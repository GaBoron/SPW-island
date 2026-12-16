// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <d3d11_4.h>
#include <d3d12.h>
#include <winrt/base.h>
#include <algorithm>
#include <cstdint>
#include <utility>

// Skiko does not expose a completion fence for its asynchronous image snapshot.
// Give it a write-once resource. Only this queue reads the reusable shared texture.
class DesktopSnapshotQueue {
    winrt::com_ptr<ID3D12Device> device;
    winrt::com_ptr<ID3D12CommandQueue> queue;
    winrt::com_ptr<ID3D12Fence> produced;
    winrt::com_ptr<ID3D12Fence> copied;
    uint64_t lastSignal = 0;
    uint64_t lastSubmission = 0;

    // Bump allocation only. Never wrap or refill a used range, even when a Java
    // lease ends. A retained snapshot keeps its backing heap alive independently.
    winrt::com_ptr<ID3D12Heap> page;
    UINT64 offset = 0, capacity = 0;
    D3D12_RESOURCE_DESC previous{};
    winrt::com_ptr<ID3D12Resource> prepared;
    bool stableSize = false;
    static D3D12_HEAP_PROPERTIES properties() {
        D3D12_HEAP_PROPERTIES props{};
        props.Type = D3D12_HEAP_TYPE_DEFAULT;
        props.CreationNodeMask = props.VisibleNodeMask = 1;
        return props;
    }
    HRESULT newPage() noexcept {
        page = nullptr;
        offset = 0;
        D3D12_HEAP_DESC heap{};
        heap.Properties = properties();
        heap.SizeInBytes = capacity;
        heap.Flags = D3D12_HEAP_FLAG_ALLOW_ONLY_RT_DS_TEXTURES;
        return device->CreateHeap(&heap, IID_PPV_ARGS(page.put()));
    }
    winrt::com_ptr<ID3D12Resource> allocate(D3D12_RESOURCE_DESC desc) {
        desc.Flags = D3D12_RESOURCE_FLAG_ALLOW_RENDER_TARGET;
        const auto info = device->GetResourceAllocationInfo(0, 1, &desc);
        const auto size = info.SizeInBytes;
        constexpr UINT64 budget = 4 * 1024 * 1024;
        winrt::com_ptr<ID3D12Resource> result;
        // Single-sample BGRA targets have the same placement alignment. Avoid
        // retaining a batch of unusually large crops.
        if (size > budget / 2 || !size || info.Alignment != D3D12_DEFAULT_RESOURCE_PLACEMENT_ALIGNMENT) {
            page = nullptr;
            capacity = 0;
            auto props = properties();
            winrt::check_hresult(device->CreateCommittedResource(&props, D3D12_HEAP_FLAG_NONE, &desc,
                D3D12_RESOURCE_STATE_COMMON, nullptr, IID_PPV_ARGS(result.put())));
            return result;
        }
        if (!page || size > capacity - offset) {
            capacity = size * std::min<UINT64>(4, budget / size);
            winrt::check_hresult(newPage());
        }
        winrt::check_hresult(device->CreatePlacedResource(page.get(), offset, &desc,
            D3D12_RESOURCE_STATE_COMMON, nullptr, IID_PPV_ARGS(result.put())));
        static constexpr GUID backingHeap{ 0x273297df, 0xe763, 0x48db, { 0xb8,0x45,0x0a,0x15,0x4c,0x42,0x16,0x00 } };
        winrt::check_hresult(result->SetPrivateDataInterface(backingHeap, page.get()));
        offset += size;
        if (offset == capacity) page = nullptr;
        return result;
    }
public:
    struct Copy {
        winrt::com_ptr<ID3D12CommandAllocator> allocator;
        winrt::com_ptr<ID3D12GraphicsCommandList> commands;
        winrt::com_ptr<ID3D12Resource> snapshot;
    };

    DesktopSnapshotQueue(ID3D12Device* consumer, ID3D11Fence* producer) {
        device.copy_from(consumer);
        winrt::handle handle;
        winrt::check_hresult(producer->CreateSharedHandle(nullptr, GENERIC_ALL, nullptr, handle.put()));
        winrt::check_hresult(device->OpenSharedHandle(handle.get(), IID_PPV_ARGS(produced.put())));
        winrt::check_hresult(device->CreateFence(0, D3D12_FENCE_FLAG_NONE, IID_PPV_ARGS(copied.put())));
        D3D12_COMMAND_QUEUE_DESC desc{};
        desc.Type = D3D12_COMMAND_LIST_TYPE_COPY;
        winrt::check_hresult(device->CreateCommandQueue(&desc, IID_PPV_ARGS(queue.put())));
    }

    ID3D12Device* consumer() const { return device.get(); }
    ID3D12Fence* completion() const { return copied.get(); }

    // Only called after publishing the last completed frame in a batch.
    void prepareNext() noexcept {
        // Only pre-create a placed resource for a stable crop. Committed
        // allocations have no page budget and stay strictly demand-driven.
        if (!capacity || prepared) return;
        if (!page && FAILED(newPage())) return;
        if (!stableSize) return;
        try {
            prepared = allocate(previous);
        } catch (...) {
            // No commands reference this reservation. Keep normal submission
            // responsible for reporting a persistent allocation failure.
            prepared = nullptr;
        }
    }

    // Called only on reset or teardown on the worker. Never free an in-flight allocator.
    void drain() noexcept {
        // ExecuteCommandLists can succeed even if the subsequent signal fails.
        while (lastSubmission > lastSignal && SUCCEEDED(device->GetDeviceRemovedReason())) {
            if (SUCCEEDED(queue->Signal(copied.get(), lastSubmission))) lastSignal = lastSubmission;
            else Sleep(1);
        }
        if (copied->GetCompletedValue() < lastSignal &&
            FAILED(copied->SetEventOnCompletion(lastSignal, nullptr))) {
            while (copied->GetCompletedValue() < lastSignal) Sleep(1);
        }
        prepared = nullptr;
        previous = {};
        stableSize = false;
        page = nullptr;
        capacity = 0;
    }

    void submit(Copy& copy, ID3D12Resource* source, uint64_t sequence) {
        // All sources are single-mip, single-sample BGRA textures from
        // DesktopSharedTexture. A reservation has never been written or leased.
        const auto desc = source->GetDesc();
        stableSize = previous.Width == desc.Width && previous.Height == desc.Height;
        previous = desc;
        if (!stableSize) prepared = nullptr;
        copy.snapshot = prepared ? std::move(prepared) : allocate(desc);
        constexpr auto type = D3D12_COMMAND_LIST_TYPE_COPY;
        if (!copy.allocator) {
            winrt::check_hresult(device->CreateCommandAllocator(type, IID_PPV_ARGS(copy.allocator.put())));
            winrt::check_hresult(device->CreateCommandList(0, type, copy.allocator.get(), nullptr,
                IID_PPV_ARGS(copy.commands.put())));
        } else {
            winrt::check_hresult(copy.allocator->Reset());
            winrt::check_hresult(copy.commands->Reset(copy.allocator.get(), nullptr));
        }
        // COPY queue accesses promote from COMMON and decay back on completion.
        copy.commands->CopyResource(copy.snapshot.get(), source);
        winrt::check_hresult(copy.commands->Close());
        winrt::check_hresult(queue->Wait(produced.get(), sequence));
        ID3D12CommandList* lists[] = { copy.commands.get() };
        queue->ExecuteCommandLists(1, lists);
        lastSubmission = sequence;
        winrt::check_hresult(queue->Signal(copied.get(), sequence));
        lastSignal = sequence;
    }
};
