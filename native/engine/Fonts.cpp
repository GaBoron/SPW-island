// SPDX-License-Identifier: GPL-3.0-only
#include "Fonts.h"
#include <windows.h>
#include <dwrite_3.h>
#include <wrl/client.h>
#include <jni.h>
#include <algorithm>
#include <cstdlib>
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

std::wstring fontPath(IDWriteFont* font, Face& item, bool loadCoverage) {
    ComPtr<IDWriteFontFace> face;
    ComPtr<IDWriteFontFile> file;
    ComPtr<IDWriteFontFileLoader> loader;
    ComPtr<IDWriteLocalFontFileLoader> local;
    UINT32 count = 1, bytes{}, length{};
    const void* key = nullptr;
    if (FAILED(font->CreateFontFace(&face))) return {};
    item.index = face->GetIndex();
    if (loadCoverage) {
        ComPtr<IDWriteFontFace1> extended;
        if (SUCCEEDED(face.As(&extended))) {
            UINT32 size{};
            extended->GetUnicodeRanges(0, nullptr, &size);
            if (size) {
                item.coverage.resize(size);
                if (FAILED(extended->GetUnicodeRanges(size, item.coverage.data(), &size))) item.coverage.clear();
            }
        }
    }
    if (FAILED(face->GetFiles(&count, file.GetAddressOf())) ||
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

std::shared_ptr<Catalog> enumerate(bool refresh, const std::wstring* requested = nullptr) {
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
    // Avoid opening every installed font for a single configured face on startup.
    UINT32 first = 0, end = fonts->GetFontFamilyCount();
    if (requested) {
        BOOL found{};
        if (SUCCEEDED(fonts->FindFamilyName(requested->c_str(), &first, &found)) && found) {
            end = first + 1;
        } else {
            ComPtr<IDWriteFactory3> factory3;
            ComPtr<IDWriteFontSet> system;
            if (FAILED(factory.As(&factory3)) || FAILED(factory3->GetSystemFontSet(&system))) return result;
            first = end = 0;
            for (auto id : {DWRITE_FONT_PROPERTY_ID_FULL_NAME, DWRITE_FONT_PROPERTY_ID_POSTSCRIPT_NAME}) {
                const DWRITE_FONT_PROPERTY property{id, requested->c_str(), nullptr};
                ComPtr<IDWriteFontSet> matches;
                ComPtr<IDWriteFontCollection1> subset;
                if (SUCCEEDED(system->GetMatchingFonts(&property, 1, &matches)) && matches->GetFontCount() &&
                    SUCCEEDED(factory3->CreateFontCollectionFromFontSet(matches.Get(), &subset))) {
                    fonts = subset;
                    end = fonts->GetFontFamilyCount();
                    break;
                }
            }
        }
    }
    for (UINT32 i = first; i < end; ++i) {
        ComPtr<IDWriteFontFamily> group;
        ComPtr<IDWriteLocalizedStrings> names;
        if (FAILED(fonts->GetFontFamily(i, &group)) || FAILED(group->GetFamilyNames(&names))) continue;
        Family item{localized(names.Get(), L"en-us"), localized(names.Get(), locale), Category::other, {}};
        if (item.name.empty()) continue;
        for (UINT32 j = 0; j < group->GetFontCount(); ++j) {
            ComPtr<IDWriteFont> font;
            if (FAILED(group->GetFont(j, &font)) || font->GetSimulations() != DWRITE_FONT_SIMULATIONS_NONE) continue;
            ComPtr<IDWriteLocalizedStrings> full, styles, postscript;
            BOOL available{};
            font->GetInformationalStrings(DWRITE_INFORMATIONAL_STRING_FULL_NAME, &full, &available);
            font->GetInformationalStrings(DWRITE_INFORMATIONAL_STRING_POSTSCRIPT_NAME, &postscript, &available);
            font->GetFaceNames(&styles);
            auto name = localized(full.Get(), L"en-us");
            auto label = localized(styles.Get(), locale);
            if (name.empty()) name = item.name;
            if (label.empty()) label = name;
            const auto weight = std::clamp(static_cast<int>(font->GetWeight()), 100, 900);
            if (item.faces.empty()) item.category = category(font.Get());
            Face face{std::move(name), std::move(label), {}, weight, font->GetStyle() != DWRITE_FONT_STYLE_NORMAL};
            face.path = fontPath(font.Get(), face, requested == nullptr);
            face.localizedName = localized(full.Get(), locale);
            face.postscript = localized(postscript.Get(), L"en-us");
            item.faces.push_back(std::move(face));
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

std::shared_ptr<const Catalog> byName(const std::wstring& name) {
    static std::wstring recentName;
    static std::shared_ptr<const Catalog> recentFamily;
    {
        std::lock_guard guard(cacheLock);
        if (cached) return cached;
        if (recentFamily && name == recentName) return recentFamily;
    }
    auto found = enumerate(false, &name);
    std::lock_guard guard(cacheLock);
    if (cached) return cached;
    recentName = name;
    recentFamily = std::move(found);
    return recentFamily;
}

size_t Family::closest(int weight, bool italic) const {
    size_t best = 0;
    int score = INT_MAX;
    for (size_t i = 0; i < faces.size(); ++i) {
        const int distance = std::abs(faces[i].weight - weight) + (faces[i].italic == italic ? 0 : 1000);
        if (distance < score || (distance == score && (weight >= 500
                ? faces[i].weight > faces[best].weight : faces[i].weight < faces[best].weight))) {
            best = i;
            score = distance;
        }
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

Selection resolve(const Catalog& list, const std::wstring& requested, int weight) {
    for (size_t i = 0; i < list.size(); ++i) {
        const auto& item = list[i];
        if (equal(item.name, requested) || equal(item.local, requested)) return {i, item.closest(weight, false)};
        for (size_t j = 0; j < item.faces.size(); ++j) {
            const auto& face = item.faces[j];
            if (equal(face.name, requested) || equal(face.localizedName, requested) ||
                equal(face.postscript, requested)) return {i, j};
        }
    }
    return {0, list.front().closest(weight, false)};
}

// A cluster must fit a single face. Search the copied ranges without opening font files on the layout thread.
const Face* fallback(const Catalog& list, const std::wstring& cluster, int weight, bool italic) {
    if (cluster.empty()) return nullptr;
    std::vector<UINT32> points;
    for (size_t i = 0; i < cluster.size(); ++i) {
        UINT32 ch = cluster[i];
        if (IS_HIGH_SURROGATE(ch) && i + 1 < cluster.size() && IS_LOW_SURROGATE(cluster[i + 1]))
            ch = 0x10000 + ((ch - 0xd800) << 10) + (cluster[++i] - 0xdc00);
        points.push_back(ch);
    }
    const Face* best = nullptr;
    int closest = INT_MAX;
    for (const auto& family : list) for (const auto& face : family.faces) {
        const int score = std::abs(face.weight - weight) + (face.italic == italic ? 0 : 1000);
        if (score >= closest || face.coverage.empty()) continue;
        const auto covers = [&](UINT32 ch) {
            const auto range = std::lower_bound(face.coverage.begin(), face.coverage.end(), ch,
                [](const auto& run, UINT32 code) { return run.last < code; });
            return range != face.coverage.end() && range->first <= ch;
        };
        if (!std::all_of(points.begin(), points.end(), covers)) continue;
        best = &face;
        closest = score;
        if (!score) return best;
    }
    return best;
}
}

extern "C" JNIEXPORT jobject JNICALL
Java_io_github_gaboron_spwisland_platform_WindowsEngine_matchFont(
        JNIEnv* env, jobject, jstring text, jint weight, jboolean byGlyph, jboolean italic) {
    try {
        const auto count = env->GetStringLength(text);
        std::wstring name(count, L'\0');
        env->GetStringRegion(text, 0, count, reinterpret_cast<jchar*>(name.data()));
        if (env->ExceptionCheck()) return nullptr;
        const auto list = byGlyph ? fonts::catalog(false) : fonts::byName(name);
        const fonts::Face* face;
        if (byGlyph) {
            face = fonts::fallback(*list, name, weight, italic);
        } else {
            const auto match = fonts::resolve(*list, name, weight);
            face = match.family ? &list->at(match.family).faces.at(match.face) : nullptr;
        }
        if (!face) return nullptr;
        const auto type = env->FindClass("io/github/gaboron/spwisland/platform/WindowsFont");
        if (!type) return nullptr;
        const auto init = env->GetMethodID(type, "<init>", "(Ljava/lang/String;Ljava/lang/String;I)V");
        if (!init) return nullptr;
        const auto stringOf = [&](const std::wstring& value) {
            return env->NewString(reinterpret_cast<const jchar*>(value.data()), static_cast<jsize>(value.size()));
        };
        const auto full = stringOf(face->name);
        const auto path = full ? stringOf(face->path) : nullptr;
        return path ? env->NewObject(type, init, full, path, static_cast<jint>(face->index)) : nullptr;
    } catch (const std::exception&) {
        return nullptr;
    }
}
