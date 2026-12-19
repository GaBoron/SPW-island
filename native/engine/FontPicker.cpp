// SPDX-License-Identifier: GPL-3.0-only
#include "FontPicker.h"
#include <windowsx.h>
#include <commctrl.h>
#include <algorithm>
#include <cmath>

namespace picker {
namespace {
int px(float value) { return static_cast<int>(std::lround(value)); }
bool inside(Rect area, Point p) {
    return p.x >= area.left && p.x < area.right && p.y >= area.top && p.y < area.bottom;
}

std::wstring textOf(HWND edit) {
    std::wstring value(static_cast<size_t>(GetWindowTextLengthW(edit)) + 1, L'\0');
    const int length = GetWindowTextW(edit, value.data(), static_cast<int>(value.size()));
    value.resize(length);
    return value;
}
}

void Model::load(const std::wstring& name, int weight) {
    const auto list = fonts::catalog(true);
    selected = 0;
    face = list->front().closest(weight, false);
    for (size_t i = 0; i < list->size(); ++i) {
        const auto& item = list->at(i);
        const auto found = std::find_if(item.faces.begin(), item.faces.end(),
            [&](const auto& style) { return style.name == name; });
        if (name == item.name || name == item.local || found != item.faces.end()) {
            selected = i;
            face = item.closest(weight, found != item.faces.end() && found->italic);
            if (found != item.faces.end() && found->weight == weight) face = found - item.faces.begin();
            break;
        }
    }
    families = list;
    filterNames();
}

void Model::select(size_t index) {
    const auto& previous = choice();
    selected = index;
    face = family().closest(previous.weight, previous.italic);
}

void Model::filterNames() {
    matching.clear();
    for (size_t i = 0; i < families->size(); ++i)
        if (families->at(i).matches(search, filter)) matching.push_back(i);
}

void Picker::refreshPreview() {
    if (!queued && window) queued = PostMessageW(window, updatePreview, 0, 0) != FALSE;
}

void Picker::layout() {
    if (!edits.back() || !model.families || IsIconic(window)) return;
    RECT rect{};
    GetClientRect(window, &rect);
    width = rect.right / scale;
    height = rect.bottom / scale;
    leftWidth = std::clamp(width * .31f, 268.f, 325.f);
    rows = {22, 166, 22 + leftWidth, height - 76};
    visible = std::max(1, static_cast<int>((rows.bottom - rows.top - 12) / 52));
    const float left = rows.right + 35, right = width - 39;
    const int columns = std::max(1, static_cast<int>((right - left + 8) / 116));
    const int maxRows = std::clamp(static_cast<int>((height - 522) / 40), 1, 4);
    const int needed = (static_cast<int>(model.family().faces.size()) + columns - 1) / columns;
    const int lines = std::clamp(needed, 1, maxRows);
    variants = {left, 198, right, 198 + lines * 40.f - 8};
    const float bottom = rows.bottom - 32;
    const float mid = (left + right) / 2;
    fields[0] = {22, 75, rows.right, 114};
    fields[1] = {left + 15, bottom - 39, mid - 4, bottom};
    fields[2] = {mid + 4, bottom - 39, right - 15, bottom};
    preview = {left + 12, variants.bottom + 63, right - 12, bottom - 48};
    for (size_t i = 0; i < edits.size(); ++i) {
        const auto& box = fields[i];
        MoveWindow(edits[i], px((box.left + 10) * scale), px((box.top + 10) * scale),
                   std::max(1, px((box.right - box.left - 20) * scale)), px(21 * scale), TRUE);
    }
    refreshPreview();
    InvalidateRect(window, nullptr, FALSE);
}

void Picker::setDpi(UINT value) {
    dpi = value;
    scale = value / 96.f;
    const auto font = CreateFontW(-px(14 * scale), 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE,
        DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY,
        DEFAULT_PITCH, L"Microsoft YaHei UI");
    require(font != nullptr);
    for (const auto edit : edits) SendMessageW(edit, WM_SETFONT, reinterpret_cast<WPARAM>(font), TRUE);
    if (editFont) DeleteObject(editFont);
    editFont = font;
}

void Picker::createEdits(HINSTANCE module) {
    editBackground = CreateSolidBrush(RGB(34, 40, 52));
    require(editBackground != nullptr);
    const wchar_t* initial[] = {L"", L"Twinkle, twinkle, little star", L"一闪一闪亮晶晶"};
    const wchar_t* hints[] = {L"搜索字体名称…", L"主歌词预览", L"翻译预览"};
    for (size_t i = 0; i < edits.size(); ++i) {
        edits[i] = CreateWindowExW(0, L"EDIT", initial[i], WS_CHILD | WS_VISIBLE | WS_TABSTOP | ES_AUTOHSCROLL,
            0, 0, 1, 1, window, reinterpret_cast<HMENU>(101 + i), module, nullptr);
        require(edits[i] != nullptr);
        SendMessageW(edits[i], EM_SETLIMITTEXT, 1024, 0);
        SendMessageW(edits[i], EM_SETCUEBANNER, FALSE, reinterpret_cast<LPARAM>(hints[i]));
    }
    setDpi(GetDpiForWindow(window));
}

HWND Picker::create(HINSTANCE module, const wchar_t* type, const std::wstring& name, int weight) {
    model.load(name, weight);
    POINT cursor{};
    GetCursorPos(&cursor);
    MONITORINFO monitor{};
    monitor.cbSize = sizeof monitor;
    require(GetMonitorInfoW(MonitorFromPoint(cursor, MONITOR_DEFAULTTONEAREST), &monitor) != FALSE);
    const auto& area = monitor.rcWork;
    require(CreateWindowExW(WS_EX_APPWINDOW, type, L"选择字体 · 动态歌词岛",
        WS_OVERLAPPEDWINDOW | WS_CLIPCHILDREN, area.left, area.top, 1, 1,
        nullptr, nullptr, module, this) != nullptr);
    createEdits(module);
    const int w = std::min<int>(area.right - area.left, px(1160 * scale));
    const int h = std::min<int>(area.bottom - area.top, px(740 * scale));
    SetWindowPos(window, nullptr, (area.left + area.right - w) / 2, (area.top + area.bottom - h) / 2,
                 w, h, SWP_NOACTIVATE | SWP_NOZORDER);
    layout();
    positionList();
    return window;
}

void Picker::choose(size_t index) {
    model.select(index);
    faceRow = 0;
    layout();
}

void Picker::tap(Point point) {
    if (inside(thumb, point)) {
        dragOffset = point.y - thumb.top;
        SetCapture(window);
        return;
    }
    // Flush invalidated hit regions before applying a second click to a refreshed catalog.
    UpdateWindow(window);
    for (const auto& hit : buttons) {
        if (!inside(hit.area, point)) continue;
        switch (hit.action) {
            case Action::filter:
                model.filter = static_cast<Category>(hit.value);
                model.filterNames();
                first = 0;
                break;
            case Action::family: choose(hit.value); break;
            case Action::face:
                model.face = hit.value;
                refreshPreview();
                break;
            case Action::refresh:
                model.load(model.choice().name, model.choice().weight);
                layout();
                positionList();
                break;
            case Action::accept: accepted = true; done = true; break;
            case Action::cancel: done = true; break;
        }
        InvalidateRect(window, nullptr, FALSE);
        return;
    }
}

void Picker::scroll(int delta, bool faces) {
    if (faces) faceRow = std::clamp(faceRow + delta, 0, maxFaceRow);
    else first = std::clamp(first + delta, 0, std::max(0, static_cast<int>(model.matching.size()) - visible));
    InvalidateRect(window, nullptr, FALSE);
}

void Picker::keyboard(int key) {
    if (key == VK_ESCAPE || key == VK_RETURN) {
        accepted = key == VK_RETURN;
        done = true;
    } else if (key == VK_TAB) {
        const auto focus = std::find(edits.begin(), edits.end(), GetFocus()) - edits.begin();
        SetFocus(edits[(focus + (GetKeyState(VK_SHIFT) < 0 ? 2 : 1)) % 3]);
    } else if (!model.matching.empty()) {
        const int step = key == VK_UP ? -1 : key == VK_DOWN ? 1 : key == VK_PRIOR ? -visible : visible;
        const auto row = std::find(model.matching.begin(), model.matching.end(), model.selected);
        const int i = row == model.matching.end() ? 0 : static_cast<int>(row - model.matching.begin()) + step;
        const int selected = std::clamp(i, 0, static_cast<int>(model.matching.size()) - 1);
        choose(model.matching[selected]);
        first = std::clamp(first, selected - visible + 1, selected);
    }
}

LRESULT Picker::dispatch(UINT msg, WPARAM wp, LPARAM lp) {
    const Point point{GET_X_LPARAM(lp) / scale, GET_Y_LPARAM(lp) / scale};
    switch (msg) {
        case WM_CLOSE: done = true; return 0;
        case WM_DESTROY: done = true; return 0;
        case activate:
            if (IsIconic(window)) ShowWindow(window, SW_RESTORE);
            SetForegroundWindow(window);
            return 0;
        case WM_GETMINMAXINFO: {
            auto* sizes = reinterpret_cast<MINMAXINFO*>(lp);
            sizes->ptMinTrackSize = {px(880 * scale), px(600 * scale)};
            return 0;
        }
        case WM_DPICHANGED: {
            if (!edits.back()) break;
            setDpi(HIWORD(wp));
            const auto& rect = *reinterpret_cast<RECT*>(lp);
            SetWindowPos(window, nullptr, rect.left, rect.top, rect.right - rect.left, rect.bottom - rect.top,
                         SWP_NOACTIVATE | SWP_NOZORDER);
            layout();
            return 0;
        }
        case WM_SIZE: layout(); return 0;
        case WM_ERASEBKGND: return 1;
        case WM_PAINT: render(); return 0;
        case WM_CTLCOLOREDIT: {
            const auto dc = reinterpret_cast<HDC>(wp);
            SetBkColor(dc, RGB(34, 40, 52));
            SetTextColor(dc, RGB(245, 247, 252));
            return reinterpret_cast<LRESULT>(editBackground);
        }
        case WM_COMMAND:
            if (HIWORD(wp) == EN_CHANGE && edits.back()) {
                if (LOWORD(wp) == 101) {
                    model.search = textOf(edits[0]);
                    model.filterNames();
                    first = 0;
                } else refreshPreview();
            }
            InvalidateRect(window, nullptr, FALSE);
            return 0;
        case WM_LBUTTONDOWN: tap(point); return 0;
        case WM_LBUTTONUP:
            if (GetCapture() == window) ReleaseCapture();
            return 0;
        case WM_CAPTURECHANGED: dragOffset = -1; return 0;
        case WM_MOUSEMOVE:
            if (dragOffset >= 0 && GetCapture() == window) {
                const float travel = rows.bottom - rows.top - 16 - (thumb.bottom - thumb.top);
                const int last = std::max(0, static_cast<int>(model.matching.size()) - visible);
                if (travel > 0) scroll(px((point.y - dragOffset - rows.top - 8) * last / travel) - first, false);
            }
            return 0;
        case WM_MOUSEWHEEL: {
            POINT mouse{GET_X_LPARAM(lp), GET_Y_LPARAM(lp)};
            ScreenToClient(window, &mouse);
            const bool faces = inside(variants, {mouse.x / scale, mouse.y / scale});
            scroll((GET_WHEEL_DELTA_WPARAM(wp) > 0 ? -1 : 1) * (faces ? 1 : 3), faces);
            return 0;
        }
    }
    return DefWindowProcW(window, msg, wp, lp);
}

LRESULT CALLBACK Picker::procedure(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    auto* self = static_cast<Picker*>(GetPropW(hwnd, windowProperty));
    if (msg == WM_NCCREATE) {
        self = static_cast<Picker*>(reinterpret_cast<CREATESTRUCTW*>(lp)->lpCreateParams);
        self->window = hwnd;
        if (!SetPropW(hwnd, windowProperty, self)) return FALSE;
    } else if (msg == WM_NCDESTROY) {
        RemovePropW(hwnd, windowProperty);
    }
    if (!self) return DefWindowProcW(hwnd, msg, wp, lp);
    try {
        return self->dispatch(msg, wp, lp);
    } catch (...) {
        self->failed = self->done = true;
        return 0;
    }
}

bool Picker::run(const std::function<bool(const fonts::Face&, const std::wstring&, const std::wstring&,
                 int, int, int, std::vector<BYTE>&)>& renderPreview) {
    ShowWindow(window, SW_SHOW);
    SetFocus(edits.front());
    MSG msg{};
    while (!done) {
        const auto result = GetMessageW(&msg, nullptr, 0, 0);
        require(result >= 0);
        if (!result) break;
        if (msg.message == updatePreview && msg.hwnd == window) {
            queued = false;
            pixelWidth = std::clamp(px((preview.right - preview.left) * scale), 1, 4096);
            pixelHeight = std::clamp(px((preview.bottom - preview.top) * scale), 1, 2048);
            draw.image.Reset();
            if (!renderPreview(model.choice(), textOf(edits[1]), textOf(edits[2]),
                               pixelWidth, pixelHeight, dpi, pixels)) return false;
            InvalidateRect(window, nullptr, FALSE);
        } else if (msg.message == WM_KEYDOWN && (msg.wParam == VK_ESCAPE || msg.wParam == VK_RETURN ||
            msg.wParam == VK_TAB || msg.wParam == VK_UP || msg.wParam == VK_DOWN ||
            msg.wParam == VK_PRIOR || msg.wParam == VK_NEXT)) {
            keyboard(static_cast<int>(msg.wParam));
        } else {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }
    require(!failed);
    return accepted;
}

Picker::~Picker() {
    if (window && IsWindow(window)) DestroyWindow(window);
    if (editFont) DeleteObject(editFont);
    if (editBackground) DeleteObject(editBackground);
}
}
