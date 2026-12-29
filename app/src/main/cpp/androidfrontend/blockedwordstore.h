/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
#pragma once

#include "blockedwords.h"

#include <fcitx-config/iniparser.h>
#include <fcitx-utils/fdstreambuf.h>
#include <fcitx-utils/fs.h>
#include <fcitx-utils/standardpaths.h>
#include <fcitx-utils/stringutils.h>
#include <fcntl.h>
#include <functional>
#include <istream>
#include <sys/stat.h>
#include <unistd.h>

namespace fcitx {

inline void BlockedShard::encode(const std::string &scope, size_t shard) {
    encoded.clear();
    hasPhrases = false;
    bytes = 0;
    if (hidden.empty() && replacements.empty()) return;
    // Disjoint numbered keys allow independent sections in the existing INI.
    size_t key = shard;
    encoded = "[" + scope + "]\n";
    auto append = [&](const std::string &word) {
        bytes += word.size();
        encoded += std::to_string(key) + "=" + stringutils::escapeForValue(word) + "\n";
        key += BlockedList::shardCount;
    };
    for (const auto &word : hidden) append(word);
    const auto firstRule = key;
    for (const auto &[word, _] : replacements) append(word);
    key = firstRule;
    for (const auto &[word, rule] : replacements) {
        bytes += rule.text.size();
        encoded += "\n[" + scope + "/" + std::to_string(key) + "]\nReplacement=";
        encoded += stringutils::escapeForValue(rule.text) + "\n";
        if (rule.inPhrases) {
            hasPhrases = true;
            encoded += "InPhrases=True\n";
        }
        key += BlockedList::shardCount;
    }
    encoded += '\n';
}

// Only an edited shard gets copied. The snapshot and its encoded data are
// never mutated while the frontend or a management read can observe them.
class BlockedEditor {
public:
    explicit BlockedEditor(BlockedList &list) : list_(list) {}

    BlockedShard &edit(const std::string &word) {
        const auto index = BlockedList::index(word);
        auto &part = dirty_[index];
        if (!part) {
            const auto &base = list_.shards[index];
            part = base ? std::make_shared<BlockedShard>(*base) : std::make_shared<BlockedShard>();
        }
        return *part;
    }

    void finish(const std::string &scope) {
        bool rebuildPhrases = false;
        list_.bytes = list_.hiddenCount = list_.replacementCount = 0;
        for (size_t i = 0; i < dirty_.size(); ++i) {
            auto &part = list_.shards[i];
            if (dirty_[i]) {
                dirty_[i]->encode(scope, i);
                rebuildPhrases |= dirty_[i]->hasPhrases || (part && part->hasPhrases);
                part = std::move(dirty_[i]);
            }
            if (!part) continue;
            list_.hiddenCount += part->hidden.size();
            list_.replacementCount += part->replacements.size();
            list_.bytes += part->bytes;
        }
        if (rebuildPhrases) {
            auto phrases = std::make_shared<BlockedList::PhraseIndex>();
            for (const auto &part : list_.shards) {
                if (!part || !part->hasPhrases) continue;
                for (const auto &[word, rule] : part->replacements) {
                    if (rule.inPhrases && !word.empty()) phrases->push_back({word});
                }
            }
            std::ranges::sort(*phrases, {}, &BlockedList::PhraseKey::word);
            // Link each key to its longest proper prefix. Sorted descendants
            // are contiguous, so only the preceding key's ancestors can match.
            for (size_t i = 1; i < phrases->size(); ++i) {
                auto &key = (*phrases)[i];
                size_t parent = i - 1;
                while (parent != std::string_view::npos &&
                       !key.word.starts_with((*phrases)[parent].word)) {
                    parent = (*phrases)[parent].parent;
                }
                key.parent = parent;
            }
            list_.phrases = std::move(phrases);
        }
    }

private:
    BlockedList &list_;
    std::array<std::shared_ptr<BlockedShard>, BlockedList::shardCount> dirty_{};
};

class BlockedWordStore {
    static constexpr char fileName[] = "conf/blocked-candidates.conf";
    struct Stamp {
        dev_t device;
        ino_t inode;
        off_t size;
        time_t modified;
        long modifiedNs;
        time_t changed;
        long changedNs;
        bool operator==(const Stamp &) const = default;
    };

