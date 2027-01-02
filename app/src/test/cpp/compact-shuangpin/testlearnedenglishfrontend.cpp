/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include "../../../main/cpp/androidfrontend/androidfrontend.cpp"
#include <algorithm>
#include <array>
#include <chrono>
#include <fcitx-utils/charutils.h>
#include <fcitx-utils/environ.h>
#include <fcitx-utils/standardpaths.h>
#include <fcitx/focusgroup.h>
#include <fcitx/inputmethodgroup.h>
#include <fcitx/inputmethodmanager.h>
#include <filesystem>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <libime/core/historybigram.h>
#include <libime/pinyin/shuangpinprofile.h>
#include <map>
#include <spell_public.h>
#include <sys/wait.h>
#include <unistd.h>

void checkLearnedEnglishProfile(fcitx::InputContext *, const std::string &,
                                bool);

namespace {
using namespace fcitx;
namespace files = std::filesystem;
constexpr std::array prefixes{"b", "bu", "buf", "buff", "buffe", "buffer"};
const std::vector<std::string> groups{"q",  "we", "rt", "y",  "u",  "io",
                                      "p",  "a",  "sd", "fg", "h",  "jk",
                                      "l;", "z",  "xc", "v",  "bn", "m"};
bool english(std::string_view word) {
  return !word.empty() && std::ranges::all_of(word, [](char c) {
    return charutils::islower(c) || charutils::isupper(c);
  });
}
void isolate(const files::path &root, bool custom) {
  for (const auto *dir :
       {"fixture/spell", "fixture/punctuation", "FCITX_CONFIG_HOME/pinyin"})
    files::create_directories(root / dir);
  files::copy_file(TEST_ENGLISH_DICTIONARY, root / "fixture/spell/en_dict.fscd",
                   files::copy_options::overwrite_existing);
  std::ofstream(root / "fixture/punctuation/punc.mb.zh_CN").close();
  if (custom)
    files::copy_file(TEST_SHOUDAO, root / "FCITX_CONFIG_HOME/pinyin/sp.dat",
                     files::copy_options::overwrite_existing);
  const std::string build = TEST_CHINESE_ADDONS_BINARY_DIR;
  const auto addonDirs =
      build + "/bin:" + StandardPaths::fcitxPath("addondir").string();
  const auto dataDirs =
      (root / "fixture").string() + ":" + build + "/test:" + build +
      "/im:" + build + "/modules:" TEST_CHINESE_ADDONS_SOURCE_DIR "/im:" +
      StandardPaths::fcitxPath("pkgdatadir").string() + ":" +
      StandardPaths::fcitxPath("pkgdatadir", "testing").string();
  setEnvironment("SKIP_FCITX_PATH", "1");
  setEnvironment("SKIP_FCITX_USER_PATH", "0");
  setEnvironment("SKIP_FCITX_SYSTEM_PATH", "0");
  setEnvironment("FCITX_ADDON_DIRS", addonDirs.c_str());
  setEnvironment("FCITX_DATA_DIRS", dataDirs.c_str());
  for (const auto *var :
       {"XDG_CONFIG_HOME", "XDG_DATA_HOME", "XDG_CACHE_HOME", "XDG_CONFIG_DIRS",
        "XDG_DATA_DIRS", "FCITX_CONFIG_HOME", "FCITX_CONFIG_DIRS",
        "FCITX_DATA_HOME"}) {
    const auto dir = root / var;
    files::create_directories(dir);
    setEnvironment(var, dir.c_str());
  }
  // Exercise the engine's own Password guard even when a client permits IME
  // use there; otherwise Fcitx bypasses it through keyboard-us entirely.
  std::ofstream(root / "FCITX_CONFIG_HOME/config")
      << "[Behavior]\nAllowInputMethodForPassword=True\n";
  FCITX_ASSERT(StandardPaths::global().userDirectory(
                   StandardPathsType::PkgData) == root / "FCITX_DATA_HOME");
  if (custom)
    FCITX_ASSERT(StandardPaths::global().locate(StandardPathsType::PkgConfig,
                                                "pinyin/sp.dat") ==
                 root / "FCITX_CONFIG_HOME/pinyin/sp.dat");
}
libime::HistoryBigram diskHistory(const files::path &root) {
  libime::HistoryBigram history;
  std::ifstream in(root / "FCITX_DATA_HOME/pinyin/user.history",
                   std::ios::binary);
  if (in)
    history.load(in);
  return history;
}
void run(const files::path &root, const std::string &profile, bool compact,
         bool reload) {
  isolate(root, profile == "Custom");
  char arg0[] = "testlearnedenglishfrontend", arg1[] = "--disable=all";
  char arg2[] =
      "--enable=pinyin,pinyinhelper,punctuation,spell,quickphrase,testim";
  char *argv[] = {arg0, arg1, arg2};
  Instance instance(3, argv);
  instance.addonManager().registerDefaultLoader(nullptr);
  instance.eventDispatcher().schedule([&] {
    FCITX_ASSERT(instance.addonManager().addon("pinyin", true));
    auto group = instance.inputMethodManager().currentGroup();
    group.inputMethodList().clear();
    for (const auto *name : {"keyboard-us", "pinyin", "shuangpin"})
      group.inputMethodList().emplace_back(name);
    group.setDefaultInputMethod("");
    instance.inputMethodManager().setGroup(std::move(group));
    AndroidFrontend frontend(&instance);
    std::vector<std::string> commits;
    frontend.setCommitStringCallback(
        [&](const std::string &text, int, bool) { commits.push_back(text); });
    frontend.activateInputContext(26, "learned-english-regression");
    auto *ic = frontend.activeInputContext();
    ic->setCapabilityFlags(CapabilityFlag::Preedit);
    frontend.focusInputContext(true);
    instance.setCurrentInputMethod(
        ic, profile == "Pinyin" ? "pinyin" : "shuangpin", true);
    frontend.setCandidatePagingMode(0);
    RawConfig config;
    config.setValueByPath("ShuangpinProfile", profile == "GB" ? "GB Standard"
                                              : profile == "Pinyin" ? "Xiaohe"
                                                                    : profile);
    config.setValueByPath("Learning", "True");
    config.setValueByPath("SpellEnabled", "True");
    config.setValueByPath("Prediction", "False");
    config.setValueByPath("PageSize", "7");
    config.setValueByPath("EnglishLongWordCandidateLimit", "3");
    const auto configure = [&] {
      frontend.resetInputContext();
      instance.inputMethodEngine(ic)->setConfigForInputMethod(
          *instance.inputMethodEntry(ic), config);
    };
    configure();
    const auto press = [&](KeySym sym) {
      frontend.keyEvent(Key(sym, KeyState::Virtual), false, 0);
      frontend.keyEvent(Key(sym, KeyState::Virtual), true, 0);
    };
    const auto candidates = [&](const std::string &code) {
      frontend.resetInputContext();
      instance.setCurrentInputMethod(
          ic, profile == "Pinyin" ? "pinyin" : "shuangpin", true);
      FCITX_ASSERT(instance.inputMethodEntry(ic)->uniqueName() ==
                   (profile == "Pinyin" ? "pinyin" : "shuangpin"));
      press(static_cast<KeySym>(compact ? 0x0200e101 : 0x0200e100));
      for (const char c : code) {
        if (compact) {
          const auto it = std::ranges::find_if(groups, [c](const auto &g) {
            return g.find(c) != std::string::npos;
          });
          FCITX_ASSERT(it != groups.end());
          press(static_cast<KeySym>(0x0200e000 + (it - groups.begin())));
        } else
          press(static_cast<KeySym>(c));
      }
      const auto result = frontend.getCandidates(0, 20000);
      checkLearnedEnglishProfile(ic, profile, compact);
      return result;
    };
    const auto words = [&](const std::string &code) {
      std::vector<std::string> result;
      for (const auto &candidate : candidates(code))
        if (english(candidate.text))
          result.push_back(candidate.text);
      return result;
    };
    const auto frequency = [&](std::string_view word) {
      instance.save();
      return diskHistory(root).rawUnigramFrequency({word, ""});
    };
    const auto select = [&](const std::string &word, int count,
                            bool learn = true, const std::string &code = "") {
      for (int i = 0; i < count; ++i) {
        const auto list = candidates(code.empty() ? word : code);
        const auto it = std::ranges::find(list, word, &CandidateEntity::text);
        FCITX_ASSERT(it != list.end())
            << profile << " missing selectable " << word;
        const auto before = commits.size();
        const auto oldFrequency = frequency(word);
        FCITX_ASSERT(frontend.selectCandidate(it->nativeIndex));
        FCITX_ASSERT(commits.size() == before + 1 && commits.back() == word);
        FCITX_ASSERT(ic->inputPanel().clientPreedit().empty());
        FCITX_ASSERT(frequency(word) == oldFrequency + learn);
      }
    };
    const auto checkPrefixes = [&](bool learned) {
      for (const auto *prefix : prefixes) {
        const auto result = words(prefix);
        const auto length = std::string_view(prefix).size();
        FCITX_ASSERT(std::ranges::count(result, "buffer") <= 1);
        FCITX_ASSERT(std::ranges::count_if(result, [&](const auto &word) {
                       return word.size() > length;
                     }) <= 3);
        if (length < 3)
          FCITX_ASSERT(std::ranges::find(result, "buffer") == result.end());
        else if (learned) {
          FCITX_ASSERT(!result.empty() && result.front() == "buffer")
              << profile << (compact ? "18" : "26") << " missing/rank "
              << prefix << ": " << result;
          const auto page = ic->inputPanel().candidateList();
          bool visible = false;
          for (int i = 0; page && i < page->size(); ++i)
            visible |= page->candidate(i).text().toString() == "buffer";
          FCITX_ASSERT(visible)
              << prefix << " learned completion deferred from first page";
        }
        FCITX_ASSERT(std::ranges::find(result, "bufzzinvalidenglish") ==
                     result.end());
        FCITX_ASSERT(std::ranges::find(result, "bufzz") == result.end());
        FCITX_ASSERT(std::ranges::find(result, "Buffer") == result.end());
      }
    };
    // Compare cold English lists after training and again in a new process.
    const auto privateLists = [&](bool write) {
      for (auto flag : {CapabilityFlag::Sensitive, CapabilityFlag::Password}) {
        ic->setCapabilityFlags(CapabilityFlags(CapabilityFlag::Preedit) | flag);
        const auto path =
            root / (flag == CapabilityFlag::Sensitive ? "sensitive.txt"
                                                      : "password.txt");
        std::ofstream out;
        std::ifstream in;
        if (write)
          out.open(path);
        else
          in.open(path);
        for (const auto *prefix : prefixes) {
          const auto result = words(prefix);
          if (write) {
            out << result.size() << '\n';
            for (const auto &word : result)
              out << std::quoted(word) << '\n';
          } else {
            size_t size = 0;
            in >> size;
            std::vector<std::string> expected(size);
            for (auto &word : expected)
              in >> std::quoted(word);
            FCITX_ASSERT(in && result == expected)
                << profile << " private history leak " << prefix;
          }
        }
        if (!write)
          select("buffer", 1, false);
      }
      ic->setCapabilityFlags(CapabilityFlag::Preedit);
    };
    if (!reload) {
      FCITX_ASSERT(frequency("buffer") == 0);
      checkPrefixes(false);
      privateLists(true);
      if (!compact) {
        auto *spell = instance.addonManager().addon("spell", true);
        FCITX_ASSERT(spell);
        // A learned word outside Spell's top-k must be recalled before
        // truncation, even when Chinese parsing disables Spell entirely.
        for (const auto *prefix : {"buf", "buffe"}) {
          const auto hints = spell->call<ISpell::hintWithProvider>(
              "en", SpellProvider::Custom, prefix, 1);
          FCITX_ASSERT(std::ranges::find(hints, "buffer") == hints.end());
        }
      }
      select("buffer", 10);
      // RED on old code: exact buffer selects/learns, shorter prefixes do not.
      checkPrefixes(true);
      select("buffet", 11);
      const auto competing = words("buff");
      FCITX_ASSERT(std::ranges::find(competing, "buffet") <
                   std::ranges::find(competing, "buffer"));
      select("buffer", 2);
      checkPrefixes(true);
      select("bug", 13);
      if (compact) {
        const auto competing = words("buf"); // [bn][u][fg] also spells bug.
        FCITX_ASSERT(std::ranges::find(competing, "bug") <
                     std::ranges::find(competing, "buffer"));
      }
      // Also select an actual prefix completion: it must consume the entire
      // input, commit once, and learn through the same candidate callback.
      select("buffer", 2, true, "buf");
    } else {
      FCITX_ASSERT(frequency("buffer") == 14);
      FCITX_ASSERT(frequency("buffet") == 11);
      FCITX_ASSERT(frequency("bug") == 13);
    }
    checkPrefixes(true);
    privateLists(false);
    FCITX_ASSERT(frequency("buffer") == 14);
    config.setValueByPath("EnglishLongWordCandidateLimit", "0");
    configure();
    for (const auto *code : prefixes) {
      const auto result = words(code);
      FCITX_ASSERT(std::ranges::none_of(result, [&](const auto &word) {
        return word.size() > std::string_view(code).size();
      }));
      if (std::string_view(code) == "buffer")
        FCITX_ASSERT(std::ranges::count(result, "buffer") == 1);
    }
    config.setValueByPath("EnglishLongWordCandidateLimit", "3");
    if (!compact) {
      if (!reload) {
        select("class", 20);
        select("classic", 10);
      } else {
        FCITX_ASSERT(frequency("class") == 20);
        FCITX_ASSERT(frequency("classic") == 11);
      }
      config.setValueByPath("EnglishLongWordCandidateLimit", "1");
      configure();
      const auto result = words("class");
      FCITX_ASSERT(std::ranges::count(result, "class") == 1);
      FCITX_ASSERT(std::ranges::count(result, "classic") == 1)
          << profile
          << " exact word consumed the completion budget: " << result;
      FCITX_ASSERT(std::ranges::count_if(result, [](const auto &word) {
                     return word.size() > 5;
                   }) == 1);
      FCITX_ASSERT(frequency("classes") == 0);
      FCITX_ASSERT(std::ranges::find(result, "classes") == result.end());
      if (!reload)
        select("classic", 1, true, "class");
      config.setValueByPath("EnglishLongWordCandidateLimit", "3");
    }
    config.setValueByPath("SpellEnabled", "False");
    configure();
    for (const auto *code : prefixes) {
      const auto result = words(code);
      // Letter symbols (e.g. B) are independent of English spelling.
      for (const auto *word : {"buffer", "buffet", "bug"})
        FCITX_ASSERT(std::ranges::find(result, word) == result.end());
    }
    frontend.resetInputContext();
    instance.save();
    delete ic;
    instance.exit();
  });
  FCITX_ASSERT(instance.exec() == 0);
}
} // namespace
int main(int argc, char **argv) {
  if (argc == 6 && std::string_view(argv[1]) == "--phase") {
    run(argv[2], argv[3], std::string_view(argv[4]) == "18",
        std::string_view(argv[5]) == "reload");
    return 0;
  }
  FCITX_ASSERT(argc == 3);
  const auto root =
      files::temp_directory_path() /
      ("fcitx-learned-english-" + std::to_string(getpid()) + "-" +
       std::to_string(
           std::chrono::steady_clock::now().time_since_epoch().count()));
  files::create_directories(root);
  const auto executable = files::absolute(argv[0]).string();
  for (const auto *phase : {"train", "reload"}) {
    const auto pid = fork();
    FCITX_ASSERT(pid >= 0);
    if (pid == 0) {
      execl(executable.c_str(), executable.c_str(), "--phase", root.c_str(),
            argv[1], argv[2], phase, nullptr);
      _exit(127);
    }
    int status = 0;
    FCITX_ASSERT(waitpid(pid, &status, 0) == pid);
    if (!WIFEXITED(status) || WEXITSTATUS(status) != 0) {
      std::cerr << "Retained failing fixture: " << root << '\n';
      return 1;
    }
    if (std::string_view(phase) == "train") {
      // Adversarial supplemental history cannot create arbitrary words or
      // leak differently cased spellings through lowercase recall.
      auto history = diskHistory(root);
      for (int i = 0; i < 20; ++i) {
        history.addWithCode({{"bufzzinvalidenglish", ""}});
        history.addWithCode({{"bufzz", ""}});
        history.addWithCode({{"Buffer", ""}});
      }
      if (std::string_view(argv[2]) == "26" &&
          (std::string_view(argv[1]) == "Pinyin" ||
           std::string_view(argv[1]) == "Xiaohe")) {
        // Keep learned legal targets recallable after loading dense, mostly
        // invalid histories sharing buf and the contraction alias prefix i.
        for (int i = 0; i < 20000; ++i) {
          std::string suffix;
          for (int value = i, j = 0; j < 4; ++j, value /= 26)
            suffix += char('a' + value % 26);
          history.addWithCode({{"buf" + suffix, ""}});
          history.addWithCode({{"i" + suffix, ""}});
        }
        FCITX_ASSERT(history.rawUnigramFrequencies("buf").size() >= 20000);
        FCITX_ASSERT(history.rawUnigramFrequencies("i").size() >= 20000);
      }
      std::ofstream out(root / "FCITX_DATA_HOME/pinyin/user.history",
                        std::ios::binary);
      history.save(out);
    }
  }
  files::remove_all(root);
}
