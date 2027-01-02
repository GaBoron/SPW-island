// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <d3d11.h>
#include <d3dcompiler.h>
#include <winrt/base.h>
#pragma comment(lib, "d3dcompiler.lib")

// WGC's FP16 monitor frames are linear scRGB, not the PQ signal on the wire.
// Convert just the requested pixels into the sRGB-encoded BGRA used by both
// Skiko and the CPU transport. The capture worker owns the immediate context.
class DesktopToneMap {
    winrt::com_ptr<ID3D11VertexShader> vertex;
    winrt::com_ptr<ID3D11PixelShader> pixel;
    winrt::com_ptr<ID3D11Buffer> constants;
    float exposure = 0;
    winrt::com_ptr<ID3D11Texture2D> crop;
    winrt::com_ptr<ID3D11ShaderResourceView> input;
    winrt::com_ptr<ID3D11Texture2D> cpuOutput;
    winrt::com_ptr<ID3D11RenderTargetView> cpuTarget;
    UINT width = 0, height = 0;

    static winrt::com_ptr<ID3DBlob> compile(const char* entry, const char* target) {
        constexpr char shader[] = R"(
            Texture2D<float4> desktop : register(t0);
            cbuffer Display : register(b0) { float exposure; };

            float4 fullscreenVertex(uint id : SV_VertexID) : SV_Position {
                return float4(id == 1 ? 3 : -1, id == 2 ? -3 : 1, 0, 1);
            }

            float4 convert(float4 position : SV_Position) : SV_Target {
                float3 rgb = desktop.Load(int3(position.xy, 0)).rgb * exposure;
                // Bring out-of-gamut colors toward an equal-luminance neutral
                // until all channels are nonnegative. Keep in-gamut hues intact.
                float low = min(rgb.r, min(rgb.g, rgb.b));
                if (low < 0) {
                    float y = max(0, dot(rgb, float3(0.2126, 0.7152, 0.0722)));
                    rgb = (rgb - low) * (y / (y - low));
                }
                // Linear through 75% of SDR white. A continuous, unit-slope
                // shoulder reserves highlight detail without clipping channels independently.
                float peak = max(rgb.r, max(rgb.g, rgb.b));
                if (peak > 0.75) {
                    float excess = peak - 0.75;
                    rgb *= (0.75 + 0.25 * excess / (excess + 0.25)) / peak;
                }
                rgb = saturate(rgb);
                float3 encoded = rgb <= 0.0031308 ? rgb * 12.92 : 1.055 * pow(rgb, 1.0 / 2.4) - 0.055;
                return float4(encoded, 1);
            }
        )";
        winrt::com_ptr<ID3DBlob> code, errors;
        const auto result = D3DCompile(shader, sizeof(shader) - 1, nullptr, nullptr, nullptr,
            entry, target, 0, 0, code.put(), errors.put());
        if (FAILED(result) && errors)
            throw winrt::hresult_error(result, winrt::to_hstring(static_cast<const char*>(errors->GetBufferPointer())));
        winrt::check_hresult(result);
        return code;
    }

    void resize(ID3D11Device* device, UINT w, UINT h, bool cpu) {
        // Capture textures need not have D3D11_BIND_SHADER_RESOURCE. One
        // reusable FP16 crop is sufficient because all draws are ordered here.
        D3D11_TEXTURE2D_DESC desc{ w, h, 1, 1, DXGI_FORMAT_R16G16B16A16_FLOAT, {1, 0},
            D3D11_USAGE_DEFAULT, D3D11_BIND_SHADER_RESOURCE };
        input = nullptr;
        crop = nullptr;
        cpuTarget = nullptr;
        cpuOutput = nullptr;
        width = 0;
        height = 0;
        winrt::check_hresult(device->CreateTexture2D(&desc, nullptr, crop.put()));
        winrt::check_hresult(device->CreateShaderResourceView(crop.get(), nullptr, input.put()));
        if (cpu) {
            desc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
            desc.BindFlags = D3D11_BIND_RENDER_TARGET;
            winrt::check_hresult(device->CreateTexture2D(&desc, nullptr, cpuOutput.put()));
            winrt::check_hresult(device->CreateRenderTargetView(cpuOutput.get(), nullptr, cpuTarget.put()));
        }
        width = w;
        height = h;
    }

public:
    explicit DesktopToneMap(ID3D11Device* device) {
        static const auto vs = compile("fullscreenVertex", "vs_4_0");
        static const auto ps = compile("convert", "ps_4_0");
        winrt::check_hresult(device->CreateVertexShader(vs->GetBufferPointer(), vs->GetBufferSize(),
            nullptr, vertex.put()));
        winrt::check_hresult(device->CreatePixelShader(ps->GetBufferPointer(), ps->GetBufferSize(),
            nullptr, pixel.put()));
        D3D11_BUFFER_DESC desc{ 16, D3D11_USAGE_DEFAULT, D3D11_BIND_CONSTANT_BUFFER };
        winrt::check_hresult(device->CreateBuffer(&desc, nullptr, constants.put()));
    }

    void draw(ID3D11Device* device, ID3D11DeviceContext* context, ID3D11Texture2D* source,
              const D3D11_BOX& box, float relativeExposure, ID3D11RenderTargetView* sharedTarget,
              ID3D11Texture2D* destination) {
        const auto w = box.right - box.left, h = box.bottom - box.top;
        if (width != w || height != h || (!sharedTarget && !cpuTarget))
            resize(device, w, h, !sharedTarget);
        if (exposure != relativeExposure) {
            exposure = relativeExposure;
            const float data[4]{ exposure };
            context->UpdateSubresource(constants.get(), 0, nullptr, data, 0, 0);
        }
        context->CopySubresourceRegion(crop.get(), 0, 0, 0, 0, source, 0, &box);
        const D3D11_VIEWPORT viewport{ 0, 0, float(w), float(h), 0, 1 };
        context->RSSetViewports(1, &viewport);
        context->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
        context->VSSetShader(vertex.get(), nullptr, 0);
        context->PSSetShader(pixel.get(), nullptr, 0);
        ID3D11Buffer* buffer = constants.get();
        context->PSSetConstantBuffers(0, 1, &buffer);
        ID3D11ShaderResourceView* view = input.get();
        context->PSSetShaderResources(0, 1, &view);
        auto target = sharedTarget ? sharedTarget : cpuTarget.get();
        context->OMSetRenderTargets(1, &target, nullptr);
        context->Draw(3, 0);
        context->OMSetRenderTargets(0, nullptr, nullptr);
        view = nullptr;
        context->PSSetShaderResources(0, 1, &view);
        if (!sharedTarget) context->CopySubresourceRegion(destination, 0, 0, 0, 0, cpuOutput.get(), 0, nullptr);
    }
};
