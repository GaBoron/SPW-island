// SPDX-License-Identifier: GPL-3.0-only
#include "../native/glass/DesktopReadback.h"
#include <cstdio>
#include <stdexcept>

using namespace winrt;

static void require(bool ok, const char* message) {
    if (!ok) throw std::runtime_error(message);
}

// Read through a separate queue only after the producer has reused its slots.
static void verify(ID3D12Device* device, ID3D12Resource* snapshot, UINT width, UINT height, UINT red) {
    const auto desc = snapshot->GetDesc();
    require(desc.Width == width && desc.Height == height, "wrong snapshot dimensions");
    D3D12_TEXTURE_COPY_LOCATION dst{};
    dst.Type = D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT;
    UINT64 bytes{};
    device->GetCopyableFootprints(&desc, 0, 1, 0, &dst.PlacedFootprint, nullptr, nullptr, &bytes);
    D3D12_HEAP_PROPERTIES heap{ D3D12_HEAP_TYPE_READBACK };
    heap.CreationNodeMask = heap.VisibleNodeMask = 1;
    D3D12_RESOURCE_DESC buffer{};
    buffer.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
    buffer.Width = bytes;
    buffer.Height = buffer.SampleDesc.Count = 1;
    buffer.DepthOrArraySize = buffer.MipLevels = 1;
    buffer.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;
    com_ptr<ID3D12Resource> pixels;
    check_hresult(device->CreateCommittedResource(&heap, D3D12_HEAP_FLAG_NONE, &buffer,
        D3D12_RESOURCE_STATE_COPY_DEST, nullptr, IID_PPV_ARGS(pixels.put())));
    dst.pResource = pixels.get();
    D3D12_TEXTURE_COPY_LOCATION src{};
    src.pResource = snapshot;
    src.Type = D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX;
    D3D12_COMMAND_QUEUE_DESC config{};
    config.Type = D3D12_COMMAND_LIST_TYPE_COPY;
    com_ptr<ID3D12CommandQueue> queue;
    com_ptr<ID3D12CommandAllocator> allocator;
    com_ptr<ID3D12GraphicsCommandList> list;
    com_ptr<ID3D12Fence> done;
    check_hresult(device->CreateCommandQueue(&config, IID_PPV_ARGS(queue.put())));
    check_hresult(device->CreateCommandAllocator(config.Type, IID_PPV_ARGS(allocator.put())));
    check_hresult(device->CreateCommandList(0, config.Type, allocator.get(), nullptr, IID_PPV_ARGS(list.put())));
    check_hresult(device->CreateFence(0, D3D12_FENCE_FLAG_NONE, IID_PPV_ARGS(done.put())));
    list->CopyTextureRegion(&dst, 0, 0, 0, &src, nullptr);
    check_hresult(list->Close());
    ID3D12CommandList* lists[]{ list.get() };
    queue->ExecuteCommandLists(1, lists);
    check_hresult(queue->Signal(done.get(), 1));
    check_hresult(done->SetEventOnCompletion(1, nullptr));
    require(done->GetCompletedValue() == 1, "readback device lost");
    void* mapped{};
    check_hresult(pixels->Map(0, nullptr, &mapped));
    for (UINT y = 0; y < height; ++y) {
        auto row = static_cast<const uint8_t*>(mapped) + y * dst.PlacedFootprint.Footprint.RowPitch;
        for (UINT x = 0; x < width; ++x)
            require(row[x*4] == 255 && row[x*4+1] == 0 && row[x*4+2] == red && row[x*4+3] == 255,
                "retained snapshot changed");
    }
    pixels->Unmap(0, nullptr);
}

