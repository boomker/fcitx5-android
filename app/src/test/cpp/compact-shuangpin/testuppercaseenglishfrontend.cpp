/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
#include <algorithm>
#include <chrono>
#include <cctype>
#include <filesystem>
#include <fstream>
#include <fcitx-utils/environ.h>
#include <fcitx-utils/standardpaths.h>
#include <fcitx-utils/utf8.h>
#include <fcitx/inputmethodgroup.h>
#include <fcitx/inputmethodmanager.h>
#include <getopt.h>
#include <iterator>
#include <string>
#include <string_view>
#include <tuple>
#include <utility>
#include <vector>

#include "../../../main/cpp/androidfrontend/androidfrontend.cpp"

static void runTest(bool reload) {
  using namespace fcitx;
  char arg0[] = "testuppercaseenglishfrontend";
  char arg1[] = "--disable=all";
  char arg2[] =
      "--enable=pinyin,pinyinhelper,punctuation,spell,quickphrase,testim";
  char *argv[] = {arg0, arg1, arg2};
  Instance instance(FCITX_ARRAY_SIZE(argv), argv);
  instance.addonManager().registerDefaultLoader(nullptr);
  instance.eventDispatcher().schedule([&instance, reload]() {
    FCITX_ASSERT(instance.addonManager().addon("pinyin", true));
    auto group = instance.inputMethodManager().currentGroup();
    group.inputMethodList().clear();
    for (const auto *name : {"keyboard-us", "pinyin", "shuangpin"}) {
      group.inputMethodList().push_back(InputMethodGroupItem(name));
    }
    group.setDefaultInputMethod("");
    instance.inputMethodManager().setGroup(std::move(group));
    AndroidFrontend frontend(&instance);
    std::vector<std::string> commits;
    std::vector<KeySym> forwarded;
    int candidateNotifications = 0;
    frontend.setCandidateListCallback(
        [&candidateNotifications](const auto &, int) {
          ++candidateNotifications;
        });
    frontend.setKeyEventCallback(
        [&forwarded](int sym, uint32_t, uint32_t, bool release, int) {
          if (!release)
            forwarded.push_back(static_cast<KeySym>(sym));
        });
    frontend.setCommitStringCallback(
        [&commits](const std::string &text, int, bool) {
          commits.push_back(text);
        });
    frontend.activateInputContext(26, "uppercase-english-host-test");
    auto *ic = frontend.activeInputContext();
    FCITX_ASSERT(ic);
    ic->setCapabilityFlags(CapabilityFlags(CapabilityFlag::Preedit) |
                           CapabilityFlag::Sensitive);
    frontend.focusInputContext(true);
    instance.setCurrentInputMethod(ic, "shuangpin", true);
    frontend.setCandidatePagingMode(0);
    const auto press = [&frontend](KeySym sym) {
      frontend.keyEvent(Key(sym, KeyState::Virtual), false, 0);
      frontend.keyEvent(Key(sym, KeyState::Virtual), true, 0);
    };
    const auto type = [&press](const std::string &text) {
      for (const auto letter : text)
        press(static_cast<KeySym>(letter));
    };
    const auto typeBwar = [&]() {
      frontend.resetInputContext();
      press(static_cast<KeySym>(0x0200e101));
      for (const char key : std::string_view("bwar"))
        press(static_cast<KeySym>(0x0200e300 + key - 'a'));
    };
    const auto assertMixedHomepageEnglish = [&](const std::string &expected) {
      const auto list = ic->inputPanel().candidateList();
      FCITX_ASSERT(list && list->size() > 1);
      std::vector<std::string> english;
      for (int i = 0; i < list->size(); ++i) {
        const auto word = list->candidate(i).text().toString();
        if (!word.empty() && std::ranges::all_of(word, [](unsigned char c) {
              return std::isalpha(c);
            })) {
          english.push_back(word);
        }
      }
      FCITX_ASSERT(english == std::vector<std::string>{expected})
          << "Expected " << expected << ", observed " << english;
    };
    // Save an exact-swipe pin in one engine and remove it after a real
    // restart. The ordinary phrase editor must never see the protocol bytes.
    const auto checkExactPin = [&] {
      frontend.resetInputContext();
      instance.setCurrentInputMethod(ic, "shuangpin", true);
      RawConfig config;
      config.setValueByPath("ShuangpinProfile", "Xiaohe");
      config.setValueByPath("Prediction", "False");
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), config);
      press(static_cast<KeySym>(0x0200e101));
      for (char letter : std::string_view("ni"))
        press(static_cast<KeySym>(0x0200e500 + letter - 'a'));
      const auto words = frontend.getCandidates(0, 512);
      const auto found = std::ranges::find(words, "泥", &CandidateEntity::text);
      FCITX_ASSERT(found != words.end());
      FCITX_ASSERT((found == words.begin()) == reload);
      const auto actions = frontend.getCandidateActions(found->nativeIndex);
      const int actionId = reload ? 2 : 1;
      FCITX_ASSERT(std::ranges::any_of(actions, [actionId](const auto &action) {
        return action.id == actionId;
      }));
      frontend.triggerCandidateAction(found->nativeIndex, actionId, -1);
      const auto updated = frontend.getCandidates(0, 1);
      FCITX_ASSERT(!updated.empty() && (updated.front().text == "泥") != reload);
      frontend.resetInputContext();
    };
    // The ordinary 26-key path uses the same candidate action IDs while
    // persisting in a separate file from compact-pins and customphrase.
    const auto checkOrdinaryPin = [&] {
      frontend.resetInputContext();
      instance.setCurrentInputMethod(ic, "shuangpin", true);
      RawConfig config;
      config.setValueByPath("ShuangpinProfile", "Xiaohe");
      config.setValueByPath("Prediction", "False");
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), config);
      press(static_cast<KeySym>(0x0200e100));
      type("ni");
      const auto words = frontend.getCandidates(0, 512);
      const auto found = std::ranges::find(words, "泥", &CandidateEntity::text);
      FCITX_ASSERT(found != words.end());
      FCITX_ASSERT((found == words.begin()) == reload);
      const auto actions = frontend.getCandidateActions(found->nativeIndex);
      const int actionId = reload ? 2 : 1;
      FCITX_ASSERT(std::ranges::any_of(actions, [actionId](const auto &action) {
        return action.id == actionId;
      }));
      if (reload) {
        FCITX_ASSERT(std::ranges::any_of(
            actions, [](const auto &action) {
              return action.id == 2 && action.icon == "unpin-candidate";
            }));
      }
      frontend.triggerCandidateAction(found->nativeIndex, actionId, -1);
      const auto updated = frontend.getCandidates(0, 1);
      FCITX_ASSERT(!updated.empty() && (updated.front().text == "泥") != reload);
      frontend.resetInputContext();
    };
    const auto checkImportedPins = [&] {
      frontend.resetInputContext();
      instance.setCurrentInputMethod(ic, "pinyin", true);
      const auto compose = [&](const std::string &code) {
        frontend.resetInputContext();
        type(code);
        const auto words = frontend.getCandidates(0, 512);
        FCITX_ASSERT(!words.empty());
        return words;
      };
      const auto action = [&](const std::string &word, int id, bool trigger = false) {
        const auto words = frontend.getCandidates(0, 512);
        const auto found = std::ranges::find(words, word, &CandidateEntity::text);
        FCITX_ASSERT(found != words.end()) << word;
        const auto actions = frontend.getCandidateActions(found->nativeIndex);
        const auto match = std::ranges::find_if(actions, [id](const auto &item) {
          return item.id == id && item.icon == (id == 1 ? "pin-candidate" : "unpin-candidate");
        });
        if (trigger) {
          FCITX_ASSERT(match != actions.end()) << word << " action " << id;
          frontend.triggerCandidateAction(found->nativeIndex, id, -1);
        }
        return match != actions.end();
      };
      const auto checkHidden = [&] {
        const auto words = compose("ma");
        FCITX_ASSERT(std::ranges::none_of(words, [](const auto &item) {
          return item.text == "用户短语" || item.text == "已禁用";
        }));
        FCITX_ASSERT(action("码", 1) && !action("码", 2));
        FCITX_ASSERT(action("保留短语", 1) && action("保留短语", 2));
      };
      const auto userPhrases = StandardPaths::global().userDirectory(
                                   StandardPathsType::PkgData) /
                               "pinyin/customphrase";
      auto *pinyin = instance.addonManager().addon("pinyin");
      if (!reload) {
        FCITX_ASSERT(compose("ma").front().text == "码");
        action("码", 2, true);
        FCITX_ASSERT(action("码", 1) && !action("码", 2));
        action("码", 1, true);
        FCITX_ASSERT(frontend.getCandidates(0, 1).front().text == "码");
        // Re-pin the dynamic source itself. Disabling it in settings must
        // leave only the unpinned natural candidate, even before a save.
        std::filesystem::create_directories(userPhrases.parent_path());
        FCITX_ASSERT(!std::filesystem::exists(userPhrases));
        std::ofstream(userPhrases) << "ma,-1=#码\n";
        pinyin->setSubConfig("customphrase", {});
        compose("ma");
        FCITX_ASSERT(action("码", 1) && !action("码", 2));
        FCITX_ASSERT(std::filesystem::remove(userPhrases));
        pinyin->setSubConfig("customphrase", {});
        FCITX_ASSERT(compose("ma").front().text == "码");
        action("码", 2, true);
        action("用户短语", 1, true);
        FCITX_ASSERT(frontend.getCandidates(0, 1).front().text == "用户短语");
        action("用户短语", 2, true);
      }
      // A later import may name an existing decoder or literal pin. One
      // unpin must clear both contributions, even if the source is dynamic.
      const std::pair<const char *, const char *> duplicates[] = {
          {"ni", "泥"}, {"mi", "米"}, {"orange", "orange"}};
      if (!reload) {
        for (const auto &[code, word] : duplicates) {
          compose(code);
          action(word, 1, true);
          FCITX_ASSERT(frontend.getCandidates(0, 1).front().text == word);
        }
      }
      const std::string imported = "# preserve order and disabled entries\n"
                                   "ni,1=泥\nni,3=其他词组\nni,-1=禁用词组\n"
                                   "mi,1=#米\norange,1=#orange\nba,1=泥\n";
      FCITX_ASSERT(!std::filesystem::exists(userPhrases));
      std::ofstream(userPhrases) << imported;
      pinyin->setSubConfig("customphrase", {});
      for (const auto &[code, word] : duplicates) {
        const auto words = compose(code);
        if (!reload) {
          FCITX_ASSERT(words.front().text == word) << code;
          action(word, 2, true);
        }
        FCITX_ASSERT(action(word, 1) && !action(word, 2)) << code;
        if (std::string_view(code) == "ni") {
          FCITX_ASSERT(action("其他词组", 2));
        }
      }
      FCITX_ASSERT(compose("ba").front().text == "泥" && action("泥", 2));
      if (!reload) {
        pinyin->save();
      }
      {
        std::ifstream input(userPhrases);
        const std::string bytes(std::istreambuf_iterator<char>{input}, {});
        FCITX_ASSERT(bytes == imported);
      }
      FCITX_ASSERT(std::filesystem::remove(userPhrases));
      // The second instance still has pending unpins at reload and exit.
      pinyin->setSubConfig("customphrase", {});
      checkHidden();
      FCITX_ASSERT(compose("ba").front().text == "用户短语");
      frontend.resetInputContext();
      instance.setCurrentInputMethod(ic, "shuangpin", true);
      press(static_cast<KeySym>(0x0200e100));
      FCITX_ASSERT(compose("ma").front().text == "码");
      FCITX_ASSERT(action("用户短语", 2));
      frontend.resetInputContext();
    };
    if (reload) {
      ic->setCapabilityFlags(CapabilityFlags(CapabilityFlag::Preedit));
      typeBwar();
      assertMixedHomepageEnglish("beat");
      checkExactPin();
      checkOrdinaryPin();
      checkImportedPins();
      // The exact-swipe pin is gone. Unpinning a grouped source must now
      // hide only that value even after a popup migrates the composition.
      auto *engine = instance.addonManager().addon("pinyin", true);
      engine->save();
      const auto dir = StandardPaths::global().userDirectory(StandardPathsType::PkgData);
      FCITX_ASSERT(std::filesystem::file_size(dir / "pinyin/compact-pins") == 0);
      press(static_cast<KeySym>(0x0200e101));
      const auto bn = static_cast<KeySym>(0x0200e300 + 'b' - 'a');
      press(bn);
      const auto list = frontend.getCandidates(0, 256);
      const auto source = std::ranges::find(list, "小写首字母", &CandidateEntity::text);
      FCITX_ASSERT(source != list.end());
      frontend.triggerCandidateAction(source->nativeIndex, 2, -1);
      engine->save();
      engine->setSubConfig("customphrase", {});
      frontend.resetInputContext();
      press(bn);
      const auto checkHidden = [&] {
        const auto words = frontend.getCandidates(0, 256);
        FCITX_ASSERT(std::ranges::find(words, "小写首字母", &CandidateEntity::text) == words.end());
        FCITX_ASSERT(std::ranges::find(words, "小写次字母", &CandidateEntity::text) != words.end());
      };
      checkHidden();
      press(static_cast<KeySym>(0x0200e400 + 'x' - 'a'));
      press(FcitxKey_BackSpace);
      checkHidden();
      // A hidden group tap must not suppress a swipe of the same letter,
      // even after inserting and removing a popup letter.
      frontend.resetInputContext();
      press(static_cast<KeySym>(0x0200e500 + 'b' - 'a'));
      const auto checkExact = [&] {
        const auto words = frontend.getCandidates(0, 256);
        FCITX_ASSERT(std::ranges::find(words, "小写首字母", &CandidateEntity::text) != words.end());
        FCITX_ASSERT(std::ranges::find(words, "小写次字母", &CandidateEntity::text) == words.end());
      };
      checkExact();
      press(static_cast<KeySym>(0x0200e400 + 'x' - 'a'));
      press(FcitxKey_BackSpace);
      checkExact();
      frontend.resetInputContext();
      press(static_cast<KeySym>(0x0200e100));
      type("b");
      const auto ordinary = frontend.getCandidates(0, 1);
      FCITX_ASSERT(!ordinary.empty() && ordinary.front().text == "小写首字母");
      delete ic;
      instance.exit();
      return;
    }
    const auto assertEnglish = [&frontend, ic,
                                &commits](const std::string &text) {
      FCITX_ASSERT(commits.empty())
          << "Premature commit while composing " << text;
      FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == text)
          << "Expected " << text << ", observed "
          << ic->inputPanel().clientPreedit().toString();
      const auto candidates = frontend.getCandidates(0, 256);
      FCITX_ASSERT(!candidates.empty()) << "No English candidates for " << text;
      FCITX_ASSERT(candidates.front().text == text);
      for (const auto &candidate : candidates) {
        FCITX_ASSERT(candidate.comment.empty())
            << candidate.text << ": " << candidate.comment;
        FCITX_ASSERT(std::all_of(candidate.text.begin(), candidate.text.end(),
                                 [](unsigned char c) { return c < 128; }))
            << candidate.text;
      }
    };
    for (const bool compact : {false, true}) {
      for (const bool fullPinyin : {false, true}) {
        RawConfig config;
        config.setValueByPath("ShuangpinProfile", "Xiaohe");
        config.setValueByPath("PreeditMode", "Composing pinyin");
        config.setValueByPath("PinyinInPreedit", fullPinyin ? "True" : "False");
        config.setValueByPath("PinyinAnnotation", "Always");
        config.setValueByPath("SpellEnabled", "True");
        config.setValueByPath("Prediction", "False");
        instance.inputMethodEngine(ic)->setConfigForInputMethod(
            *instance.inputMethodEntry(ic), config);
        frontend.resetInputContext();
        press(static_cast<KeySym>(compact ? 0x0200e101 : 0x0200e100));
        for (const auto &[input, expected] :
             {std::pair{"Gqt", false}, std::pair{"Gwt", true},
              std::pair{"Ge", true}}) {
          type(input);
          const auto hints = frontend.getCandidates(0, 256);
          FCITX_ASSERT(std::ranges::any_of(hints, [](const auto &c) {
                         return c.text == "Get";
                       }) == expected) << input;
          frontend.resetInputContext();
        }
        std::string prefix;
        for (const auto letter : std::string("Will")) {
          press(static_cast<KeySym>(letter));
          prefix += letter;
          assertEnglish(prefix);
          FCITX_ASSERT(instance.inputMethodEntry(ic)->uniqueName() ==
                       "shuangpin");
        }
        for (int i = 0; i < 4; ++i)
          press(FcitxKey_BackSpace);
        FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
        if (compact) {
          for (int index : {16, 5, 10, 14})
            press(static_cast<KeySym>(0x0200e000 + index));
        } else {
          type("nihc");
        }
        const auto chinese = frontend.getCandidates(0, 256);
        FCITX_ASSERT(
            std::any_of(chinese.begin(), chinese.end(),
                        [](const auto &c) { return c.text == "你好"; }));
        FCITX_ASSERT(commits.empty());
        frontend.resetInputContext();
        type("WILL");
        assertEnglish("WILL");
        frontend.resetInputContext();
        type("Hel");
        assertEnglish("Hel");
        const auto completions = frontend.getCandidates(0, 256);
        const auto completion = std::find_if(
            completions.begin(), completions.end(), [](const auto &c) {
              if (c.text.size() <= 3)
                return false;
              std::string prefix = c.text.substr(0, 3);
              std::transform(prefix.begin(), prefix.end(), prefix.begin(),
                             [](unsigned char c) { return std::tolower(c); });
              return prefix == "hel";
            });
        FCITX_ASSERT(completion != completions.end())
            << "Missing English completion for Hel";
        FCITX_ASSERT(frontend.selectCandidate(
            static_cast<int>(std::distance(completions.begin(), completion))));
        FCITX_ASSERT(commits == std::vector<std::string>{completion->text});
        FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
        commits.clear();
      }
    }
    // Highlight changes in a normal Chinese composition must immediately
    // switch between full pinyin and the original English encoding.
    RawConfig config;
    config.setValueByPath("ShuangpinProfile", "Xiaohe");
    config.setValueByPath("PreeditMode", "Composing pinyin");
    config.setValueByPath("PinyinInPreedit", "True");
    config.setValueByPath("SpellEnabled", "True");
    config.setValueByPath("Prediction", "False");
    config.setValueByPath("NextCandidate/0", "Tab");
    config.setValueByPath("PrevCandidate/0", "Shift+Tab");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), config);
    frontend.resetInputContext();
    press(static_cast<KeySym>(0x0200e100));
    type("will");
    const auto mixed = frontend.getCandidates(0, 256);
    const auto english =
        std::find_if(mixed.begin(), mixed.end(),
                     [](const auto &c) { return c.text == "will"; });
    FCITX_ASSERT(english != mixed.end());
    const auto englishIndex =
        static_cast<int>(std::distance(mixed.begin(), english));
    FCITX_ASSERT(englishIndex > 0);
    const auto snapshot = frontend.getCandidateViewportSnapshot(256);
    const auto notificationsBeforeHighlight = candidateNotifications;
    FCITX_ASSERT(frontend.setCandidateCursor(englishIndex));
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "will");
    FCITX_ASSERT(frontend.getCandidateViewportSnapshot(256).revision ==
                 snapshot.revision);
    FCITX_ASSERT(candidateNotifications == notificationsBeforeHighlight)
        << "Highlight must not republish the candidate list";
    FCITX_ASSERT(frontend.setCandidateCursor(0));
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() != "will");
    FCITX_ASSERT(frontend.getCandidateViewportSnapshot(256).revision ==
                 snapshot.revision);
    FCITX_ASSERT(candidateNotifications == notificationsBeforeHighlight);
    FCITX_ASSERT(frontend.setCandidateCursor(englishIndex - 1));
    frontend.keyEvent(Key(FcitxKey_Tab), false, 0);
    FCITX_ASSERT(
        ic->inputPanel().candidateList()->toBulkCursor()->globalCursorIndex() ==
        englishIndex)
        << "English index " << englishIndex << ", observed "
        << ic->inputPanel()
               .candidateList()
               ->toBulkCursor()
               ->globalCursorIndex();
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "will")
        << ic->inputPanel().clientPreedit().toString();
    FCITX_ASSERT(commits.empty());
    FCITX_ASSERT(frontend.setCandidateCursor(1));
    frontend.keyEvent(Key(FcitxKey_Tab, KeyState::Shift), false, 0);
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() != "will");
    FCITX_ASSERT(commits.empty());

    // Preserve the selected UTF-8 prefix and character cursor while a
    // compact popup letter moves the composition to the literal buffer.
    for (const bool cursorAtBeginning : {false, true}) {
      config.setValueByPath("PreeditCursorPositionAtBeginning",
                            cursorAtBeginning ? "True" : "False");
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), config);
      frontend.resetInputContext();
      press(static_cast<KeySym>(0x0200e101));
      type("nihc");
      const auto candidates = frontend.getCandidates(0, 256);
      const auto ni =
          std::find_if(candidates.begin(), candidates.end(),
                       [](const auto &c) { return c.text == "你"; });
      FCITX_ASSERT(ni != candidates.end());
      FCITX_ASSERT(frontend.selectCandidate(
          static_cast<int>(std::distance(candidates.begin(), ni))));
      FCITX_ASSERT(commits.empty());
      frontend.repositionCursor(1);
      press(static_cast<KeySym>(0x0200e400 + ('i' - 'a')));
      const auto &preedit = ic->inputPanel().clientPreedit();
      FCITX_ASSERT(preedit.toString() == "你ihc") << preedit.toString();
      if (cursorAtBeginning) {
        FCITX_ASSERT(preedit.stringAt(0) == "你i");
        FCITX_ASSERT(preedit.stringAt(1) == "hc");
        FCITX_ASSERT(preedit.cursor() == 0);
      } else {
        FCITX_ASSERT(preedit.cursor() == 4);
      }
      FCITX_ASSERT(commits.empty());
      press(FcitxKey_BackSpace);
      FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "你hc");
      FCITX_ASSERT(commits.empty());
      frontend.repositionCursor(3);
      forwarded.clear();
      press(FcitxKey_period);
      FCITX_ASSERT(commits == std::vector<std::string>{"你hc"}) << commits;
      FCITX_ASSERT(forwarded == std::vector<KeySym>{FcitxKey_period});
      commits.clear();
    }
    config.setValueByPath("PreeditCursorPositionAtBeginning", "False");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), config);
    frontend.resetInputContext();
    press(static_cast<KeySym>(0x0200e101));
    type("I'm");
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "I'm");
    press(FcitxKey_Return);
    FCITX_ASSERT(commits == std::vector<std::string>{"I'm"}) << commits;
    commits.clear();
    frontend.resetInputContext();
    type("X-1");
    assertEnglish("X-1");
    press(FcitxKey_Return);
    FCITX_ASSERT(commits == std::vector<std::string>{"X-1"}) << commits;
    commits.clear();
    frontend.resetInputContext();
    for (int index : {16, 5, 10, 14})
      press(static_cast<KeySym>(0x0200e000 + index));
    frontend.repositionCursor(2);
    press(static_cast<KeySym>(0x0200e400 + ('i' - 'a')));
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "BIiHX")
        << ic->inputPanel().clientPreedit().toString();
    press(FcitxKey_BackSpace);
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "BIHX")
        << ic->inputPanel().clientPreedit().toString();
    press(FcitxKey_Return);
    FCITX_ASSERT(commits == std::vector<std::string>{"BIHX"}) << commits;
    commits.clear();
    frontend.resetInputContext();
    for (int index : {16, 5, 10, 14})
      press(static_cast<KeySym>(0x0200e000 + index));
    press(static_cast<KeySym>(0x0200e400 + 26 + ('W' - 'A')));
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "BIHXW");
    FCITX_ASSERT(commits.empty());
    press(FcitxKey_Return);
    FCITX_ASSERT(commits == std::vector<std::string>{"BIHXW"}) << commits;
    commits.clear();

    // Exercise actual compact-key events, including a word whose matching
    // letters are the second members of WE and IO. A highlighted completion
    // displays only the prefix corresponding to the entered key positions.
    const auto groupKey = [&press](int index) {
      press(static_cast<KeySym>(0x0200e000 + index));
    };
    const auto popupLetter = [&press](char letter) {
      const int offset = letter >= 'A' && letter <= 'Z'
                             ? 26 + letter - 'A'
                             : letter - 'a';
      press(static_cast<KeySym>(0x0200e400 + offset));
    };
    const auto exactLetter = [&press](char letter) {
      press(static_cast<KeySym>(0x0200e500 + letter - 'a'));
    };

    const auto selectExpandedWord = [&](const std::string &word) {
      const auto candidates = frontend.getCandidates(0, 256);
      const auto candidate = std::ranges::find_if(
          candidates, [&](const auto &c) { return c.text == word; });
      FCITX_ASSERT(candidate != candidates.end()) << "Missing " << word;
      FCITX_ASSERT(commits.empty()) << commits;
      FCITX_ASSERT(frontend.selectCandidate(candidate->nativeIndex)) << word;
      FCITX_ASSERT(commits == std::vector<std::string>{word}) << commits;
      commits.clear();
    };

    // Check the eligible horizontal row as well as the full, unpaged list.
    {
      RawConfig saved;
      auto *engine = instance.inputMethodEngine(ic);
      const auto &entry = *instance.inputMethodEntry(ic);
      engine->getConfigForInputMethod(entry)->save(saved);
      auto options = config;
      options.setValueByPath("Learning", "True");
      options.setValueByPath("SymbolsEnabled", "True");
      options.setValueByPath("FoldSymbolCandidates", "True");
      options.setValueByPath("PageSize", "6");
      options.setValueByPath("WordCandidateLimit", "33");
      options.setValueByPath("Number of sentence", "2");
      options.setValueByPath("LongWordLengthLimit", "3");
      options.setValueByPath("LongWordCandidateLimit", "5");
      options.setValueByPath("EnglishLongWordCandidateLimit", "3");
      options.setValueByPath("FirstPageSymbolQuota", "1");
      options.setValueByPath("FirstPageMixedEnglishQuota", "1");
      options.setValueByPath("FirstPageCorrectionQuota", "1");
      options.setValueByPath("FirstPageAbbreviationQuota", "-1");
      options.setValueByPath("FirstPageTwoKeyWordQuota", "1");
      engine->setConfigForInputMethod(entry, options);
      for (const bool compact : {false, true}) {
        const auto row = [&](const char *word, std::string_view groups) {
          frontend.resetInputContext();
          press(static_cast<KeySym>(compact ? 0x0200e101 : 0x0200e100));
          if (compact) {
            for (const char key : groups)
              press(static_cast<KeySym>(0x0200e300 + key - 'a'));
          } else {
            type(word);
          }
          auto snapshot = frontend.getCandidateViewportSnapshot(6, true);
          FCITX_ASSERT(snapshot.candidates.size() == 6) << word;
          return snapshot;
        };
        for (const auto &[word, groups, expected] :
             {std::tuple{"cant", "xabr", "can't"}, {"well", "wwll", "well"}}) {
          const auto snapshot = row(word, groups);
          std::vector<std::string> english;
          for (const auto &item : snapshot.candidates) {
            if (std::ranges::any_of(
                    item.text, [](unsigned char c) { return std::isalpha(c); }))
              english.push_back(item.text);
          }
          FCITX_ASSERT(english == std::vector<std::string>{expected})
              << word << " compact=" << compact << ", observed " << english;
          const auto match = std::ranges::find(snapshot.candidates, expected,
                                               &CandidateEntity::text);
          FCITX_ASSERT(frontend.selectCandidate(match->nativeIndex));
          FCITX_ASSERT(commits == std::vector<std::string>{expected})
              << commits;
          commits.clear();
        }
        // BN, U and FG are shared by bug and buf.
        const auto checkBug = [&](std::string_view learnedChinese = {}) {
          const auto bug = row("bug", "buf").candidates;
          const auto source =
              std::ranges::find(bug, "bug", &CandidateEntity::text);
          std::vector<std::string> texts;
          for (const auto &item : bug)
            texts.push_back(item.text);
          FCITX_ASSERT(source == bug.begin() + 1 &&
                       std::next(source)->text == "🐛" &&
                       std::next(source)->symbolSourceId == source->nativeIndex)
              << "compact=" << compact << ", observed " << texts;
          if (!learnedChinese.empty()) {
            FCITX_ASSERT(std::string_view(bug.front().text) == learnedChinese)
                << "compact=" << compact << ", expected " << learnedChinese
                << " first, observed " << texts;
          }
          FCITX_ASSERT(std::ranges::count_if(bug,
                                             [](const auto &item) {
                                               return item.symbolSourceId >= 0;
                                             }) == 1)
              << texts;
          assertMixedHomepageEnglish("bug");
        };
        checkBug();
        const auto bugSymbols = row("bug", "buf").candidates;
        const auto emoji =
            std::ranges::find(bugSymbols, "🐛", &CandidateEntity::text);
        FCITX_ASSERT(emoji != bugSymbols.end());
        FCITX_ASSERT(frontend.selectCandidate(emoji->nativeIndex));
        FCITX_ASSERT(commits == std::vector<std::string>{"🐛"}) << commits;
        commits.clear();
        // Learned Chinese choices can bring their own symbols ahead of bug.
        const auto flags = ic->capabilityFlags();
        frontend.resetInputContext();
        ic->setCapabilityFlags(CapabilityFlags(CapabilityFlag::Preedit));
        // The two layouts share a history. Give each successive choice a
        // clear frequency lead instead of relying on the tie breaker.
        int repetitions = compact ? 4 : 1;
        for (const auto *word : {"不管", "不过", "不光"}) {
          for (int i = 0; i < repetitions; ++i) {
            row("bug", "buf");
            selectExpandedWord(word);
            checkBug();
          }
          ++repetitions;
          checkBug(word);
          if (std::string_view(word) == "不管") {
            frontend.resetInputContext();
            options.setValueByPath("FirstPageMixedEnglishQuota", "0");
            engine->setConfigForInputMethod(entry, options);
            const auto chinese = row("bug", "buf").candidates;
            const auto learned =
                std::ranges::find(chinese, "不管", &CandidateEntity::text);
            FCITX_ASSERT(learned != chinese.end() &&
                         std::next(learned) != chinese.end() &&
                         std::next(learned)->text == "🤷🏻" &&
                         std::next(learned)->symbolSourceId ==
                             learned->nativeIndex)
                << "compact=" << compact;
            FCITX_ASSERT(std::ranges::none_of(chinese, [](const auto &item) {
              return item.text == "bug" || item.text == "🐛";
            }));
            frontend.resetInputContext();
            options.setValueByPath("FirstPageMixedEnglishQuota", "1");
            engine->setConfigForInputMethod(entry, options);
          }
        }
        frontend.resetInputContext();
        options.setValueByPath("FoldSymbolCandidates", "False");
        engine->setConfigForInputMethod(entry, options);
        checkBug();
        frontend.resetInputContext();
        options.setValueByPath("FoldSymbolCandidates", "True");
        engine->setConfigForInputMethod(entry, options);
        ic->setCapabilityFlags(flags);
        const auto buf = row("buf", "buf");
        FCITX_ASSERT(std::ranges::find(buf.candidates, "buffalo",
                                       &CandidateEntity::text) ==
                     buf.candidates.end());
        const auto all = frontend.getCandidates(0, buf.total);
        FCITX_ASSERT(all.size() == static_cast<size_t>(buf.total));
        FCITX_ASSERT(std::ranges::none_of(
            all, [](const auto &item) { return item.text == "buffalo"; }))
            << "compact=" << compact;
        frontend.resetInputContext();
        press(static_cast<KeySym>(compact ? 0x0200e101 : 0x0200e100));
        type("Buf");
        const auto completions = frontend.getCandidates(0, 256);
        for (const auto *word : {"Buffet", "Buffer"}) {
          const auto candidate =
              std::ranges::find(completions, word, &CandidateEntity::text);
          FCITX_ASSERT(candidate != completions.end())
              << "compact=" << compact << ", missing " << word;
        }
        FCITX_ASSERT(std::ranges::none_of(completions, [](const auto &item) {
          return item.text == "Buffalo";
        })) << "compact=" << compact;
      }
      frontend.resetInputContext();
      engine->setConfigForInputMethod(entry, saved);
    }

    // Only a configured maximum limits ordinary English alternatives.
    for (const auto *limit : {"-1", "0", "1", "2"}) {
      config.setValueByPath("FirstPageMixedEnglishQuota", limit);
      config.setValueByPath("SpellEnabled", "True");
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), config);
      frontend.resetInputContext();
      press(static_cast<KeySym>(0x0200e101));
      for (const char key : std::string_view("ibl"))
        press(static_cast<KeySym>(0x0200e300 + key - 'a'));
      const auto list = ic->inputPanel().candidateList();
      const auto snapshot = frontend.getCandidateViewportSnapshot(256);
      std::vector<std::string> visible;
      for (int j = 0; j < list->size(); ++j) {
        const auto text = list->candidate(j).text().toString();
        if (text == "only" || text == "online") visible.push_back(text);
      }
      const auto expected = *limit == '0' ? 0u : *limit == '1' ? 1u : 2u;
      FCITX_ASSERT(visible.size() == expected) << visible;
      if (expected) FCITX_ASSERT(visible.front() == "only");
      for (const auto *word : {"only", "online"}) {
        const auto found = std::ranges::find(snapshot.candidates, word, &CandidateEntity::text);
        FCITX_ASSERT(found != snapshot.candidates.end());
        FCITX_ASSERT(found->isDeferredFallback ==
                     (std::ranges::find(visible, word) == visible.end()));
      }
    }
    config.setValueByPath("FirstPageMixedEnglishQuota", "1");
    // Ordinary group taps offer English alongside Chinese. In the default
    // layout, typing O, N and L sends the representatives I, B and L.
    for (const bool spellEnabled : {true, false}) {
      config.setValueByPath("SpellEnabled", spellEnabled ? "True" : "False");
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), config);
      for (const auto &[keys, expected] :
           {std::pair{std::string_view("map"), "map"},
            std::pair{std::string_view("ibl"), "only"},
            std::pair{std::string_view("lijw"), "like"},
            std::pair{std::string_view("wwll"), "well"},
            std::pair{std::string_view("bwar"), "near"}}) {
        frontend.resetInputContext();
        press(static_cast<KeySym>(0x0200e101));
        for (const char key : keys) {
          press(static_cast<KeySym>(0x0200e300 + key - 'a'));
        }
        const auto candidates = frontend.getCandidates(0, 256);
        const auto english = std::ranges::find_if(candidates, [&](const auto &c) {
          return c.text == expected;
        });
        FCITX_ASSERT(commits.empty());
        if (!spellEnabled) {
          FCITX_ASSERT(english == candidates.end()) << expected;
          continue;
        }
        FCITX_ASSERT(english != candidates.end()) << "Missing " << expected;
        const auto index = std::distance(candidates.begin(), english);
        const auto list = ic->inputPanel().candidateList();
        std::vector<std::string> englishOnFirstPage;
        for (int i = 0; i < list->size(); ++i) {
          const auto text = list->candidate(i).text().toString();
          if (std::ranges::all_of(text, [](unsigned char c) {
                return std::isalpha(c);
              })) {
            englishOnFirstPage.push_back(text);
          }
        }
        FCITX_ASSERT((englishOnFirstPage == std::vector<std::string>{expected}))
            << englishOnFirstPage;
        if (keys == "bwar") {
          // near, beat and bear share these four keys. Only near is on the
          // first page, but all three should be selectable in the full list.
          for (const auto *word : {"beat", "bear"}) {
            FCITX_ASSERT(std::ranges::any_of(candidates, [&](const auto &c) {
              return c.text == word;
            })) << "Missing grouped alternative " << word;
          }
        }
        if (keys == "ibl") {
          bool onlineOnLaterPage = false;
          auto *pages = list->toPageable();
          for (int page = 1; page < pages->totalPages() && !onlineOnLaterPage;
               ++page) {
            pages->setPage(page);
            for (int i = 0; i < list->size(); ++i) {
              onlineOnLaterPage |= list->candidate(i).text().toString() == "online";
            }
          }
          FCITX_ASSERT(onlineOnLaterPage);
          pages->setPage(0);
        }
        FCITX_ASSERT(frontend.selectCandidate(static_cast<int>(index)));
        FCITX_ASSERT(commits == std::vector<std::string>{expected}) << commits;
        commits.clear();
      }
      frontend.resetInputContext();
      press(static_cast<KeySym>(0x0200e100));
      for (const auto *word : {"like", "well"}) {
        type(word);
        const auto list = ic->inputPanel().candidateList();
        bool onFirstPage = false;
        for (int i = 0; list && i < list->size(); ++i) {
          onFirstPage |= list->candidate(i).text().toString() == word;
        }
        FCITX_ASSERT(onFirstPage == spellEnabled) << word;
        frontend.resetInputContext();
      }
    }
    config.setValueByPath("SpellEnabled", "True");
    config.setValueByPath("EnglishLongWordCandidateLimit", "128");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), config);

    const auto checkDeferredCompletion = [&](const std::string &firstPageWord,
                                              const std::string &completion) {
      const auto candidates = frontend.getCandidates(0, 256);
      const auto entry = std::ranges::find_if(candidates, [&](const auto &word) {
        return word.text == completion;
      });
      FCITX_ASSERT(entry != candidates.end()) << "Missing " << completion;
      const auto list = ic->inputPanel().candidateList();
      auto *pages = list->toPageable();
      bool onFirstPage = false;
      bool onLaterPage = false;
      for (int page = 0; page < pages->totalPages(); ++page) {
        pages->setPage(page);
        for (int i = 0; i < list->size(); ++i) {
          const auto text = list->candidate(i).text().toString();
          if (page == 0) {
            onFirstPage |= text == firstPageWord;
            FCITX_ASSERT(text != completion) << completion;
          } else {
            onLaterPage |= text == completion;
          }
        }
      }
      FCITX_ASSERT(onFirstPage) << firstPageWord;
      FCITX_ASSERT(onLaterPage) << completion;
      FCITX_ASSERT(frontend.selectCandidate(
          static_cast<int>(std::distance(candidates.begin(), entry))));
      FCITX_ASSERT(commits == std::vector<std::string>{completion}) << commits;
      commits.clear();
    };

    // The eight-letter completion exceeds twice the three entered positions
    // in both regular composition and literal English mode.
    for (const bool literal : {false, true}) {
      frontend.resetInputContext();
      press(static_cast<KeySym>(0x0200e101));
      if (literal) {
        for (const char letter : std::string_view("key")) popupLetter(letter);
      } else {
        for (int index : {11, 1, 3}) groupKey(index);
      }
      const auto shortInput = frontend.getCandidates(0, 4096);
      FCITX_ASSERT(
          std::ranges::find(shortInput, "key", &CandidateEntity::text) !=
          shortInput.end());
      FCITX_ASSERT(
          std::ranges::find(shortInput, "keyboard", &CandidateEntity::text) ==
          shortInput.end());
      if (literal)
        popupLetter('b');
      else
        groupKey(16);
      const auto boundary = frontend.getCandidates(0, 256);
      const auto keyboard =
          std::ranges::find(boundary, "keyboard", &CandidateEntity::text);
      FCITX_ASSERT(keyboard != boundary.end());
      FCITX_ASSERT(frontend.selectCandidate(keyboard->nativeIndex));
      FCITX_ASSERT(commits == std::vector<std::string>{"keyboard"}) << commits;
      commits.clear();
    }
    frontend.resetInputContext();
    press(static_cast<KeySym>(0x0200e101));
    // The H, A, P keys match happened, which outranks happen by frequency.
    // The shorter completion should still get the homepage slot.
    for (int index : {10, 7, 6})
      groupKey(index);
    assertMixedHomepageEnglish("happen");
    const auto hap = frontend.getCandidates(0, 4096);
    FCITX_ASSERT(std::ranges::find(hap, "happened", &CandidateEntity::text) ==
                 hap.end());
    frontend.resetInputContext();
    for (int index : {5, 16, 12})
      groupKey(index);
    checkDeferredCompletion("only", "online");

    for (const bool compact : {false, true}) {
      frontend.resetInputContext();
      press(static_cast<KeySym>(compact ? 0x0200e101 : 0x0200e100));
      if (compact) {
        for (const char representative : std::string_view("bwaur")) {
          press(static_cast<KeySym>(0x0200e300 + representative - 'a'));
        }
        press(FcitxKey_KP_Multiply);
      } else {
        type("beaut*");
      }
      FCITX_ASSERT(commits.empty()) << commits;
      FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "beaut*");
      const auto list = ic->inputPanel().candidateList();
      FCITX_ASSERT(list && list->size() > 1);
      FCITX_ASSERT(list->candidate(0).text().toString() == "beautiful");
      const auto results = frontend.getCandidates(0, 256);
      FCITX_ASSERT(std::ranges::any_of(results, [](const auto &c) {
        return c.text == "beauty";
      }));
      FCITX_ASSERT(frontend.selectCandidate(0));
      FCITX_ASSERT((commits == std::vector<std::string>{"beautiful"}))
          << commits;
      commits.clear();

      if (compact) {
        for (const char representative : std::string_view("fwr")) {
          press(static_cast<KeySym>(0x0200e300 + representative - 'a'));
        }
        press(FcitxKey_KP_Multiply);
      } else {
        type("get*");
      }
      const auto getList = ic->inputPanel().candidateList();
      FCITX_ASSERT(getList && getList->size() > 1);
      FCITX_ASSERT(getList->candidate(0).text().toString() == "gets");
      int getCompletions = 0;
      for (int i = 0; i < getList->size(); ++i) {
        const auto word = getList->candidate(i).text().toString();
        FCITX_ASSERT(word.size() <= 6) << word;
        getCompletions += word.starts_with("get") && word.size() > 3;
      }
      FCITX_ASSERT(getCompletions >= 2);
      const auto getResults = frontend.getCandidates(0, 256);
      FCITX_ASSERT(std::ranges::any_of(getResults, [](const auto &c) {
        return c.text == "getting";
      }));
      FCITX_ASSERT(frontend.selectCandidate(0));
      FCITX_ASSERT((commits == std::vector<std::string>{"gets"})) << commits;
      commits.clear();
    }

    // A wildcard can replace any number of middle letters in both layouts.
    for (const bool compact : {false, true}) {
      frontend.resetInputContext();
      press(static_cast<KeySym>(compact ? 0x0200e101 : 0x0200e100));
      if (compact) {
        groupKey(14); // xc
        groupKey(4);  // u
        press(FcitxKey_KP_Multiply);
        groupKey(17); // m
      } else {
        type("cu*m");
      }
      FCITX_ASSERT(commits.empty()) << commits;
      const auto matches = frontend.getCandidates(0, 256);
      const auto custom = std::ranges::find_if(matches, [](const auto &c) {
        return c.text == "custom";
      });
      FCITX_ASSERT(custom != matches.end());
      FCITX_ASSERT(std::ranges::none_of(matches, [](const auto &c) {
        return c.text == "customer";
      }));
      FCITX_ASSERT(frontend.setCandidateCursor(custom->nativeIndex));
      FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "cu*m");
      FCITX_ASSERT(frontend.selectCandidate(custom->nativeIndex));
      FCITX_ASSERT(commits == std::vector<std::string>{"custom"}) << commits;
      commits.clear();
    }

    RawConfig limitedConfig;
    instance.inputMethodEngine(ic)->getConfigForInputMethod(
        *instance.inputMethodEntry(ic))->save(limitedConfig);
    limitedConfig.setValueByPath("LongWordLengthLimit", "3");
    limitedConfig.setValueByPath("ShuangpinInitialFuzzy", "True");
    limitedConfig.setValueByPath("PartialSpLength", "2");
    limitedConfig.setValueByPath("WordCandidateLimit", "0");
    limitedConfig.setValueByPath("SymbolsEnabled", "False");
    const auto longerThanThree = [](const auto &candidate) {
      return utf8::length(candidate.text) > 3;
    };
    for (const auto [chineseLimit, englishLimit] :
         {std::pair{2, 1}, std::pair{0, 2}, std::pair{2, 0}}) {
      limitedConfig.setValueByPath("LongWordCandidateLimit",
                                   std::to_string(chineseLimit));
      limitedConfig.setValueByPath("EnglishLongWordCandidateLimit",
                                   std::to_string(englishLimit));
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), limitedConfig);
      frontend.resetInputContext();
      press(static_cast<KeySym>(0x0200e101));
      // The I/O, B/N and L groups admit both English and Chinese completions.
      for (const char representative : std::string_view("ibl")) {
        press(static_cast<KeySym>(0x0200e300 + representative - 'a'));
      }
      const auto mixed = frontend.getCandidates(0, 4096);
      const auto english = std::ranges::count_if(mixed, [&](const auto &c) {
        return longerThanThree(c) &&
               std::ranges::all_of(c.text, [](unsigned char ch) { return ch < 128; });
      });
      const auto chinese = std::ranges::count_if(mixed, longerThanThree) - english;
      FCITX_ASSERT(english == englishLimit) << english << " English completions";
      FCITX_ASSERT(chinese == chineseLimit) << chinese << " Chinese completions";
    }
    for (const int limit : {3, 2, 0}) {
      limitedConfig.setValueByPath("EnglishLongWordCandidateLimit",
                                   std::to_string(limit));
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), limitedConfig);
      for (const bool wildcard : {false, true}) {
        frontend.resetInputContext();
        press(static_cast<KeySym>(wildcard ? 0x0200e100 : 0x0200e101));
        if (wildcard) {
          type("get*");
        } else {
          for (const char letter : std::string_view("get")) popupLetter(letter);
        }
        const auto results = frontend.getCandidates(0, 256);
        const auto completionCount = std::ranges::count_if(results, longerThanThree);
        if (wildcard) {
          FCITX_ASSERT(completionCount > 3)
              << "Wildcard completions were capped at " << limit;
        } else {
          FCITX_ASSERT(completionCount == limit)
              << "Automatic English completion limit " << limit;
        }
        FCITX_ASSERT(std::ranges::any_of(results, [](const auto &c) {
          return c.text == "get";
        }));
      }
    }
    frontend.resetInputContext();
    config.setValueByPath("EnglishLongWordCandidateLimit", "3");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), config);

    // Swiped letters remain exact when a popup starts English composition.
    // Presentation separators must not become part of preedit or candidates.
    for (const bool ambiguous : {false, true}) {
      frontend.resetInputContext();
      press(static_cast<KeySym>(0x0200e101));
      exactLetter('w');
      if (ambiguous) {
        groupKey(5); // IO
      } else {
        exactLetter('i');
      }
      popupLetter('l');
      FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "wil")
          << ic->inputPanel().clientPreedit().toString();
      const auto candidates = frontend.getCandidates(0, 256);
      FCITX_ASSERT(!candidates.empty());
      FCITX_ASSERT(std::all_of(candidates.begin(), candidates.end(),
                               [](const auto &candidate) {
                                 return candidate.text.find(' ') == std::string::npos;
                               }));
      FCITX_ASSERT(std::any_of(candidates.begin(), candidates.end(),
                               [](const auto &candidate) {
                                 return candidate.text == "will";
                               }));
      while (!ic->inputPanel().clientPreedit().empty()) {
        press(FcitxKey_BackSpace);
        FCITX_ASSERT(commits.empty());
      }
    }
    frontend.resetInputContext();
    exactLetter('n');
    exactLetter('i');
    popupLetter('w');
    assertEnglish("niw");
    for (const auto *remaining : {"ni", "n", ""}) {
      press(FcitxKey_BackSpace);
      FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == remaining);
      FCITX_ASSERT(commits.empty());
    }

    for (const auto &prefix : {std::string("h"), std::string("he"),
                               std::string("yo"), std::string("YO"),
                               std::string("W"), std::string("Wi")}) {
      frontend.resetInputContext();
      press(static_cast<KeySym>(0x0200e101));
      for (const auto letter : prefix)
        popupLetter(letter);
      FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == prefix);
      FCITX_ASSERT(commits.empty()) << "Popup letters committed " << prefix;
      const auto candidates = frontend.getCandidates(0, 256);
      FCITX_ASSERT(std::any_of(
          candidates.begin(), candidates.end(), [&prefix](const auto &candidate) {
            return candidate.text.size() > prefix.size() &&
                   candidate.text.starts_with(prefix);
          })) << "Missing English completion for popup prefix " << prefix;
      FCITX_ASSERT(std::all_of(candidates.begin(), candidates.end(),
                               [](const auto &candidate) {
                                 return candidate.comment.empty();
                               }));
    }
    const auto highlightEnglish = [&frontend, &instance, ic, &commits](
                                      const std::string &word, size_t length) {
      const auto candidates = frontend.getCandidates(0, 256);
      const auto candidate =
          std::find_if(candidates.begin(), candidates.end(),
                       [&word](const auto &c) { return c.text == word; });
      FCITX_ASSERT(candidate != candidates.end()) << "Missing " << word;
      for (const auto &c : candidates) {
        FCITX_ASSERT(c.comment.empty()) << c.text << ": " << c.comment;
        FCITX_ASSERT(std::all_of(c.text.begin(), c.text.end(),
                                 [](unsigned char ch) { return ch < 128; }));
      }
      const auto index =
          static_cast<int>(std::distance(candidates.begin(), candidate));
      FCITX_ASSERT(frontend.setCandidateCursor(index));
      FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() ==
                   word.substr(0, length))
          << ic->inputPanel().clientPreedit().toString();
      FCITX_ASSERT(commits.empty());
      FCITX_ASSERT(instance.inputMethodEntry(ic)->uniqueName() == "shuangpin");
      return index;
    };
    // Inserting both a group and a popup inside an English suffix must use
    // suffix-relative positions; deleting into its prefix must update both.
    frontend.resetInputContext();
    for (int index : {16, 5, 10, 14})
      groupKey(index);
    popupLetter('W');
    type("ill");
    assertEnglish("BIHXWill");
    frontend.repositionCursor(6);
    press(FcitxKey_BackSpace);
    groupKey(1); // WE replaces i, resolving the suffix as Well
    highlightEnglish("BIHXWell", 8);
    frontend.repositionCursor(6);
    press(FcitxKey_Delete);
    popupLetter('l');
    highlightEnglish("BIHXWell", 8);
    press(FcitxKey_Home);
    press(FcitxKey_Delete);
    highlightEnglish("IHXWell", 7);
    frontend.repositionCursor(5);
    frontend.keyEvent(Key(FcitxKey_BackSpace, KeyState::Ctrl), false, 0);
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "ll");
    press(FcitxKey_End);
    press(FcitxKey_BackSpace);
    press(FcitxKey_BackSpace);
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    FCITX_ASSERT(commits.empty());

    frontend.resetInputContext();
    press(FcitxKey_W);
    groupKey(5);  // IO
    groupKey(12); // L;
    highlightEnglish("Will", 3);
    groupKey(12);
    highlightEnglish("Will", 4);
    press(FcitxKey_BackSpace);
    highlightEnglish("Will", 3);
    groupKey(12);
    highlightEnglish("Will", 4);
    frontend.repositionCursor(2);
    press(FcitxKey_BackSpace);
    groupKey(1); // replace IO with WE at its original position
    highlightEnglish("Well", 4);
    frontend.repositionCursor(2);
    press(FcitxKey_Delete);
    groupKey(12);
    highlightEnglish("Well", 4);
    frontend.resetInputContext();
    press(static_cast<KeySym>(0x0200e400 + 26 + ('W' - 'A')));
    press(static_cast<KeySym>(0x0200e400 + ('i' - 'a')));
    groupKey(12);
    groupKey(12);
    highlightEnglish("Will", 4);
    for (int i = 0; i < 4; ++i)
      press(FcitxKey_BackSpace);
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    for (int index : {16, 5, 10, 14})
      groupKey(index);
    const auto restored = frontend.getCandidates(0, 256);
    FCITX_ASSERT(std::any_of(restored.begin(), restored.end(),
                             [](const auto &c) { return c.text == "你好"; }));
    FCITX_ASSERT(commits.empty());
    frontend.resetInputContext();
    press(FcitxKey_H);
    for (int index : {1, 12, 12, 5})
      groupKey(index);
    const auto hello = highlightEnglish("Hello", 5);
    FCITX_ASSERT(frontend.selectCandidate(hello));
    FCITX_ASSERT(commits == std::vector<std::string>{"Hello"});
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    commits.clear();

    // A failed prediction displays every ambiguous group; a click between
    // those expanded labels still selects the corresponding input position.
    frontend.resetInputContext();
    press(FcitxKey_W);
    groupKey(16); // BN
    groupKey(16);
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "W[bn][bn]");
    frontend.repositionCursor(3); // inside the first [bn] label
    press(static_cast<KeySym>(0x0200e400 + ('x' - 'a')));
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "Wx[bn][bn]");
    press(FcitxKey_BackSpace);
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "W[bn][bn]");
    frontend.repositionCursor(5);
    press(static_cast<KeySym>(0x0200e400 + ('x' - 'a')));
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "W[bn]x[bn]");
    press(FcitxKey_BackSpace);
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "W[bn][bn]");
    press(FcitxKey_Return);
    FCITX_ASSERT(commits == std::vector<std::string>{"W[bn][bn]"});
    commits.clear();
    frontend.resetInputContext();
    press(FcitxKey_W);
    groupKey(16);
    forwarded.clear();
    press(FcitxKey_period);
    FCITX_ASSERT(commits == std::vector<std::string>{"W[bn]"});
    FCITX_ASSERT(forwarded == std::vector<KeySym>{FcitxKey_period});

    // Uppercase English composes with general custom phrases from the user
    // phrase source. Duplicate outputs collapse, disabled entries stay hidden,
    // and selecting the mixed-script phrase commits its complete value.
    frontend.resetInputContext();
    commits.clear();
    press(static_cast<KeySym>(0x0200e101));
    const auto hasPhrase = [&](std::string_view text) {
      const auto words = frontend.getCandidates(0, 256);
      return std::ranges::any_of(words, [&](const auto &word) {
        return word.text == text;
      });
    };
    // A compact tap consumes one code position, including both alternatives.
    press(static_cast<KeySym>(0x0200e300 + 'b' - 'a'));
    FCITX_ASSERT(hasPhrase("小写首字母") && hasPhrase("小写次字母"));
    FCITX_ASSERT(!hasPhrase("大写单键") && !hasPhrase("双键词组"));
    groupKey(16);
    FCITX_ASSERT(hasPhrase("双键词组") && !hasPhrase("小写首字母"));
    press(FcitxKey_Left);
    FCITX_ASSERT(!hasPhrase("小写首字母") && !hasPhrase("双键词组"));
    press(FcitxKey_End);
    press(FcitxKey_BackSpace);
    FCITX_ASSERT(hasPhrase("小写首字母"));
    frontend.resetInputContext();
    // Horizontal swipes consume one exact letter, including when mixed
    // with group taps. A popup remains literal until its position is removed.
    exactLetter('b');
    FCITX_ASSERT(hasPhrase("小写首字母") && !hasPhrase("小写次字母"));
    FCITX_ASSERT(!hasPhrase("大写单键") && !hasPhrase("双键词组"));
    exactLetter('n');
    FCITX_ASSERT(hasPhrase("双键词组") && !hasPhrase("小写首字母"));
    press(FcitxKey_BackSpace);
    groupKey(16);
    FCITX_ASSERT(hasPhrase("双键词组"));
    frontend.resetInputContext();
    exactLetter('n');
    FCITX_ASSERT(hasPhrase("小写次字母") && !hasPhrase("小写首字母"));
    exactLetter('b');
    FCITX_ASSERT(!hasPhrase("双键词组"));
    frontend.resetInputContext();
    groupKey(16);
    exactLetter('b');
    FCITX_ASSERT(!hasPhrase("双键词组"));
    press(FcitxKey_BackSpace);
    exactLetter('n');
    FCITX_ASSERT(hasPhrase("双键词组"));
    for (const char popup : {'n', 'N'}) {
      frontend.resetInputContext();
      exactLetter('b');
      popupLetter(popup);
      FCITX_ASSERT(!hasPhrase("双键词组"));
      press(FcitxKey_BackSpace);
      FCITX_ASSERT(hasPhrase("小写首字母") && !hasPhrase("小写次字母")) << popup;
      exactLetter('n');
      FCITX_ASSERT(hasPhrase("双键词组"));
      frontend.resetInputContext();
      groupKey(16);
      popupLetter(popup);
      FCITX_ASSERT(!hasPhrase("双键词组") && !hasPhrase("混合双键"));
      press(FcitxKey_BackSpace);
      FCITX_ASSERT(hasPhrase("小写首字母") && hasPhrase("小写次字母"));
      FCITX_ASSERT(!hasPhrase("大写单键"));
      exactLetter('n');
      FCITX_ASSERT(hasPhrase("双键词组") && !hasPhrase("混合双键"));
    }
    // An uppercase popup can leave a display prefix after it is erased.
    // A restored whole-code phrase must still replace the entire input.
    for (bool grouped : {false, true}) {
      frontend.resetInputContext();
      if (grouped) {
        groupKey(16);
      } else {
        exactLetter('b');
      }
      popupLetter('N');
      press(FcitxKey_BackSpace);
      const auto words = frontend.getCandidates(0, 256);
      const auto restored = std::ranges::find_if(words, [](const auto &word) {
        return word.text == "小写首字母";
      });
      FCITX_ASSERT(restored != words.end());
      FCITX_ASSERT(commits.empty());
      FCITX_ASSERT(frontend.selectCandidate(restored->nativeIndex));
      FCITX_ASSERT(commits == std::vector<std::string>{"小写首字母"})
          << "grouped=" << grouped << " commits=" << commits;
      FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
      commits.clear();
    }
    frontend.resetInputContext();
    popupLetter('b');
    exactLetter('n');
    FCITX_ASSERT(!hasPhrase("双键词组"));
    frontend.resetInputContext();
    press(FcitxKey_B);
    exactLetter('n');
    FCITX_ASSERT(hasPhrase("混合双键") && !hasPhrase("双键词组"));
    for (const std::string prefix : {"DNS", "dns"}) {
      frontend.resetInputContext();
      press(static_cast<KeySym>(0x0200e101));
      for (size_t i = 0; i < prefix.size(); ++i) {
        popupLetter(prefix[i]);
        FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() ==
                     prefix.substr(0, i + 1));
        FCITX_ASSERT(!hasPhrase("DNS 服务器"));
      }
    }
    frontend.resetInputContext();
    press(static_cast<KeySym>(0x0200e101));
    press(FcitxKey_D);
    popupLetter('N');
    press(FcitxKey_S);
    FCITX_ASSERT(!hasPhrase("DNS 服务器"));
    press(FcitxKey_Left);
    press(FcitxKey_BackSpace);
    press(FcitxKey_N);
    FCITX_ASSERT(!hasPhrase("DNS 服务器"));
    press(FcitxKey_End);
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "DNS");
    FCITX_ASSERT(commits.empty());
    const auto phraseCandidates = frontend.getCandidates(0, 256);
    const auto mixedPhrase =
        std::find_if(phraseCandidates.begin(), phraseCandidates.end(),
                     [](const auto &candidate) {
                       return candidate.text == "DNS 服务器";
                     });
    FCITX_ASSERT(mixedPhrase != phraseCandidates.end())
        << "Uppercase English input skipped the configured mixed phrase";
    FCITX_ASSERT(std::count_if(phraseCandidates.begin(), phraseCandidates.end(),
                               [](const auto &candidate) {
                                 return candidate.text == "DNS 服务器";
                               }) == 1)
        << "The custom phrase was not deduplicated";
    FCITX_ASSERT(std::none_of(phraseCandidates.begin(), phraseCandidates.end(),
                              [](const auto &candidate) {
                                return candidate.text == "禁用的短语";
                              }))
        << "A disabled custom phrase was offered";
    const auto mixedPhraseIndex = static_cast<int>(
        std::distance(phraseCandidates.begin(), mixedPhrase));
    FCITX_ASSERT(frontend.selectCandidate(mixedPhraseIndex));
    FCITX_ASSERT(commits == std::vector<std::string>{"DNS 服务器"})
        << commits;
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    commits.clear();

    // Committing an English candidate seeds prediction context. A following
    // Chinese commit becomes a next-word prediction, not a completion.
    config.setValueByPath("Prediction", "True");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), config);
    ic->setCapabilityFlags(CapabilityFlags(CapabilityFlag::Preedit));
    frontend.resetInputContext();
    press(static_cast<KeySym>(0x0200e101));
    for (const auto letter : std::string("DNA"))
      popupLetter(letter);
    const auto dnaCandidates = frontend.getCandidates(0, 256);
    FCITX_ASSERT(std::none_of(dnaCandidates.begin(), dnaCandidates.end(),
                              [](const auto &candidate) {
                                return candidate.text == "检测";
                              }))
        << "A learned prediction was offered as an English completion";
    const auto dna = std::find_if(dnaCandidates.begin(), dnaCandidates.end(),
                                  [](const auto &candidate) {
                                    return candidate.text == "DNA";
                                  });
    FCITX_ASSERT(dna != dnaCandidates.end()) << "DNA candidate is missing";
    FCITX_ASSERT(frontend.selectCandidate(static_cast<int>(
        std::distance(dnaCandidates.begin(), dna))));
    FCITX_ASSERT(commits == std::vector<std::string>{"DNA"}) << commits;
    commits.clear();

    press(static_cast<KeySym>(0x0200e100));
    type("jiance");
    const auto chineseCandidates = frontend.getCandidates(0, 256);
    const auto detection =
        std::find_if(chineseCandidates.begin(), chineseCandidates.end(),
                     [](const auto &candidate) {
                       return candidate.text == "检测";
                     });
    FCITX_ASSERT(detection != chineseCandidates.end())
        << "The Chinese word for the learning sequence is missing";
    FCITX_ASSERT(frontend.selectCandidate(static_cast<int>(
        std::distance(chineseCandidates.begin(), detection))));
    FCITX_ASSERT(commits == std::vector<std::string>{"检测"}) << commits;
    commits.clear();

    frontend.resetInputContext();
    press(static_cast<KeySym>(0x0200e101));
    for (const auto letter : std::string("DNA"))
      popupLetter(letter);
    const auto completions = frontend.getCandidates(0, 256);
    FCITX_ASSERT(std::none_of(completions.begin(), completions.end(),
                              [](const auto &candidate) {
                                return candidate.text == "检测";
                              }))
        << "The learned prediction leaked into English completions";
    const auto learnedEnglish =
        std::find_if(completions.begin(), completions.end(),
                     [](const auto &candidate) {
                       return candidate.text == "DNA";
                     });
    FCITX_ASSERT(learnedEnglish != completions.end());
    FCITX_ASSERT(frontend.selectCandidate(static_cast<int>(
        std::distance(completions.begin(), learnedEnglish))));
    FCITX_ASSERT(commits == std::vector<std::string>{"DNA"}) << commits;
    const auto predictions = frontend.getCandidates(0, 256);
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    std::string predictionNames;
    for (const auto &candidate : predictions) {
      predictionNames += candidate.text + "|";
    }
    FCITX_ASSERT(std::count_if(predictions.begin(), predictions.end(),
                              [](const auto &candidate) {
                                return candidate.text == "检测";
                              }) == 1)
        << "The learned Chinese next-word prediction was not offered after DNA: "
        << predictionNames;
    commits.clear();

    const auto setLearning = [&](bool enabled, bool sensitive) {
      frontend.resetInputContext();
      config.setValueByPath("Prediction", "False");
      config.setValueByPath("Learning", enabled ? "True" : "False");
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), config);
      auto flags = CapabilityFlags(CapabilityFlag::Preedit);
      if (sensitive)
        flags |= CapabilityFlag::Sensitive;
      ic->setCapabilityFlags(flags);
    };
    // English choices use the normal user model. Neither the spell candidate
    // nor the standalone pinned candidate belongs to Chinese pair ranking.
    const auto selectionHistory = [&] {
      instance.addonManager().addon("pinyin")->save();
      const auto file = StandardPaths::global().userDirectory(
                            StandardPathsType::PkgData) /
                        "pinyin/shuangpin.history";
      std::ifstream input(file, std::ios::binary);
      FCITX_ASSERT(input.good());
      std::string bytes(std::istreambuf_iterator<char>{input}, {});
      FCITX_ASSERT(!bytes.empty());
      return bytes;
    };
    const auto beforeEnglish = selectionHistory();
    setLearning(true, false);
    typeBwar();
    assertMixedHomepageEnglish("near");
    for (const auto [enabled, sensitive] :
         {std::pair{false, false}, std::pair{true, true}}) {
      setLearning(enabled, sensitive);
      typeBwar();
      selectExpandedWord("beat");
      // Observe the next ranking in a normal context after each guarded commit.
      setLearning(true, false);
      typeBwar();
      assertMixedHomepageEnglish("near");
    }
    selectExpandedWord("beat");
    typeBwar();
    assertMixedHomepageEnglish("beat");

    FCITX_ASSERT(selectionHistory() == beforeEnglish);
    const auto pinEnglish = [&](int actionId) {
      const auto words = frontend.getCandidates(0, 256);
      const auto found = std::ranges::find(words, "beat", &CandidateEntity::text);
      FCITX_ASSERT(found != words.end());
      const auto actions = frontend.getCandidateActions(found->nativeIndex);
      FCITX_ASSERT(std::ranges::any_of(actions, [actionId](const auto &action) {
        return action.id == actionId;
      }));
      frontend.triggerCandidateAction(found->nativeIndex, actionId, -1);
    };
    pinEnglish(1);
    FCITX_ASSERT(frontend.getCandidates(0, 1).front().text == "beat");
    selectExpandedWord("beat");
    FCITX_ASSERT(selectionHistory() == beforeEnglish);
    typeBwar();
    pinEnglish(2);
    assertMixedHomepageEnglish("beat");

    config.setValueByPath("PageSize", "3");
    config.setValueByPath("SymbolsEnabled", "False");
    setLearning(true, false);
    const auto typeLike = [&](bool compact) {
      frontend.resetInputContext();
      press(static_cast<KeySym>(compact ? 0x0200e101 : 0x0200e100));
      if (compact) {
        for (int index : {12, 5, 11, 1})
          groupKey(index);
      } else {
        type("like");
      }
    };
    for (bool compact : {false, true}) {
      typeLike(compact);
      assertMixedHomepageEnglish("like");
    }
    const std::vector<std::string_view> learnedWords = {"立刻", "理科", "力克"};
    for (const auto word : learnedWords) {
      for (int count = 0; count < 3; ++count) {
        typeLike(false);
        selectExpandedWord(std::string(word));
      }
    }
    for (bool compact : {false, true}) {
      typeLike(compact);
      const auto list = ic->inputPanel().candidateList();
      FCITX_ASSERT(list && list->size() == 3);
      std::vector<std::string> firstPage;
      for (int i = 0; i < list->size(); ++i)
        firstPage.push_back(list->candidate(i).text().toString());
      FCITX_ASSERT(std::ranges::is_permutation(firstPage, learnedWords))
          << "compact=" << compact << ", observed " << firstPage;
      const auto firstRow = frontend.getCandidates(0, 3);
      FCITX_ASSERT(std::ranges::is_permutation(
          firstRow, learnedWords, {}, [](const auto &candidate) {
            return std::string_view(candidate.text);
          }));
      selectExpandedWord("like");
    }

    // Real FSCD data restores apostrophes in grouped matches. The literal
    // projection must retain every typed position, and Return commits that
    // projection without the automatically restored punctuation.
    frontend.resetInputContext();
    config.setValueByPath("ShuangpinProfile", "Xiaohe");
    config.setValueByPath("SpellEnabled", "True");
    config.setValueByPath("EnglishLongWordCandidateLimit", "0");
    instance.setCurrentInputMethod(ic, "shuangpin", true);
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), config);
    popupLetter('Y');
    for (const int index : {5, 4, 2, 1})
      groupKey(index); // Y + io + u + rt + we => You're
    const auto youre = frontend.getCandidates(0, 256);
    const auto youreCandidate = std::ranges::find_if(
        youre, [](const auto &candidate) { return candidate.text == "You're"; });
    FCITX_ASSERT(youreCandidate != youre.end())
        << "Real dictionary missed You're";
    FCITX_ASSERT(frontend.setCandidateCursor(
        static_cast<int>(std::distance(youre.begin(), youreCandidate))));
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "Youre")
        << ic->inputPanel().clientPreedit().toString();
    press(FcitxKey_Return);
    FCITX_ASSERT(commits == std::vector<std::string>{"Youre"}) << commits;
    commits.clear();

    frontend.resetInputContext();
    popupLetter('w');
    for (const int index : {1, 15, 1})
      groupKey(index); // w + we + v + we => we've
    const auto weve = frontend.getCandidates(0, 256);
    const auto weveCandidate = std::ranges::find_if(
        weve, [](const auto &candidate) { return candidate.text == "we've"; });
    FCITX_ASSERT(weveCandidate != weve.end())
        << "Exact contraction disappeared with zero completion quota";
    FCITX_ASSERT(frontend.selectCandidate(
        static_cast<int>(std::distance(weve.begin(), weveCandidate))));
    FCITX_ASSERT(commits == std::vector<std::string>{"we've"}) << commits;
    commits.clear();
    instance.setCurrentInputMethod(ic, "pinyin", true);

    // Ziranma recognizes or-an-ge and pi-ck-le as complete syllable pairs.
    // Exact dictionary words should survive even with completions disabled.
    auto exactConfig = config;
    exactConfig.setValueByPath("ShuangpinProfile", "Ziranma");
    exactConfig.setValueByPath("EnglishLongWordCandidateLimit", "0");
    for (bool enabled : {false, true}) {
      frontend.resetInputContext();
      exactConfig.setValueByPath("SpellEnabled", enabled ? "True" : "False");
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), exactConfig);
      press(static_cast<KeySym>(0x0200e100));
      type("orange");
      const auto candidates = frontend.getCandidates(0, 256);
      const auto count = std::ranges::count_if(
          candidates, [](const auto &item) { return item.text == "orange"; });
      FCITX_ASSERT(count == (enabled ? 1 : 0))
          << "SpellEnabled=" << enabled << ", orange count=" << count;
      if (enabled) {
        assertMixedHomepageEnglish("orange");
        selectExpandedWord("orange");
        type("pickle");
        selectExpandedWord("pickle");
      }
      // Only the contraction is a dictionary word. Its apostrophe-free
      // lookup key must not be inserted as a literal 26-key match.
      frontend.resetInputContext();
      type("youre");
      const auto aliases = frontend.getCandidates(0, 256);
      FCITX_ASSERT(std::ranges::none_of(aliases, [](const auto &item) {
        return item.text == "youre";
      })) << "SpellEnabled=" << enabled;
    }

    frontend.resetInputContext();
    instance.setCurrentInputMethod(ic, "pinyin", true);
    FCITX_ASSERT(instance.inputMethodEntry(ic)->uniqueName() == "pinyin");
    setLearning(true, false);
    press(static_cast<KeySym>(0x0200e100));
    type("orange");
    assertMixedHomepageEnglish("orange");
    selectExpandedWord("orange");
    const auto assertWildcardFirst = [&](const std::string &expected,
                                         const std::string &keys = "beaut*") {
      type(keys);
      FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == keys);
      const auto candidates = frontend.getCandidates(0, 256);
      FCITX_ASSERT(!candidates.empty());
      FCITX_ASSERT(candidates.front().text == expected)
          << "Expected " << expected << ", observed " << candidates.front().text;
    };
    for (const auto [enabled, sensitive] :
         {std::pair{false, false}, std::pair{true, true}}) {
      setLearning(enabled, sensitive);
      assertWildcardFirst("beautiful");
      selectExpandedWord("beauty");
      setLearning(true, false);
      assertWildcardFirst("beautiful");
    }
    setLearning(true, false);
    assertWildcardFirst("beautiful");
    selectExpandedWord("beauty");
    assertWildcardFirst("beauty");
    frontend.resetInputContext();
    assertWildcardFirst("Beautiful", "Beaut*");
    selectExpandedWord("Beauty");
    assertWildcardFirst("Beauty", "Beaut*");
    frontend.resetInputContext();
    assertWildcardFirst("BEAUTIFUL", "BEAUT*");
    frontend.resetInputContext();
    // The learned display word includes an apostrophe before the last
    // typed letter. Its frequency must not leak to the literal "well".
    assertWildcardFirst("well", "wel*");
    selectExpandedWord("we'll");
    assertWildcardFirst("we'll", "wel*");
    setLearning(true, true);
    assertWildcardFirst("well", "wel*");
    setLearning(true, false);
    config.setValueByPath("EnglishLongWordCandidateLimit", "0");
    config.setValueByPath("EnglishWildcardEnabled", "True");
    setLearning(false, false);
    forwarded.clear();
    press(FcitxKey_asterisk);
    FCITX_ASSERT(forwarded == std::vector<KeySym>{FcitxKey_asterisk});
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
    type("cu*m");
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "cu*m");
    press(FcitxKey_BackSpace);
    FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() == "cu*");
    type("m");
    selectExpandedWord("custom");
    type("Cu*M");
    selectExpandedWord("CustoM");
    config.setValueByPath("EnglishWildcardEnabled", "False");
    instance.inputMethodEngine(ic)->setConfigForInputMethod(
        *instance.inputMethodEntry(ic), config);
    frontend.resetInputContext();
    forwarded.clear();
    type("Cu*");
    FCITX_ASSERT(commits == std::vector<std::string>{"Cu"}) << commits;
    FCITX_ASSERT(forwarded == std::vector<KeySym>{FcitxKey_asterisk});
    FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());

    checkExactPin();
    checkOrdinaryPin();
    checkImportedPins();
    // The editor deletes a source, not a prefix or learned/pinned candidates.
    // Keep the real uppercase English path and exact, case-sensitive siblings.
    {
      const auto &paths = StandardPaths::global();
      const auto phraseFile = paths.locate(StandardPathsType::PkgData,
                                           "pinyin/customphrase");
      const auto read = [](const std::filesystem::path &file) {
        std::ifstream in(file);
        return std::string(std::istreambuf_iterator<char>(in), {});
      };
      const auto original = read(phraseFile);
      const auto pinFile = paths.userDirectory(StandardPathsType::PkgData) /
                           "pinyin/candidate-pins";
      const auto pins = read(pinFile);
      auto *pinyin = instance.addonManager().addon("pinyin", true);
      const auto replace = [&](std::string_view content) {
        { std::ofstream out(phraseFile); out << content; }
        pinyin->setSubConfig("customphrase", {});
      };
      const auto candidates = [&](const std::string &code) {
        frontend.resetInputContext();
        type(code);
        return frontend.getCandidates(0, 256);
      };
      const auto contains = [](const auto &words, std::string_view text) {
        return std::ranges::any_of(words, [&](const auto &word) {
          return word.text == text;
        });
      };
      // Exercise the real spell provider, native bulk indices, measured first
      // row, page split and actual commits. Only the three fixed slots are seeded.
      const std::string fixed = "http,1=甲\nhttp,1=乙\nhttp,1=丙\n";
      const std::string automatic = "http,auto=超文本传输协议\nhttp,auto=#超文本传输协议\n"
                                    "http,auto=第二条\nhttp,-auto=已停用\nhttp,auto=http\n";
      const auto configure = [&](bool spell, int quota) {
        frontend.resetInputContext();
        RawConfig options;
        options.setValueByPath("SpellEnabled", spell ? "True" : "False");
        options.setValueByPath("Prediction", "False");
        options.setValueByPath("Learning", "True");
        options.setValueByPath("PageSize", "6");
        options.setValueByPath("SymbolsEnabled", "True");
        options.setValueByPath("FoldSymbolCandidates", "True");
        options.setValueByPath("FirstPageMixedEnglishQuota", std::to_string(quota));
        for (const auto *name : {"FirstPageSymbolQuota", "FirstPageAbbreviationQuota",
                                 "FirstPageCorrectionQuota", "FirstPageTwoKeyWordQuota",
                                 "LongWordCandidateLimit", "EnglishLongWordCandidateLimit"})
          options.setValueByPath(name, "0");
        instance.inputMethodEngine(ic)->setConfigForInputMethod(
            *instance.inputMethodEntry(ic), options);
      };
      const auto textList = [](const auto &words) {
        std::vector<std::string> result;
        for (const auto &item : words) result.push_back(item.text);
        return result;
      };
      const auto complete = [&] {
        const auto *bulk = ic->inputPanel().candidateList()->toBulk();
        const auto words = frontend.getCandidates(0, bulk->totalSize());
        FCITX_ASSERT(static_cast<int>(words.size()) == bulk->totalSize());
        return textList(words);
      };
      const auto commit = [&](int index, const std::string &expected) {
        commits.clear();
        FCITX_ASSERT(frontend.selectCandidate(index));
        FCITX_ASSERT(commits == std::vector<std::string>{expected}) << commits;
        FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
        commits.clear();
      };
      RawConfig savedPinyin, savedShuangpin;
      const auto restore = [&](const RawConfig &saved) {
        frontend.resetInputContext();
        instance.inputMethodEngine(ic)->setConfigForInputMethod(*instance.inputMethodEntry(ic), saved);
      };
      for (const auto *scheme : {"pinyin", "shuangpin"}) {
        instance.setCurrentInputMethod(ic, scheme, true);
        press(static_cast<KeySym>(0x0200e100));
        instance.inputMethodEngine(ic)->getConfigForInputMethod(*instance.inputMethodEntry(ic))->save(
            std::string_view(scheme) == "pinyin" ? savedPinyin : savedShuangpin);
        ic->setCapabilityFlags(CapabilityFlags(CapabilityFlag::Preedit) | CapabilityFlag::Sensitive);
        configure(true, 0);
        replace(fixed);
        candidates("http");
        const auto originalRow = frontend.getCandidateViewportSnapshot(6, true);
        auto expected = complete();
        FCITX_ASSERT(expected.size() > 6 && expected[3] == "http") << scheme;
        expected.insert(expected.begin() + 4, {"超文本传输协议", "第二条"});
        replace(fixed + automatic);
        // Refresh this very composition. Re-decoding from scratch can break
        // ties differently among hundreds of low-ranking Shuangpin results.
        press(FcitxKey_Left);
        FCITX_ASSERT(!contains(frontend.getCandidates(0, 256), "超文本传输协议"));
        press(FcitxKey_End);
        auto words = frontend.getCandidates(0, 256);
        const auto actual = complete();
        FCITX_ASSERT(actual.size() == expected.size()) << scheme << actual.size() << expected.size();
        for (size_t index = 0; index < expected.size(); ++index) {
          FCITX_ASSERT(actual[index] == expected[index])
              << scheme << " index " << index << " got " << actual[index] << " expected " << expected[index];
        }
        const auto row = frontend.getCandidateViewportSnapshot(6, true);
        FCITX_ASSERT(!contains(row.candidates, "http") &&
                     textList(row.candidates) == textList(originalRow.candidates))
            << scheme << textList(row.candidates) << textList(originalRow.candidates);
        FCITX_ASSERT(row.eligibleCount == originalRow.eligibleCount);
        commit(words[4].nativeIndex, "超文本传输协议");

        // Learn the actual spelling to make it eligible for the first row.
        // The original three fixed slots and the raw code must not move.
        ic->setCapabilityFlags(CapabilityFlags(CapabilityFlag::Preedit));
        configure(true, 1);
        replace(fixed);
        words = candidates("http");
        FCITX_ASSERT(words[3].text == "http");
        commit(words[3].nativeIndex, "http");
        words = candidates("http");
        const auto baseline = frontend.getCandidateViewportSnapshot(6, true);
        FCITX_ASSERT(baseline.candidates.size() >= 4 && baseline.candidates[3].text == "http")
            << scheme << textList(baseline.candidates);
        replace(fixed + automatic);
        words = candidates("http");
        const auto visible = frontend.getCandidateViewportSnapshot(6, true);
        const std::vector<std::string> prefix = {"甲", "乙", "丙", "http", "超文本传输协议", "第二条"};
        FCITX_ASSERT(textList(visible.candidates) == prefix) << textList(visible.candidates);
        FCITX_ASSERT(std::ranges::count(complete(), "http") == 1);
        FCITX_ASSERT(frontend.setCandidateViewportIfCurrent(visible.revision, 4, {0, 1, 2, 3}, -1));
        const auto list = ic->inputPanel().candidateList();
        FCITX_ASSERT(list->size() == 4 && list->candidate(3).text().toString() == "http");
        list->toPageable()->next();
        FCITX_ASSERT(list->candidate(0).text().toString() == "超文本传输协议");
        FCITX_ASSERT(list->candidate(1).text().toString() == "第二条");
        const auto expanded = frontend.getExpandedCandidates(4, 2, 4, {}, {0, 1, 2, 3});
        FCITX_ASSERT(expanded.size() == 2 && expanded[0].text == prefix[4] &&
                     expanded[1].text == prefix[5]);
        commit(expanded[0].nativeIndex, prefix[4]);

        // A zero English quota defers the entire run, even after learning.
        configure(true, 0);
        words = candidates("http");
        const auto limited = frontend.getCandidateViewportSnapshot(6, true);
        FCITX_ASSERT(limited.candidates.size() >= 4 && !contains(limited.candidates, "http") &&
                     !contains(limited.candidates, prefix[4]) && !contains(limited.candidates, prefix[5]))
            << scheme << textList(limited.candidates);
        FCITX_ASSERT(words.size() >= 6 && words[3].text == "http" && words[4].text == prefix[4] &&
                     words[5].text == prefix[5]);
        const int fourth = limited.candidates[3].nativeIndex;
        FCITX_ASSERT(fourth > 5);
        FCITX_ASSERT(frontend.setCandidateViewportIfCurrent(limited.revision, 4, {0, 1, 2, fourth}, -1));
        const auto paged = ic->inputPanel().candidateList();
        FCITX_ASSERT(paged->size() == 4 &&
                     paged->candidate(3).text().toString() == limited.candidates[3].text);
        paged->toPageable()->next();
        const auto rest = frontend.getExpandedCandidates(3, 3, 3, {fourth}, {0, 1, 2, fourth});
        FCITX_ASSERT(paged->size() >= 3 && rest.size() == 3);
        for (int i = 0; i < 3; ++i) {
          FCITX_ASSERT(paged->candidate(i).text().toString() == prefix[3 + i]);
          FCITX_ASSERT(rest[i].text == prefix[3 + i] && rest[i].nativeIndex == 3 + i);
        }
        commit(rest[2].nativeIndex, prefix[5]);

        ic->setCapabilityFlags(CapabilityFlags(CapabilityFlag::Preedit) | CapabilityFlag::Sensitive);
        configure(false, 0);
        replace("http,1=固定\nhttp,auto=超文本传输协议\nhttp,auto=第二条\n");
        words = candidates("http");
        FCITX_ASSERT(std::ranges::count(complete(), "http") == 0);
        FCITX_ASSERT(words.size() > 3 && words[0].text == "固定" &&
                     words[1].text == "超文本传输协议" && words[2].text == "第二条");
        FCITX_ASSERT(ic->inputPanel().candidateList()->candidate(1).text().toString() == words[1].text);
        commit(words[2].nativeIndex, "第二条");
        if (std::string_view(scheme) == "pinyin") restore(savedPinyin);
      }
      configure(true, -1);
      // Replacing two spelling suggestions must preserve the file order of
      // followers, including when the first page ends at their anchor.
      for (const auto &[first, second] :
           {std::pair{"bear", "near"}, std::pair{"near", "bear"}}) {
        replace(std::string("beat,auto=") + first + "\nbeat,auto=" + second + "\n");
        typeBwar();
        const auto words = frontend.getCandidates(0, 512);
        const auto anchor = std::ranges::find(words, "beat", &CandidateEntity::text);
        FCITX_ASSERT(std::distance(anchor, words.end()) >= 3);
        FCITX_ASSERT(anchor[1].text == first && anchor[2].text == second)
            << first << second << anchor[1].text << anchor[2].text;
        const int split = anchor->nativeIndex + 1;
        const auto snapshot = frontend.getCandidateViewportSnapshot(split, true);
        std::vector<int> visible;
        for (int i = 0; i < split; ++i) visible.push_back(i);
        FCITX_ASSERT(frontend.setCandidateViewportIfCurrent(snapshot.revision, split, visible, -1));
        const auto list = ic->inputPanel().candidateList();
        list->toPageable()->next();
        FCITX_ASSERT(list->size() >= 2 && list->candidate(0).text().toString() == first &&
                     list->candidate(1).text().toString() == second);
        const auto expanded = frontend.getExpandedCandidates(split, 2, split, {}, visible);
        FCITX_ASSERT(expanded.size() == 2 && expanded[0].text == first && expanded[1].text == second);
        commit(expanded[1].nativeIndex, second);
      }
      // A spelling replaced by a follower remains an anchor for other codes
      // that match the same compact input. Defer the entire chain together.
      for (const auto *chain : {"beat,auto=bear\nbear,auto=熊\n",
                                "bear,auto=熊\nbeat,auto=bear\n"}) {
        for (int quota : {-1, 0}) {
          configure(true, quota);
          replace("");
          typeBwar();
          const auto first = ic->inputPanel().candidateList()->candidate(0).text().toString();
          replace(chain);
          typeBwar();
          const auto words = frontend.getCandidates(0, 512);
          const auto beat = std::ranges::find(words, "beat", &CandidateEntity::text);
          FCITX_ASSERT(std::distance(beat, words.end()) >= 3 &&
                       beat[1].text == "bear" && beat[2].text == "熊") << textList(words);
          const auto initial = frontend.getCandidateViewportSnapshot(6, true);
          if (!quota) {
            for (const auto *word : {"beat", "bear", "熊"})
              FCITX_ASSERT(!contains(initial.candidates, word));
          }
          commits.clear();
          press(FcitxKey_space);
          FCITX_ASSERT(commits == std::vector<std::string>{first}) << commits << first;
          commits.clear();
          if (!quota) continue;
          for (int offset : {1, 2}) {
            typeBwar();
            const int split = beat->nativeIndex + offset;
            const auto snapshot = frontend.getCandidateViewportSnapshot(split, true);
            std::vector<int> visible;
            for (int i = 0; i < split; ++i) visible.push_back(i);
            FCITX_ASSERT(frontend.setCandidateViewportIfCurrent(snapshot.revision, split, visible, -1));
            const auto list = ic->inputPanel().candidateList();
            list->toPageable()->next();
            const auto expanded = frontend.getExpandedCandidates(split, 3 - offset, split, {}, visible);
            FCITX_ASSERT(expanded.size() == 3 - offset && list->size() >= 3 - offset);
            for (int i = 0; i < 3 - offset; ++i) {
              FCITX_ASSERT(list->candidate(i).text().toString() == beat[offset + i].text);
              FCITX_ASSERT(expanded[i].text == beat[offset + i].text);
            }
            commit(expanded.back().nativeIndex, "熊");
          }
        }
      }
      configure(true, -1);
      replace("beat,auto=bear\nbear,auto=beat\n");
      typeBwar();
      const auto cycle = complete();
      FCITX_ASSERT(std::ranges::count(cycle, "bear") == 1 && std::ranges::count(cycle, "beat") == 1);
      typeBwar();
      FCITX_ASSERT(complete() == cycle);
      replace("beat,auto=节拍\n");
      typeBwar(); // Group representatives bwar match the actual dictionary code beat.
      auto compact = frontend.getCandidates(0, 512);
      auto beat = std::ranges::find(compact, "beat", &CandidateEntity::text);
      FCITX_ASSERT(beat != compact.end() && std::next(beat) != compact.end() &&
                   std::next(beat)->text == "节拍");
      commit(std::next(beat)->nativeIndex, "节拍");
      frontend.resetInputContext();
      press(static_cast<KeySym>(0x0200e101));
      for (const char key : std::string_view("beat")) exactLetter(key);
      const auto exact = frontend.getCandidates(0, 512);
      const auto exactBeat = std::ranges::find(exact, "beat", &CandidateEntity::text);
      FCITX_ASSERT(exactBeat != exact.end() && std::next(exactBeat) != exact.end() &&
                   std::next(exactBeat)->text == "节拍");
      commit(std::next(exactBeat)->nativeIndex, "节拍");
      press(static_cast<KeySym>(0x0200e100));
      replace("HTTP,auto=大写跟随\nHTTP,-auto=大写停用\n");
      auto literal = candidates("HTTP");
      FCITX_ASSERT(literal.size() >= 2 && literal[0].text == "HTTP" &&
                   literal[1].text == "大写跟随" && !contains(literal, "大写停用"));
      commit(literal[1].nativeIndex, "大写跟随");
      restore(savedShuangpin);
      // Enable normal learning: selecting this source must not secretly leave
      // its Chinese value in the English history after deleting the source.
      ic->setCapabilityFlags(CapabilityFlags(CapabilityFlag::Preedit));
      instance.setCurrentInputMethod(ic, "pinyin", true);
      replace("b,1=点按单键\nbN,1=混合编码\nbn,1=小写编码\n");
      const auto nonTap = [&](KeySym sym) {
        const Key key(sym, KeyStates(KeyState::Virtual) | static_cast<KeyState>(1U << 23));
        frontend.keyEvent(key, false, 0);
        frontend.keyEvent(key, true, 0);
      };
      FCITX_ASSERT(contains(candidates("bN"), "混合编码"));
      FCITX_ASSERT(!hasPhrase("小写编码") && !hasPhrase("点按单键"));
      press(FcitxKey_Left);
      FCITX_ASSERT(!hasPhrase("点按单键") && !hasPhrase("混合编码"));
      press(FcitxKey_Delete);
      FCITX_ASSERT(hasPhrase("点按单键"));
      nonTap(FcitxKey_n);
      FCITX_ASSERT(!hasPhrase("小写编码"));
      press(FcitxKey_BackSpace);
      FCITX_ASSERT(hasPhrase("点按单键"));
      frontend.resetInputContext();
      nonTap(FcitxKey_b);
      FCITX_ASSERT(!hasPhrase("点按单键"));
      press(FcitxKey_n);
      FCITX_ASSERT(!hasPhrase("小写编码"));
      press(FcitxKey_Home);
      press(FcitxKey_Delete);
      press(FcitxKey_b);
      press(FcitxKey_End);
      FCITX_ASSERT(hasPhrase("小写编码"));
      replace("HTTP,1=超文本传输协议\nHTTZ,1=保留前缀候选\nHTTP,-1=禁用协议\n");
      for (const auto &code : {"H", "HtT", "HTT", "HtTp", "HTTPs", "http"}) {
        const auto partial = candidates(code);
        FCITX_ASSERT(!contains(partial, "超文本传输协议"));
        FCITX_ASSERT(!contains(partial, "保留前缀候选"));
      }
      auto words = candidates("HTTP");
      FCITX_ASSERT(!words.empty() && words.front().text == "超文本传输协议");
      FCITX_ASSERT(!contains(words, "禁用协议"));
      FCITX_ASSERT(frontend.selectCandidate(words.front().nativeIndex));
      replace("HTTZ,1=保留前缀候选\nHTTP,-1=禁用协议\n");
      for (const auto &code : {"H", "HtT", "HTTP"}) {
        words = candidates(code);
        FCITX_ASSERT(!contains(words, "超文本传输协议"));
        FCITX_ASSERT(!contains(words, "禁用协议"));
      }
      FCITX_ASSERT(contains(candidates("HTTZ"), "保留前缀候选"));
      FCITX_ASSERT(read(pinFile) == pins);
      replace(original);
      frontend.resetInputContext();
      ic->setCapabilityFlags(CapabilityFlags(CapabilityFlag::Preedit) |
                             CapabilityFlag::Sensitive);
    }
    instance.save();
    delete ic;
    instance.exit();
  });
  FCITX_ASSERT(instance.exec() == 0);
}

