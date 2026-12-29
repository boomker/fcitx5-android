/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
#pragma once

#include <algorithm>
#include <array>
#include <functional>
#include <iterator>
#include <map>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <unordered_map>
#include <unordered_set>
#include <vector>

struct BlockedCandidateUpdate {
    struct Replacement {
        std::string text;
        bool inPhrases;
        bool operator==(const Replacement &) const = default;
    };
    using Selection = std::unordered_set<std::string>;
    using Replacements = std::map<std::string, Replacement, std::less<>>;
    Selection selection;
    std::vector<std::string> scopes;
    bool add = false;
    std::optional<Replacement> replacement;
};

namespace fcitx {

inline std::string blockScope(const std::string &scheme, bool prediction) {
    return (prediction ? "Prediction:" : "Candidate:") + scheme;
}

// Each shard is independently copyable and retains its encoded INI section.
// Published shards are immutable, including while JNI enumerates a snapshot.
struct BlockedShard {
    BlockedCandidateUpdate::Selection hidden;
    BlockedCandidateUpdate::Replacements replacements;
    bool hasPhrases = false;
    std::string encoded;
    size_t bytes = 0;

    void encode(const std::string &scope, size_t shard);
};

struct BlockedList {
    static constexpr size_t shardCount = 128;
    std::array<std::shared_ptr<const BlockedShard>, shardCount> shards{};
    // Sorted keys form contiguous ranges for each prefix. Views point into
    // immutable shards, so a shard containing rules must rebuild this index.
    struct PhraseKey {
        std::string_view word;
        size_t parent = std::string_view::npos;
    };
    using PhraseIndex = std::vector<PhraseKey>;
    std::shared_ptr<const PhraseIndex> phrases;
    size_t hiddenCount = 0;
    size_t replacementCount = 0;
    size_t bytes = 0;

    static size_t index(std::string_view word) {
        return std::hash<std::string_view>{}(word) % shardCount;
    }

    bool hidden(const std::string &word) const {
        const auto &part = shards[index(word)];
        return part && part->hidden.contains(word);
    }

    const BlockedCandidateUpdate::Replacement *lookup(std::string_view word) const {
        const auto &part = shards[index(word)];
        if (!part) return nullptr;
        const auto it = part->replacements.find(word);
        return it == part->replacements.end() ? nullptr : &it->second;
    }

    size_t longestPhrase(std::string_view input) const {
        // Every matching key is either the lexicographic predecessor or
        // one of its prefixes. Skip unrelated lengths and whole branches.
        if (!phrases || input.empty()) return 0;
        const auto boundary = [&](size_t length) {
            return length == input.size() || (input[length] & 0xc0) != 0x80;
        };
        const auto next = std::ranges::upper_bound(*phrases, input, {}, &PhraseKey::word);
        if (next == phrases->begin()) return 0;
        const auto &key = *std::prev(next);
        if (input.starts_with(key.word) && boundary(key.word.size())) return key.word.size();
        if (key.parent == std::string_view::npos || key.word.front() != input.front()) return 0;
        const auto common = std::ranges::mismatch(input, key.word).in1 - input.begin();
        for (size_t i = key.parent; i != std::string_view::npos; i = (*phrases)[i].parent) {
            const auto length = (*phrases)[i].word.size();
            if (length <= static_cast<size_t>(common) && boundary(length)) return length;
        }
        return 0;
    }

    std::string replace(const std::string &text, bool display,
                        std::optional<std::string> *commit = nullptr) const;
};

using BlockedWords = std::unordered_map<std::string, BlockedList>;
using BlockedSnapshot = std::shared_ptr<const BlockedWords>;

} // namespace fcitx
