// SPDX-License-Identifier: GPL-3.0-only
#pragma once
#include <memory>
#include <string>
#include <vector>

namespace fonts {
enum class Category { all, chinese, english, other };
struct Face {
    std::wstring name, label, path;
    int weight;
    bool italic;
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
}
