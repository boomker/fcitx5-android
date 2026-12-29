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
    // A transient startup failure must still prevent saving after the path
    // becomes writable again. Only a successful read may re-enable writes.
    BlockedCandidateUpdate add;
    add.scopes = {scope};
    add.add = true;
    add.selection = {"追加"};
    BlockedWordStore recovering;
    const auto failLoad = [&] {
        fsys::rename(file, dir / "backup");
        fsys::create_directory(file);
        recovering.load(path);
        fsys::remove(file);
        fsys::rename(dir / "backup", file);
    };
    failLoad();
    FCITX_ASSERT(!recovering.save(add, {}));
    recovering.load(path);
    FCITX_ASSERT(recovering.snapshot()->at(scope).hidden("保留"));
    FCITX_ASSERT(recovering.save(add, {}));
    const auto good = recovering.snapshot();
    std::ofstream(file) << "[Candidate:pinyin]\n0=保留\n1=外部\n";
    failLoad();
    FCITX_ASSERT(recovering.snapshot() == good);
    add.selection = {"重载"};
    FCITX_ASSERT(!recovering.save(add, {}));
    recovering.load(path);
    FCITX_ASSERT(recovering.save(add, {}));
    // Keep the real file and its stat stamp unchanged throughout the failed
    // read. The injected descriptor ends cleanly after one valid INI entry.
    const auto lastLoaded = recovering.snapshot();
    const std::string prefix = "[Candidate:pinyin]\n0=保留\n";
    const auto complete = prefix + "1=外部\n2=重载\n3=不能丢失\n";
    std::ofstream(file) << complete;
    const auto shortFile = dir / "short.conf";
    std::ofstream(shortFile) << prefix;
    const auto modified = fsys::last_write_time(file);
    // A directory opens successfully but fails the first read (EISDIR).
    // The monitored config path still points to the complete regular file.
    BlockedWordStore cold;
    cold.load(path, [&](const std::string &) {
        auto fd = UnixFD::own(::open(dir.c_str(), O_RDONLY | O_DIRECTORY));
        FCITX_ASSERT(fd.isValid());
        return fd;
    });
    FCITX_ASSERT(cold.snapshot()->empty());
    add.selection = {"恢复后写入"};
    FCITX_ASSERT(!cold.save(add, {}));
    cold.load(path);
    FCITX_ASSERT(cold.snapshot()->at(scope).hidden("不能丢失"));

    bool opened = false;
    recovering.load(path, [&](const std::string &target) {
        FCITX_ASSERT(target == file.string());
        opened = true;
        auto fd = UnixFD::own(::open(shortFile.c_str(), O_RDONLY));
        FCITX_ASSERT(fd.isValid());
        return fd;
    });
    FCITX_ASSERT(opened);
    FCITX_ASSERT(recovering.snapshot() == lastLoaded);
    FCITX_ASSERT(!recovering.save(add, {}));
    FCITX_ASSERT(fsys::last_write_time(file) == modified);
    std::ifstream unchanged(file);
    FCITX_ASSERT(std::string(std::istreambuf_iterator<char>(unchanged), {}) == complete);
    recovering.load(path);
    FCITX_ASSERT(recovering.snapshot()->at(scope).hidden("不能丢失"));
    FCITX_ASSERT(recovering.save(add, {}));
    BlockedWordStore store;
    store.load(path);
    FCITX_ASSERT(store.snapshot()->at(scope).hidden("不能丢失"));
    FCITX_ASSERT(store.snapshot()->at(scope).hidden("恢复后写入"));
    FCITX_ASSERT(store.snapshot()->at(scope).hidden("外部"));
    FCITX_ASSERT(store.snapshot()->at(scope).hidden("重载"));
    FCITX_ASSERT(!store.snapshot()->at(scope).hidden("追加"));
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

    update.replacement = BlockedCandidateUpdate::Replacement{"", false};
    update.selection = {"保留"};
    FCITX_ASSERT(!store.save(update, {}, "新词"));
    FCITX_ASSERT(!store.save(update, {}, "b1"));
    update.selection = {"改名"};
    update.replacement = BlockedCandidateUpdate::Replacement{"Y", true};
    FCITX_ASSERT(store.save(update, {}, "b1"));
    FCITX_ASSERT(!store.snapshot()->at(scope).lookup("b1"));
    FCITX_ASSERT(store.snapshot()->at(scope).lookup("改名")->text == "Y");
    FCITX_ASSERT(restored.lookup("b1"));
    update.selection.clear();
    update.replacement = BlockedCandidateUpdate::Replacement{"X,🙂", true};
    const auto beforeSplit = store.snapshot();
    FCITX_ASSERT(!store.save(update, {}, "改名"));
    update.selection = {"新目标", "保留"};
    FCITX_ASSERT(!store.save(update, {}, "改名"));
    FCITX_ASSERT(store.snapshot() == beforeSplit);
    update.selection = {"改名", "新目标"};
    FCITX_ASSERT(store.save(update, {}, "改名"));
    for (const auto &target : update.selection) {
        const auto *rule = store.snapshot()->at(scope).lookup(target);
        FCITX_ASSERT(rule && *rule == *update.replacement);
    }
    update.replacement = BlockedCandidateUpdate::Replacement{"", false};
    update.selection = {"新目标", "再追加"};
    FCITX_ASSERT(store.save(update, {}, "新目标"));
    FCITX_ASSERT(store.snapshot()->at(scope).hidden("新目标"));
    FCITX_ASSERT(store.snapshot()->at(scope).hidden("再追加"));
    update.selection = {"分词一", "分词二"};
    FCITX_ASSERT(store.save(update, {}, "再追加"));
    BlockedWordStore reread;
    reread.load(path);
    FCITX_ASSERT(!reread.snapshot()->at(scope).hidden("再追加"));
    FCITX_ASSERT(reread.snapshot()->at(scope).hidden("分词一"));
    FCITX_ASSERT(reread.snapshot()->at(scope).hidden("分词二"));
    const auto lastGood = store.snapshot();
    fsys::remove(file);
    fsys::create_directory(file);
    update.selection = {"失败"};
    FCITX_ASSERT(!store.save(update, {}, "改名"));
    FCITX_ASSERT(store.snapshot() == lastGood);
    update.replacement.reset();
    update.add = false;
    update.selection = {"新词"};
    FCITX_ASSERT(!store.save(update, {}));
    FCITX_ASSERT(store.snapshot() == lastGood);
    fsys::remove(file);
    store.load(path);
    FCITX_ASSERT(store.snapshot()->empty());
    fsys::remove_all(dir);
}
