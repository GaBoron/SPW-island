// SPDX-License-Identifier: GPL-3.0-only
#include <windows.h>
#include <roapi.h>
#include <dwmapi.h>
#include <d2d1.h>
#include <windows.graphics.interop.h>
#include <windows.ui.composition.interop.h>
#include <winrt/Windows.Foundation.h>
#include <winrt/Windows.Graphics.h>
#include <winrt/Windows.System.h>
#include <winrt/Windows.UI.Composition.Desktop.h>
#include <future>
#include <memory>

namespace {
using namespace winrt;
using namespace winrt::Windows::UI::Composition;
using namespace winrt::Windows::UI::Composition::Desktop;
using GeometryInterop = ABI::Windows::Graphics::IGeometrySource2DInterop;

// Carry the same curves as the Skia foreground, including disjoint playback and queue islands.
struct ClipSource : implements<ClipSource, winrt::Windows::Graphics::IGeometrySource2D, GeometryInterop> {
    com_ptr<ID2D1PathGeometry> path;

    ClipSource(ID2D1Factory* factory, float const* data, int count, bool winding) {
        check_hresult(factory->CreatePathGeometry(path.put()));
        com_ptr<ID2D1GeometrySink> sink;
        check_hresult(path->Open(sink.put()));
        sink->SetFillMode(winding ? D2D1_FILL_MODE_WINDING : D2D1_FILL_MODE_ALTERNATE);
        bool open = false;
        int i = 0;
        auto point = [&]() -> D2D1_POINT_2F {
            if (count - i < 2) throw hresult_invalid_argument();
            i += 2;
            return {data[i - 2], data[i - 1]};
        };
        while (i < count) {
            // java.awt.geom.PathIterator segment type followed by its control/end points.
            switch (static_cast<int>(data[i++])) {
            case 0:
                if (open) sink->EndFigure(D2D1_FIGURE_END_CLOSED);
                sink->BeginFigure(point(), D2D1_FIGURE_BEGIN_FILLED);
                open = true;
                break;
            case 1: sink->AddLine(point()); break;
            case 2: sink->AddQuadraticBezier(D2D1_QUADRATIC_BEZIER_SEGMENT{point(), point()}); break;
            case 3: sink->AddBezier(D2D1_BEZIER_SEGMENT{point(), point(), point()}); break;
            case 4:
                if (open) sink->EndFigure(D2D1_FIGURE_END_CLOSED);
                open = false;
                break;
            default: throw hresult_invalid_argument();
            }
        }
        if (open) sink->EndFigure(D2D1_FIGURE_END_CLOSED);
        check_hresult(sink->Close());
    }

