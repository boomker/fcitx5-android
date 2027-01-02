/* SPDX-License-Identifier: LGPL-2.1-or-later */
#include "pinyin.h"
#include <fstream>
#include <libime/pinyin/shuangpinprofile.h>
#include <map>
#include <tuple>
#include <vector>
using namespace fcitx;

// Missing custom files silently fall back to Ziranma: compare actual mappings.
void checkLearnedEnglishProfile(InputContext *ic, const std::string &profile,
                                bool compact) {
  const auto *property =
      static_cast<PinyinState *>(ic->property("pinyinState"));
  FCITX_ASSERT(property && property->groupedInput_ == compact);
  FCITX_ASSERT(!property->englishInput_ && property->literalInput_.empty());
  const auto &state = *property;
  if (profile == "Xiaohe" && !compact && state.context_.userInput() == "buff") {
    // Two complete Shuangpin pairs have englishNess == 0. The learned
    // completion must still be generated on this ordinary input path.
    FCITX_ASSERT(
        state.context_.preeditWithCursor(libime::PinyinPreeditMode::RawText)
            .first == "bu ff");
  }
  if (profile == "Pinyin") {
    FCITX_ASSERT(!state.context_.useShuangpin());
    return;
  }
  const std::map<std::string, libime::ShuangpinBuiltinProfile> builtins{
      {"Xiaohe", libime::ShuangpinBuiltinProfile::Xiaohe},
      {"MS", libime::ShuangpinBuiltinProfile::MS},
      {"Ziguang", libime::ShuangpinBuiltinProfile::Ziguang},
      {"GB", libime::ShuangpinBuiltinProfile::GB},
      {"Ziranma", libime::ShuangpinBuiltinProfile::Ziranma},
      {"ABC", libime::ShuangpinBuiltinProfile::ABC},
      {"Zhongwenzhixing", libime::ShuangpinBuiltinProfile::Zhongwenzhixing},
      {"PinyinJiajia", libime::ShuangpinBuiltinProfile::PinyinJiajia}};
  std::unique_ptr<libime::ShuangpinProfile> expected;
  if (profile == "Custom") {
    std::ifstream in(TEST_SHOUDAO);
    expected = std::make_unique<libime::ShuangpinProfile>(in);
  } else
    expected = std::make_unique<libime::ShuangpinProfile>(builtins.at(profile));
  const auto actual =
      compact ? state.groupedSourceProfile_ : state.context_.shuangpinProfile();
  const auto table = [](const libime::ShuangpinProfile &source) {
    std::vector<std::tuple<std::string, int, int>> result;
    for (const auto &[code, syllables] : source.table())
      for (const auto &[syllable, flags] : syllables)
        if (flags == libime::PinyinFuzzyFlag::None)
          result.emplace_back(code, static_cast<int>(syllable.initial()),
                              static_cast<int>(syllable.final()));
    return result;
  };
  FCITX_ASSERT(actual && table(*actual) == table(*expected)) << profile;
}
