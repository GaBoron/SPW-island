// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <windows.h>
#include <dxgi1_6.h>
#include <winrt/base.h>
#include <vector>

struct DesktopColor {
    bool hdr = false;
    // Windows reports the SDR white multiplier in thousandths of scRGB reference white (80 nits).
    // Zero means no reading is available. Never carry another monitor's white level across.
    ULONG whiteLevel = 0;

    DXGI_FORMAT format() const {
        return hdr ? DXGI_FORMAT_R16G16B16A16_FLOAT : DXGI_FORMAT_B8G8R8A8_UNORM;
    }
    float relativeExposure() const { return whiteLevel ? 1000.f / whiteLevel : 1.f; }
};

// DXGI identifies the active color space. DisplayConfig addresses white level by
// target ID, so resolve the same display's GDI source name, even on hybrid GPUs.
class DesktopDisplay {
    winrt::com_ptr<IDXGIFactory1> factory;
    winrt::com_ptr<IDXGIOutput6> output;
    DISPLAYCONFIG_SDR_WHITE_LEVEL white{};

    void select(HMONITOR monitor) {
        white = {};
        output = nullptr;
        factory = nullptr;
        winrt::check_hresult(CreateDXGIFactory1(IID_PPV_ARGS(factory.put())));
        for (UINT a = 0;; ++a) {
            winrt::com_ptr<IDXGIAdapter1> adapter;
            const auto adapterStatus = factory->EnumAdapters1(a, adapter.put());
            if (adapterStatus == DXGI_ERROR_NOT_FOUND) break;
            winrt::check_hresult(adapterStatus);
            for (UINT o = 0;; ++o) {
                winrt::com_ptr<IDXGIOutput> candidate;
                const auto status = adapter->EnumOutputs(o, candidate.put());
                if (status == DXGI_ERROR_NOT_FOUND) break;
                winrt::check_hresult(status);
                DXGI_OUTPUT_DESC description{};
                winrt::check_hresult(candidate->GetDesc(&description));
                if (description.Monitor == monitor) {
                    output = candidate.try_as<IDXGIOutput6>();
                    return;
                }
            }
        }
        throw winrt::hresult_error(DXGI_ERROR_NOT_FOUND, L"Cannot identify the capture display");
    }

    void findTarget(const wchar_t* deviceName) {
        UINT32 pathCount{}, modeCount{};
        if (GetDisplayConfigBufferSizes(QDC_ONLY_ACTIVE_PATHS, &pathCount, &modeCount) != ERROR_SUCCESS)
            return;
        std::vector<DISPLAYCONFIG_PATH_INFO> paths(pathCount);
        std::vector<DISPLAYCONFIG_MODE_INFO> modes(modeCount);
        if (QueryDisplayConfig(QDC_ONLY_ACTIVE_PATHS, &pathCount, paths.data(),
                &modeCount, modes.data(), nullptr) != ERROR_SUCCESS) return;
        for (UINT32 i = 0; i < pathCount; ++i) {
            const auto& path = paths[i];
            DISPLAYCONFIG_SOURCE_DEVICE_NAME source{};
            source.header = { DISPLAYCONFIG_DEVICE_INFO_GET_SOURCE_NAME, sizeof(source),
                path.sourceInfo.adapterId, path.sourceInfo.id };
            if (DisplayConfigGetDeviceInfo(&source.header) != ERROR_SUCCESS ||
                lstrcmpiW(source.viewGdiDeviceName, deviceName) != 0) continue;
            white.header = { DISPLAYCONFIG_DEVICE_INFO_GET_SDR_WHITE_LEVEL, sizeof(white),
                path.targetInfo.adapterId, path.targetInfo.id };
            return;
        }
    }

public:
    bool current() const { return factory && factory->IsCurrent(); }

    DesktopColor read(HMONITOR monitor, bool reselect) {
        // A stale factory can keep reporting the pre-toggle color space on its old output.
        if (reselect || !current()) select(monitor);
        if (!output) return {};
        DXGI_OUTPUT_DESC1 desc{};
        winrt::check_hresult(output->GetDesc1(&desc));
        if (desc.ColorSpace != DXGI_COLOR_SPACE_RGB_FULL_G2084_NONE_P2020) {
            white = {};
            return {};
        }
        if (!white.header.size) findTarget(desc.DeviceName);
        if (white.header.size && DisplayConfigGetDeviceInfo(&white.header) == ERROR_SUCCESS &&
            white.SDRWhiteLevel > 0) return { true, white.SDRWhiteLevel };
        // Topology can change between the size, path and target queries. Retry on the next poll.
        white = {};
        return { true, 0 };
    }
};