    HRESULT __stdcall GetGeometry(ID2D1Geometry** value) noexcept override {
        path->AddRef();
        *value = path.get();
        return S_OK;
    }
    HRESULT __stdcall TryGetGeometryUsingFactory(ID2D1Factory* factory, ID2D1Geometry** value) noexcept override {
        com_ptr<ID2D1Factory> owner;
        path->GetFactory(owner.put());
        *value = nullptr;
        return owner.get() == factory ? GetGeometry(value) : S_OK;
    }
};

// AWT owns the calling thread. Balance only our successful initialization on that same thread.
struct Apartment {
    HRESULT result = RoInitialize(RO_INIT_MULTITHREADED);
    Apartment() {
        if (result != RPC_E_CHANGED_MODE) check_hresult(result);
    }
    ~Apartment() { if (SUCCEEDED(result)) RoUninitialize(); }
};

struct HostBrush {
    HWND window;
    BOOL original = FALSE;
    explicit HostBrush(HWND hwnd) : window(hwnd) {
        DwmGetWindowAttribute(window, DWMWA_USE_HOSTBACKDROPBRUSH, &original, sizeof(original));
        const BOOL enabled = TRUE;
        check_hresult(DwmSetWindowAttribute(window, DWMWA_USE_HOSTBACKDROPBRUSH, &enabled, sizeof(enabled)));
    }
    ~HostBrush() {
        if (IsWindow(window)) DwmSetWindowAttribute(window, DWMWA_USE_HOSTBACKDROPBRUSH, &original, sizeof(original));
    }
};

class GaussianBackdrop {
    Apartment apartment;
    HostBrush host;
    winrt::Windows::System::DispatcherQueueController controller{nullptr};
    Compositor compositor{nullptr};
    DesktopWindowTarget target{nullptr};
    SpriteVisual visual{nullptr};
    CompositionPathGeometry clip{nullptr};
    com_ptr<ID2D1Factory> factory;
    void start(HWND window) {
        check_hresult(D2D1CreateFactory(D2D1_FACTORY_TYPE_MULTI_THREADED, factory.put()));
        compositor = Compositor();
        auto interop = compositor.as<ABI::Windows::UI::Composition::Desktop::ICompositorDesktopInterop>();
        // Place the system backdrop below Skiko's heavyweight child, leaving input and z order untouched.
        check_hresult(interop->CreateDesktopWindowTarget(window, FALSE,
            reinterpret_cast<ABI::Windows::UI::Composition::Desktop::IDesktopWindowTarget**>(put_abi(target))));
        visual = compositor.CreateSpriteVisual();
        visual.RelativeSizeAdjustment({1.f, 1.f});
        visual.Brush(compositor.CreateHostBackdropBrush());
        clip = compositor.CreatePathGeometry();
        visual.Clip(compositor.CreateGeometricClip(clip));
        target.Root(visual);
    }

    // Only creation and teardown require the compositing thread. Do not wait for a
    // dispatch, a desktop frame or a presentation fence while the silhouette moves.
    template<typename F> void dispatch(F work) {
        auto result = std::make_shared<std::promise<HRESULT>>();
        auto ready = result->get_future();
        if (!controller.DispatcherQueue().TryEnqueue([work, result]() noexcept {
            HRESULT hr = S_OK;
            try { work(); } catch (...) { hr = winrt::to_hresult(); }
            result->set_value(hr);
        })) throw hresult_error(RO_E_CLOSED);
        check_hresult(ready.get());
    }

public:
    explicit GaussianBackdrop(HWND window) : host(window) {
        controller = winrt::Windows::System::DispatcherQueueController::CreateOnDedicatedThread();
        try {
            dispatch([this, window] { start(window); });
        } catch (...) {
            controller.ShutdownQueueAsync();
            throw;
        }
    }

    void update(float const* path, int count, bool winding, float opacity) {
        if (!path || count <= 0) throw hresult_invalid_argument();
        clip.Path(CompositionPath(make<ClipSource>(factory.get(), path, count, winding)));
        visual.Opacity(opacity);
    }

    ~GaussianBackdrop() {
        try {
            dispatch([this] {
                target.Root(nullptr);
                target.Close();
                compositor.Close();
            });
        } catch (...) {}
        try { controller.ShutdownQueueAsync(); } catch (...) {}
    }
};
}

extern "C" {
__declspec(dllexport) HRESULT BlurCreate(HWND window, void** result) noexcept {
    if (!result) return E_POINTER;
    *result = nullptr;
    try {
        *result = new GaussianBackdrop(window);
        return S_OK;
    } catch (...) { return winrt::to_hresult(); }
}

__declspec(dllexport) HRESULT BlurUpdate(void* handle, float const* path, int count, int winding, float opacity) noexcept {
    if (!handle) return E_POINTER;
    try {
        static_cast<GaussianBackdrop*>(handle)->update(path, count, winding != 0, opacity);
        return S_OK;
    } catch (...) { return winrt::to_hresult(); }
}

__declspec(dllexport) void BlurDestroy(void* handle) noexcept { delete static_cast<GaussianBackdrop*>(handle); }
}
