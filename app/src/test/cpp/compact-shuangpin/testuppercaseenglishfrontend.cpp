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
#include <string>
#include <string_view>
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
    if (reload) {
      ic->setCapabilityFlags(CapabilityFlags(CapabilityFlag::Preedit));
      typeBwar();
      assertMixedHomepageEnglish("beat");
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
      checkDeferredCompletion("key", "keyboard");
    }
    frontend.resetInputContext();
    press(static_cast<KeySym>(0x0200e101));
    // The H, A, P keys match happened, which outranks happen by frequency.
    // The shorter completion should still get the homepage slot.
    for (int index : {10, 7, 6})
      groupKey(index);
    checkDeferredCompletion("happen", "happened");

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
    const auto dnsPrefix = [&frontend](const std::string &prefix) {
      const auto candidates = frontend.getCandidates(0, 256);
      FCITX_ASSERT(std::any_of(candidates.begin(), candidates.end(),
                               [](const auto &candidate) {
                                 return candidate.text == "DNS 服务器";
                               })) << "Mixed phrase was missing for prefix " << prefix;
    };
    const auto checkDnsPrefixes = [&frontend, &press, &popupLetter, &dnsPrefix, ic](
                                     const std::string &prefix) {
      frontend.resetInputContext();
      press(static_cast<KeySym>(0x0200e101));
      for (size_t i = 0; i < prefix.size(); ++i) {
        popupLetter(prefix[i]);
        FCITX_ASSERT(ic->inputPanel().clientPreedit().toString() ==
                     prefix.substr(0, i + 1));
        dnsPrefix(prefix.substr(0, i + 1));
      }
    };
    checkDnsPrefixes("DNS");
    checkDnsPrefixes("dns");
    frontend.resetInputContext();
    press(static_cast<KeySym>(0x0200e101));
    for (const auto letter : std::string("DNS"))
      popupLetter(letter);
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

    const auto selectExpandedWord = [&](const std::string &word) {
      const auto candidates = frontend.getCandidates(0, 256);
      const auto candidate = std::ranges::find_if(candidates, [&](const auto &c) {
        return c.text == word;
      });
      FCITX_ASSERT(candidate != candidates.end()) << "Missing " << word;
      FCITX_ASSERT(commits.empty()) << commits;
      FCITX_ASSERT(frontend.selectCandidate(candidate->nativeIndex)) << word;
      FCITX_ASSERT(commits == std::vector<std::string>{word}) << commits;
      commits.clear();
    };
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
  std::filesystem::create_directories(phraseRoot / "spell");
  std::filesystem::copy_file(TEST_ENGLISH_DICTIONARY,
                             phraseRoot / "spell/en_dict.fscd");
  {
    std::ofstream phrases(phraseRoot / "pinyin/customphrase");
    FCITX_ASSERT(phrases.good());
    phrases << "DNS,1=DNS 服务器\n"
               "DNS,2=DNS 服务器\n"
               "DNA,1=DNA\n"
               "jiance,1=检测\n"
               "DNS,-1=禁用的短语\n";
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
  runTest(false);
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
  std::filesystem::remove_all(phraseRoot);
  return 0;
}
