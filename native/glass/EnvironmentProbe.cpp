// SPDX-License-Identifier: GPL-3.0-only
#include <windows.h>
#include <dxgi1_6.h>
#include <winrt/base.h>
#include <algorithm>
#include <cstring>
#include "DesktopDisplay.h"

namespace {
using GetDpiForMonitorFn = HRESULT(WINAPI*)(HMONITOR, int, UINT*, UINT*);
using GetDpiForSystemFn = UINT(WINAPI*)();

int queryDpiPercent(HMONITOR monitor) noexcept {
    // MDT_EFFECTIVE_DPI = 0
    if (HMODULE shcore = LoadLibraryW(L"Shcore.dll")) {
        auto fn = reinterpret_cast<GetDpiForMonitorFn>(GetProcAddress(shcore, "GetDpiForMonitor"));
        UINT dpiX = 0, dpiY = 0;
        const HRESULT hr = fn ? fn(monitor, 0, &dpiX, &dpiY) : E_FAIL;
        FreeLibrary(shcore);
        if (SUCCEEDED(hr) && dpiX > 0) {
            return std::clamp(static_cast<int>(MulDiv(static_cast<int>(dpiX), 100, 96)), 50, 600);
        }
    }
    if (HMODULE user32 = GetModuleHandleW(L"user32.dll")) {
        auto fn = reinterpret_cast<GetDpiForSystemFn>(GetProcAddress(user32, "GetDpiForSystem"));
        if (fn) {
            const UINT dpi = fn();
            if (dpi > 0) {
                return std::clamp(static_cast<int>(MulDiv(static_cast<int>(dpi), 100, 96)), 50, 600);
            }
        }
    }
    return 0;
}

int queryRefreshHz(HMONITOR monitor) noexcept {
    MONITORINFOEXW info{};
    info.cbSize = sizeof(info);
    if (!GetMonitorInfoW(monitor, &info)) return 0;
    DEVMODEW mode{};
    mode.dmSize = sizeof(mode);
    if (!EnumDisplaySettingsW(info.szDevice, ENUM_CURRENT_SETTINGS, &mode)) return 0;
    const int hz = static_cast<int>(mode.dmDisplayFrequency);
    return (hz >= 24 && hz <= 1000) ? hz : 0;
}

void writeUtf8(const wchar_t* src, char* dst, int capacity) noexcept {
    if (!dst || capacity <= 0) return;
    dst[0] = '\0';
    if (!src || !src[0]) return;
    const int written = WideCharToMultiByte(CP_UTF8, 0, src, -1, dst, capacity, nullptr, nullptr);
    if (written <= 0) dst[0] = '\0';
}

bool probeAdapterName(HMONITOR monitor, char* gpuBuffer, int gpuCapacity) noexcept {
    if (!gpuBuffer || gpuCapacity <= 0) return false;
    gpuBuffer[0] = '\0';
    try {
        winrt::com_ptr<IDXGIFactory1> factory;
        if (FAILED(CreateDXGIFactory1(IID_PPV_ARGS(factory.put())))) return false;

        wchar_t fallbackName[128]{};
        for (UINT a = 0;; ++a) {
            winrt::com_ptr<IDXGIAdapter1> adapter;
            if (factory->EnumAdapters1(a, adapter.put()) == DXGI_ERROR_NOT_FOUND) break;
            DXGI_ADAPTER_DESC1 desc{};
            if (FAILED(adapter->GetDesc1(&desc))) continue;
            if (!fallbackName[0] && (desc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE) == 0 && desc.Description[0]) {
                wcsncpy_s(fallbackName, desc.Description, _TRUNCATE);
            }
            for (UINT o = 0;; ++o) {
                winrt::com_ptr<IDXGIOutput> output;
                if (adapter->EnumOutputs(o, output.put()) == DXGI_ERROR_NOT_FOUND) break;
                DXGI_OUTPUT_DESC outDesc{};
                if (SUCCEEDED(output->GetDesc(&outDesc)) && outDesc.Monitor == monitor) {
                    writeUtf8(desc.Description, gpuBuffer, gpuCapacity);
                    return gpuBuffer[0] != '\0';
                }
            }
        }
        if (fallbackName[0]) {
            writeUtf8(fallbackName, gpuBuffer, gpuCapacity);
            return gpuBuffer[0] != '\0';
        }
    } catch (...) {}
    return false;
}
}

extern "C" {
/**
 * One-shot display/GPU/HDR probe for telemetry initialization on a background thread.
 * Returns 0 on success (fields that could not be queried are left at 0 / empty string).
 */
__declspec(dllexport) int GlassProbeEnvironment(
    int originX, int originY, int usePoint,
    char* gpuBuffer, int gpuCapacity,
    int* outRefreshHz, int* outDpiPercent, int* outHdr
) noexcept {
    if (gpuBuffer && gpuCapacity > 0) gpuBuffer[0] = '\0';
    if (outRefreshHz) *outRefreshHz = 0;
    if (outDpiPercent) *outDpiPercent = 0;
    if (outHdr) *outHdr = 0;
    try {
        const POINT pt{ usePoint ? originX : 0, usePoint ? originY : 0 };
        HMONITOR monitor = MonitorFromPoint(pt, usePoint ? MONITOR_DEFAULTTONEAREST : MONITOR_DEFAULTTOPRIMARY);
        if (!monitor) return -1;

        if (outRefreshHz) *outRefreshHz = queryRefreshHz(monitor);
        if (outDpiPercent) *outDpiPercent = queryDpiPercent(monitor);
        if (gpuBuffer && gpuCapacity > 0) probeAdapterName(monitor, gpuBuffer, gpuCapacity);
        if (outHdr) {
            try {
                DesktopDisplay display;
                const auto color = display.read(monitor, true);
                *outHdr = color.hdr ? 1 : 0;
            } catch (...) {
                *outHdr = 0;
            }
        }
        return 0;
    } catch (...) {
        return -2;
    }
}
}
