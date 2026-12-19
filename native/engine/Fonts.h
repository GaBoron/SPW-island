// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <dwrite_1.h>
#include <memory>
#include <string>
#include <vector>

namespace fonts {
enum class Category { all, chinese, english, other };
struct Face {
    std::wstring name, label, path;
    int weight;
    bool italic;
    UINT32 index = 0;
    std::wstring localizedName, postscript;
    std::vector<DWRITE_UNICODE_RANGE> coverage;
};

struct Family {
    std::wstring name, local;
    Category category;
    std::vector<Face> faces;
    size_t closest(int weight, bool italic) const;
    bool matches(const std::wstring& query, Category filter) const;
};

using Catalog = std::vector<Family>;
std::shared_ptr<const Catalog> catalog(bool refresh);
struct Selection { size_t family, face; };
Selection resolve(const Catalog& list, const std::wstring& requested, int weight);
}