int main() try {
    com_ptr<ID3D11Device> device;
    com_ptr<ID3D11DeviceContext> context;
    check_hresult(D3D11CreateDevice(nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, D3D11_CREATE_DEVICE_BGRA_SUPPORT,
        nullptr, 0, D3D11_SDK_VERSION, device.put(), nullptr, context.put()));
    com_ptr<IDXGIAdapter> adapter;
    check_hresult(device.as<IDXGIDevice>()->GetAdapter(adapter.put()));
    com_ptr<ID3D12Device> consumer;
    check_hresult(D3D12CreateDevice(adapter.get(), D3D_FEATURE_LEVEL_11_0, IID_PPV_ARGS(consumer.put())));
    D3D11_TEXTURE2D_DESC desc{ 1280, 512, 1, 1, DXGI_FORMAT_B8G8R8A8_UNORM, {1, 0},
        D3D11_USAGE_DEFAULT, D3D11_BIND_RENDER_TARGET };
    com_ptr<ID3D11Texture2D> source;
    com_ptr<ID3D11RenderTargetView> view;
    check_hresult(device->CreateTexture2D(&desc, nullptr, source.put()));
    check_hresult(device->CreateRenderTargetView(source.get(), nullptr, view.put()));
    DesktopReadback capture(device.get(), context.get());
    require(capture.shareWith(consumer.get()), "shared capture unavailable");
    DesktopReadback::Frame frame;
    auto submit = [&](int red, RECT crop = {3, 5, 964, 261}) {
        float rgba[]{ red / 255.f, 0, 1, 1 };
        context->ClearRenderTargetView(view.get(), rgba);
        return capture.submit(device.get(), context.get(), source.get(), crop, {}, red, red);
    };
    auto receive = [&](int latest) {
        const auto deadline = GetTickCount64() + 5000;
        while (capture.pending()) {
            if (!capture.takeLatest(context.get(), frame)) {
                require(GetTickCount64() < deadline, "capture timed out");
                WaitForSingleObject(capture.completion(), 50);
            }
        }
        require(frame.sourceTime == latest, "did not publish newest frame");
        capture.prepareNext();
    };
    require(submit(1), "initial submit");
    receive(1);
    auto first = frame.snapshot;
    // A reservation is single-use. Hold its result across another reservation,
    // a change of aspect ratio, and a reset before the next submit.
    require(submit(110), "stable size");
    receive(110);
    capture.prepareNext();
    require(submit(111), "prepared submit");
    receive(111);
    auto retained = frame.snapshot;
    const RECT reshaped{0, 0, 512, 480};
    require(submit(112, reshaped), "discard mismatched reservation");
    receive(112);
    verify(consumer.get(), frame.snapshot.get(), 512, 480, 112);
    require(submit(113, reshaped), "repeat changed size");
    receive(113);
    capture.reset();
    require(submit(114), "submit after reservation reset");
    receive(114);
    verify(consumer.get(), retained.get(), 961, 256, 111);
    verify(consumer.get(), frame.snapshot.get(), 961, 256, 114);

    for (int n = 2; n <= 92; n += 3) {
        require(submit(n) && submit(n+1) && submit(n+2) && !submit(0), "slot capacity");
        receive(n+2);
    }
    auto last = frame.snapshot;
    require(submit(95, {0, 0, 1280, 512}), "resized submit");
    receive(95);
    auto large = frame.snapshot;
    capture.filterUnchanged(device.get());
    auto drain = [&] {
        const auto deadline = GetTickCount64() + 5000;
        bool published = false;
        while (capture.pending()) {
            require(GetTickCount64() < deadline, "comparison timed out");
            WaitForSingleObject(capture.completion(), 50);
            if (capture.takeLatest(context.get(), frame)) published = true;
        }
        return published;
    };
    require(submit(95) && drain(), "first dialog crop");
    require(submit(95) && !drain(), "duplicate dialog crop");
    require(submit(96) && submit(96) && submit(96) && drain(), "coalesced change");
    require(frame.sourceTime == 96, "lost changed frame");
    const RECT moved{ 4, 5, 965, 261 };
    require(submit(96, moved) && drain(), "moved identical crop");
    const D3D11_BOX corner{ 964, 260, 0, 965, 261, 1 };
    const UINT pixel = 0xff6100ff;
    context->UpdateSubresource(source.get(), 0, &corner, &pixel, 4, 0);
    require(capture.submit(device.get(), context.get(), source.get(), moved, {}, 97, 97) && drain(),
        "one channel changed by one at the last pixel");
    require(capture.submit(device.get(), context.get(), source.get(), moved, {}, 98, 98) && !drain(),
        "repeated single-pixel change");
    capture.reset();
    require(capture.submit(device.get(), context.get(), source.get(), moved, {}, 99, 99) && drain(),
        "first frame after session reset");
    require(submit(96) && capture.completion(), "pending reset");
    capture.reset();
    require(!capture.pending() && submit(97), "restart after reset");
    capture.useCpu();
    require(!capture.shared() && submit(98), "CPU fallback");
    receive(98);
    require(!frame.snapshot && frame.pixels.size() == 961 * 256 * 4 && frame.pixels[2] == 98, "CPU pixels");
    verify(consumer.get(), first.get(), 961, 256, 1);
    verify(consumer.get(), last.get(), 961, 256, 94);
    verify(consumer.get(), large.get(), 1280, 512, 95);
    std::puts("Desktop readback passed");
    return 0;
} catch (hresult_error const& error) {
    std::fprintf(stderr, "HRESULT %08x: %ls\n", unsigned(error.code()), error.message().c_str());
    return 1;
} catch (std::exception const& error) {
    std::fprintf(stderr, "%s\n", error.what());
    return 1;
}
