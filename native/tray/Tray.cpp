// SPDX-License-Identifier: GPL-3.0-only
#include <windows.h>
#include <windowsx.h>
#include <objbase.h>
#include <shellapi.h>
#include <wincrypt.h>
#include <cstdio>
#include <cstring>
#include <cwchar>
#include <vector>

namespace {
// Windows associates this GUID with the full path of the helper executable.
constexpr wchar_t iconId[] = L"{dbc76514-1111-48b5-9113-6bf71e8776f1}";
constexpr UINT callbackMessage = WM_APP + 1;
NOTIFYICONDATAW icon{};
UINT taskbarCreated;
DWORD parentId;
bool registered;

void sendLine(const char* line) {
    DWORD written;
    WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), line, static_cast<DWORD>(std::strlen(line)), &written, nullptr);
}

void removeIcon() {
    if (registered) Shell_NotifyIconW(NIM_DELETE, &icon);
    registered = false;
}

bool registerIcon(const char* reason) {
    registered = Shell_NotifyIconW(NIM_ADD, &icon) != FALSE;
    if (!registered) {
        sendLine("ERROR\tWindows 托盘图标注册失败\n");
        return false;
    }
    icon.uVersion = NOTIFYICON_VERSION_4;
    if (!Shell_NotifyIconW(NIM_SETVERSION, &icon)) {
        removeIcon();
        sendLine("ERROR\tWindows 托盘图标版本设置失败\n");
        return false;
    }
    char line[96];
    std::snprintf(line, sizeof line, "REGISTERED\t%s\t%.36ls\n", reason, iconId + 1);
    sendLine(line);
    return true;
}

LRESULT CALLBACK windowProc(HWND window, UINT message, WPARAM position, LPARAM event) {
    if (message == taskbarCreated) {
        if (!registerIcon("explorer_restart")) DestroyWindow(window);
        return 0;
    }
    if (message == callbackMessage) {
        const auto action = LOWORD(event);
        if (action == WM_LBUTTONDBLCLK || action == NIN_KEYSELECT) {
            sendLine("TOGGLE\n");
        } else if (action == WM_CONTEXTMENU) {
            POINT cursor{GET_X_LPARAM(position), GET_Y_LPARAM(position)};
            if (cursor.x == -1 && cursor.y == -1) GetCursorPos(&cursor);
            AllowSetForegroundWindow(parentId);
            char line[48];
            std::snprintf(line, sizeof line, "MENU\t%ld\t%ld\n", cursor.x, cursor.y);
            sendLine(line);
        }
        return 0;
    }
    if (message == WM_DESTROY) {
        removeIcon();
        PostQuitMessage(0);
        return 0;
    }
    return DefWindowProcW(window, message, position, event);
}

HICON loadIcon(const wchar_t* encoded) {
    DWORD size = 0;
    if (!CryptStringToBinaryW(encoded, 0, CRYPT_STRING_BASE64, nullptr, &size, nullptr, nullptr) || !size)
        return nullptr;
    std::vector<BYTE> png(size);
    if (!CryptStringToBinaryW(encoded, 0, CRYPT_STRING_BASE64, png.data(), &size, nullptr, nullptr))
        return nullptr;
    return CreateIconFromResourceEx(png.data(), size, TRUE, 0x00030000, 0, 0, LR_DEFAULTCOLOR);
}

// STOP is the only command. A broken pipe also means that the plugin has exited.
DWORD WINAPI waitForStop(void* window) {
    char command;
    DWORD read;
    ReadFile(GetStdHandle(STD_INPUT_HANDLE), &command, 1, &read, nullptr);
    PostMessageW(static_cast<HWND>(window), WM_CLOSE, 0, 0);
    return 0;
}

int run(HINSTANCE instance) {
    WNDCLASSW type{};
    type.hInstance = instance;
    type.lpszClassName = L"SpwIslandTray";
    type.lpfnWndProc = windowProc;
    taskbarCreated = RegisterWindowMessageW(L"TaskbarCreated");
    if (!taskbarCreated || !RegisterClassW(&type)) {
        sendLine("ERROR\t无法监听 Windows 托盘恢复事件\n");
        return 1;
    }
    // Explorer broadcasts TaskbarCreated to top-level windows only.
    icon.hWnd = CreateWindowExW(WS_EX_TOOLWINDOW, type.lpszClassName, L"SPW Island notification icon",
        WS_POPUP, 0, 0, 0, 0, nullptr, nullptr, instance, nullptr);
    if (!icon.hWnd) {
        sendLine("ERROR\t无法创建 Windows 托盘窗口\n");
        return 1;
    }
    icon.cbSize = sizeof icon;
    icon.uID = 1;
    icon.uFlags = NIF_MESSAGE | NIF_ICON | NIF_TIP | NIF_GUID | NIF_SHOWTIP;
    icon.uCallbackMessage = callbackMessage;
    wcscpy_s(icon.szTip, L"灵动词岛 for SPW");
    if (!registerIcon("startup")) {
        DestroyWindow(icon.hWnd);
        return 1;
    }
    HANDLE reader = CreateThread(nullptr, 0, waitForStop, icon.hWnd, 0, nullptr);
    if (!reader) {
        sendLine("ERROR\t无法监听托盘退出命令\n");
        DestroyWindow(icon.hWnd);
        return 1;
    }
    sendLine("READY\n");
    MSG message;
    BOOL result;
    while ((result = GetMessageW(&message, nullptr, 0, 0)) > 0) {
        TranslateMessage(&message);
        DispatchMessageW(&message);
    }
    CancelSynchronousIo(reader);
    CloseHandle(reader);
    if (result == -1) DestroyWindow(icon.hWnd);
    return result == -1 ? 1 : 0;
}
} // namespace

int WINAPI wWinMain(HINSTANCE instance, HINSTANCE, PWSTR, int) {
    int count;
    auto args = CommandLineToArgvW(GetCommandLineW(), &count);
    if (!args) return 2;
    if (count == 3) {
        wchar_t* end;
        parentId = std::wcstoul(args[2], &end, 10);
        if (parentId && !*end) icon.hIcon = loadIcon(args[1]);
    }
    LocalFree(args);
    if (!icon.hIcon || FAILED(CLSIDFromString(iconId, &icon.guidItem))) {
        sendLine("ERROR\tWindows 托盘图标参数无效\n");
        return 2;
    }
    const int result = run(instance);
    DestroyIcon(icon.hIcon);
    return result;
}
