/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
#include <algorithm>
#include <string>
#include <vector>

#include <fcitx-utils/testing.h>
#include <fcitx-utils/standardpaths.h>

// Build the real frontend in one translation unit, as testandroidfrontend does.
#include "../../../main/cpp/androidfrontend/androidfrontend.cpp"
#include "../../../main/cpp/androidfrontend/blockedwordstore.h"

class TestCandidate : public fcitx::CandidateWord {
public:
    TestCandidate(std::string text, const CandidateWord *source = nullptr,
                  std::string comment = {}) : CandidateWord(fcitx::Text(std::move(text))) {
        setSourceCandidate(source);
        setComment(fcitx::Text(std::move(comment)));
        setSpaceBetweenComment(false);
    }

    using CandidateWord::setDeferredFallback;

    void select(fcitx::InputContext *inputContext) const override {
        inputContext->commitString(text().toString());
    }
};

int main() {
    using namespace fcitx;
    BlockedList rules;
    BlockedEditor editor(rules);
    editor.edit("字").replacements["字"] = {"替", true};
    editor.edit("字🙂").replacements["字🙂"] = {"字", true};
    editor.edit("字🙂甲").replacements["字🙂甲"] = {"精确", false};
    editor.edit("字🙂丙").replacements["字🙂丙"] = {"长", true};
    for (int i = 1; i <= 1000; ++i) {
        const std::string key(i, 'a');
        editor.edit(key).replacements[key] = {"X", true};
    }
    const std::string partial = std::string("🙂").substr(0, 2);
    editor.edit(partial).replacements[partial] = {"invalid", true};
    editor.edit("ab").replacements["ab"] = {"Y", true};
    editor.edit("abc").replacements["abc"] = {"Z", true};
    editor.finish("Candidate:pinyin");
    // The closest lexicographic predecessor "abc" is not a prefix of "abd".
    FCITX_ASSERT(rules.replace("abd", false) == "Yd");
    FCITX_ASSERT(rules.replace("🙂🙂", true) == "🙂🙂");
    auto edited = rules;
    BlockedEditor removeRule(edited);
    removeRule.edit("ab").replacements.erase("ab");
    removeRule.finish("Candidate:pinyin");
    FCITX_ASSERT(edited.replace("abd", false) == "Xbd");
    FCITX_ASSERT(rules.replace("abd", false) == "Yd");
    BlockedList similar;
    BlockedEditor similarEditor(similar);
    for (int i = 1; i <= 1000; ++i) {
        const auto key = std::string(i, 'a') + 'b';
        similarEditor.edit(key).replacements[key] = {"X", true};
    }
    similarEditor.finish("Candidate:pinyin");
    const std::string sharedPrefix(4096, 'a');
    FCITX_ASSERT(similar.replace(sharedPrefix, false) == sharedPrefix);
    FCITX_ASSERT(similar.replace(sharedPrefix + 'b', false) == std::string(3096, 'a') + 'X');
    std::optional<std::string> commit;
    FCITX_ASSERT(rules.replace("𠀀字🙂甲字", true, &commit) == "𠀀字(字🙂)甲替(字)");
    FCITX_ASSERT(commit == "𠀀字甲替");
    FCITX_ASSERT(rules.replace("𠀀字🙂甲字", false) == *commit);
    FCITX_ASSERT(rules.replace("字🙂甲", false) == "精确");
    FCITX_ASSERT(rules.replace("字🙂丙字", false) == "长替");
    const std::string miss(4096, 'b');
    FCITX_ASSERT(rules.replace(miss, true) == miss);
    FCITX_ASSERT(rules.replace(miss + std::string(1001, 'a'), false) == miss + "XX");
    const std::string full = std::string(16376, 'b') + "字";
    FCITX_ASSERT(rules.replace(full, true).size() == 16384);
    commit.reset();
    FCITX_ASSERT(rules.replace(full + "!", true, &commit) == full + "!" && !commit);
    FCITX_ASSERT(rules.replace(full + "!", false) == full + "!");
    const std::string addonBuild = TEST_CHINESE_ADDONS_BINARY_DIR;
    setupTestingEnvironment(addonBuild, {"bin"},
                            {addonBuild + "/test", addonBuild + "/im",
                             addonBuild + "/modules", TEST_CHINESE_ADDONS_SOURCE_DIR "/im",
                             StandardPaths::fcitxPath("pkgdatadir")});
    char arg0[] = "testexpandedcandidatefrontend";
    char arg1[] = "--disable=all";
    char arg2[] = "--enable=pinyin,pinyinhelper,punctuation,spell,quickphrase,testim";
    char *argv[] = {arg0, arg1, arg2};
    Instance instance(FCITX_ARRAY_SIZE(argv), argv);
    instance.addonManager().registerDefaultLoader(nullptr);
    instance.eventDispatcher().schedule([&instance]() {
        FCITX_ASSERT(instance.addonManager().addon("pinyin", true));
        auto group = instance.inputMethodManager().currentGroup();
        group.inputMethodList().clear();
        group.inputMethodList().push_back(InputMethodGroupItem("keyboard-us"));
        group.inputMethodList().push_back(InputMethodGroupItem("pinyin"));
        group.inputMethodList().push_back(InputMethodGroupItem("shuangpin"));
        group.setDefaultInputMethod("");
        instance.inputMethodManager().setGroup(std::move(group));
        AndroidFrontend frontend(&instance);
        frontend.activateInputContext(24, "expanded-symbol-order");
        auto *ic = frontend.activeInputContext();
        FCITX_ASSERT(ic);
        ic->setCapabilityFlags(CapabilityFlag::Preedit);
        frontend.focusInputContext(true);
        instance.setCurrentInputMethod(ic, "pinyin", true);
        frontend.setCandidatePagingMode(0);
        const std::vector<std::string> texts = {
            "差哦不", "茶品", "差哦被", "差", "cha", "👎", "叉", "茶",
            "❌", "❎", "🍵", "iamb", "查"};
        const std::vector<int> sources = {-1, -1, -1, -1, -1, 4, -1, -1, 6, 6, 7, -1, -1};
        auto list = std::make_unique<CommonCandidateList>();
        std::vector<const CandidateWord *> words;
        for (size_t i = 0; i < texts.size(); ++i) {
            auto candidate = std::make_unique<TestCandidate>(
                    texts[i], sources[i] < 0 ? nullptr : words[sources[i]],
                    sources[i] == 6 ? "(叉)" : "");
            words.push_back(candidate.get());
            list->append(std::move(candidate));
        }
        list->setPageSize(8);
        ic->inputPanel().setCandidateList(std::move(list));

        const std::vector<int> expected = {4, 5, 6, 8, 9, 7, 10, 11, 12};
        const auto expanded = frontend.getExpandedCandidates(4, 64, 4);
        FCITX_ASSERT(expanded.size() == expected.size());
        std::vector<CandidateEntity> pages;
        for (int offset = 4; offset < 13; offset += 2) {
            const auto page = frontend.getExpandedCandidates(offset, 2, 4);
            pages.insert(pages.end(), page.begin(), page.end());
        }
        FCITX_ASSERT(pages.size() == expanded.size());
        for (size_t i = 0; i < expanded.size(); ++i) {
            FCITX_ASSERT(expanded[i].nativeIndex == expected[i]);
            FCITX_ASSERT(expanded[i].text == texts[expected[i]]);
            FCITX_ASSERT(pages[i].nativeIndex == expected[i]);
        }
        FCITX_ASSERT(expanded[3].comment == "(叉)");
        FCITX_ASSERT(expanded[3].displayComment == "");
        const auto visibleSources = frontend.getExpandedCandidates(8, 3, 8);
        FCITX_ASSERT(visibleSources[0].nativeIndex == 8);
        FCITX_ASSERT(visibleSources[1].nativeIndex == 9);
        FCITX_ASSERT(visibleSources[2].nativeIndex == 10);
        FCITX_ASSERT(visibleSources[2].displayComment == "(茶)");
        const auto excluded = frontend.getExpandedCandidates(4, 64, 4, {6});
        const std::vector<int> expectedExcluded = {8, 9, 4, 5, 7, 10, 11, 12};
        FCITX_ASSERT(excluded.size() == expectedExcluded.size());
        for (size_t i = 0; i < excluded.size(); ++i) {
            FCITX_ASSERT(excluded[i].nativeIndex == expectedExcluded[i]);
        }
        // The display permutation and comment override leave native identity
        // and the snapshot checked by long-press actions unchanged.
        const auto native = frontend.getCandidates(0, 64);
        for (size_t i = 0; i < native.size(); ++i) FCITX_ASSERT(native[i].text == texts[i]);
        FCITX_ASSERT(native[8].comment == "(叉)");
        FCITX_ASSERT(!native[8].displayComment);
        std::vector<std::string> commits;
        frontend.setCommitStringCallback([&commits](const std::string &text, int, bool) {
            commits.push_back(text);
        });
        FCITX_ASSERT(frontend.selectCandidate(expanded[3].nativeIndex));
        FCITX_ASSERT(frontend.selectCandidate(expanded[4].nativeIndex));
        FCITX_ASSERT(frontend.selectCandidate(expanded[6].nativeIndex));
        FCITX_ASSERT(commits == std::vector<std::string>({"❌", "❎", "🍵"}));
        FCITX_ASSERT(frontend.getExpandedCandidates(-1, 4, 0).empty());
        FCITX_ASSERT(frontend.getExpandedCandidates(4, 0, 4).empty());

        // Two visible sources have interleaved detached choices. Reordering
        // the row changes the group order without splitting either group.
        const std::vector<std::string> mixedTexts = {
            "叉", "茶", "羊", "❌", "🍵", "❎", "查", "🐑"};
        const std::vector<int> mixedSources = {-1, -1, -1, 0, 1, 0, -1, 2};
        auto mixedList = std::make_unique<CommonCandidateList>();
        std::vector<const CandidateWord *> mixedWords;
        for (size_t i = 0; i < mixedTexts.size(); ++i) {
            const int source = mixedSources[i];
            auto candidate = std::make_unique<TestCandidate>(
                    mixedTexts[i], source < 0 ? nullptr : mixedWords[source],
                    source < 0 ? "" : "(" + mixedTexts[source] + ")");
            mixedWords.push_back(candidate.get());
            mixedList->append(std::move(candidate));
        }
        mixedList->setPageSize(2);
        ic->inputPanel().setCandidateList(std::move(mixedList));
        const auto mixedNative = frontend.getCandidates(0, 64);
        const auto originalRow = frontend.getExpandedCandidates(2, 64, 2, {}, {0, 1});
        FCITX_ASSERT(originalRow.size() == 6 && originalRow.front().text == "❌");
        const std::vector<int> visibleOrder = {1, 0};
        const auto mixedExpanded = frontend.getExpandedCandidates(2, 64, 2, {}, visibleOrder);
        const std::vector<int> expectedMixed = {4, 3, 5, 2, 7, 6};
        FCITX_ASSERT(mixedExpanded.size() == expectedMixed.size());
        for (size_t i = 0; i < mixedExpanded.size(); ++i) {
            FCITX_ASSERT(mixedExpanded[i].nativeIndex == expectedMixed[i]);
            FCITX_ASSERT(mixedExpanded[i].text == mixedTexts[expectedMixed[i]]);
            FCITX_ASSERT(mixedExpanded[i].selectionActionId < 0);
        }
        FCITX_ASSERT(mixedExpanded[4].displayComment == "");
        for (const int batchSize : {1, 3}) {
            std::vector<CandidateEntity> mixedPages;
            for (int offset = 2; offset < 2 + static_cast<int>(expectedMixed.size()); offset += batchSize) {
                const auto page = frontend.getExpandedCandidates(offset, batchSize, 2, {}, visibleOrder);
                mixedPages.insert(mixedPages.end(), page.begin(), page.end());
            }
            FCITX_ASSERT(mixedPages.size() == mixedExpanded.size());
            for (size_t i = 0; i < mixedPages.size(); ++i) {
                FCITX_ASSERT(mixedPages[i].nativeIndex == mixedExpanded[i].nativeIndex);
                FCITX_ASSERT(mixedPages[i].text == mixedExpanded[i].text);
            }
        }
        const auto mixedNativeAfter = frontend.getCandidates(0, 64);
        FCITX_ASSERT(mixedNativeAfter.size() == mixedNative.size());
        for (size_t i = 0; i < mixedNative.size(); ++i) {
            FCITX_ASSERT(mixedNativeAfter[i].text == mixedNative[i].text);
            FCITX_ASSERT(mixedNativeAfter[i].comment == mixedNative[i].comment);
        }

        // Real pinyin-generated symbols also identify a live source in the
        // same list, not an inferred glyph or the symbol's dictionary index.
        instance.setCurrentInputMethod(ic, "pinyin", true);
        RawConfig symbolConfig;
        symbolConfig.setValueByPath("SymbolsEnabled", "True");
        symbolConfig.setValueByPath("FoldSymbolCandidates", "True");
        symbolConfig.setValueByPath("Prediction", "False");
        instance.inputMethodEngine(ic)->setConfigForInputMethod(
                *instance.inputMethodEntry(ic), symbolConfig);
        frontend.resetInputContext();
        for (const char key : std::string("cha")) {
            frontend.keyEvent(Key(static_cast<KeySym>(key)), false, 0);
        }
        const auto realList = ic->inputPanel().candidateList();
        FCITX_ASSERT(realList && realList->toBulk());
        FCITX_ASSERT(!ic->inputPanel().clientPreedit().empty());
        const auto *bulk = realList->toBulk();
        int symbols = 0;
        for (int i = 0; i < bulk->totalSize(); ++i) {
            const auto *source = bulk->candidateFromAll(i).sourceCandidate();
            if (!source) continue;
            symbols++;
            bool found = false;
            for (int j = 0; j < i; ++j) found = found || &bulk->candidateFromAll(j) == source;
            FCITX_ASSERT(found);
        }
        FCITX_ASSERT(symbols > 0);

        // Exercise the actual presentation with a long deferred tail. Equal
        // labels on page two must still resolve to distinct bulk identities.
        auto *pinyin = instance.addonManager().addon("pinyin", true);
        auto *items = realList->toModifiable();
        std::vector<TestCandidate *> injected;
        for (int i = 0; i < 1000; ++i) {
            auto word = std::make_unique<TestCandidate>(i < 3 ? "相同" : std::to_string(i));
            word->setDeferredFallback(true);
            injected.push_back(word.get());
            items->append(std::move(word));
        }
        const auto refresh = [&] {
            const std::function<bool(const CandidateWord &)> filter = [](const CandidateWord &word) {
                return dynamic_cast<const TestCandidate *>(&word) != nullptr;
            };
            FCITX_ASSERT(pinyin->call<IPinyinEngine::filterAndroidCandidates>(ic, filter));
        };
        refresh();
        const auto empty = frontend.getCandidateViewportSnapshot(24, true);
        FCITX_ASSERT(empty.foldingEnabled && empty.total == 1000 && empty.eligibleCount == 0);
        FCITX_ASSERT(empty.candidates.empty());
        FCITX_ASSERT(frontend.getExpandedCandidates(0, 1000, 0).size() == 1000);
        for (int index : {0, 37, 907}) injected[index]->setDeferredFallback(false);
        FCITX_ASSERT(!frontend.getCandidateViewportSnapshot(24, true).foldingEnabled);
        refresh();
        const auto sparse = frontend.getCandidateViewportSnapshot(24, true);
        FCITX_ASSERT(sparse.revision != empty.revision && sparse.total == 1000);
        FCITX_ASSERT(sparse.eligibleCount == 3 && sparse.candidates.size() == 3);
        FCITX_ASSERT(sparse.candidates[0].nativeIndex == 0 &&
                     sparse.candidates[1].nativeIndex == 37 &&
                     sparse.candidates[2].nativeIndex == 907);
        FCITX_ASSERT(!frontend.setCandidateViewportIfCurrent(empty.revision, 3, {0, 37, 907}, -1));
        FCITX_ASSERT(frontend.setCandidateViewportIfCurrent(sparse.revision, 3, {0, 37, 907}, -1));
        const auto remaining = frontend.getExpandedCandidates(1, 1000, 1, {37, 907}, {0, 37, 907});
        FCITX_ASSERT(remaining.size() == 997 && remaining.front().nativeIndex == 1);
        FCITX_ASSERT(frontend.selectCandidate(sparse.candidates[2].nativeIndex));
        FCITX_ASSERT(commits.back() == "907");
        frontend.setCandidatePagingMode(1);
        FCITX_ASSERT(!frontend.currentCandidateForAction(1));
        FCITX_ASSERT(frontend.currentCandidateForAction(1, true) == injected[1]);
        realList->toPageable()->next();
        FCITX_ASSERT(realList->size() == 3 && &realList->candidate(1) == injected[2]);
        FCITX_ASSERT(frontend.currentCandidateForAction(1) == injected[1]);
        FCITX_ASSERT(!frontend.currentCandidateForAction(1, true));
        FCITX_ASSERT(!frontend.currentCandidateForAction(0));
        FCITX_ASSERT(!frontend.currentCandidateForAction(907));
        realList->toPageable()->next();
        FCITX_ASSERT(!frontend.currentCandidateForAction(1));
        realList->toPageable()->setPage(0);
        FCITX_ASSERT(!frontend.currentCandidateForAction(1));
        frontend.setCandidatePagingMode(0);
        FCITX_ASSERT(frontend.currentCandidateForAction(1) == injected[1]);
        items->replace(1, std::make_unique<TestCandidate>("相同"));
        FCITX_ASSERT(!frontend.currentCandidateForAction(1));
        FCITX_ASSERT(!frontend.currentCandidateForAction(1, true));

        // A measured row can contain several folded groups. Each group has
        // one native head, and unfolding keeps all of its actions selectable.
        for (const auto *limit : {"-1", "0", "1", "2"}) {
            frontend.resetInputContext();
            symbolConfig.setValueByPath("FirstPageSymbolQuota", limit);
            instance.inputMethodEngine(ic)->setConfigForInputMethod(
                *instance.inputMethodEntry(ic), symbolConfig);
            for (const char key : std::string("cha"))
                frontend.keyEvent(Key(static_cast<KeySym>(key)), false, 0);
            const auto snapshot = frontend.getCandidateViewportSnapshot(256);
            const auto probe = frontend.getCandidateViewportSnapshot(24, true);
            FCITX_ASSERT(probe.revision == snapshot.revision && probe.total == snapshot.total);
            FCITX_ASSERT(probe.eligibleCount == std::ranges::count_if(
                snapshot.candidates, [](const auto &c) { return !c.isDeferredFallback; }));
            FCITX_ASSERT(probe.candidates.size() == 24);
            std::vector<int> page;
            std::unordered_set<int> sources;
            int firstSymbol = -1;
            for (const auto &word : snapshot.candidates) {
                if (word.isDeferredFallback) continue;
                if (word.symbolSourceId >= 0) {
                    if (firstSymbol < 0) firstSymbol = word.nativeIndex;
                    FCITX_ASSERT(sources.insert(word.symbolSourceId).second);
                }
                const auto &eligible = probe.candidates[page.size()];
                FCITX_ASSERT(eligible.nativeIndex == word.nativeIndex && eligible.text == word.text);
                FCITX_ASSERT(eligible.symbolSourceId == word.symbolSourceId &&
                             eligible.symbolCount == word.symbolCount && !eligible.isDeferredFallback);
                page.push_back(word.nativeIndex);
                if (page.size() == 24) break;
            }
            if (limit[0] == '-') FCITX_ASSERT(sources.size() >= 2);
            else FCITX_ASSERT(sources.size() == static_cast<size_t>(limit[0] - '0'));
            FCITX_ASSERT(frontend.setCandidateViewportIfCurrent(
                snapshot.revision, static_cast<int>(page.size()), page, firstSymbol));
            const auto measured = ic->inputPanel().candidateList();
            FCITX_ASSERT(measured->size() == static_cast<int>(page.size()));
            size_t heads = 0;
            for (int j = 0; j < measured->size(); ++j) {
                FCITX_ASSERT(measured->candidate(j).text().toString() == snapshot.candidates[page[j]].text);
                if (measured->candidate(j).sourceCandidate()) ++heads;
            }
            FCITX_ASSERT(heads == sources.size());
            const auto expanded = frontend.getExpandedCandidates(0, 1024, 0);
            for (const auto *symbol : {"❌", "❎", "🍵"})
                FCITX_ASSERT(std::ranges::count(expanded, symbol, &CandidateEntity::text) == 1);
        }
        const auto last = frontend.getCandidateViewportSnapshot(1);
        FCITX_ASSERT(frontend.setCandidateViewportIfCurrent(last.revision, 0, {}, -2));
        symbolConfig.setValueByPath("FirstPageSymbolQuota", "-1");
        instance.inputMethodEngine(ic)->setConfigForInputMethod(
            *instance.inputMethodEntry(ic), symbolConfig);

        frontend.resetInputContext();
        for (const char key : std::string("kaishi")) {
            frontend.keyEvent(Key(static_cast<KeySym>(key)), false, 0);
        }
        const auto sourceVisible = frontend.getExpandedCandidates(1, 128, 1);
        const auto visibleHead = std::find_if(sourceVisible.begin(), sourceVisible.end(), [](const auto &candidate) {
            return candidate.text == "▶️";
        });
        FCITX_ASSERT(visibleHead != sourceVisible.end());
        FCITX_ASSERT(visibleHead->comment == "…");
        FCITX_ASSERT(visibleHead->displayComment == "");
        const auto actions = frontend.getCandidateActions(visibleHead->nativeIndex);
        FCITX_ASSERT(actions.size() == 1);
        FCITX_ASSERT(actions.front().text == "🔛");
        FCITX_ASSERT(actions.front().icon == "folded-symbol");
        const auto visibleAlternative = std::next(visibleHead);
        FCITX_ASSERT(visibleAlternative != sourceVisible.end());
        FCITX_ASSERT(visibleAlternative->text == "🔛");
        FCITX_ASSERT(visibleAlternative->nativeIndex == visibleHead->nativeIndex);
        FCITX_ASSERT(visibleAlternative->selectionActionId == actions.front().id);
        FCITX_ASSERT(visibleAlternative->actionSourceText == visibleHead->text);
        FCITX_ASSERT(visibleAlternative->displayComment == "");
        // The expanded window supplies the actual horizontal row. Even
        // immediately following that row, the group is in a separate panel.
        const auto acrossRows = frontend.getExpandedCandidates(1, 2, 1, {}, {0});
        FCITX_ASSERT(acrossRows.size() == 2);
        FCITX_ASSERT(acrossRows[0].text == "▶️" && acrossRows[1].text == "🔛");
        for (const auto &item : acrossRows) {
            FCITX_ASSERT(item.displayComment == "(开始)" && !item.spaceBetweenComment);
            FCITX_ASSERT(item.nativeIndex == visibleHead->nativeIndex);
        }
        FCITX_ASSERT(acrossRows[1].selectionActionId == actions.front().id);
        const auto rawFolded = frontend.getCandidates(0, 1024);
        FCITX_ASSERT(rawFolded[visibleHead->nativeIndex].comment == "…");
        FCITX_ASSERT(!rawFolded[visibleHead->nativeIndex].displayComment);
        FCITX_ASSERT(rawFolded[visibleHead->nativeIndex].selectionActionId < 0);

        const auto sourceHidden = frontend.getExpandedCandidates(0, 1024, 0);
        const auto hiddenHead = std::find_if(sourceHidden.begin(), sourceHidden.end(), [](const auto &candidate) {
            return candidate.text == "▶️" && candidate.selectionActionId < 0;
        });
        FCITX_ASSERT(hiddenHead != sourceHidden.end());
        FCITX_ASSERT(hiddenHead->displayComment == "");
        const auto alternative = std::next(hiddenHead);
        FCITX_ASSERT(alternative != sourceHidden.end());
        FCITX_ASSERT(alternative->text == "🔛");
        FCITX_ASSERT(alternative->nativeIndex == hiddenHead->nativeIndex);
        FCITX_ASSERT(alternative->selectionActionId == actions.front().id);
        FCITX_ASSERT(alternative->actionSourceText == hiddenHead->text);
        FCITX_ASSERT(alternative->comment == "…");
        FCITX_ASSERT(alternative->displayComment == "");
        const auto originalFolded = frontend.getCandidates(0, 1024);
        FCITX_ASSERT(originalFolded[hiddenHead->nativeIndex].comment == "…");
        FCITX_ASSERT(sourceHidden.size() == originalFolded.size() + 1);
        std::vector<CandidateEntity> foldedPages;
        for (int offset = 0; offset < static_cast<int>(sourceHidden.size()); offset += 2) {
            const auto page = frontend.getExpandedCandidates(offset, 2, 0);
            foldedPages.insert(foldedPages.end(), page.begin(), page.end());
        }
        FCITX_ASSERT(foldedPages.size() == sourceHidden.size());
        for (size_t i = 0; i < sourceHidden.size(); ++i) {
            FCITX_ASSERT(foldedPages[i].nativeIndex == sourceHidden[i].nativeIndex);
            FCITX_ASSERT(foldedPages[i].selectionActionId == sourceHidden[i].selectionActionId);
            FCITX_ASSERT(foldedPages[i].text == sourceHidden[i].text);
        }

        const auto full = frontend.getCandidateViewportSnapshot(4);
        FCITX_ASSERT(frontend.setCandidateViewportIfCurrent(full.revision, 1, {0}, -1));
        const auto deferred = frontend.getExpandedCandidates(1, 2, 1, {}, {0});
        FCITX_ASSERT(deferred.size() == 2);
        FCITX_ASSERT(deferred[0].text == "▶️" && deferred[1].text == "🔛");
        for (int i = 0; i < 2; ++i) {
            FCITX_ASSERT(deferred[i].displayComment == "(开始)" && !deferred[i].spaceBetweenComment);
            FCITX_ASSERT(deferred[i].nativeIndex == i + 1 && deferred[i].selectionActionId < 0);
        }
        const auto measured = frontend.getCandidateViewportSnapshot(4);
        FCITX_ASSERT(frontend.setCandidateViewportIfCurrent(measured.revision, 0, {}, -2));

        // Another visible candidate can separate the source from its head.
        // The promoted group still needs an identifying display comment.
        auto *modifiable = ic->inputPanel().candidateList()->toModifiable();
        FCITX_ASSERT(modifiable);
        modifiable->insert(1, std::make_unique<TestCandidate>("上排"));
        modifiable->insert(2, std::make_unique<TestCandidate>("中间"));
        const auto detachedNative = frontend.getCandidates(0, 1024);
        const auto detached = frontend.getExpandedCandidates(2, 1024, 2);
        FCITX_ASSERT(detached.size() >= 3);
        const auto detachedHead = detached.begin();
        FCITX_ASSERT(detachedHead->text == "▶️" && detachedHead->selectionActionId < 0);
        FCITX_ASSERT(detachedHead->nativeIndex == visibleHead->nativeIndex + 2);
        FCITX_ASSERT(detachedHead->comment == "…");
        const auto sourceComment = "(" + detachedNative.front().text + ")";
        FCITX_ASSERT(detachedHead->displayComment == sourceComment);
        const auto detachedAlternative = std::next(detachedHead);
        FCITX_ASSERT(detachedAlternative != detached.end());
        FCITX_ASSERT(detachedAlternative->text == "🔛");
        FCITX_ASSERT(detachedAlternative->nativeIndex == detachedHead->nativeIndex);
        FCITX_ASSERT(detachedAlternative->selectionActionId == actions.front().id);
        FCITX_ASSERT(detachedAlternative->actionSourceText == detachedHead->text);
        FCITX_ASSERT(detachedAlternative->displayComment == sourceComment);
        FCITX_ASSERT(detached[2].text == "中间");
        const auto detachedNativeAfter = frontend.getCandidates(0, 1024);
        FCITX_ASSERT(detachedNativeAfter.size() == detachedNative.size());
        for (size_t i = 0; i < detachedNative.size(); ++i) {
            FCITX_ASSERT(detachedNativeAfter[i].text == detachedNative[i].text);
            FCITX_ASSERT(detachedNativeAfter[i].comment == detachedNative[i].comment);
        }
        frontend.triggerCandidateAction(detachedAlternative->nativeIndex, detachedAlternative->selectionActionId, 0);
        FCITX_ASSERT(commits.back() == "🔛");

        // The best abbreviation can sit after a learned completion. A short
        // viewport must not pull it ahead of its learned native rank.
        instance.setCurrentInputMethod(ic, "shuangpin", true);
        RawConfig abbreviationConfig;
        abbreviationConfig.setValueByPath("ShuangpinProfile", "Xiaohe");
        abbreviationConfig.setValueByPath("PartialSpLength", "3");
        abbreviationConfig.setValueByPath("AbbreviationConfigMigrated", "True");
        abbreviationConfig.setValueByPath("Learning", "True");
        abbreviationConfig.setValueByPath("KeepCurrentContext", "False");
        abbreviationConfig.setValueByPath("Prediction", "False");
        abbreviationConfig.setValueByPath("SpellEnabled", "False");
        abbreviationConfig.setValueByPath("SymbolsEnabled", "False");
        abbreviationConfig.setValueByPath("ShuangpinInitialFuzzy", "False");
        instance.inputMethodEngine(ic)->setConfigForInputMethod(
            *instance.inputMethodEntry(ic), abbreviationConfig);
        const auto typeAbbreviation = [&]() {
            frontend.resetInputContext();
            for (const char key : std::string("wum"))
                frontend.keyEvent(Key(static_cast<KeySym>(key)), false, 0);
        };
        typeAbbreviation();
        const auto beforeLearning = frontend.getCandidates(0, 1024);
        const auto completion = std::ranges::find(beforeLearning, "雾霾", &CandidateEntity::text);
        FCITX_ASSERT(completion != beforeLearning.end());
        FCITX_ASSERT(frontend.selectCandidate(completion->nativeIndex));
        FCITX_ASSERT(commits.back() == "雾霾");
        typeAbbreviation();
        const auto abbreviationNative = frontend.getCandidates(0, 1024);
        FCITX_ASSERT(abbreviationNative.front().text == "雾霾");
        const auto best = std::ranges::find_if(abbreviationNative, &CandidateEntity::isBestAbbreviation);
        FCITX_ASSERT(best != abbreviationNative.end() && best->nativeIndex > 0);
        const auto abbreviationSnapshot = frontend.getCandidateViewportSnapshot(1);
        FCITX_ASSERT(abbreviationSnapshot.foldingEnabled);
        FCITX_ASSERT(abbreviationSnapshot.candidates.size() == 1);
        FCITX_ASSERT(abbreviationSnapshot.candidates.front().text == "雾霾");
        FCITX_ASSERT(frontend.getCandidates(0, 1024)[best->nativeIndex].text == best->text);
        FCITX_ASSERT(frontend.selectCandidate(best->nativeIndex));
        FCITX_ASSERT(commits.back() == best->text);
        delete ic;
        instance.exit();
    });
    instance.exec();
    return 0;
}
