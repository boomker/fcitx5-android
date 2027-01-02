/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
#include <cstdlib>
#include <iostream>
#include <numeric>
#include <vector>

#include "../../../main/cpp/androidfrontend/expandedcandidateorder.h"

static void require(bool condition) {
    if (!condition) {
        std::cerr << "Expanded candidate order regression failed\n";
        std::abort();
    }
}

static void expectOrder(const std::vector<int> &sources, int firstHiddenIndex,
                        const std::vector<int> &expected, const char *label) {
    const auto actual = fcitx::expandedCandidateOrder(sources, firstHiddenIndex);
    if (actual == expected) return;
    std::cerr << label << "\n  actual: ";
    for (const int index : actual) std::cerr << index << ' ';
    std::cerr << "\n  expected: ";
    for (const int index : expected) std::cerr << index << ' ';
    std::cerr << '\n';
    std::abort();
}

int main() {
    using fcitx::expandedCandidateOrder;
    // Zero symbol quota: 时间 00:45 | 0时45分 〇时四十五分 ⌚.
    // The deferred clock has a lower bulk index than the visible Lua tail.
    const std::vector<int> sparseLua = {-1, 0, -1, -1, -1, -1};
    const auto isTime = [](int index) { return index >= 2 && index <= 4; };
    require(expandedCandidateOrder(sparseLua, 1, std::vector<int>{2},
                                   std::vector<int>{0, 2}, isTime) ==
            std::vector<int>({3, 4, 1, 5}));
    // With no visible Lua tail the deferred clock retains its priority.
    require(expandedCandidateOrder(sparseLua, 1, {}, std::vector<int>{0}, isTime) ==
            std::vector<int>({1, 2, 3, 4, 5}));
    // A hidden or split run precedes folded symbols, even across a sparse row.
    const std::vector<int> followers = {2, 3};
    const std::vector<int> withSymbols = {-1, -1, -1, -1, 1, 0, -1};
    require(expandedCandidateOrder(withSymbols, 0, {}, {}, {}, followers) ==
            std::vector<int>({0, 5, 1, 2, 3, 4, 6}));
    require(expandedCandidateOrder(withSymbols, 2, {}, {}, {}, followers) ==
            std::vector<int>({2, 3, 5, 4, 6}));
    require(expandedCandidateOrder(withSymbols, 0, std::vector<int>{1, 2},
                                   std::vector<int>{1, 2}, {}, followers) ==
            std::vector<int>({3, 4, 0, 5, 6}));
    // 或 获 活 火 海鸥 | 货 🚚 和 祸 伙 惑 霍 🔥
    expectOrder({-1, -1, -1, -1, -1, -1, 5, -1, -1, -1, -1, -1, 3}, 5,
                {12, 5, 6, 7, 8, 9, 10, 11},
                "The visible 火 must put its deferred emoji at the start of expansion");
    // 差哦不 茶品 差哦被 差 cha 👎 叉 茶 ❌ ❎ 🍵 iamb 查
    const std::vector<int> screenshot = {
        -1, -1, -1, -1, -1, 4, -1, -1, 6, 6, 7, -1, -1};
    require(expandedCandidateOrder(screenshot, 4) ==
            std::vector<int>({4, 5, 6, 8, 9, 7, 10, 11, 12}));
    // Visible X/tea/X choices start the expansion in complete groups. The
    // hidden source still keeps its own child immediately after it.
    const std::vector<int> mixed = {-1, -1, -1, 0, 1, 0, -1, 2};
    expectOrder(mixed, 2, {3, 5, 4, 2, 7, 6}, "Interleaved visible sources must stay contiguous");
    expectOrder({-1, -1, -1, 1, 0, 1, -1, 2}, 2, {4, 3, 5, 2, 7, 6},
                "Visible-source order must take priority over the first symbol's engine position");
    const std::vector<int> sparseRow = {2};
    require(expandedCandidateOrder(mixed, 1, sparseRow, std::vector<int>{0, 2}) ==
            std::vector<int>({3, 5, 7, 1, 4, 6}));
    require(expandedCandidateOrder(mixed, 1, sparseRow, std::vector<int>{2, 0}) ==
            std::vector<int>({7, 3, 5, 1, 4, 6}));
    require(expandedCandidateOrder(mixed, 1, sparseRow, std::vector<int>{2, 2, 1, -1, 0, 99}) ==
            std::vector<int>({7, 3, 5, 1, 4, 6}));

    // riq: 日期 📅 入场券 date1 | date2 date3 🎟 🎫 ... . The abbreviation
    // is visible out of order, and its two symbols must stay together.
    std::vector<int> dates(17, -1);
    dates[1] = 0;
    dates[15] = dates[16] = 14;
    const auto isDate = [](int i) { return i >= 2 && i <= 4; };
    const auto expandedDates = [&](int firstHidden, const std::vector<int> &row) {
        return expandedCandidateOrder(dates, firstHidden, std::vector<int>{14}, row, isDate);
    };
    require(expandedDates(3, {0, 1, 14, 2}) ==
            std::vector<int>({3, 4, 15, 16, 5, 6, 7, 8, 9, 10, 11, 12, 13}));
    require(expandedDates(4, {0, 1, 14, 2, 3}) ==
            std::vector<int>({4, 15, 16, 5, 6, 7, 8, 9, 10, 11, 12, 13}));
    // Narrow rows show no date. A fully hidden run stays behind visible
    // sources' symbols, as does a run that is not at the displayed boundary.
    require(expandedDates(2, {0, 1, 14}) ==
            std::vector<int>({15, 16, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13}));
    require(expandedDates(3, {0, 1, 2, 14}) ==
            std::vector<int>({15, 16, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13}));
    require(expandedDates(5, {0, 1, 14, 2, 3, 4}) ==
            std::vector<int>({15, 16, 5, 6, 7, 8, 9, 10, 11, 12, 13}));

    expectOrder({-1, -1, 0, -1, 0, 1, -1}, 2, {2, 4, 5, 3, 6},
                "An ordinary candidate cannot split a visible-source symbol group");
    expectOrder(screenshot, 8, {8, 9, 10, 11, 12},
                "A second X choice cannot be moved behind tea");
    const std::vector<int> excluded = {6};
    require(expandedCandidateOrder(screenshot, 4, excluded) ==
            std::vector<int>({8, 9, 4, 5, 7, 10, 11, 12}));
    // A deep score-ranked correction already shown in slot two must not
    // appear again in the expanded projection. Its hole remains pageable.
    std::vector<int> deepCorrection(270, -1);
    const auto correctionTail = expandedCandidateOrder(deepCorrection, 3,
                                                       std::vector<int>{25});
    std::vector<int> visited{0, 25, 1, 2};
    visited.insert(visited.end(), correctionTail.begin(), correctionTail.end());
    std::ranges::sort(visited);
    std::vector<int> complete(270);
    std::iota(complete.begin(), complete.end(), 0);
    require(visited == complete);
    require(expandedCandidateOrder(screenshot, 4, std::vector<int>{6, 8}) ==
            std::vector<int>({9, 4, 5, 7, 10, 11, 12}));
    // Excluding a source and one visible symbol leaves its other symbols
    // available, with no excluded child reintroduced by group emission.
    require(expandedCandidateOrder(mixed, 2, std::vector<int>{2, 3}) ==
            std::vector<int>({5, 4, 7, 6}));
    require(expandedCandidateOrder(screenshot, 4,
                                   std::vector<int>{-1, 6, 6, 100}) ==
            expandedCandidateOrder(screenshot, 4, excluded));
    require(expandedCandidateOrder({}, 0).empty());
    require(expandedCandidateOrder(screenshot, 100).empty());
    require(expandedCandidateOrder(screenshot, -1) ==
            expandedCandidateOrder(screenshot, 0));
    // Self, forward, missing and nested sources are not usable associations.
    require(expandedCandidateOrder(std::vector<int>{0, 3, 99, -1, 1}, 0) ==
            std::vector<int>({0, 1, 2, 3, 4}));

    // A long detached run crosses ordinary page sizes. Slice the complete
    // permutation so roots and symbols cannot be separated by a fetch boundary.
    std::vector<int> longRun(75, -1);
    for (int i = 5; i < 70; ++i) longRun[i] = 2;
    const auto order = expandedCandidateOrder(longRun, 2);
    require(order.front() == 2);
    require(order[1] == 5 && order[55] == 59 && order[56] == 60);
    std::vector<int> paged;
    for (size_t offset = 0; offset < order.size(); offset += 7) {
        const auto end = std::min(offset + 7, order.size());
        paged.insert(paged.end(), order.begin() + offset, order.begin() + end);
    }
    require(paged == order);
    const auto sparseOrder = expandedCandidateOrder(longRun, 2,
                                                    std::vector<int>{2, 5, 20, 70});
    paged.clear();
    for (size_t offset = 0; offset < sparseOrder.size(); offset += 7) {
        const auto end = std::min(offset + 7, sparseOrder.size());
        paged.insert(paged.end(), sparseOrder.begin() + offset,
                     sparseOrder.begin() + end);
    }
    require(paged == sparseOrder);
    std::ranges::sort(paged);
    std::vector<int> sparseExpected;
    for (int index = 2; index < static_cast<int>(longRun.size()); ++index)
        if (index != 2 && index != 5 && index != 20 && index != 70)
            sparseExpected.push_back(index);
    require(paged == sparseExpected);

    for (size_t total = 0; total < 80; ++total) {
        std::vector<int> sources(total, -1);
        for (size_t i = 3; i < total; ++i) {
            if (i % 3 != 0) sources[i] = static_cast<int>(i % 3);
        }
        for (int start = 0; start <= static_cast<int>(total) + 1; ++start) {
            auto actual = expandedCandidateOrder(sources, start);
            std::sort(actual.begin(), actual.end());
            std::vector<int> expected(total - std::min<size_t>(start, total));
            std::iota(expected.begin(), expected.end(), std::min<size_t>(start, total));
            require(actual == expected);
            std::vector<int> sparseExclusions;
            for (size_t index = 0; index < total; ++index)
                if (index % 5 == 2 || index % 7 == 3)
                    sparseExclusions.push_back(static_cast<int>(index));
            auto sparse = expandedCandidateOrder(sources, start, sparseExclusions);
            std::ranges::sort(sparse);
            std::erase_if(expected, [&](int index) {
                return std::ranges::find(sparseExclusions, index) != sparseExclusions.end();
            });
            require(sparse == expected);
        }
    }
    return 0;
}
