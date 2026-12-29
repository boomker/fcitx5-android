/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
#include "../../../main/cpp/androidfrontend/blockedwordstore.h"

#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <fcitx-utils/log.h>

int main() {
    using namespace fcitx;
    namespace fsys = std::filesystem;
    auto path = (fsys::temp_directory_path() / "blocked-words-XXXXXX").string();
    FCITX_ASSERT(mkdtemp(path.data()));
    FCITX_ASSERT(setenv("FCITX_CONFIG_HOME", path.c_str(), 1) == 0);
    FCITX_ASSERT(setenv("XDG_CONFIG_HOME", path.c_str(), 1) == 0);
    const auto dir = StandardPaths::global().userDirectory(StandardPathsType::PkgConfig);
    FCITX_ASSERT(dir == path);
    const auto file = dir / "conf/blocked-candidates.conf";
    fsys::create_directories(file.parent_path());
    std::ofstream(file) << "[Candidate:pinyin]\n0=保留\n";
    const auto scope = blockScope("pinyin", false);
    BlockedWordStore store;
    store.load(path);
    BlockedCandidateUpdate update;
    update.scopes = {scope};
    update.add = true;
    BlockedCandidateUpdate::Replacements imported;
    for (int i = 0; i < 50000; ++i) {
        imported["b" + std::to_string(i)] = {"X", true};
    }
    imported["𠀀/=字"] = {"\n\\🙂=X(Y) \t", true};
    FCITX_ASSERT(store.save(update, imported));
    const auto original = store.snapshot();
    store.load(path);
    FCITX_ASSERT(store.snapshot() == original);

    update.selection = {"新词"};
    FCITX_ASSERT(store.save(update, {}));
    store.releasePrevious();
    const auto &before = original->at(scope);
    const auto &after = store.snapshot()->at(scope);
    FCITX_ASSERT(!before.hidden("新词") && after.hidden("新词"));
    size_t changed = 0;
    for (size_t i = 0; i < BlockedList::shardCount; ++i) {
        changed += before.shards[i] != after.shards[i];
    }
    FCITX_ASSERT(changed == 1);
    update.add = false;
    update.selection = {"b100"};
    FCITX_ASSERT(store.save(update, {}));
    FCITX_ASSERT(before.lookup("b100"));
    BlockedWordStore restarted;
    restarted.load(path);
    const auto &restored = restarted.snapshot()->at(scope);
    FCITX_ASSERT(restored.hidden("新词") && restored.hidden("保留"));
    FCITX_ASSERT(!restored.lookup("b100"));
    FCITX_ASSERT(restored.replacementCount == imported.size() - 1);
    for (const auto &[word, rule] : imported) {
        if (word == "b100") continue;
        FCITX_ASSERT(restored.lookup(word) && *restored.lookup(word) == rule);
    }

    const auto lastGood = store.snapshot();
    fsys::remove(file);
    fsys::create_directory(file);
    update.selection = {"新词"};
    FCITX_ASSERT(!store.save(update, {}));
    FCITX_ASSERT(store.snapshot() == lastGood);
    fsys::remove(file);
    store.load(path);
    FCITX_ASSERT(store.snapshot()->empty());
    fsys::remove_all(dir);
}
