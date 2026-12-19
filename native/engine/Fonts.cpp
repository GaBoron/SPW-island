// SPDX-License-Identifier: GPL-3.0-only
#include "Fonts.h"
#include <windows.h>
#include <dwrite.h>
#include <wrl/client.h>
#include <jni.h>
#include <algorithm>
#include <cwctype>
#include <mutex>
#include <stdexcept>

namespace fonts {
namespace {
using Microsoft::WRL::ComPtr;
std::mutex cacheLock;
std::shared_ptr<const Catalog> cached;

std::wstring localized(IDWriteLocalizedStrings* names, const wchar_t* locale) {
    if (!names || !names->GetCount()) return {};
    UINT32 index = 0, length = 0;
    BOOL found = FALSE;
    if (FAILED(names->FindLocaleName(locale, &index, &found)) || !found) index = 0;
    if (FAILED(names->GetStringLength(index, &length))) return {};
    std::wstring text(length + 1, L'\0');
    if (FAILED(names->GetString(index, text.data(), length + 1))) return {};
    text.resize(length);
    return text;
}

std::wstring fontPath(IDWriteFont* font) {
    ComPtr<IDWriteFontFace> face;
    ComPtr<IDWriteFontFile> file;
    ComPtr<IDWriteFontFileLoader> loader;
    ComPtr<IDWriteLocalFontFileLoader> local;
    UINT32 count = 1, bytes{}, length{};
    const void* key = nullptr;
    if (FAILED(font->CreateFontFace(&face)) || FAILED(face->GetFiles(&count, file.GetAddressOf())) ||
        count != 1 || FAILED(file->GetLoader(&loader)) || FAILED(loader.As(&local)) ||
        FAILED(file->GetReferenceKey(&key, &bytes)) ||
        FAILED(local->GetFilePathLengthFromKey(key, bytes, &length))) return {};
    std::wstring path(length + 1, L'\0');
    if (FAILED(local->GetFilePathFromKey(key, bytes, path.data(), length + 1))) return {};
    path.resize(length);
    return path;
}

bool supports(IDWriteFont* font, UINT32 ch) {
    BOOL found{};
    return SUCCEEDED(font->HasCharacter(ch, &found)) && found;
}

Category category(IDWriteFont* font) {
    if (supports(font, L'汉') && supports(font, L'国')) return Category::chinese;
    if (supports(font, L'A') && supports(font, L'z') && !supports(font, L'中')) return Category::english;
    return Category::other;
}

std::shared_ptr<Catalog> enumerate(bool refresh) {
    ComPtr<IDWriteFactory> factory;
    ComPtr<IDWriteFontCollection> fonts;
    if (FAILED(DWriteCreateFactory(DWRITE_FACTORY_TYPE_SHARED, __uuidof(IDWriteFactory),
            reinterpret_cast<IUnknown**>(factory.GetAddressOf()))) ||
        FAILED(factory->GetSystemFontCollection(&fonts, refresh))) throw std::runtime_error("DirectWrite catalog unavailable");
    wchar_t locale[LOCALE_NAME_MAX_LENGTH]{};
    GetUserDefaultLocaleName(locale, LOCALE_NAME_MAX_LENGTH);
    auto result = std::make_shared<Catalog>();
    result->push_back({L"", L"内置 MiSans", Category::chinese, {
        {L"", L"细体", L"", 300, false}, {L"", L"正体", L"", 400, false},
        {L"", L"中等", L"", 500, false}, {L"", L"粗体", L"", 700, false}
    }});
    for (UINT32 i = 0; i < fonts->GetFontFamilyCount(); ++i) {
        ComPtr<IDWriteFontFamily> group;
        ComPtr<IDWriteLocalizedStrings> names;
        if (FAILED(fonts->GetFontFamily(i, &group)) || FAILED(group->GetFamilyNames(&names))) continue;
        Family item{localized(names.Get(), L"en-us"), localized(names.Get(), locale), Category::other, {}};
        if (item.name.empty()) continue;
        for (UINT32 j = 0; j < group->GetFontCount(); ++j) {
            ComPtr<IDWriteFont> font;
            if (FAILED(group->GetFont(j, &font)) || font->GetSimulations() != DWRITE_FONT_SIMULATIONS_NONE) continue;
            ComPtr<IDWriteLocalizedStrings> full, styles;
            BOOL available{};
            font->GetInformationalStrings(DWRITE_INFORMATIONAL_STRING_FULL_NAME, &full, &available);
            font->GetFaceNames(&styles);
            auto name = localized(full.Get(), L"en-us");
            auto label = localized(styles.Get(), locale);
            if (name.empty()) name = item.name;
            if (label.empty()) label = name;
            const auto weight = std::clamp(static_cast<int>(font->GetWeight()), 100, 900);
            if (item.faces.empty()) item.category = category(font.Get());
            item.faces.push_back({std::move(name), std::move(label), fontPath(font.Get()), weight,
                                  font->GetStyle() != DWRITE_FONT_STYLE_NORMAL});
        }
        if (!item.faces.empty()) result->push_back(std::move(item));
    }
    std::sort(result->begin() + 1, result->end(), [](const Family& a, const Family& b) {
        return _wcsicmp(a.name.c_str(), b.name.c_str()) < 0;
    });
    return result;
}

bool equal(const std::wstring& a, const std::wstring& b) {
    return CompareStringOrdinal(a.c_str(), -1, b.c_str(), -1, TRUE) == CSTR_EQUAL;
}
}

std::shared_ptr<const Catalog> catalog(bool refresh) {
    if (!refresh) {
        std::lock_guard guard(cacheLock);
        if (cached) return cached;
    }
    auto loaded = enumerate(refresh);
    std::lock_guard guard(cacheLock);
    if (!cached || refresh) cached = std::move(loaded);
    return cached;
}

size_t Family::closest(int weight, bool italic) const {
    size_t best = 0;
    int score = INT_MAX;
    for (size_t i = 0; i < faces.size(); ++i) {
        const int distance = std::abs(faces[i].weight - weight) + (faces[i].italic == italic ? 0 : 1000);
        if (distance < score) { best = i; score = distance; }
    }
    return best;
}

bool Family::matches(const std::wstring& query, Category filter) const {
    if (filter != Category::all && filter != category) return false;
    if (query.empty()) return true;
    const auto contains = [&](const std::wstring& value) {
        return FindStringOrdinal(FIND_FROMSTART, value.c_str(), -1, query.c_str(), -1, TRUE) >= 0;
    };
    return contains(name) || contains(local);
}

const Face* resolve(const Catalog& list, const std::wstring& requested, int weight) {
    for (const auto& item : list) {
        if (equal(item.name, requested) || equal(item.local, requested)) return &item.faces[item.closest(weight, false)];
        for (const auto& face : item.faces) if (equal(face.name, requested)) return &face;
    }
    return nullptr;
}
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsEngine_fontFile(
        JNIEnv* env, jobject, jstring family, jint weight) {
    try {
        const auto count = env->GetStringLength(family);
        std::wstring name(count, L'\0');
        env->GetStringRegion(family, 0, count, reinterpret_cast<jchar*>(name.data()));
        if (env->ExceptionCheck()) return nullptr;
        const auto list = fonts::catalog(false);
        const auto* face = fonts::resolve(*list, name, weight);
        if (!face || face->path.empty()) return nullptr;
        return env->NewString(reinterpret_cast<const jchar*>(face->path.data()), static_cast<jsize>(face->path.size()));
    } catch (const std::exception&) {
        return nullptr;
    }
}