int main() {
  using namespace fcitx;
  const std::string addonBuild = TEST_CHINESE_ADDONS_BINARY_DIR;
  const auto phraseRoot = std::filesystem::temp_directory_path() /
                          ("fcitx-uppercase-english-" +
                           std::to_string(std::chrono::steady_clock::now()
                                              .time_since_epoch()
                                              .count()));
  std::filesystem::create_directories(phraseRoot / "pinyin");
  // Both instances expect punctuation keys to reach the client unchanged.
  const auto punctuation = phraseRoot / "punctuation/punc.mb.zh_CN";
  std::filesystem::create_directory(punctuation.parent_path());
  std::ofstream(punctuation).close();
  std::filesystem::create_directories(phraseRoot / "spell");
  std::filesystem::copy_file(TEST_ENGLISH_DICTIONARY,
                             phraseRoot / "spell/en_dict.fscd");
  {
    std::ofstream phrases(phraseRoot / "pinyin/customphrase");
    FCITX_ASSERT(phrases.good());
    phrases << "b,1=小写首字母\nn,1=小写次字母\nB,1=大写单键\nbn,1=双键词组\nBn,1=混合双键\n"
               "DNS,1=DNS 服务器\n"
               "DNS,2=DNS 服务器\n"
               "DNA,1=DNA\n"
               "jiance,1=检测\n"
               "DNS,-1=禁用的短语\n"
               "ma,1=#码\n"
               "ma,3=用户短语\n"
               "ma,4=保留短语\n"
               "ma,-1=已禁用\n"
               "ba,1=用户短语\n";
  }
  // Keep the fixture's addon and data paths while allowing isolated user saves.
  const auto addonDirs = addonBuild + "/bin:" +
                         StandardPaths::fcitxPath("addondir").string();
  const auto dataDirs = phraseRoot.string() + ":" + addonBuild + "/test:" +
                        addonBuild + "/im:" + addonBuild + "/modules:"
                        TEST_CHINESE_ADDONS_SOURCE_DIR "/im:" +
                        StandardPaths::fcitxPath("pkgdatadir").string() + ":" +
                        StandardPaths::fcitxPath("pkgdatadir", "testing").string();
  setEnvironment("SKIP_FCITX_PATH", "1");
  setEnvironment("SKIP_FCITX_USER_PATH", "0");
  setEnvironment("SKIP_FCITX_SYSTEM_PATH", "0");
  setEnvironment("FCITX_ADDON_DIRS", addonDirs.c_str());
  setEnvironment("FCITX_DATA_DIRS", dataDirs.c_str());
  for (const auto *variable : {"XDG_CONFIG_HOME", "XDG_DATA_HOME",
                               "XDG_CACHE_HOME", "XDG_CONFIG_DIRS", "XDG_DATA_DIRS",
                               "FCITX_CONFIG_HOME", "FCITX_CONFIG_DIRS",
                               "FCITX_DATA_HOME"}) {
    setEnvironment(variable, (phraseRoot / variable).string().c_str());
  }
  const auto &paths = StandardPaths::global();
  FCITX_ASSERT(paths.userDirectory(StandardPathsType::PkgData) ==
               phraseRoot / "FCITX_DATA_HOME");
  FCITX_ASSERT(paths.userDirectory(StandardPathsType::PkgConfig) ==
               phraseRoot / "FCITX_CONFIG_HOME");
  FCITX_ASSERT(paths.locate(StandardPathsType::PkgData, "pinyin/customphrase") ==
               phraseRoot / "pinyin/customphrase");
  FCITX_ASSERT(paths.locate(StandardPathsType::PkgData, "spell/en_dict.fscd") ==
               phraseRoot / "spell/en_dict.fscd");
  FCITX_ASSERT(paths.locate(StandardPathsType::PkgData,
                            "punctuation/punc.mb.zh_CN") ==
               punctuation);
  runTest(false);
  const auto pins = phraseRoot / "FCITX_DATA_HOME/pinyin/compact-pins";
  const auto candidatePins =
      phraseRoot / "FCITX_DATA_HOME/pinyin/candidate-pins";
  FCITX_ASSERT(std::filesystem::file_size(pins) > 0);
  FCITX_ASSERT(std::filesystem::file_size(candidatePins) > 0);
  FCITX_ASSERT(!std::filesystem::exists(
      phraseRoot / "FCITX_DATA_HOME/pinyin/customphrase"));
  FCITX_ASSERT(std::filesystem::is_regular_file(
      phraseRoot / "FCITX_DATA_HOME/pinyin/user.history"));
  // A fresh Instance parses the addon arguments again.
#ifdef __APPLE__
  optreset = 1;
  optind = 1;
#else
  optind = 0;
#endif
  runTest(true);
  {
    std::ifstream in(pins);
    const std::string serialized{std::istreambuf_iterator<char>(in), {}};
    FCITX_ASSERT(serialized.ends_with(",-1=@小写首字母\n"));
    FCITX_ASSERT(std::ranges::count(serialized, '\n') == 1);
  }
  {
    std::ifstream in(candidatePins);
    const std::string serialized{std::istreambuf_iterator<char>(in),
                                 std::istreambuf_iterator<char>()};
    FCITX_ASSERT(serialized.find(",-1=@#码") != std::string::npos);
    FCITX_ASSERT(serialized.find(",-1=@用户短语") != std::string::npos);
    FCITX_ASSERT(serialized.find(",1=ni:泥") == std::string::npos);
    FCITX_ASSERT(serialized.find(",-1=@泥") != std::string::npos);
    FCITX_ASSERT(serialized.find(",-1=@#米") != std::string::npos);
    FCITX_ASSERT(serialized.find(",-1=@#orange") != std::string::npos);
    FCITX_ASSERT(serialized.find(",1=:orange") == std::string::npos);
    FCITX_ASSERT(serialized.find("已禁用") == std::string::npos);
    FCITX_ASSERT(!std::filesystem::exists(
        phraseRoot / "FCITX_DATA_HOME/pinyin/customphrase"));
  }
  std::filesystem::remove_all(phraseRoot);
  return 0;
}
