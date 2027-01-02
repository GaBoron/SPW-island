// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include "Fonts.h"
#include <windows.h>
#include <d2d1.h>
#include <dwrite.h>
#include <wrl/client.h>
#include <array>
#include <functional>
#include <stdexcept>

namespace picker {
using Microsoft::WRL::ComPtr;
using Rect = D2D1_RECT_F;
using Point = D2D1_POINT_2F;
using fonts::Category;

inline void require(bool ok) {
    if (!ok) throw std::runtime_error("Windows font picker initialization failed");
}

enum class Action { filter, family, face, refresh, cancel, accept };
struct Button { Rect area; Action action; size_t value; };
inline constexpr wchar_t windowProperty[] = L"SpwIsland.FontPicker";
constexpr UINT updatePreview = WM_APP + 20;
constexpr UINT activate = WM_APP + 21;

struct Model {
    std::shared_ptr<const fonts::Catalog> families;
    std::vector<size_t> matching;
    size_t selected = 0, face = 0;
    std::wstring search;
    Category filter = Category::all;

    const fonts::Family& family() const { return families->at(selected); }
    const fonts::Face& choice() const { return family().faces.at(face); }
    void load(const std::wstring& name, int weight);
    void select(size_t index);
    void filterNames();
};

struct Drawing {
    ComPtr<ID2D1Factory> factory;
    ComPtr<IDWriteFactory> textFactory;
    ComPtr<ID2D1DCRenderTarget> target;
    ComPtr<ID2D1SolidColorBrush> brush;
    ComPtr<ID2D1LinearGradientBrush> backgroundBrush;
    ComPtr<ID2D1Bitmap> image;
    std::array<ComPtr<IDWriteTextFormat>, 7> styles;
    Drawing();
    void bind(HDC dc, const RECT& bounds, UINT dpi);
    void text(const std::wstring& value, Rect box, int style, UINT32 color, bool center = false);
    void fill(Rect bounds, UINT32 color, float radius = 0, UINT32 border = 0);
    void background(float w, float h);
};

class Picker {
    HWND window{};
    std::array<HWND, 3> edits{};
    HBRUSH editBackground{};
    HFONT editFont{};
    Drawing draw;
    Model model;
    int fontSize;
    UINT dpi = 96;
    float scale = 1, width = 0, height = 0, leftWidth = 325;
    std::array<Rect, 3> fields{};
    Rect rows{}, variants{}, preview{}, thumb{};
    int first = 0, visible = 1, faceRow = 0, maxFaceRow = 0;
    float dragOffset = -1;
    bool accepted = false, done = false, failed = false, queued = false;
    std::vector<Button> buttons;
    std::vector<BYTE> pixels;
    int pixelWidth = 0, pixelHeight = 0;
    void layout();
    void positionList();
    void refreshPreview();
    void render();
    void tap(Point point);
    void scroll(int delta, bool faces);
    void choose(size_t index);
    void keyboard(int key);
    void paintList();
    void paintDetails();
    void button(Rect box, const std::wstring& label, Action action, size_t value = 0, bool active = false);
    void setDpi(UINT value);
    void createEdits(HINSTANCE module);
    LRESULT dispatch(UINT msg, WPARAM wp, LPARAM lp);
    static LRESULT CALLBACK procedure(HWND, UINT, WPARAM, LPARAM);

public:
    explicit Picker(int size) : fontSize(size) {}
    ~Picker();
    HWND create(HINSTANCE module, const wchar_t* type, const std::wstring& name, int weight);
    bool run(const std::function<bool(const fonts::Face&, const std::wstring&, const std::wstring&,
             int, int, int, std::vector<BYTE>&)>& renderPreview);
    const fonts::Face& choice() const { return model.choice(); }
    static WNDPROC windowProcedure() { return procedure; }
};
}
