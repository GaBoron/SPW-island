// SPDX-License-Identifier: GPL-3.0-only
#include "FontPicker.h"
#include <algorithm>
#include <cmath>

namespace picker {
namespace {
constexpr UINT32 surface = 0x202631, raised = 0x2a303d, accent = 0x4b82f5;
constexpr UINT32 stroke = 0x424a5b, white = 0xf5f7fc, muted = 0xb7c1d2;
constexpr float rowHeight = 52;
enum Style { caption, regular, item, emphasis, title, heading, logo };
}

Drawing::Drawing() {
    require(SUCCEEDED(D2D1CreateFactory(D2D1_FACTORY_TYPE_SINGLE_THREADED, factory.GetAddressOf())));
    require(SUCCEEDED(DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED, __uuidof(IDWriteFactory),
        reinterpret_cast<IUnknown**>(textFactory.GetAddressOf()))));
    constexpr float sizes[] = {12, 13, 15, 15, 22, 25, 26};
    for (size_t i = 0; i < styles.size(); ++i) {
        auto& style = styles[i];
        require(SUCCEEDED(textFactory->CreateTextFormat(L"Microsoft YaHei UI", nullptr,
            i >= emphasis ? DWRITE_FONT_WEIGHT_SEMI_BOLD : DWRITE_FONT_WEIGHT_NORMAL,
            DWRITE_FONT_STYLE_NORMAL, DWRITE_FONT_STRETCH_NORMAL, sizes[i], L"zh-CN", &style)));
        style->SetWordWrapping(DWRITE_WORD_WRAPPING_NO_WRAP);
        style->SetParagraphAlignment(DWRITE_PARAGRAPH_ALIGNMENT_CENTER);
        ComPtr<IDWriteInlineObject> ellipsis;
        if (SUCCEEDED(textFactory->CreateEllipsisTrimmingSign(style.Get(), &ellipsis))) {
            DWRITE_TRIMMING trim{DWRITE_TRIMMING_GRANULARITY_CHARACTER, 0, 0};
            style->SetTrimming(&trim, ellipsis.Get());
        }
    }
}

void Drawing::bind(HDC dc, const RECT& bounds, UINT dpi) {
    if (!target) {
        const auto properties = D2D1::RenderTargetProperties(D2D1_RENDER_TARGET_TYPE_DEFAULT,
            D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_IGNORE));
        require(SUCCEEDED(factory->CreateDCRenderTarget(&properties, &target)));
        require(SUCCEEDED(target->CreateSolidColorBrush(D2D1::ColorF(0u), &brush)));
    }
    target->SetDpi(static_cast<float>(dpi), static_cast<float>(dpi));
    require(SUCCEEDED(target->BindDC(dc, &bounds)));
}

void Drawing::text(const std::wstring& value, Rect box, int style, UINT32 color, bool center) {
    if (value.empty() || box.right <= box.left || box.bottom <= box.top) return;
    brush->SetColor(D2D1::ColorF(color));
    styles[style]->SetTextAlignment(center ? DWRITE_TEXT_ALIGNMENT_CENTER : DWRITE_TEXT_ALIGNMENT_LEADING);
    target->DrawText(value.c_str(), static_cast<UINT32>(value.size()), styles[style].Get(), box,
                     brush.Get(), D2D1_DRAW_TEXT_OPTIONS_CLIP);
}

void Drawing::fill(Rect bounds, UINT32 color, float radius, UINT32 border) {
    const auto box = D2D1::RoundedRect(bounds, radius, radius);
    brush->SetColor(D2D1::ColorF(color));
    target->FillRoundedRectangle(box, brush.Get());
    if (border) {
        brush->SetColor(D2D1::ColorF(border));
        target->DrawRoundedRectangle(box, brush.Get(), 1);
    }
}

void Drawing::background(float w, float h) {
    if (!backgroundBrush) {
        D2D1_GRADIENT_STOP stops[] = {{0, D2D1::ColorF(0x303547u)}, {.5f, D2D1::ColorF(0x181d27u)},
                                     {1, D2D1::ColorF(0x28232eu)}};
        ComPtr<ID2D1GradientStopCollection> colors;
        require(SUCCEEDED(target->CreateGradientStopCollection(stops, 3, &colors)));
        require(SUCCEEDED(target->CreateLinearGradientBrush(
            D2D1::LinearGradientBrushProperties({0, 0}, {w, h}), colors.Get(), &backgroundBrush)));
    } else {
        backgroundBrush->SetEndPoint({w, h});
    }
    target->FillRectangle({0, 0, w, h}, backgroundBrush.Get());
}

void Picker::button(Rect box, const std::wstring& label, Action action, size_t value, bool active) {
    buttons.push_back({box, action, value});
    draw.fill(box, active ? accent : raised, 8, active ? accent : stroke);
    box.left += 5;
    box.right -= 5;
    draw.text(label, box, regular, white, true);
}

void Picker::positionList() {
    const auto match = std::find(model.matching.begin(), model.matching.end(), model.selected);
    first = match == model.matching.end() ? 0 : std::max(0, static_cast<int>(match - model.matching.begin()) - visible / 2);
}

