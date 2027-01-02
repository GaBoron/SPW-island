// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <d3d11.h>
#include <d3dcompiler.h>
#include <winrt/base.h>
#pragma comment(lib, "d3dcompiler.lib")

// Auxiliary windows have no animation clock. WGC may still deliver a new monitor
// texture on every refresh, even when every byte under the glass is unchanged.
class DesktopCropChanges {
    winrt::com_ptr<ID3D11ComputeShader> shader;
    winrt::com_ptr<ID3D11UnorderedAccessView> history;
    winrt::com_ptr<ID3D11Buffer> flag;
    winrt::com_ptr<ID3D11UnorderedAccessView> output;
    RECT previous{};

public:
    struct Slot {
        winrt::com_ptr<ID3D11ShaderResourceView> input;
        winrt::com_ptr<ID3D11Buffer> result;
        bool comparable = false;

        // The D3D12 snapshot fence already covers this D3D11 copy. Some drivers
        // still return WAS_STILL_DRAWING for every DO_NOT_WAIT staging-buffer map.
        bool changed(ID3D11DeviceContext* context) const {
            if (!comparable) return true;
            D3D11_MAPPED_SUBRESOURCE mapped{};
            if (FAILED(context->Map(result.get(), 0, D3D11_MAP_READ, 0, &mapped)))
                return true;
            const auto value = *static_cast<const UINT*>(mapped.pData);
            context->Unmap(result.get(), 0);
            return value != 0;
        }
    };

    static winrt::com_ptr<ID3DBlob> compile() {
        constexpr char source[] = R"(
            Texture2D<float4> current : register(t0);
            RWTexture2D<uint> previous : register(u0);
            RWBuffer<uint> changed : register(u1);
            groupshared uint dirty;
            [numthreads(16,16,1)]
            void main(uint3 id : SV_DispatchThreadID, uint lane : SV_GroupIndex) {
                if (lane == 0) dirty = 0;
                GroupMemoryBarrierWithGroupSync();
                uint w, h;
                current.GetDimensions(w, h);
                if (id.x < w && id.y < h) {
                    uint4 c = (uint4)round(current[id.xy] * 255.0);
                    uint pixel = c.x | (c.y << 8) | (c.z << 16) | (c.w << 24);
                    if (previous[id.xy] != pixel) {
                        previous[id.xy] = pixel;
                        InterlockedOr(dirty, 1u);
                    }
                }
                GroupMemoryBarrierWithGroupSync();
                if (lane == 0 && dirty != 0) InterlockedOr(changed[0], 1u);
            }
        )";
        winrt::com_ptr<ID3DBlob> code;
        winrt::check_hresult(D3DCompile(source, sizeof(source) - 1, nullptr, nullptr, nullptr,
            "main", "cs_5_0", 0, 0, code.put(), nullptr));
        return code;
    }

    explicit DesktopCropChanges(ID3D11Device* device) {
        static const auto code = compile();
        winrt::check_hresult(device->CreateComputeShader(code->GetBufferPointer(), code->GetBufferSize(),
            nullptr, shader.put()));
        D3D11_BUFFER_DESC desc{ sizeof(UINT), D3D11_USAGE_DEFAULT, D3D11_BIND_UNORDERED_ACCESS };
        winrt::check_hresult(device->CreateBuffer(&desc, nullptr, flag.put()));
        D3D11_UNORDERED_ACCESS_VIEW_DESC view{};
        view.Format = DXGI_FORMAT_R32_UINT;
        view.ViewDimension = D3D11_UAV_DIMENSION_BUFFER;
        view.Buffer.NumElements = 1;
        winrt::check_hresult(device->CreateUnorderedAccessView(flag.get(), &view, output.put()));
    }

    void reset() { history = nullptr; }

    void compare(ID3D11Device* device, ID3D11DeviceContext* context, ID3D11Texture2D* texture,
                 RECT crop, Slot& slot) {
        const UINT w = crop.right - crop.left, h = crop.bottom - crop.top;
        slot.comparable = history && EqualRect(&previous, &crop);
        if (!history || w != UINT(previous.right - previous.left) || h != UINT(previous.bottom - previous.top)) {
            D3D11_TEXTURE2D_DESC desc{ w, h, 1, 1, DXGI_FORMAT_R32_UINT, {1, 0},
                D3D11_USAGE_DEFAULT, D3D11_BIND_UNORDERED_ACCESS };
            winrt::com_ptr<ID3D11Texture2D> pixels;
            winrt::check_hresult(device->CreateTexture2D(&desc, nullptr, pixels.put()));
            history = nullptr;
            winrt::check_hresult(device->CreateUnorderedAccessView(pixels.get(), nullptr, history.put()));
        }
        previous = crop;
        if (!slot.input)
            winrt::check_hresult(device->CreateShaderResourceView(texture, nullptr, slot.input.put()));
        if (!slot.result) {
            D3D11_BUFFER_DESC desc{ sizeof(UINT), D3D11_USAGE_STAGING, 0, D3D11_CPU_ACCESS_READ };
            winrt::check_hresult(device->CreateBuffer(&desc, nullptr, slot.result.put()));
        }
        const UINT zeros[4]{};
        context->ClearUnorderedAccessViewUint(output.get(), zeros);
        ID3D11UnorderedAccessView* targets[]{ history.get(), output.get() };
        ID3D11ShaderResourceView* input = slot.input.get();
        context->CSSetShader(shader.get(), nullptr, 0);
        context->CSSetShaderResources(0, 1, &input);
        context->CSSetUnorderedAccessViews(0, 2, targets, nullptr);
        context->Dispatch((w + 15) / 16, (h + 15) / 16, 1);
        input = nullptr;
        targets[0] = targets[1] = nullptr;
        context->CSSetShaderResources(0, 1, &input);
        context->CSSetUnorderedAccessViews(0, 2, targets, nullptr);
        if (slot.comparable) context->CopyResource(slot.result.get(), flag.get());
    }
};
