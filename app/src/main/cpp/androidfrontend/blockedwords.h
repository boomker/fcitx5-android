/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
#pragma once

#include <array>
#include <functional>
#include <map>
#include <memory>
#include <optional>
#include <set>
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
    std::set<size_t> phraseLengths;
    std::string encoded;
    size_t bytes = 0;

    void encode(const std::string &scope, size_t shard);
};

struct BlockedList {
    static constexpr size_t shardCount = 128;
    std::array<std::shared_ptr<const BlockedShard>, shardCount> shards{};
    std::set<size_t> phraseLengths;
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

    std::string replace(const std::string &text, bool display,
                        std::optional<std::string> *commit = nullptr) const;
};

using BlockedWords = std::unordered_map<std::string, BlockedList>;
using BlockedSnapshot = std::shared_ptr<const BlockedWords>;

} // namespace fcitx