void Picker::paintList() {
    const wchar_t* filters[] = {L"全部", L"简体中文", L"English", L"其他"};
    const float unit = (leftWidth - 18) / 4;
    for (int i = 0; i < 4; ++i) {
        const float x = 22 + (unit + 6) * i;
        button({x, 124, x + unit, 156}, filters[i], Action::filter, i, static_cast<int>(model.filter) == i);
    }
    draw.fill(rows, surface, 12, stroke);
    const auto count = static_cast<int>(model.matching.size());
    const int maxFirst = std::max(0, count - visible);
    first = std::clamp(first, 0, maxFirst);
    if (!count) draw.text(L"未找到匹配的字体", {36, rows.top + 6, rows.right, rows.top + 50}, regular, muted);
    for (int i = 0; i < visible && first + i < count; ++i) {
        const size_t index = model.matching[first + i];
        const auto& family = model.families->at(index);
        const float y = rows.top + 6 + i * rowHeight;
        const Rect row{rows.left + 5, y, rows.right - 12, y + rowHeight - 2};
        buttons.push_back({row, Action::family, index});
        if (index == model.selected) draw.fill(row, 0x2b3b5d, 8, accent);
        const bool subtitle = !index || family.local != family.name;
        draw.text(index ? family.name : L"MiSans", {row.left + 12, y, row.right - 6, y + (subtitle ? 30 : 50)}, item, white);
        if (subtitle) draw.text(index ? family.local : L"插件默认 · 多语言回退",
            {row.left + 12, y + 25, row.right - 6, y + 47}, caption, muted);
    }
    thumb = {};
    if (maxFirst > 0) {
        const float track = rows.bottom - rows.top - 16;
        const float size = std::max(26.f, track * visible / count);
        const float y = rows.top + 8 + (track - size) * first / maxFirst;
        thumb = {rows.right - 9, y, rows.right - 4, y + size};
        draw.fill(thumb, 0x71809b, 2.5f);
    }
}

void Picker::paintDetails() {
    const auto& family = model.family();
    const float left = variants.left, right = variants.right;
    draw.fill({left - 17, 75, right + 17, rows.bottom}, surface, 16, stroke);
    draw.text(model.selected ? family.name : L"MiSans", {left, 88, right, 126}, heading, white);
    const auto& path = model.choice().path;
    const auto source = !model.selected ? L"插件内置字体" : path.empty() ? L"Windows 系统字体" :
        path.substr(path.find_last_of(L"\\/") + 1);
    draw.text(source, {left, 126, right, 149}, caption, muted);
    draw.text(L"可用字形", {left, 163, left + 75, 188}, emphasis, white);
    draw.text(std::to_wstring(family.faces.size()) + L" 款", {left + 78, 163, right, 188}, caption, muted);
    const int columns = std::max(1, static_cast<int>((right - left + 8) / 116));
    const int lines = std::max(1, static_cast<int>((variants.bottom - variants.top + 8) / 40));
    const int count = static_cast<int>(family.faces.size());
    maxFaceRow = std::max(0, (count + columns - 1) / columns - lines);
    faceRow = std::clamp(faceRow, 0, maxFaceRow);
    if (maxFaceRow) draw.text(L"滚动查看更多字形", {right - 128, 163, right, 188}, caption, muted);
    const float cell = (right - left + 8) / columns;
    for (int i = 0; i < lines * columns; ++i) {
        const auto index = static_cast<size_t>(faceRow * columns + i);
        if (index >= family.faces.size()) break;
        const float x = left + (i % columns) * cell, y = variants.top + (i / columns) * 40;
        button({x, y, x + cell - 8, y + 32}, family.faces[index].label, Action::face, index, model.face == index);
    }
    draw.fill({left, variants.bottom + 18, right, rows.bottom - 17}, raised, 13);
    draw.text(L"预览", {left + 15, preview.top - 39, left + 67, preview.top - 8}, emphasis, white);
    draw.text(L"字号 " + std::to_wstring(fontSize) + L" · 在 SPW 设置中调整",
              {left + 70, preview.top - 39, right, preview.top - 8}, caption, muted);
    if (!draw.image && !pixels.empty()) {
        const auto props = D2D1::BitmapProperties(
            D2D1::PixelFormat(DXGI_FORMAT_B8G8R8A8_UNORM, D2D1_ALPHA_MODE_PREMULTIPLIED));
        require(SUCCEEDED(draw.target->CreateBitmap(D2D1::SizeU(pixelWidth, pixelHeight), pixels.data(),
            pixelWidth * 4, props, &draw.image)));
    }
    if (draw.image) draw.target->DrawBitmap(draw.image.Get(), preview);
    else draw.text(L"正在生成预览…", preview, regular, muted, true);
}

void Picker::render() {
    PAINTSTRUCT paint{};
    HDC dc = BeginPaint(window, &paint);
    RECT bounds{};
    GetClientRect(window, &bounds);
    if (!IsRectEmpty(&bounds) && model.families) {
        try {
            draw.bind(dc, bounds, dpi);
            draw.target->BeginDraw();
            buttons.clear();
            draw.background(width, height);
            draw.text(L"Aa", {22, 17, 63, 59}, logo, accent);
            draw.text(L"选择字体", {76, 17, width - 128, 59}, title, white);
            draw.text(L"歌词外观", {width - 96, 17, width - 22, 59}, regular, muted, true);
            paintList();
            paintDetails();
            for (size_t i = 0; i < fields.size(); ++i) {
                draw.fill(fields[i], 0x222834, 8, GetFocus() == edits[i] ? accent : stroke);
            }
            const float y = height - 60;
            button({22, y, 168, y + 38}, L"刷新字体列表", Action::refresh);
            button({width - 219, y, width - 125, y + 38}, L"取消", Action::cancel);
            button({width - 116, y, width - 22, y + 38}, L"确定", Action::accept, 0, true);
            const auto result = draw.target->EndDraw();
            if (result == D2DERR_RECREATE_TARGET) {
                draw.image.Reset(); draw.backgroundBrush.Reset(); draw.brush.Reset(); draw.target.Reset();
                InvalidateRect(window, nullptr, FALSE);
            } else require(SUCCEEDED(result));
        } catch (...) {
            EndPaint(window, &paint);
            throw;
        }
    }
    EndPaint(window, &paint);
}
}