    static UnixFD openReadOnly(const std::string &path) {
        return UnixFD::own(::open(path.c_str(), O_RDONLY | O_CLOEXEC));
    }

    std::optional<Stamp> stamp() const {
        struct stat info{};
        if (::stat(path_.c_str(), &info) != 0) {
            if (errno == ENOENT) return Stamp{};
            return std::nullopt;
        }
        if (!S_ISREG(info.st_mode)) return std::nullopt;
#if defined(__APPLE__)
        const auto modified = info.st_mtimespec;
        const auto changed = info.st_ctimespec;
#else
        const auto modified = info.st_mtim;
        const auto changed = info.st_ctim;
#endif
        return Stamp{info.st_dev, info.st_ino, info.st_size, modified.tv_sec,
                     modified.tv_nsec, changed.tv_sec, changed.tv_nsec};
    }

public:
    // Called on IO before startup and before explicit reloads. Never borrow
    // addon pointers here: the frontend may not even exist yet.
    void load(const std::string &configDir,
              const std::function<UnixFD(const std::string &)> &openFile = openReadOnly) {
        // A failed reload may leave a readable but stale snapshot. Invalidate
        // its write permission even when the path has not changed.
        loaded_ = false;
        const auto path = configDir + "/" + fileName;
        if (path != path_) {
            path_ = path;
            stamp_.reset();
            current_ = std::make_shared<BlockedWords>();
        }
        for (int attempt = 0; attempt < 2; ++attempt) {
            const auto before = stamp();
            if (!before) return;
            if (before == stamp_) {
                loaded_ = true;
                return;
            }
            auto next = std::make_shared<BlockedWords>();
            if (before->size) {
                IFDStreamBuf buffer(openFile(path_));
                if (!buffer.is_open()) return;
                std::istream input(&buffer);
                RawConfig config;
                readFromIni(config, input);
                // IFDStreamBuf reports read errors through badbit. At EOF its
                // buffer is drained, so the descriptor must also have reached
                // the size from the pre-read stamp before we accept the INI.
                if (input.bad() || !input.eof() ||
                    ::lseek(buffer.fd(), 0, SEEK_CUR) != before->size) return;
                for (const auto &scope : config.subItems()) {
                    const auto &section = config[scope];
                    BlockedEditor editor((*next)[scope]);
                    for (const auto &key : section.subItems()) {
                        const auto item = section.get(key);
                        const auto &word = item->value();
                        if (word.empty()) continue;
                        auto &part = editor.edit(word);
                        const auto replacement = item->get("Replacement");
                        if (!replacement || replacement->value().empty()) {
                            if (!part.replacements.contains(word)) part.hidden.insert(word);
                        } else {
                            const auto phrases = item->get("InPhrases");
                            part.hidden.erase(word);
                            part.replacements[word] = {replacement->value(), phrases && phrases->value() == "True"};
                        }
                    }
                    editor.finish(scope);
                }
            }
            if (before != stamp()) continue;
            stage(std::move(next), before);
            loaded_ = true;
            return;
        }
    }

