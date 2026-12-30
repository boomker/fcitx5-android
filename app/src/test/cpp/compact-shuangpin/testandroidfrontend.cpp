/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

#include <algorithm>
#include <array>
#include <cstdlib>
#include <fcitx-utils/eventdispatcher.h>
#include <fcitx-utils/standardpaths.h>
#include <fcitx-utils/testing.h>
#include <fcitx-utils/utf8.h>
#include <fcitx/inputmethodgroup.h>
#include <fcitx/inputmethodmanager.h>
#include <optional>
#include <filesystem>
#include <fstream>
#include <string>
#include <string_view>
#include <vector>
#include "../../../../../lib/fcitx5-chinese-addons/src/main/cpp/fcitx5-chinese-addons/im/pinyin/pinyinconfigmigration.h"
#include "../../../../../lib/fcitx5-chinese-addons/src/main/cpp/fcitx5-chinese-addons/im/pinyin/rarepinyinreadings.h"

// Compile the real frontend in one translation unit: helper-types.h currently
// defines PagedCandidateEntity::Empty alongside its declarations.
#include "../../../main/cpp/androidfrontend/androidfrontend.cpp"

int main() {
  using namespace fcitx;
  for (const bool enabled : {false, true}) {
    RawConfig legacy;
    legacy.setValueByPath("PartialSpLength", "3");
    legacy.setValueByPath("Fuzzy/PartialSp", enabled ? "True" : "False");
    migrateAbbreviationConfig(legacy);
    FCITX_ASSERT(legacy.get("PartialSpLength")->value() == (enabled ? "3" : "0"));
    FCITX_ASSERT(!legacy.get("Fuzzy/PartialSp"));
    migrateAbbreviationConfig(legacy);
    FCITX_ASSERT(legacy.get("PartialSpLength")->value() == (enabled ? "3" : "0"));
  }
  RawConfig legacyPinyin;
  legacyPinyin.setValueByPath("PartialSpLength", "4");
  legacyPinyin.setValueByPath("Fuzzy/PartialSp", "False");
  migrateAbbreviationConfig(legacyPinyin, true);
  FCITX_ASSERT(legacyPinyin.get("PartialSpLength")->value() == "2");
  legacyPinyin.setValueByPath("PartialSpLength", "0");
  migrateAbbreviationConfig(legacyPinyin, true);
  FCITX_ASSERT(legacyPinyin.get("PartialSpLength")->value() == "0");
  RawConfig defaultPinyin;
  migrateAbbreviationConfig(defaultPinyin, true);
  FCITX_ASSERT(defaultPinyin.get("PartialSpLength")->value() == "2");
  RawConfig implicitDisabled;
  migrateAbbreviationConfig(implicitDisabled);
  FCITX_ASSERT(!implicitDisabled.get("PartialSpLength"));
  implicitDisabled.setValueByPath("PartialSpLength", "4");
  migrateAbbreviationConfig(implicitDisabled);
  FCITX_ASSERT(implicitDisabled.get("PartialSpLength")->value() == "0");
  implicitDisabled.setValueByPath("AbbreviationConfigMigrated", "True");
  implicitDisabled.setValueByPath("PartialSpLength", "4");
  migrateAbbreviationConfig(implicitDisabled);
  FCITX_ASSERT(implicitDisabled.get("PartialSpLength")->value() == "4");
  const std::string addonBuild = TEST_CHINESE_ADDONS_BINARY_DIR;
  auto temp =
      (std::filesystem::temp_directory_path() / "fcitx-compact-XXXXXX").string();
  const auto *created = mkdtemp(temp.data());
  FCITX_ASSERT(created);
  const std::filesystem::path root(temp);
  // This test expects punctuation keys to reach the client unchanged.
  const auto punctuation = root / "punctuation/punc.mb.zh_CN";
  std::filesystem::create_directory(punctuation.parent_path());
  std::ofstream(punctuation).close();
  setupTestingEnvironment(addonBuild, {"bin"},
                          {temp, addonBuild + "/test", addonBuild + "/im",
                           addonBuild + "/modules",
                           StandardPaths::fcitxPath("pkgdatadir")});
  FCITX_ASSERT(StandardPaths::global().locate(StandardPathsType::PkgData,
                                             "punctuation/punc.mb.zh_CN") ==
               punctuation);
  const auto fixture = root / "data/quickphrase.d/test-compact.mb";
  std::filesystem::create_directories(fixture.parent_path());
  const auto spellDir = root / "spell";
  std::filesystem::create_directories(spellDir);
  std::filesystem::copy_file(TEST_ENGLISH_DICTIONARY,
                             spellDir / "en_dict.fscd");
  std::ofstream(fixture) << "qw 左词\nqe 右词\nqw 共用\nqe 共用\n"
                         << "qet 连续右词\nqet! 带符号\nat 英文后置\n"
                         << "wi 左左探针\nwo 左右探针\nei 右左探针\neo 右右探针\n"
                         << "q" << std::string(27, 'e') << " 长串右词\n";
  char arg0[] = "testandroidfrontend";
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
    std::vector<std::string> commits;
    std::optional<std::vector<CandidateActionEntity>> projectedSyllables;
    int forwardedKeys = 0;
    KeySym lastForwardedKey{};
    frontend.setCommitStringCallback(
        [&commits](const std::string &text, int, bool) {
          commits.push_back(text);
        });
    frontend.setKeyEventCallback(
        [&forwardedKeys, &lastForwardedKey](int sym, uint32_t, uint32_t, bool,
                                            int) {
          ++forwardedKeys;
          lastForwardedKey = static_cast<KeySym>(sym);
        });
    frontend.setInputPanelCallback(
        [&projectedSyllables](const fcitx::Text &, const fcitx::Text &,
                              const fcitx::Text &,
                              const std::vector<CandidateActionEntity> &,
                              const std::optional<
                                  std::vector<CandidateActionEntity>> &syllables) {
          projectedSyllables = syllables;
        });
    frontend.activateInputContext(18, "compact-shuangpin-host-test");
    auto *ic = frontend.activeInputContext();
    FCITX_ASSERT(ic);
    ic->setCapabilityFlags(CapabilityFlag::Preedit);
    frontend.focusInputContext(true);
    instance.setCurrentInputMethod(ic, "shuangpin", true);
    RawConfig config;
    config.setValueByPath("ShuangpinProfile", "Xiaohe");
    config.setValueByPath("Prediction", "False");
    config.setValueByPath("PreeditMode", "Composing pinyin");
    config.setValueByPath("PinyinInPreedit", "False");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), config);
    frontend.resetInputContext();

    const auto sendCompact = [&frontend](KeySym sym) {
      FCITX_ASSERT(Key::keySymToUnicode(sym) == 0);
      const Key key(sym, KeyState::Virtual);
      frontend.keyEvent(key, false, 0);
      frontend.keyEvent(key, true, 0);
    };
    sendCompact(static_cast<KeySym>(0x0200e101));
    const auto currentConfig = [&instance, ic]() {
      RawConfig result;
      instance.inputMethodEngine(ic)->getConfigForInputMethod(
          *instance.inputMethodEntry(ic))->save(result);
      return result;
    };
    const auto projected = [ic, &projectedSyllables]() {
      static_cast<AndroidInputContext *>(ic)->updateInputPanel();
      FCITX_ASSERT(projectedSyllables.has_value());
      return *projectedSyllables;
    };
    FCITX_ASSERT(currentConfig().get("Fuzzy/NG_GN")->value() == "False");
    FCITX_ASSERT(currentConfig().get("CompactTypoDefaultApplied")->value() == "True");
    FCITX_ASSERT(!currentConfig().get("Fuzzy/PartialSp"));
    RawConfig explicitTypo;
    explicitTypo.setValueByPath("Fuzzy/NG_GN", "True");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), explicitTypo);
    sendCompact(static_cast<KeySym>(0x0200e100));
    sendCompact(static_cast<KeySym>(0x0200e101));
    FCITX_ASSERT(currentConfig().get("Fuzzy/NG_GN")->value() == "True");
    explicitTypo.setValueByPath("Fuzzy/NG_GN", "False");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), explicitTypo);
    for (int index : {16, 5, 10, 14}) {
      sendCompact(static_cast<KeySym>(0x0200e000 + index));
    }
    const auto candidates = frontend.getCandidates(0, 128);
    const auto nihao = std::find_if(candidates.begin(), candidates.end(),
                                    [](const CandidateEntity &candidate) {
                                      return candidate.text == "你好";
                                    });
    FCITX_ASSERT(nihao != candidates.end());
    FCITX_ASSERT(frontend.selectCandidate(
        static_cast<int>(std::distance(candidates.begin(), nihao))));
    FCITX_ASSERT(commits == std::vector<std::string>{"你好"});
    FCITX_ASSERT(forwardedKeys == 0);

    // Syllables confirm successive input positions, including positions with
    // the same compact code. Fetch each action from the current list.
    const auto typeNiHao = [&sendCompact]() {
      for (int index : {16, 5, 10, 14}) {
        sendCompact(static_cast<KeySym>(0x0200e000 + index));
      }
    };
    const auto syllables = [ic]() {
      auto list = ic->inputPanel().candidateList();
      FCITX_ASSERT(list && list->toTabbed());
      std::vector<CandidateAction> result;
      for (const auto &action : list->toTabbed()->tabActions()) {
        if (action.id() >= 0) result.push_back(action);
      }
      return result;
    };
    const auto confirm = [&frontend, &syllables](const std::string &text) {
      const auto actions = syllables();
      auto action = std::find_if(actions.begin(), actions.end(),
                                [&text](const auto &item) {
                                  return item.text() == text;
                                });
      FCITX_ASSERT(action != actions.end());
      FCITX_ASSERT(!action->isCheckable());
      frontend.triggerCandidateListTabAction(action->id());
    };
    const auto confirmProjected = [&frontend, &projected](
                                      const std::string &text) {
      const auto actions = projected();
      const auto action = std::find_if(
          actions.begin(), actions.end(), [&text](const auto &item) {
            return item.text == text;
          });
      FCITX_ASSERT(action != actions.end());
      frontend.triggerCandidateListTabAction(action->id);
    };
    typeNiHao();
    // Composing pinyin lives in the application editor, so the keyboard's
    // panel and its syllable strip are hidden. No projection is needed.
    FCITX_ASSERT(!ic->inputPanel().clientPreedit().empty());
    FCITX_ASSERT(ic->inputPanel().preedit().empty());
    FCITX_ASSERT(projected().empty());
    frontend.resetInputContext();

    // Projection tests need composing text in the keyboard panel. Disabling
    // client preedit keeps that panel visible, as on Android.
    config.setValueByPath("PreeditMode", "Do not show");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), config);
    frontend.resetInputContext();

    // The strip only offers complete final syllables. The preedit and the
    // expanded panel still represent a pending initial.
    const auto stripLabels = [&projected]() {
      std::vector<std::string> labels;
      for (const auto &action : projected()) {
        labels.push_back(action.isSeparator ? "|" : action.text);
      }
      return labels;
    };
    sendCompact(static_cast<KeySym>(0x0200e100));
    const auto typeKeys = [&frontend](std::string_view keys) {
      for (char key : keys) {
        frontend.keyEvent(Key(static_cast<KeySym>(key), KeyState::Virtual),
                          false, 0);
      }
    };
    typeKeys("h");
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "h");
    FCITX_ASSERT(projected().empty());
    frontend.resetInputContext();
    typeKeys("buh");
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "bu h");
    FCITX_ASSERT(stripLabels() == std::vector<std::string>{"bu"});
    confirmProjected("bu");
    FCITX_ASSERT(projected().empty());
    const auto pendingTabs = syllables();
    FCITX_ASSERT(std::any_of(pendingTabs.begin(), pendingTabs.end(),
                             [](const auto &item) { return item.text() == "h"; }));
    typeKeys("u");
    FCITX_ASSERT(stripLabels() == std::vector<std::string>{"hu"});
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    FCITX_ASSERT(projected().empty());
    frontend.resetInputContext();
    for (const auto input : {"bu'h", "buh'", "bui", "buu", "buv"}) {
      typeKeys(input);
      FCITX_ASSERT(stripLabels() == std::vector<std::string>{"bu"}) << input;
      frontend.resetInputContext();
    }
    for (const auto tail : {"a", "e", "o", "hu"}) {
      typeKeys("bu");
      typeKeys(tail);
      FCITX_ASSERT((stripLabels() == std::vector<std::string>{"bu", "|", tail}))
          << tail;
      confirmProjected(tail);
      FCITX_ASSERT(stripLabels() == std::vector<std::string>{"bu"});
      frontend.resetInputContext();
    }
    // A mixed bu+h+u reading must remain selectable behind the complete pairs.
    // The single-character reading of 许 cannot override the phrase 不许.
    const auto rankOf = [&frontend](std::string_view text) {
      const auto words = frontend.getCandidates(0, 128);
      const auto it = std::find_if(words.begin(), words.end(),
                                   [text](const auto &word) {
                                     return word.text == text;
                                   });
      return it == words.end() ? -1 : static_cast<int>(it - words.begin());
    };
    typeKeys("buhu");
    FCITX_ASSERT(rankOf("不糊") == 0);
    FCITX_ASSERT(rankOf("不许") == -1);
    for (const auto word : {"不护", "不互"}) {
      const auto rank = rankOf(word);
      FCITX_ASSERT(rank > 0 && rank < 5) << word;
      FCITX_ASSERT(rankOf("不合适") > rank);
    }
    confirmProjected("hu");
    FCITX_ASSERT(rankOf("不糊") == 0);
    FCITX_ASSERT(rankOf("不许") == -1);
    FCITX_ASSERT(rankOf("不合适") == -1);
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    FCITX_ASSERT(rankOf("不合适") > rankOf("不糊"));
    frontend.resetInputContext();
    typeKeys("bu'hu");
    FCITX_ASSERT(rankOf("不糊") == 0);
    confirmProjected("hu");
    FCITX_ASSERT(rankOf("不许") == -1);
    frontend.resetInputContext();
    typeKeys("buxu");
    confirmProjected("xu");
    FCITX_ASSERT(rankOf("不许") >= 0);
    frontend.resetInputContext();

    // A rare reading may compete for a rare character's place, but never
    // becomes the unlearned default. Deferred choices remain in expansion.
    const auto checkReading = [&](std::string_view keys, std::string_view words,
                                  bool requireDeferred = false) {
      const auto list = ic->inputPanel().candidateList();
      FCITX_ASSERT(list && list->size() > 0) << keys;
      const auto *bulk = list->toBulk();
      FCITX_ASSERT(bulk && !bulk->candidateFromAll(0).isDeferredFallback()) << keys;
      for (const auto word : utf8::MakeUTF8StringViewRange(words)) {
        FCITX_ASSERT(list->candidate(0).text().toString() != word) << keys << word;
        FCITX_ASSERT(bulk->candidateFromAll(0).text().toString() != word) << keys << word;
        bool found = false;
        for (int i = 0; i < bulk->totalSize(); ++i) {
          const auto &item = bulk->candidateFromAll(i);
          if (item.text().toString() != word) continue;
          if (requireDeferred && !item.isDeferredFallback()) continue;
          found = true;
          if (item.isDeferredFallback()) {
            for (int slot = 0; slot < list->size(); ++slot) {
              FCITX_ASSERT(&list->candidate(slot) != &item) << keys << word;
            }
          }
          break;
        }
        FCITX_ASSERT(found) << keys << word;
      }
    };
    typeKeys("cf");
    checkReading("cf", "参", true);
    frontend.resetInputContext();
    typeKeys("is");
    checkReading("is", "种", true);
    frontend.resetInputContext();

    // The uncommon zhai reading remains selectable in both 26-key schemes.
    typeKeys("vd");
    checkReading("vd", "侧", true);
    FCITX_ASSERT(rankOf("侧") > 0) << rankOf("侧");
    frontend.resetInputContext();
    instance.setCurrentInputMethod(ic, "pinyin", true);
    RawConfig fullConfig;
    fullConfig.setValueByPath("PreeditMode", "Do not show");
    fullConfig.setValueByPath("Fuzzy/Correction", "QWERTY");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), fullConfig);
    typeKeys("cen");
    const auto cen = ic->inputPanel().candidateList();
    FCITX_ASSERT(cen && cen->size() >= 4);
    FCITX_ASSERT(cen->candidate(0).text().toString() == "岑");
    FCITX_ASSERT(cen->candidate(1).text().toString() == "涔");
    FCITX_ASSERT(cen->candidate(2).text().toString() == "梣");
    FCITX_ASSERT(cen->candidate(3).text().toString() == "参")
        << cen->candidate(3).text().toString();
    frontend.resetInputContext();
    typeKeys("ang");
    checkReading("ang", "仰", true);
    frontend.resetInputContext();
    typeKeys("nun");
    checkReading("nun", "媆", true);
    frontend.resetInputContext();
    for (const auto &[syllable, characters] : rarePinyinReadings) {
      typeKeys(syllable);
      checkReading(syllable, characters);
      frontend.resetInputContext();
    }
    const auto checkCommonReading = [&](std::string_view keys, std::string_view word) {
      typeKeys(keys);
      const auto list = ic->inputPanel().candidateList();
      FCITX_ASSERT(list && list->size() && list->candidate(0).text().toString() == word)
          << keys << word;
      frontend.resetInputContext();
    };
    checkCommonReading("bore", "般若");
    checkCommonReading("cenci", "参差");
    checkCommonReading("cen'ci", "参差");
    checkCommonReading("canjia", "参加");
    checkCommonReading("zhongzi", "种子");
    checkCommonReading("hang", "行");
    checkCommonReading("xing", "行");
    checkCommonReading("shuo", "说");
    checkCommonReading("cen", "岑");
    checkCommonReading("zuan", "钻");
    checkCommonReading("cen'ci'bu'qi", "参差不齐");
    typeKeys("zhai");
    FCITX_ASSERT(rankOf("侧") > 0) << rankOf("侧");
    confirmProjected("zhai");
    checkReading("zhai", "侧祭", true);
    FCITX_ASSERT(rankOf("侧") > 0);
    frontend.resetInputContext();
    typeKeys("ce");
    FCITX_ASSERT(rankOf("侧") == 0);
    frontend.resetInputContext();
    typeKeys("zhaiyao");
    FCITX_ASSERT(rankOf("摘要") == 0);
    frontend.resetInputContext();

    typeKeys("ni'zai'hao");
    for (const auto label : {"hao", "zai", "ni"}) {
      confirmProjected(label);
    }
    FCITX_ASSERT(projected().empty());
    frontend.resetInputContext();

    const auto checkConfirmation = [&](std::string_view keys, const char *before,
                                       const char *choice, const char *after) {
      typeKeys(keys);
      FCITX_ASSERT(ic->inputPanel().preedit().toString() == before);
      confirmProjected(choice);
      FCITX_ASSERT(ic->inputPanel().preedit().toString() == after)
          << ic->inputPanel().preedit().toString();
      if (keys == "zdhc") {
        const auto ctrl = KeyStates(KeyState::Virtual) | KeyState::Ctrl;
        const auto &preedit = ic->inputPanel().preedit();
        const std::string_view expected(after);
        const auto boundary = static_cast<int>(expected.find(' '));
        frontend.keyEvent(Key(FcitxKey_Left, ctrl), false, 0);
        FCITX_ASSERT(preedit.cursor() == boundary)
            << preedit.toString() << " cursor=" << preedit.cursor();
        frontend.keyEvent(Key(FcitxKey_Left, ctrl), false, 0);
        FCITX_ASSERT(preedit.cursor() == 0);
        frontend.keyEvent(Key(FcitxKey_Right, ctrl), false, 0);
        FCITX_ASSERT(preedit.cursor() == boundary);
        frontend.keyEvent(Key(FcitxKey_Right, ctrl), false, 0);
        FCITX_ASSERT(preedit.cursor() == static_cast<int>(expected.size()));
      }
      frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
      FCITX_ASSERT(ic->inputPanel().preedit().toString() == before);
      frontend.resetInputContext();
    };
    for (const bool full : {false, true}) {
      fullConfig.setValueByPath("PinyinInPreedit", full ? "True" : "False");
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), fullConfig);
      checkConfirmation("zai", "zai", "zao", "zao");
    }
    instance.setCurrentInputMethod(ic, "shuangpin", true);
    auto confirmationConfig = config;
    confirmationConfig.setValueByPath("Fuzzy/Z_ZH", "True");
    confirmationConfig.setValueByPath("Fuzzy/PartialFinal", "True");
    for (const bool full : {false, true}) {
      confirmationConfig.setValueByPath("PinyinInPreedit", full ? "True" : "False");
      confirmationConfig.setValueByPath("PartialSpLength", "0");
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), confirmationConfig);
      checkConfirmation("zd", full ? "zai" : "zd", "zhai", full ? "zhai" : "vd");
      checkConfirmation("zdhc", full ? "zai hao" : "zd hc", "zhai",
                        full ? "zhai hao" : "vd hc");
      checkConfirmation("a", "a", "ang", full ? "ang" : "ah");
      confirmationConfig.setValueByPath("PartialSpLength", "2");
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), confirmationConfig);
      checkConfirmation("zdhc", full ? "zai hao" : "zd hc", "zhai",
                        full ? "zhai hao" : "vd hc");
      typeKeys("zdhc");
      confirmProjected("zhai");
      frontend.keyEvent(Key(FcitxKey_BackSpace, KeyStates(KeyState::Virtual) | KeyState::Ctrl),
                        false, 0);
      FCITX_ASSERT(ic->inputPanel().preedit().toString() == (full ? "zhai" : "vd"));
      frontend.resetInputContext();
    }
    config.setValueByPath("Fuzzy/Z_ZH", "False");
    config.setValueByPath("Fuzzy/PartialFinal", "False");
    config.setValueByPath("PartialSpLength", "2");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), config);
    sendCompact(static_cast<KeySym>(0x0200e101));
    // Grouped XC + FG also offers other readings. Only cen is constrained.
    sendCompact(static_cast<KeySym>(0x0200e00e));
    sendCompact(static_cast<KeySym>(0x0200e009));
    confirmProjected("cen");
    checkReading("cen", "参");
    FCITX_ASSERT(rankOf("参") == 3) << rankOf("参");
    frontend.resetInputContext();
    // The WE key contains both the unfinished w and the complete vowel e.
    for (int index : {16, 4, 1}) {
      sendCompact(static_cast<KeySym>(0x0200e000 + index));
    }
    const auto mixed = stripLabels();
    const auto divider = std::find(mixed.begin(), mixed.end(), "|");
    FCITX_ASSERT(divider != mixed.end() && mixed.end() - divider == 2 &&
                 mixed.back() == "e");
    const auto checkVowel = [&]() {
      const auto before = ic->inputPanel().preedit().toString();
      confirmProjected("e");
      const auto confirmed = ic->inputPanel().preedit().toString();
      FCITX_ASSERT(confirmed.ends_with(" e")) << confirmed;
      sendCompact(static_cast<KeySym>(0x0200e00a));
      FCITX_ASSERT(ic->inputPanel().preedit().toString().ends_with(" e h"));
      frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
      FCITX_ASSERT(ic->inputPanel().preedit().toString() == confirmed);
      frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
      FCITX_ASSERT(ic->inputPanel().preedit().toString() == before);
    };
    checkVowel();
    frontend.resetInputContext();

    typeNiHao();
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    FCITX_ASSERT(!ic->inputPanel().preedit().empty());
    const auto initialProjection = projected();
    FCITX_ASSERT(std::any_of(initialProjection.begin(), initialProjection.end(),
                             [](const auto &action) { return action.text == "bi"; }));
    FCITX_ASSERT(std::any_of(initialProjection.begin(), initialProjection.end(),
                             [](const auto &action) { return action.text == "hua"; }));
    FCITX_ASSERT(std::any_of(initialProjection.begin(), initialProjection.end(),
                             [](const auto &action) { return action.text == "ni"; }));
    FCITX_ASSERT(std::any_of(initialProjection.begin(), initialProjection.end(),
                             [](const auto &action) { return action.text == "hao"; }));

    // Hiding the panel must clear the existing projection IDs, even when the
    // candidate list survives. An old click cannot confirm a hidden syllable.
    const auto projectedBi = std::find_if(
        initialProjection.begin(), initialProjection.end(),
        [](const auto &action) { return action.text == "bi"; });
    FCITX_ASSERT(projectedBi != initialProjection.end());
    const auto projectionList = ic->inputPanel().candidateList();
    const auto visiblePanelPreedit = ic->inputPanel().preedit();
    // Change only panel visibility so this exercises invalidation on the same
    // live list without a configuration reload resetting the decoder.
    ic->inputPanel().setPreedit({});
    FCITX_ASSERT(ic->inputPanel().candidateList() == projectionList);
    FCITX_ASSERT(ic->inputPanel().preedit().empty());
    FCITX_ASSERT(projected().empty());
    const auto hiddenPreedit = ic->inputPanel().clientPreedit().toString();
    frontend.triggerCandidateListTabAction(projectedBi->id);
    FCITX_ASSERT(ic->inputPanel().candidateList() == projectionList);
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == hiddenPreedit);
    FCITX_ASSERT(ic->inputPanel().preedit().empty());
    FCITX_ASSERT(projected().empty());
    FCITX_ASSERT(commits == std::vector<std::string>{"你好"});

    ic->inputPanel().setPreedit(visiblePanelPreedit);
    FCITX_ASSERT(ic->inputPanel().candidateList() == projectionList);
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    FCITX_ASSERT(!ic->inputPanel().preedit().empty());
    const auto restoredProjection = projected();
    FCITX_ASSERT(restoredProjection.size() == initialProjection.size());
    FCITX_ASSERT(std::any_of(restoredProjection.begin(), restoredProjection.end(),
                             [](const auto &action) { return action.text == "bi"; }));
    confirm("bi");
    auto second = syllables();
    FCITX_ASSERT(std::none_of(second.begin(), second.end(), [](const auto &a) {
      return a.text() == "bi" || a.text() == "ni";
    }));
    confirm("hua");
    FCITX_ASSERT(syllables().empty());
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "bi hx")
        << ic->inputPanel().preedit().toString();
    FCITX_ASSERT(commits == std::vector<std::string>{"你好"});
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    FCITX_ASSERT(!syllables().empty());
    FCITX_ASSERT(ic->inputPanel().preedit().toString().starts_with("bi "));
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    auto first = syllables();
    FCITX_ASSERT(std::any_of(first.begin(), first.end(),
                             [](const auto &a) { return a.text() == "bi"; }));
    frontend.resetInputContext();

    // Keys appended after confirmations must be removed before the last
    // confirmation is made available again.
    typeNiHao();
    confirm("bi");
    confirm("hua");
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "bi hx");
    sendCompact(static_cast<KeySym>(0x0200e010)); // BN (n)
    sendCompact(static_cast<KeySym>(0x0200e005)); // IO (i)
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "bi hx ni")
        << ic->inputPanel().preedit().toString();
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "bi hx b")
        << ic->inputPanel().preedit().toString();
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "bi hx")
        << ic->inputPanel().preedit().toString();
    FCITX_ASSERT(syllables().empty());
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    const auto restoredAfterTyped = syllables();
    FCITX_ASSERT(
        std::any_of(restoredAfterTyped.begin(), restoredAfterTyped.end(),
                    [](const auto &action) { return action.text() == "hua"; }));
    frontend.resetInputContext();

    // Tail actions retain their input range. Confirming the last pair first
    // must leave the first pair pending, and undo follows confirmation order.
    typeNiHao();
    const auto tailFirst = projected();
    const auto tailAction =
        std::find_if(tailFirst.begin(), tailFirst.end(),
                     [](const auto &action) { return action.text == "hua"; });
    FCITX_ASSERT(tailAction != tailFirst.end());
    frontend.triggerCandidateListTabAction(tailAction->id);
    FCITX_ASSERT(ic->inputPanel().preedit().toString().ends_with(" hx"))
        << ic->inputPanel().preedit().toString();
    const auto afterTail = projected();
    FCITX_ASSERT(!afterTail.empty());
    FCITX_ASSERT(
        std::none_of(afterTail.begin(), afterTail.end(),
                     [](const auto &action) { return action.text == "hua"; }));
    const auto pendingHead = syllables();
    FCITX_ASSERT(
        std::any_of(pendingHead.begin(), pendingHead.end(),
                    [](const auto &action) { return action.text() == "bi"; }));
    FCITX_ASSERT(
        std::any_of(pendingHead.begin(), pendingHead.end(),
                    [](const auto &action) { return action.text() == "ni"; }));
    confirm("bi");
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "bi hx");
    FCITX_ASSERT(projected().empty());
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    FCITX_ASSERT(ic->inputPanel().preedit().toString().ends_with(" hx"))
        << ic->inputPanel().preedit().toString();
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "ni hc")
        << ic->inputPanel().preedit().toString();
    FCITX_ASSERT(commits == std::vector<std::string>{"你好"});
    frontend.resetInputContext();

    // bn io z sd fg jk. A confirmed tail can outlive the best candidate.
    for (int index : {16, 5, 13, 8, 9, 11}) {
      sendCompact(static_cast<KeySym>(0x0200e000 + index));
    }
    const auto checkPanel = [ic](std::string_view expected) {
      const auto shown = ic->inputPanel().preedit().toString();
      FCITX_ASSERT(shown == expected) << shown << " expected " << expected;
    };
    checkPanel("ni zd gj");
    confirmProjected("guai");
    checkPanel("ni zd gk");
    confirmProjected("zong");
    checkPanel("ni zs gk");
    confirmProjected("bi");
    checkPanel("bi zs gk");
    FCITX_ASSERT(projected().empty());
    for (const auto expected : {"ni zs gk", "ni zd gk", "ni zd gj"}) {
      frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
      checkPanel(expected);
    }
    frontend.resetInputContext();

    // Three identical grouped pairs keep distinct left/right actions as
    // the right edge moves. Use a fresh action ID after every click.
    for (int index : {16, 5, 16, 5, 16, 5}) {
      sendCompact(static_cast<KeySym>(0x0200e000 + index));
    }
    for (const auto label : {"ni", "bi"}) {
      const auto actions = projected();
      const auto divider = std::ranges::find_if(
          actions, [](const auto &a) { return a.isSeparator; });
      FCITX_ASSERT(divider != actions.end());
      const auto right = std::find_if(
          divider, actions.end(), [label](const auto &a) { return a.text == label; });
      FCITX_ASSERT(right != actions.end());
      frontend.triggerCandidateListTabAction(right->id);
    }
    confirmProjected("ni");
    checkPanel("ni bi ni");
    frontend.resetInputContext();

    // Direct full-pinyin syllables remain available until confirmed.
    config.setValueByPath("PinyinInPreedit", "True");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), config);
    frontend.resetInputContext();
    for (int index : {16, 4, 1}) {
      sendCompact(static_cast<KeySym>(0x0200e000 + index));
    }
    checkVowel();
    frontend.resetInputContext();
    typeNiHao();
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "ni hao");
    const auto fullPinyinProjection = projected();
    FCITX_ASSERT(std::any_of(fullPinyinProjection.begin(),
                             fullPinyinProjection.end(), [](const auto &action) {
                               return action.text == "ni";
                             }));
    FCITX_ASSERT(std::any_of(fullPinyinProjection.begin(),
                             fullPinyinProjection.end(), [](const auto &action) {
                               return action.text == "hao";
                             }));
    FCITX_ASSERT(std::any_of(fullPinyinProjection.begin(),
                             fullPinyinProjection.end(), [](const auto &action) {
                               return action.text == "bi";
                             }));
    FCITX_ASSERT(std::any_of(fullPinyinProjection.begin(),
                             fullPinyinProjection.end(), [](const auto &action) {
                               return action.text == "hua";
                             }));
    confirmProjected("ni");
    const auto afterFullPinyinHead = syllables();
    FCITX_ASSERT(std::any_of(afterFullPinyinHead.begin(), afterFullPinyinHead.end(),
                             [](const auto &action) { return action.text() == "hao"; }));
    confirmProjected("hao");
    FCITX_ASSERT(syllables().empty());
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    const auto afterFullPinyinUndo = syllables();
    FCITX_ASSERT(std::any_of(afterFullPinyinUndo.begin(), afterFullPinyinUndo.end(),
                             [](const auto &action) { return action.text() == "hao"; }));
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    const auto restoredFullPinyin = projected();
    FCITX_ASSERT(std::any_of(restoredFullPinyin.begin(), restoredFullPinyin.end(),
                             [](const auto &action) { return action.text == "ni"; }));
    FCITX_ASSERT(std::any_of(restoredFullPinyin.begin(), restoredFullPinyin.end(),
                             [](const auto &action) { return action.text == "hao"; }));
    frontend.resetInputContext();
    config.setValueByPath("PinyinInPreedit", "False");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), config);
    frontend.resetInputContext();

    for (int index : {16, 5, 16, 5}) {
      sendCompact(static_cast<KeySym>(0x0200e000 + index));
    }
    const auto repeatedProjection = projected();
    FCITX_ASSERT(!repeatedProjection.empty());
    for (const auto &action : repeatedProjection) {
      FCITX_ASSERT(std::count_if(
          repeatedProjection.begin(), repeatedProjection.end(),
          [&action](const auto &other) { return other.text == action.text; }) == 1);
    }
    confirm("bi");
    confirm("ni");
    FCITX_ASSERT(syllables().empty());
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "bi ni");
    frontend.resetInputContext();
    // An invalid two-key pair still offers the parser's first single key.
    sendCompact(static_cast<KeySym>(0x0200e001)); // WE
    sendCompact(static_cast<KeySym>(0x0200e006)); // P
    confirm("w");
    confirm("p");
    FCITX_ASSERT(syllables().empty());
    frontend.resetInputContext();

    // Directional letters constrain one physical-key position without
    // switching profiles, starting English, or committing the earlier input.
    const auto exactLetter = [&sendCompact](char letter) {
      sendCompact(static_cast<KeySym>(0x0200e500 + letter - 'a'));
    };
    // A complete raw Shuangpin code and its full-pinyin equivalent remain
    // available in the strip until explicitly confirmed.
    exactLetter('b');
    exactLetter('d');
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "bd");
    const auto bdProjection = projected();
    FCITX_ASSERT(std::any_of(bdProjection.begin(), bdProjection.end(),
                             [](const auto &action) { return action.text == "bai"; }));
    const auto bdTabs = syllables();
    FCITX_ASSERT(std::any_of(bdTabs.begin(), bdTabs.end(),
                             [](const auto &action) { return action.text() == "bai"; }));
    confirmProjected("bai");
    FCITX_ASSERT(syllables().empty());
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    const auto restoredBdProjection = projected();
    FCITX_ASSERT(std::any_of(restoredBdProjection.begin(), restoredBdProjection.end(),
                             [](const auto &action) { return action.text == "bai"; }));
    frontend.resetInputContext();
    // The remaining protocol checks exercise composing text in the editor.
    config.setValueByPath("PreeditMode", "Composing pinyin");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), config);
    frontend.resetInputContext();
    const auto hasCandidate = [&frontend](const std::string &text) {
      const auto all = frontend.getCandidates(0, 256);
      return std::any_of(all.begin(), all.end(), [&text](const auto &candidate) {
        return candidate.text == text;
      });
    };
    exactLetter('n');
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "n");
    sendCompact(static_cast<KeySym>(0x0200e005)); // IO
    FCITX_ASSERT(hasCandidate("你"));
    FCITX_ASSERT(!hasCandidate("比"));
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "ni");
    frontend.keyEvent(Key(FcitxKey_Left, KeyState::Virtual), false, 0);
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    exactLetter('b');
    frontend.keyEvent(Key(FcitxKey_End, KeyState::Virtual), false, 0);
    FCITX_ASSERT(hasCandidate("比"));
    FCITX_ASSERT(!hasCandidate("你"));
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "bi");
    frontend.resetInputContext();
    sendCompact(static_cast<KeySym>(0x0200e010)); // BN
    exactLetter('i');
    FCITX_ASSERT(hasCandidate("比"));
    FCITX_ASSERT(hasCandidate("你"));
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    exactLetter('o');
    FCITX_ASSERT(hasCandidate("波"));
    // Check the pair's readings. Abbreviated pinyin can still match just BN.
    const auto editedSyllables = syllables();
    FCITX_ASSERT(std::ranges::any_of(editedSyllables, [](const auto &action) {
      return action.text() == "bo";
    }));
    FCITX_ASSERT(std::ranges::none_of(editedSyllables, [](const auto &action) {
      return action.text() == "ni";
    }));
    frontend.resetInputContext();
    exactLetter('n');
    sendCompact(static_cast<KeySym>(0x0200e005)); // IO
    exactLetter('h');
    sendCompact(static_cast<KeySym>(0x0200e00e)); // XC
    FCITX_ASSERT(hasCandidate("你好"));
    FCITX_ASSERT(commits == std::vector<std::string>{"你好"});
    frontend.resetInputContext();
    sendCompact(static_cast<KeySym>(0x0200e010)); // BN
    sendCompact(static_cast<KeySym>(0x0200e005)); // IO
    confirm("ni");
    exactLetter('h');
    sendCompact(static_cast<KeySym>(0x0200e00e)); // XC
    FCITX_ASSERT(hasCandidate("你好"));
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString().starts_with("ni "));
    FCITX_ASSERT(commits == std::vector<std::string>{"你好"});
    frontend.resetInputContext();
    // A pending English prefix continues in English when the layout returns
    // to compact and receives the same lowercase directional protocol.
    frontend.keyEvent(Key(FcitxKey_W, KeyState::Virtual), false, 0);
    exactLetter('i');
    exactLetter('l');
    exactLetter('l');
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "Will");
    FCITX_ASSERT(commits == std::vector<std::string>{"你好"});
    frontend.resetInputContext();

    // Popup English may follow a composing-code prefix. Its group metadata
    // describes only the English suffix, not absolute buffer positions.
    // Deleting the popup letter and then its prefix must not erase past that
    // shorter metadata vector or leave the original prefix on screen.
    for (const bool exactPrefix : {false, true}) {
      if (exactPrefix) {
        exactLetter('n');
      } else {
        sendCompact(static_cast<KeySym>(0x0200e010)); // BN
      }
      sendCompact(static_cast<KeySym>(0x0200e005)); // IO
      const char popupLetter = exactPrefix ? 'w' : 'W';
      const auto popupOffset = exactPrefix ? 'w' - 'a' : 26 + 'W' - 'A';
      sendCompact(static_cast<KeySym>(0x0200e400 + popupOffset));
      auto expected = ic->inputPanel().clientPreedit().toString();
      FCITX_ASSERT(expected.size() > 1 && expected.back() == popupLetter);
      while (!expected.empty()) {
        expected.pop_back();
        frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
        FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == expected)
            << "exactPrefix=" << exactPrefix << ": "
            << ic->inputPanel().clientPreedit().toString();
        FCITX_ASSERT(commits == std::vector<std::string>{"你好"});
      }
      frontend.resetInputContext();
    }

    // Every directional letter is editable even when this scheme cannot
    // start a Chinese syllable with it (notably Xiaohe i/u/v).
    for (const auto *profile : {"Xiaohe", "MS", "Ziranma", "ABC", "Ziguang",
                                "Zhongwenzhixing", "PinyinJiajia", "GB Standard"}) {
      config.setValueByPath("ShuangpinProfile", profile);
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), config);
      FCITX_ASSERT(currentConfig().get("ShuangpinProfile")->value() == profile)
          << "Expected " << profile << ", observed "
          << currentConfig().get("ShuangpinProfile")->value();
      frontend.resetInputContext();
      sendCompact(static_cast<KeySym>(0x0200e101));
      for (char letter = 'a'; letter <= 'z'; ++letter) {
        exactLetter(letter);
        FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() ==
                     std::string(1, letter)) << profile << ": " << letter;
        frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
        FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
        FCITX_ASSERT(commits == std::vector<std::string>{"你好"});
        frontend.resetInputContext();
      }
    }
    config.setValueByPath("ShuangpinProfile", "Xiaohe");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), config);
    frontend.resetInputContext();

    std::vector<KeySym> compactProtocol;
    for (int index = 0; index < 52; ++index) {
      compactProtocol.push_back(static_cast<KeySym>(0x0200e400 + index));
    }
    for (int index = 0; index < 26; ++index) {
      compactProtocol.push_back(static_cast<KeySym>(0x0200e500 + index));
    }
    for (int index = 0; index < 18; ++index) {
      compactProtocol.push_back(static_cast<KeySym>(0x0200e000 + index));
    }
    for (uint32_t sym : {0x0200e100, 0x0200e101, 0x0200e200,
                         0x0200e201, 0x0200e202}) {
      compactProtocol.push_back(static_cast<KeySym>(sym));
    }
    for (int index = 0; index < 27; ++index) {
      compactProtocol.push_back(static_cast<KeySym>(0x0200e210 + index));
      compactProtocol.push_back(static_cast<KeySym>(0x0200e300 + index));
    }
    // A physical, modified, or release-only protocol event cannot type or
    // open a configuration transaction, and cannot reach application code.
    for (const auto sym : compactProtocol) {
      frontend.keyEvent(Key(sym), false, 0);
      frontend.keyEvent(Key(sym, KeyStates(KeyState::Virtual) | KeyState::Ctrl),
                        false, 0);
      frontend.keyEvent(Key(sym, KeyState::Virtual), true, 0);
    }
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    FCITX_ASSERT(commits == std::vector<std::string>{"你好"});
    FCITX_ASSERT(forwardedKeys == 0);

    // Send the new transaction through the real Android frontend. WQ keeps
    // its configured character order, while all profile syllables still decode.
    const std::vector<std::string> groups = {
        "e", "wq", "rt", "y", "u", "io", "p", "a", "sd", "fg", "h", "jk",
        "l;", "z", "xc", "v", "bn", "m"};
    const auto configureGroups = [&sendCompact](
                                      const std::vector<std::string> &layout) {
      sendCompact(static_cast<KeySym>(0x0200e200));
      for (const auto &letters : layout) {
        for (const char letter : letters) {
          sendCompact(static_cast<KeySym>(0x0200e210 +
                                            (letter == ';' ? 26 : letter - 'a')));
        }
        sendCompact(static_cast<KeySym>(0x0200e201));
      }
      sendCompact(static_cast<KeySym>(0x0200e202));
      sendCompact(static_cast<KeySym>(0x0200e101));
    };
    configureGroups(groups);
    for (const char representative : std::string("bihx")) {
      sendCompact(static_cast<KeySym>(0x0200e300 + representative - 'a'));
    }
    const auto customCandidates = frontend.getCandidates(0, 128);
    const auto customNihao = std::find_if(
        customCandidates.begin(), customCandidates.end(),
        [](const CandidateEntity &candidate) { return candidate.text == "你好"; });
    FCITX_ASSERT(customNihao != customCandidates.end());
    FCITX_ASSERT(frontend.selectCandidate(
        static_cast<int>(std::distance(customCandidates.begin(), customNihao))));
    sendCompact(static_cast<KeySym>(0x0200e300 + ('w' - 'a')));
    frontend.keyEvent(Key(FcitxKey_Return, KeyState::Virtual), false, 0);
    std::vector<std::string> expectedCommits = {"你好", "你好", "w"};
    FCITX_ASSERT(commits == expectedCommits);
    FCITX_ASSERT(forwardedKeys == 0);

    // Layout notifications can arrive while an addon owns the key pipeline.
    // The next grouped input must use the requested layout after it exits.
    sendCompact(static_cast<KeySym>(0x0200e100));
    config.setValueByPath("QuickPhraseKey", "Control+semicolon");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), config);
    frontend.keyEvent(
        Key(FcitxKey_semicolon, KeyStates(KeyState::Ctrl) | KeyState::Virtual),
        false, 0);
    frontend.keyEvent(Key(FcitxKey_x, KeyState::Virtual), false, 0);
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "x");
    const std::vector<std::string> factoryGroups = {
        "q", "we", "rt", "y", "u", "io", "p", "a", "sd", "fg", "h", "jk",
        "l;", "z", "xc", "v", "bn", "m"};
    configureGroups(factoryGroups);
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "x");
    frontend.keyEvent(Key(FcitxKey_Return, KeyState::Virtual), false, 0);
    expectedCommits.push_back("x");
    FCITX_ASSERT(commits == expectedCommits);
    sendCompact(static_cast<KeySym>(0x0200e300 + ('w' - 'a')));
    frontend.keyEvent(Key(FcitxKey_Return, KeyState::Virtual), false, 0);
    expectedCommits.push_back("w");
    FCITX_ASSERT(commits == expectedCommits) << commits;

    // With QuickPhrase owning the key pipeline, taps type the first letter,
    // and swipes and popup choices can enter the second letter of a group.
    const auto quickPhrase = [&frontend]() {
      frontend.keyEvent(
          Key(FcitxKey_semicolon, KeyStates(KeyState::Ctrl) | KeyState::Virtual),
          false, 0);
    };
    sendCompact(static_cast<KeySym>(0x0200e101));
    quickPhrase();
    sendCompact(static_cast<KeySym>(0x0200e300 + 'r' - 'a'));
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "r");
    configureGroups(factoryGroups);
    for (const auto sym : compactProtocol) {
      frontend.keyEvent(Key(sym), false, 0);
      frontend.keyEvent(Key(sym, KeyStates(KeyState::Virtual) | KeyState::Ctrl),
                        false, 0);
      frontend.keyEvent(Key(sym, KeyState::Virtual), true, 0);
    }
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "r");
    sendCompact(static_cast<KeySym>(0x0200e001)); // WE
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "rw");
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    exactLetter('e');
    sendCompact(static_cast<KeySym>(0x0200e400 + 'c' - 'a'));
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "rec");
    const auto quickCandidates = frontend.getCandidates(0, 128);
    const auto record = std::find_if(quickCandidates.begin(), quickCandidates.end(),
        [](const CandidateEntity &candidate) { return candidate.text == "●REC"; });
    FCITX_ASSERT(record != quickCandidates.end());
    FCITX_ASSERT(frontend.selectCandidate(
        static_cast<int>(std::distance(quickCandidates.begin(), record))));
    expectedCommits.push_back("●REC");
    FCITX_ASSERT(commits == expectedCommits);
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    quickPhrase();
    sendCompact(static_cast<KeySym>(0x0200e400 + 26 + 'E' - 'A'));
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "E");
    frontend.keyEvent(Key(FcitxKey_Escape, KeyState::Virtual), false, 0);
    typeNiHao();
    const auto resumed = frontend.getCandidates(0, 128);
    FCITX_ASSERT(std::any_of(resumed.begin(), resumed.end(),
        [](const CandidateEntity &candidate) { return candidate.text == "你好"; }));
    frontend.resetInputContext();
    FCITX_ASSERT(commits == expectedCommits);
    FCITX_ASSERT(forwardedKeys == 0);

    const auto rankQuick = [&frontend](const std::string &word) {
      const auto list = frontend.getCandidates(0, 512);
      const auto found = std::find_if(list.begin(), list.end(),
          [&](const auto &candidate) { return candidate.text == word; });
      return found == list.end() ? -1 : static_cast<int>(found - list.begin());
    };
    auto tap = [&sendCompact](char ch) {
      sendCompact(static_cast<KeySym>(0x0200e300 + ch - 'a'));
    };
    std::vector<std::string> branchExpected;
    for (const std::string_view code : {"wi", "wo", "ei"}) {
      quickPhrase();
      for (char ch : code) exactLetter(ch);
      const auto branch = frontend.getCandidates(0, 512);
      FCITX_ASSERT(std::any_of(branch.begin(), branch.end(), [&](const auto &item) {
        return item.text.starts_with(code);
      }));
      for (const auto &item : branch) {
        if (std::find(branchExpected.begin(), branchExpected.end(), item.text) ==
            branchExpected.end()) {
          branchExpected.push_back(item.text);
        }
      }
      frontend.keyEvent(Key(FcitxKey_Escape, KeyState::Virtual), false, 0);
    }
    // eo changes two positions: its dictionary hit follows ei, but it
    // must not trigger another English spell lookup.
    branchExpected.push_back("右右探针");
    quickPhrase();
    tap('w');
    tap('i');
    const auto orderedBranches = frontend.getCandidates(0, 512);
    std::vector<std::string> actualBranches;
    for (const auto &item : orderedBranches) actualBranches.push_back(item.text);
    FCITX_ASSERT(actualBranches == branchExpected)
        << actualBranches << " expected " << branchExpected;
    FCITX_ASSERT(frontend.selectCandidate(rankQuick("右左探针")));
    expectedCommits.push_back("右左探针");
    FCITX_ASSERT(commits == expectedCommits);
    // A short dictionary entry ("wo") cannot supply "wor" completions.
    // The single-substitution branch must survive that prefix miss for spell.
    quickPhrase();
    tap('w');
    tap('i');
    exactLetter('r');
    const auto spellOnly = frontend.getCandidates(0, 512);
    FCITX_ASSERT(std::any_of(spellOnly.begin(), spellOnly.end(), [](const auto &item) {
      return item.text.starts_with("wor");
    }));
    frontend.keyEvent(Key(FcitxKey_Escape, KeyState::Virtual), false, 0);
    // URL punctuation suppresses every spell branch, only for this refresh.
    quickPhrase();
    tap('w');
    tap('i');
    for (const char ch : std::string_view(".@/+%")) {
      auto *qp = instance.addonManager().addon("quickphrase");
      FCITX_ASSERT(qp->call<IQuickPhrase::typeInput>(ic, std::string(1, ch), false));
      FCITX_ASSERT(frontend.getCandidates(0, 512).empty());
      frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
      const auto restored = frontend.getCandidates(0, 512);
      FCITX_ASSERT(std::equal(restored.begin(), restored.end(), branchExpected.begin(),
          branchExpected.end(), [](const auto &item, const auto &text) { return item.text == text; }));
    }
    frontend.keyEvent(Key(FcitxKey_Escape, KeyState::Virtual), false, 0);
    quickPhrase();
    tap('a');
    exactLetter('r');
    const auto primary = frontend.getCandidates(0, 512);
    FCITX_ASSERT(std::any_of(primary.begin(), primary.end(), [](const auto &item) {
      return item.text.starts_with("ar");
    }));
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    tap('r');
    const auto combined = frontend.getCandidates(0, 512);
    FCITX_ASSERT(rankQuick("英文后置") >= static_cast<int>(primary.size()));
    FCITX_ASSERT(std::equal(primary.begin(), primary.end(), combined.begin(),
        [](const auto &a, const auto &b) { return a.text == b.text; }));
    FCITX_ASSERT(frontend.selectCandidate(rankQuick("英文后置")));
    expectedCommits.push_back("英文后置");
    FCITX_ASSERT(commits == expectedCommits);
    {
      auto *qp = instance.addonManager().addon("quickphrase");
      bool ranAlternative = false;
      auto provider = qp->call<IQuickPhrase::addProvider>(
          [&](InputContext *, const std::string &input,
              const QuickPhraseAddCandidateCallback &add) {
            if (input == "qe") {
              ranAlternative = true;
              add("不得执行", "不得执行", QuickPhraseAction::AutoCommit);
            }
            if (input != "qw") return true;
            add("主串回调", "主串回调", QuickPhraseAction::Commit);
            return false;
          });
      quickPhrase();
      tap('q');
      tap('w');
      FCITX_ASSERT(!ranAlternative && rankQuick("主串回调") == 0);
      FCITX_ASSERT(rankQuick("左词") < 0 && rankQuick("右词") > 0);
      tap('r');
      FCITX_ASSERT(frontend.selectCandidate(rankQuick("连续右词")));
      expectedCommits.push_back("连续右词");
      FCITX_ASSERT(commits == expectedCommits);
    }
    quickPhrase();
    tap('q');
    tap('w');
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "qw");
    FCITX_ASSERT(!ic->inputPanel().auxUp().empty());
    FCITX_ASSERT(rankQuick("左词") >= 0);
    FCITX_ASSERT(rankQuick("右词") > rankQuick("左词"));
    frontend.keyEvent(Key(FcitxKey_Left, KeyState::Virtual), false, 0);
    auto *quickAddon = instance.addonManager().addon("quickphrase");
    FCITX_ASSERT(quickAddon->call<IQuickPhrase::typeInput>(ic, "。🙂", false));
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "q。🙂w");
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    frontend.keyEvent(Key(FcitxKey_Left, KeyState::Virtual), false, 0);
    frontend.keyEvent(Key(FcitxKey_Delete, KeyState::Virtual), false, 0);
    FCITX_ASSERT(rankQuick("右词") > rankQuick("左词"));
    frontend.keyEvent(Key(FcitxKey_End, KeyState::Virtual), false, 0);
    const auto both = frontend.getCandidates(0, 512);
    FCITX_ASSERT(std::count_if(both.begin(), both.end(), [](const auto &item) {
      return item.text == "共用";
    }) == 1);
    tap('r');
    FCITX_ASSERT(rankQuick("连续右词") >= 0 && rankQuick("左词") < 0);
    frontend.keyEvent(Key(FcitxKey_exclam, KeyState::Virtual), false, 0);
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "qwr!");
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    FCITX_ASSERT(rankQuick("带符号") >= 0);
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    FCITX_ASSERT(rankQuick("右词") > rankQuick("左词"));
    FCITX_ASSERT(frontend.selectCandidate(rankQuick("右词")));
    expectedCommits.push_back("右词");
    FCITX_ASSERT(commits == expectedCommits);
    FCITX_ASSERT(ic->inputPanel().empty());
    quickPhrase();
    tap('q');
    exactLetter('w');
    FCITX_ASSERT(rankQuick("左词") >= 0 && rankQuick("右词") < 0);
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Virtual), false, 0);
    sendCompact(static_cast<KeySym>(0x0200e400 + 'e' - 'a'));
    FCITX_ASSERT(rankQuick("右词") >= 0 && rankQuick("左词") < 0);
    frontend.keyEvent(Key(FcitxKey_Escape, KeyState::Virtual), false, 0);
    quickPhrase();
    tap('q');
    for (int i = 0; i < 27; ++i) tap('w');
    FCITX_ASSERT(rankQuick("长串右词") >= 0);
    for (int i = 0; i < 5; ++i) tap('w');
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "q" + std::string(29, 'w'));
    FCITX_ASSERT(quickAddon->call<IQuickPhrase::typeInput>(ic, "!", false));
    FCITX_ASSERT(ic->inputPanel().preedit().toString() == "q" + std::string(29, 'w'));
    frontend.keyEvent(Key(FcitxKey_Escape, KeyState::Virtual), false, 0);
    FCITX_ASSERT(!quickAddon->call<IQuickPhrase::typeInput>(ic, "!", false));
    FCITX_ASSERT(ic->inputPanel().empty() && commits == expectedCommits);

    // A queued layout update must not send compact keys to a different IM.
    for (const std::string ime : {"pinyin", "keyboard-us"}) {
      instance.setCurrentInputMethod(ic, ime, true);
      FCITX_ASSERT(instance.inputMethodEntry(ic)->uniqueName() == ime);
      for (const auto sym : compactProtocol) sendCompact(sym);
      FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    }
    FCITX_ASSERT(commits == expectedCommits);
    FCITX_ASSERT(forwardedKeys == 0);

    // Android's highlight is local. Synchronize its exact candidate before
    // Return without using navigation bindings, selecting text, or learning.
    instance.setCurrentInputMethod(ic, "shuangpin", true);
    config.setValueByPath("NextCandidate/0", "Control+n");
    config.setValueByPath("PrevCandidate/0", "Control+p");
    for (const bool fullPinyin : {false, true}) {
      config.setValueByPath("PinyinInPreedit", fullPinyin ? "True" : "False");
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), config);
      for (const int pagingMode : {0, 1}) {
        frontend.resetInputContext();
        frontend.setCandidatePagingMode(pagingMode);
        sendCompact(static_cast<KeySym>(0x0200e101));
        typeNiHao();
        const auto all = frontend.getCandidates(0, 256);
        const auto bihua = std::find_if(all.begin(), all.end(), [](const auto &candidate) {
          return candidate.text == "壁画";
        });
        FCITX_ASSERT(bihua != all.end());
        const int absoluteIndex = static_cast<int>(std::distance(all.begin(), bihua));
        FCITX_ASSERT(absoluteIndex > 0);
        const auto list = ic->inputPanel().candidateList();
        const int pageBefore = list->toPageable()->currentPage();
        int cursorIndex = absoluteIndex;
        if (pagingMode) {
          // The page can omit or promote candidates while retaining their
          // absolute indices in the bulk list.
          const auto *target = &list->toBulk()->candidateFromAll(absoluteIndex);
          int visibleIndex = -1;
          for (int page = 0;
               page < list->toPageable()->totalPages() && visibleIndex < 0;
               ++page) {
            list->toPageable()->setPage(page);
            for (int index = 0; index < list->size(); ++index) {
              if (&list->candidate(index) == target) {
                visibleIndex = index;
                break;
              }
            }
          }
          FCITX_ASSERT(visibleIndex >= 0);
          if (!frontend.getCandidateViewportSnapshot(1).foldingEnabled) {
            cursorIndex = visibleIndex;
          }
        }
        FCITX_ASSERT(!frontend.setCandidateCursor(-1));
        FCITX_ASSERT(!frontend.setCandidateCursor(100000));
        FCITX_ASSERT(frontend.call<IAndroidFrontend::setCandidateCursor>(cursorIndex));
        FCITX_ASSERT(list->toBulkCursor()->globalCursorIndex() == absoluteIndex);
        if (!pagingMode) FCITX_ASSERT(list->toPageable()->currentPage() == pageBefore);
        FCITX_ASSERT(commits == expectedCommits);
        frontend.keyEvent(Key(FcitxKey_Return, KeyState::Virtual), false, 0);
        expectedCommits.push_back(fullPinyin ? "bihua" : "bihx");
        FCITX_ASSERT(commits == expectedCommits) << commits;
        FCITX_ASSERT(!frontend.setCandidateCursor(0));
      }
    }
    // Raw Return must restore exact letters even when no complete pair
    // can be decoded; internal projection aliases must never be committed.
    for (const auto &text : {std::string("ni"), std::string("wp")}) {
      frontend.resetInputContext();
      sendCompact(static_cast<KeySym>(0x0200e101));
      for (char letter : text) exactLetter(letter);
      FCITX_ASSERT(commits == expectedCommits);
      frontend.keyEvent(Key(FcitxKey_Return, KeyState::Virtual), false, 0);
      expectedCommits.push_back(text);
      FCITX_ASSERT(commits == expectedCommits) << commits;
    }
    config.setValueByPath("PinyinInPreedit", "False");
    for (const auto *profile : {"Xiaohe", "MS", "Ziranma", "ABC", "Ziguang",
                                "Zhongwenzhixing", "PinyinJiajia", "GB Standard"}) {
      config.setValueByPath("ShuangpinProfile", profile);
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), config);
      frontend.resetInputContext();
      sendCompact(static_cast<KeySym>(0x0200e101));
      for (char letter = 'a'; letter <= 'z'; ++letter) {
        exactLetter(letter);
        FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() ==
                     std::string(1, letter)) << profile << ": " << letter;
        FCITX_ASSERT(commits == expectedCommits);
        frontend.keyEvent(Key(FcitxKey_Return, KeyState::Virtual), false, 0);
        expectedCommits.emplace_back(1, letter);
        FCITX_ASSERT(commits == expectedCommits) << profile << ": " << letter;
        FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
      }
    }

    // Normal punctuation symbols share their Unicode values with the exact
    // projection aliases for k and m. In compact mode they must still reach
    // punctuation handling, rather than becoming another preedit letter.
    config.setValueByPath("ShuangpinProfile", "Xiaohe");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), config);
    frontend.resetInputContext();
    const auto commitSuffix = [&commits](size_t first) {
      std::string result;
      for (size_t index = first; index < commits.size(); ++index) {
        result += commits[index];
      }
      return result;
    };
    const auto sendPunctuation =
        [&frontend, ic, &sendCompact, &commits, &forwardedKeys,
         &lastForwardedKey](KeySym sym) {
      frontend.resetInputContext();
      sendCompact(static_cast<KeySym>(0x0200e101));
      const auto firstCommit = commits.size();
      const auto firstForwarded = forwardedKeys;
      frontend.keyEvent(Key(sym, KeyState::Virtual), false, 0);
      FCITX_ASSERT(ic->inputPanel().clientPreedit().empty())
          << ic->inputPanel().clientPreedit().toString();
      FCITX_ASSERT(commits.size() == firstCommit);
      FCITX_ASSERT(forwardedKeys == firstForwarded + 1);
      FCITX_ASSERT(lastForwardedKey == sym) << lastForwardedKey;
    };
    sendPunctuation(FcitxKey_comma);
    sendPunctuation(FcitxKey_period);

    const auto typeGrouped = [&sendCompact](const std::string &input) {
      constexpr std::array<std::string_view, 18> groups = {
          "q",  "we", "rt", "y", "u", "io", "p", "a",
          "sd", "fg", "h",  "jk", "l;", "z", "xc", "v",
          "bn", "m"};
      for (const char letter : input) {
        const auto group = std::find_if(
            groups.begin(), groups.end(), [letter](std::string_view letters) {
              return letters.find(letter) != letters.npos;
            });
        FCITX_ASSERT(group != groups.end());
        sendCompact(static_cast<KeySym>(
            0x0200e000 + std::distance(groups.begin(), group)));
      }
    };
    const auto assertCompositionPunctuation =
        [&frontend, ic, &sendCompact, &typeGrouped, &exactLetter, &commits,
         &commitSuffix, &forwardedKeys, &lastForwardedKey](
            const std::string &input, bool grouped, KeySym punctuation) {
          frontend.resetInputContext();
          sendCompact(static_cast<KeySym>(0x0200e101));
          if (grouped) {
            typeGrouped(input);
          } else {
            for (const char letter : input) exactLetter(letter);
          }
          FCITX_ASSERT(!ic->inputPanel().clientPreedit().empty());
          const auto candidates = frontend.getCandidates(0, 256);
          FCITX_ASSERT(!candidates.empty());
          const auto selected = candidates.front().text;
          const auto first = commits.size();
          const auto firstForwarded = forwardedKeys;
          frontend.keyEvent(Key(punctuation, KeyState::Virtual), false, 0);
          FCITX_ASSERT(ic->inputPanel().clientPreedit().empty())
              << ic->inputPanel().clientPreedit().toString();
          FCITX_ASSERT(commitSuffix(first) == selected) << commitSuffix(first);
          FCITX_ASSERT(forwardedKeys == firstForwarded + 1);
          FCITX_ASSERT(lastForwardedKey == punctuation) << lastForwardedKey;
        };
    // The first case exercises grouped input. The exact ke/ma codes contain
    // the letters whose private projection aliases are comma and period.
    assertCompositionPunctuation("ni", true, FcitxKey_comma);
    assertCompositionPunctuation("ke", false, FcitxKey_comma);
    assertCompositionPunctuation("ma", false, FcitxKey_period);
    FCITX_ASSERT(forwardedKeys == 5);

    // Learn only after the checks that require a fresh history and commit log.
    sendCompact(static_cast<KeySym>(0x0200e100));
    instance.setCurrentInputMethod(ic, "pinyin", true);
    RawConfig preview;
    preview.setValueByPath("PreeditMode", "Commit preview");
    preview.setValueByPath("SwitchInputMethodBehavior", "Commit default selection");
    preview.setValueByPath("KeepCurrentContext", "True");
    preview.setValueByPath("Prediction", "False");
    const auto checkDefault = [&](std::string_view code, std::string_view first,
                                  bool moveInside = false) {
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), preview);
      typeKeys(code);
      const auto list = ic->inputPanel().candidateList();
      FCITX_ASSERT(list && list->size() && list->candidate(0).text().toString() == first)
          << code << first;
      if (moveInside) {
        // At zu|an the displayed candidates cover only the first segment.
        for (int i = 0; i < 2; ++i) {
          frontend.keyEvent(Key(FcitxKey_Left, KeyState::Virtual), false, 0);
        }
        FCITX_ASSERT(rankOf(first) == -1) << code << first;
      }
      FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == first)
          << code << ic->inputPanel().clientPreedit().toString();
      const auto before = commits.size();
      instance.setCurrentInputMethod(ic, "keyboard-us", true);
      FCITX_ASSERT(commits.size() == before + 1 && commits.back() == first)
          << code << commits.back();
      instance.setCurrentInputMethod(ic, "pinyin", true);
    };
    checkDefault("cen", "岑");
    checkDefault("zhai", "宅");
    checkDefault("zuan", "钻");
    checkDefault("zuan", "钻", true);
    const auto chooseRare = [&](std::string_view keys, std::string_view word,
                                bool deferred = true) {
      typeKeys(keys);
      const auto words = frontend.getCandidates(0, 512);
      const auto match = std::find_if(words.begin(), words.end(), [&](const auto &item) {
        return item.text == word && item.isDeferredFallback == deferred;
      });
      FCITX_ASSERT(match != words.end()) << keys << word;
      const auto before = commits.size();
      FCITX_ASSERT(frontend.selectCandidate(static_cast<int>(match - words.begin())));
      FCITX_ASSERT(commits.size() == before + 1 && commits.back() == word);
    };
    const auto checkFirstPage = [&](std::string_view keys, std::string_view word) {
      typeKeys(keys);
      const auto list = ic->inputPanel().candidateList();
      FCITX_ASSERT(list && list->size() > 0);
      bool found = false;
      for (int i = 0; i < std::min(5, list->size()); ++i) {
        const auto &item = list->candidate(i);
        if (item.text().toString() == word) {
          FCITX_ASSERT(!item.isDeferredFallback());
          found = true;
          break;
        }
      }
      FCITX_ASSERT(found) << keys << word;
      frontend.resetInputContext();
    };
    chooseRare("zuan", "赚");
    checkDefault("zuan", "赚", true);
    typeKeys("zuan");
    FCITX_ASSERT(rankOf("赚") == 0);
    frontend.triggerCandidateAction(0, 0, 1);
    frontend.resetInputContext();
    checkDefault("zuan", "钻", true);
    chooseRare("cen", "参", false);
    checkDefault("cen", "参");
    checkFirstPage("cen", "参");
    // Learning 参 can promote segmented alternatives such as 参次.
    checkFirstPage("cen'ci", "参差");
    checkCommonReading("cen'ci'bu'qi", "参差不齐");
    typeKeys("cen");
    FCITX_ASSERT(rankOf("参") == 0);
    frontend.triggerCandidateAction(0, 0, 1);
    frontend.resetInputContext();
    checkDefault("cen", "岑");
    typeKeys("cen");
    FCITX_ASSERT(rankOf("参") == 3);
    frontend.resetInputContext();
    // A low dictionary score alone can bury an explicitly selected reading.
    chooseRare("ba", "伯");
    // Two deliberate commits in one retained context must stay independent.
    chooseRare("ze", "侧");
    chooseRare("zhai", "侧");
    typeKeys("zhai");
    const auto zhaiIndex = rankOf("侧");
    FCITX_ASSERT(zhaiIndex >= 0);
    frontend.triggerCandidateAction(zhaiIndex, 0, 1);
    frontend.resetInputContext();
    checkDefault("zhai", "宅");
    checkFirstPage("ze", "侧");
    checkFirstPage("ba", "伯");
    checkCommonReading("baba", "爸爸");
    chooseRare("bi", "佛");
    checkFirstPage("bi", "佛");
    chooseRare("bi", "拂");
    checkFirstPage("bi", "拂");
    instance.setCurrentInputMethod(ic, "shuangpin", true);
    preview.setValueByPath("ShuangpinProfile", "Xiaohe");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), preview);
    typeKeys("cf");
    const auto active = ic->inputPanel().candidateList();
    FCITX_ASSERT(active && active->size() && !active->candidate(0).isDeferredFallback());
    const auto expected = active->candidate(0).text().toString();
    FCITX_ASSERT(expected != "参");
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == expected);
    const auto beforeSwitch = commits.size();
    sendCompact(static_cast<KeySym>(0x0200e101));
    FCITX_ASSERT(commits.size() == beforeSwitch + 1 && commits.back() == expected)
        << commits.back() << expected;
    instance.setCurrentInputMethod(ic, "keyboard-us", true);

    // Ordinary application input still reaches the frontend callback.
    frontend.keyEvent(Key(FcitxKey_x, KeyState::Virtual), false, 0);
    FCITX_ASSERT(forwardedKeys == 6);
    FCITX_ASSERT(lastForwardedKey == FcitxKey_x);
    delete ic;
    instance.exit();
  });
  instance.exec();
  std::filesystem::remove_all(root);
  return 0;
}
