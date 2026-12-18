// SPDX-License-Identifier: GPL-3.0-only
#include "../native/glass/DesktopReadback.h"
#include <DirectXPackedVector.h>
#include <cstdio>
#include <stdexcept>

using namespace winrt;

static void require(bool ok, const char* message) {
    if (!ok) throw std::runtime_error(message);
}

// Read through a separate queue only after the producer has reused its slots.
static std::vector<uint8_t> readSnapshot(ID3D12Device* device, ID3D12Resource* snapshot, UINT width, UINT height) {
    const auto desc = snapshot->GetDesc();
    require(desc.Width == width && desc.Height == height, "wrong snapshot dimensions");
    require(desc.Format == DXGI_FORMAT_B8G8R8A8_UNORM, "unexpected Skia texture format");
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
    std::vector<uint8_t> result(size_t(width) * height * 4);
    for (UINT y = 0; y < height; ++y) {
        auto row = static_cast<const uint8_t*>(mapped) + y * dst.PlacedFootprint.Footprint.RowPitch;
        std::memcpy(result.data() + size_t(y) * width * 4, row, size_t(width) * 4);
    }
    pixels->Unmap(0, nullptr);
    return result;
}

static void verify(ID3D12Device* device, ID3D12Resource* snapshot, UINT width, UINT height, UINT red) {
    const auto pixels = readSnapshot(device, snapshot, width, height);
    for (size_t i = 0; i < pixels.size(); i += 4)
        require(pixels[i] == 255 && pixels[i+1] == 0 && pixels[i+2] == red && pixels[i+3] == 255,
            "retained snapshot changed");
}

static void verifyHdr(ID3D11Device* device, ID3D11DeviceContext* context, ID3D12Device* consumer) {
    // 160-nit SDR white. Use a non-shader-readable WGC-like frame with padding
    // and a negative desktop origin to catch accidental full-frame sampling.
    using DirectX::PackedVector::XMHALF4;
    XMHALF4 data[4][16]{};
    for (int y : {1, 2}) {
        auto row = data[y] + 3;
        row[0] = XMHALF4(0.f, 0.f, 0.f, 0.f);
        row[1] = XMHALF4(1.f, .5f, .002f, 1.f);
        row[2] = XMHALF4(1.5f, 1.5f, 1.5f, 1.f);
        row[3] = XMHALF4(2.f, 2.f, 2.f, 1.f);
        row[4] = XMHALF4(4.f, 4.f, 4.f, 1.f);
        row[5] = XMHALF4(8.f, 8.f, 8.f, 1.f);
        row[6] = XMHALF4(-.25f, 1.f, .125f, 1.f);
        row[7] = XMHALF4(4.f, 2.f, 1.f, 1.f);
        row[8] = XMHALF4(-1.f, -1.f, -1.f, 1.f);
    }
    D3D11_TEXTURE2D_DESC desc{ 16, 4, 1, 1, DXGI_FORMAT_R16G16B16A16_FLOAT, {1, 0}, D3D11_USAGE_DEFAULT };
    D3D11_SUBRESOURCE_DATA initial{ data, sizeof(data[0]) };
    com_ptr<ID3D11Texture2D> source;
    check_hresult(device->CreateTexture2D(&desc, &initial, source.put()));
    DesktopReadback capture(device, context);
    require(capture.shareWith(consumer), "HDR sharing unavailable");
    capture.filterUnchanged(device);
    DesktopReadback::Frame frame;
    auto receive = [&] {
        const auto deadline = GetTickCount64() + 5000;
        while (capture.pending()) {
            require(GetTickCount64() < deadline, "HDR readback timed out");
            WaitForSingleObject(capture.completion(), 50);
            if (capture.takeLatest(context, frame)) return true;
        }
        return false;
    };
    auto convert = [&](ULONG white, LONG w = 9) {
        require(capture.submit(device, context, source.get(), { -97, 21, -97 + w, 23 },
            { -100, 20 }, 1, 1, {true, white}), "HDR submit");
        return receive();
    };
    require(convert(2000), "first HDR frame missing");
    auto original = frame.snapshot;
    const auto bgra = readSnapshot(consumer, original.get(), 9, 2);
    require(std::equal(bgra.begin(), bgra.begin() + 36, bgra.begin() + 36), "HDR row pitch");
    for (size_t i = 3; i < bgra.size(); i += 4) require(bgra[i] == 255, "non-opaque monitor");
    auto gray = [&](int index) {
        const auto pixel = bgra.data() + index * 4;
        require(pixel[0] == pixel[1] && pixel[1] == pixel[2], "neutral acquired a tint");
        return pixel[0];
    };
    require(gray(0) == 0 && gray(8) == 0, "black or negative scRGB lifted");
    require(bgra[4] == 3 && bgra[5] == 137 && bgra[6] == 188, "SDR white, sRGB transfer or BGRA order");
    require(gray(2) == 225 && gray(3) >= 235 && gray(3) < gray(4) && gray(4) < gray(5),
        "SDR midtones or HDR highlight separation lost");
    require(bgra[26] == 0 && bgra[25] > bgra[24] && bgra[24] > 0, "out-of-gamut color");
    require(bgra[30] == gray(4) && bgra[29] < 188 && bgra[29] > bgra[28], "colored highlight clipped");
    require(!convert(2000), "duplicate tone-mapped dialog frame");
    require(convert(1000), "white adjustment did not update the crop");
    const auto brighter = readSnapshot(consumer, frame.snapshot.get(), 9, 2);
    require(brighter[6] == gray(3), "new SDR white ignored");
    require(!convert(0), "unavailable white level must use scRGB reference white");
    require(convert(2000, 7), "resized HDR crop");
    require(readSnapshot(consumer, frame.snapshot.get(), 7, 2)[6] == 188, "resized HDR pixel");
    capture.reset();
    desc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
    std::array<UINT, 16 * 4> pixels;
    pixels.fill(0xff6200ff);
    D3D11_SUBRESOURCE_DATA sdrData{ pixels.data(), 16 * sizeof(UINT) };
    com_ptr<ID3D11Texture2D> sdr;
    check_hresult(device->CreateTexture2D(&desc, &sdrData, sdr.put()));
    require(capture.submit(device, context, sdr.get(), { 0, 0, 9, 2 }, {}, 2, 2) && receive(), "HDR to SDR reset");
    verify(consumer, frame.snapshot.get(), 9, 2, 98);
    capture.reset();
    require(convert(2000) && readSnapshot(consumer, frame.snapshot.get(), 9, 2) == bgra, "SDR to HDR reset");
    capture.useCpu();
    require(convert(2000) && !frame.snapshot && frame.pixels == bgra, "HDR CPU transport differs from GPU");
    require(readSnapshot(consumer, original.get(), 9, 2) == bgra, "retained HDR frame changed");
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
    verifyHdr(device.get(), context.get(), consumer.get());
    std::puts("Desktop readback passed");
    return 0;
} catch (hresult_error const& error) {
    std::fprintf(stderr, "HRESULT %08x: %ls\n", unsigned(error.code()), error.message().c_str());
    return 1;
} catch (std::exception const& error) {
    std::fprintf(stderr, "%s\n", error.what());
    return 1;
}