    bool save(const BlockedCandidateUpdate &update,
              const BlockedCandidateUpdate::Replacements &imported,
              const std::string &renameFrom = {}) {
        if (!loaded_ || update.scopes.empty()) return false;
        constexpr size_t maxBytes = 8 * 1024 * 1024;
        constexpr size_t maxWords = 250000;
        auto remaining = maxBytes / update.scopes.size();
        auto admit = [&](const std::string &word, size_t bytes) {
            if (bytes > 4096 || word.size() > remaining || bytes > remaining - word.size()) return false;
            remaining -= word.size() + bytes;
            return true;
        };
        for (const auto &[word, rule] : imported) {
            if (!admit(word, rule.text.size())) return false;
        }
        if (update.add || !renameFrom.empty() || (update.replacement && !update.replacement->text.empty())) {
            for (const auto &word : update.selection) {
                if (!admit(word, update.replacement ? update.replacement->text.size() : 0)) return false;
            }
        }
        auto next = std::make_shared<BlockedWords>(*current_);
        bool changed = false;
        for (const auto &scope : update.scopes) {
            auto &list = (*next)[scope];
            const auto oldBytes = list.bytes;
            const auto oldCount = list.hiddenCount + list.replacementCount;
            BlockedEditor editor(list);
            bool edited = false;
            if (!renameFrom.empty()) {
                // Validate the entire edit against one snapshot before modifying either shard.
                if (update.add || !update.replacement || update.scopes.size() != 1 ||
                    update.selection.empty() || !imported.empty() ||
                    (!list.hidden(renameFrom) && !list.lookup(renameFrom))) return false;
                for (const auto &target : update.selection) {
                    if (target != renameFrom && (list.hidden(target) || list.lookup(target))) return false;
                }
                if (!update.selection.contains(renameFrom)) {
                    auto &part = editor.edit(renameFrom);
                    part.hidden.erase(renameFrom);
                    part.replacements.erase(renameFrom);
                    edited = true;
                }
            }
            auto assign = [&](const std::string &word, const auto &value) {
                const auto *old = list.lookup(word);
                if (old && *old == value) return;
                auto &part = editor.edit(word);
                part.hidden.erase(word);
                part.replacements.insert_or_assign(word, value);
                edited = true;
            };
            for (const auto &[word, rule] : imported) assign(word, rule);
            for (const auto &word : update.selection) {
                const bool hidden = list.hidden(word);
                const bool replaced = list.lookup(word);
                if (update.replacement) {
                    if (renameFrom.empty() && !hidden && !replaced) return false;
                    if (!update.replacement->text.empty()) {
                        assign(word, *update.replacement);
                        continue;
                    }
                    if (hidden) continue;
                } else if (update.add ? (hidden || replaced) : (!hidden && !replaced)) {
                    continue;
                }
                auto &part = editor.edit(word);
                part.replacements.erase(word);
                if (update.add || update.replacement) part.hidden.insert(word);
                else part.hidden.erase(word);
                edited = true;
            }
            if (!edited) {
                if (!oldCount) next->erase(scope);
                continue;
            }
            editor.finish(scope);
            const auto count = list.hiddenCount + list.replacementCount;
            if ((count > maxWords && count > oldCount) ||
                (list.bytes > maxBytes && list.bytes > oldBytes)) return false;
            if (!count) next->erase(scope);
            changed = true;
        }
        if (!changed) return true;

        const auto saved = StandardPaths::global().safeSave(
            StandardPathsType::PkgConfig, fileName, [&](int fd) {
                for (const auto &[_, list] : *next) {
                    for (const auto &part : list.shards) {
                        if (!part || part->encoded.empty()) continue;
                        const auto &data = part->encoded;
                        if (fs::safeWrite(fd, data.data(), data.size()) !=
                            static_cast<ssize_t>(data.size())) return false;
                    }
                }
                return true;
            });
        if (!saved) return false;
        stage(std::move(next), stamp());
        return true;
    }

    const BlockedSnapshot &snapshot() const { return current_; }
    void releasePrevious() { previous_.reset(); }

private:
    void stage(BlockedSnapshot next, std::optional<Stamp> version) {
        previous_ = std::exchange(current_, std::move(next));
        stamp_ = version;
    }
    bool loaded_ = false;
    std::string path_;
    std::optional<Stamp> stamp_;
    BlockedSnapshot current_ = std::make_shared<BlockedWords>();
    BlockedSnapshot previous_;
};

} // namespace fcitx
