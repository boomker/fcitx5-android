/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
#ifndef FCITX5_ANDROID_EXPANDEDCANDIDATEORDER_H
#define FCITX5_ANDROID_EXPANDEDCANDIDATEORDER_H

#include <algorithm>
#include <functional>
#include <span>
#include <vector>

namespace fcitx {

// Return original engine indices for the expanded window. Finish a Lua run
// split by the row boundary before emitting visible sources' symbols in row
// order. Other symbols follow their source.
// A sparse first row may have consumed indices beyond the visible prefix.
inline std::vector<int>
expandedCandidateOrder(std::span<const int> sources, int firstHiddenIndex,
                       std::span<const int> excludedIndices = {},
                       std::span<const int> visibleIndices = {},
                       const std::function<bool(int)> &isLua = {},
                       std::span<const int> following = {}) {
    const int total = static_cast<int>(sources.size());
    const int start = std::clamp(firstHiddenIndex, 0, total);
    std::vector<bool> excluded(total, false);
    for (const int index : excludedIndices) {
        if (index >= 0 && index < total) excluded[index] = true;
    }

    std::vector<bool> grouped(total, false);
    std::vector<std::vector<int>> groups(total);
    for (int index = start; index < total; ++index) {
        if (excluded[index]) continue;
        const int source = sources[index];
        // Sources precede their children and are ordinary candidates. Invalid
        // associations retain their engine order instead of losing an item.
        if (source < 0 || source >= index || sources[source] >= 0) continue;
        grouped[index] = true;
        groups[source].push_back(index);
    }

    std::vector<int> order;
    order.reserve(total - start);
    // A reserved hint can move ahead of the Lua run. Check the actual row
    // tail so a fully hidden run doesn't jump ahead of deferred symbols.
    const int tail = visibleIndices.empty() ? start - 1 : visibleIndices.back();
    int luaStart = total;
    int luaEnd = total;
    if (isLua && tail >= 0 && tail < total && isLua(tail)) {
        // A zero symbol quota can leave an earlier symbol hole before the
        // visible Lua tail. Continue from the actual tail, not that hole.
        luaStart = std::max(start, tail + 1);
        luaEnd = luaStart;
        while (luaEnd < total && !excluded[luaEnd] && !grouped[luaEnd] && isLua(luaEnd)) {
            order.push_back(luaEnd++);
        }
    }

    const auto appendGroup = [&](int source) {
        auto &group = groups[source];
        order.insert(order.end(), group.begin(), group.end());
        group.clear();
    };
    for (const int source : visibleIndices) {
        if (source >= 0 && source < total && (source < start || excluded[source])) {
            appendGroup(source);
        }
    }
    // Callers without row order can still use the source's engine position.
    for (int source = 0; source < total; ++source) {
        if (source < start || excluded[source] || (source >= luaStart && source < luaEnd)) appendGroup(source);
    }
    for (int index = start; index < total; ++index) {
        if (excluded[index] || grouped[index] || (index >= luaStart && index < luaEnd)) continue;
        order.push_back(index);
        appendGroup(index);
    }
    if (!following.empty()) {
        // Bulk indices already place each run directly after its code. Keep
        // that adjacency when symbols are regrouped or a sparse row splits it.
        std::vector<bool> follows(total, false);
        for (int index : following) {
            if (index > 0 && index < total) follows[index] = true;
        }
        std::vector<int> result;
        result.reserve(order.size());
        const auto appendRun = [&](int source) {
            for (int i = source + 1; i < total && follows[i] && !excluded[i]; ++i) {
                result.push_back(i);
            }
        };
        for (int index : following) {
            if (index < start || index <= 0 || index >= total || excluded[index]) continue;
            if (index == start || excluded[index - 1]) appendRun(index - 1);
        }
        for (int index : order) {
            if (follows[index]) continue;
            result.push_back(index);
            appendRun(index);
        }
        return result;
    }
    return order;
}

} // namespace fcitx

#endif // FCITX5_ANDROID_EXPANDEDCANDIDATEORDER_H
