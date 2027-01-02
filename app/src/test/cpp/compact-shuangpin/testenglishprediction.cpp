/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
#include "radixtrie.h"
#include "spell-custom-dict-format.h"
#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <fcitx-utils/endian_p.h>
#include <fcitx-utils/log.h>
#include <fcitx-utils/unixfd.h>
#include <fcntl.h>
#include <limits>
#include <optional>
#include <sstream>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "englishprediction.h"

namespace {
uint16_t cost(uint16_t frequency) {
  return fcitx::encodeFreqCost(fcitx::ceffToFreqCost(frequency));
}

std::string
dictionary(const std::vector<std::pair<std::string, uint16_t>> &entries) {
  fcitx::RadixTrieBuilder builder;
  std::string pool;
  std::vector<uint32_t> keyChars;
  size_t maxKeyChars = 0;
  for (const auto &[word, encodedCost] : entries) {
    auto key = fcitx::foldLowerUtf8(word, &keyChars);
    maxKeyChars = std::max(maxKeyChars, keyChars.size());
    const auto offset = static_cast<uint32_t>(pool.size());
    const auto add = [&](uint8_t flags) {
      const auto length = static_cast<uint16_t>(word == key ? 0 : word.size());
      if (length && pool.size() == offset) {
        pool += word;
      }
      builder.add(key,
                  fcitx::packSpellWordRef(length ? offset : 0, length, flags),
                  encodedCost);
    };
    // Keep empty keys only to exercise malformed dictionaries.
    const bool apostrophe = key.find('\'') != std::string::npos;
    add(apostrophe ? fcitx::kSpellWordFlagHasApostrophe : 0);
    if (apostrophe) {
      std::erase(key, '\'');
      if (!key.empty()) {
        add(fcitx::kSpellWordFlagApostropheOmitted);
      }
    }
  }
  const auto trie = builder.serialize();
  fcitx::SpellDictHeader header{};
  std::ranges::copy(fcitx::kSpellDictBinMagic, header.magic.begin());
  header.trieBytes = htole32(static_cast<uint32_t>(trie.size()));
  header.stringPoolBytes = htole32(static_cast<uint32_t>(pool.size()));
  header.maxKeyChars = htole32(static_cast<uint32_t>(maxKeyChars));
  std::string result(sizeof(header), '\0');
  std::memcpy(result.data(), &header, sizeof(header));
  result.append(reinterpret_cast<const char *>(trie.data()), trie.size());
  result += pool;
  return result;
}

void setLittleEndian32(std::string &bytes, size_t offset, uint32_t value) {
  FCITX_ASSERT(offset + sizeof(value) <= bytes.size());
  value = htole32(value);
  std::memcpy(bytes.data() + offset, &value, sizeof(value));
}

std::vector<std::string>
words(const std::vector<fcitx::EnglishPrediction> &matches) {
  std::vector<std::string> result;
  for (const auto &match : matches)
    result.push_back(match.word);
  return result;
}
} // namespace

int main() {
  fcitx::EnglishPredictor predictor;
  const auto data = dictionary({{"willow", cost(60000)},
                                {"Will", cost(100)},
                                {"well", cost(200)},
                                {"hello", cost(300)},
                                {"he", cost(1)},
                                {"willful", cost(400)},
                                {"custom", cost(500)},
                                {"customer", cost(600)},
                                {"cushion", cost(700)},
                                {"ordinary", cost(50000)},
                                {"unusual", cost(49900)},
                                {"homepage", cost(62000)},
                                {"almosthome", cost(61900)}});
  std::istringstream valid(data);
  FCITX_ASSERT(predictor.load(valid));
  // Short and low-frequency words belong to the full dictionary too.
  FCITX_ASSERT(predictor.contains("he"));
  FCITX_ASSERT(predictor.contains("will"));
  FCITX_ASSERT(!predictor.contains("wil"));
  FCITX_ASSERT(!predictor.contains("wall"));
  FCITX_ASSERT(!predictor.contains(""));
  FCITX_ASSERT(!predictor.contains("我"));
  FCITX_ASSERT(predictor.isCommon("ordinary"));
  FCITX_ASSERT(!predictor.isCommon("unusual"));
  FCITX_ASSERT(predictor.isCommon("ordinary", false));
  FCITX_ASSERT(!predictor.isCommon("ordinary", true));
  FCITX_ASSERT(predictor.isCommon("homepage", true));
  FCITX_ASSERT(!predictor.isCommon("almosthome", true));
  FCITX_ASSERT(!predictor.isCommon("he", false));
  FCITX_ASSERT(words(predictor.match({"h", "we"}, 10)) ==
               std::vector<std::string>({"he", "hello"}));
  auto exactOnly = predictor.match(
      {"hh", "we"}, 10,
      [](const fcitx::EnglishPrediction &match) {
        FCITX_ASSERT(match.word.size() == 2);
        return true;
      },
      std::nullopt, {}, true);
  FCITX_ASSERT(words(exactOnly) == std::vector<std::string>({"he"}));
  FCITX_ASSERT(words(predictor.match({"h", "we", "l", "l", "io"}, 10)) ==
               std::vector<std::string>({"hello"}));
  FCITX_ASSERT(words(predictor.match({"w", "io", "l", "l"}, 10)) ==
               std::vector<std::string>({"will", "willow", "willful"}));
  FCITX_ASSERT(words(predictor.match({"w", "we", "l", "l"}, 10)) ==
               std::vector<std::string>({"well"}));
  FCITX_ASSERT(words(predictor.match({"w", "i", "l", "l"}, 1)) ==
               std::vector<std::string>({"will"}));
  FCITX_ASSERT(words(predictor.match({"c", "u", "*", "m"}, 10)) ==
               std::vector<std::string>({"custom"}));
  FCITX_ASSERT(words(predictor.match({"c", "u", "*", "s", "t", "o", "m"},
                                     10)) ==
               std::vector<std::string>({"custom"}));
  FCITX_ASSERT(words(predictor.match({"xc", "u", "*", "io", "m"}, 10)) ==
               std::vector<std::string>({"custom"}));
  FCITX_ASSERT(predictor.match({"*"}, 10).empty());
  FCITX_ASSERT(predictor.match({"c", "u", "*", "m", "m"}, 10).empty());
  FCITX_ASSERT(words(predictor.match({"w", "*", "l"}, 1, {}, std::nullopt,
                                     {{"will", 5}, {"willow", 10}})) ==
               std::vector<std::string>({"will"}));
  const fcitx::EnglishPredictor::LearnedFrequencies learned{
      {"will", 30}, {"willful", 2}, {"willow", 1}, {"well", 99}};
  FCITX_ASSERT(words(predictor.match({"w", "i", "l", "l", "*"}, 1, {},
                                     std::nullopt, learned)) ==
               std::vector<std::string>({"willful"}));
  FCITX_ASSERT(words(predictor.match({"w", "i", "l", "l", "*"}, 3, {},
                                     std::nullopt, learned)) ==
               std::vector<std::string>({"willful", "willow", "will"}));
  FCITX_ASSERT(
      words(predictor.match({"w", "i", "l", "l", "*"}, 1, {}, 6, learned)) ==
      std::vector<std::string>({"willow", "willful"}));
  FCITX_ASSERT(predictor.match({}, 10).empty());
  FCITX_ASSERT(predictor.match({"w", ""}, 10).empty());
  FCITX_ASSERT(predictor.match({"w"}, 0).empty());
  FCITX_ASSERT(predictor.match({"q", "z"}, 10).empty());

  {
    fcitx::EnglishPredictor recall;
    std::istringstream data(dictionary({{"class", 1000},
                                        {"classic", 2000},
                                        {"classes", 500},
                                        {"buffer", 2000},
                                        {"buffet", 1000},
                                        {"i'll", 1000},
                                        {"illness", 2000}}));
    FCITX_ASSERT(recall.load(data));
    fcitx::EnglishPredictor::LearnedFrequencies history{
        {"class", 20},  {"classic", 10}, {"buffer", 14},
        {"buffet", 11}, {"i'll", 3},     {"illness", 9}};
    std::vector<std::string> queries;
    const auto lookup = [&](std::string_view word) {
      queries.emplace_back(word);
      const auto it = history.find(std::string(word));
      return it == history.end() ? 0 : it->second;
    };
    const auto check = [&] {
      queries.clear();
      FCITX_ASSERT(words(recall.match({"c", "l", "a", "s", "s"}, 1, {}, 5, {},
                                      false, lookup)) ==
                   std::vector<std::string>({"class", "classic"}));
      // The unlearned, cheaper classes cannot steal the one completion slot.
      FCITX_ASSERT(queries.size() == 3);
      queries.clear();
      FCITX_ASSERT(words(recall.match({"b", "u", "f"}, 1, {}, std::nullopt, {},
                                      false, lookup)) ==
                   std::vector<std::string>({"buffer"}));
      FCITX_ASSERT(queries.size() == 2);
      queries.clear();
      FCITX_ASSERT(words(recall.match({"i", "l", "l"}, 1, {}, std::nullopt, {},
                                      false, lookup)) ==
                   std::vector<std::string>({"illness"}));
      FCITX_ASSERT(std::ranges::is_permutation(
          queries, std::vector<std::string>({"i'll", "illness"})));
    };
    check();
    // Dense alphabetic histories sharing buf, or the alias prefix i, must
    // not change the set or count of point queries into history.
    for (int i = 0; i < 20000; ++i) {
      std::string suffix;
      for (int value = i, j = 0; j < 4; ++j, value /= 26)
        suffix += char('a' + value % 26);
      history["buf" + suffix] = 100;
      history["i" + suffix] = 100;
    }
    check();
  }

  // Use encoded costs directly to exercise adjacent values at each cutoff.
  std::istringstream boundaries(dictionary({
      {"World", 14657},
      {"outside", 14658},
      {"Online", 12152},
      {"Dakota", 12153},
      {"four", cost(65534)},
  }));
  FCITX_ASSERT(predictor.load(boundaries));
  FCITX_ASSERT(predictor.isCommon("WORLD"));
  FCITX_ASSERT(!predictor.isCommon("outside"));
  FCITX_ASSERT(predictor.isCommon("ONLINE", true));
  FCITX_ASSERT(predictor.isCommon("Dakota"));
  FCITX_ASSERT(!predictor.isCommon("Dakota", true));
  FCITX_ASSERT(!predictor.isCommon("four"));
  FCITX_ASSERT(!predictor.isCommon("four", true));
  FCITX_ASSERT(!predictor.isCommon(""));
  FCITX_ASSERT(!predictor.isCommon("", true));

  std::istringstream aliases(dictionary({
      {"can't", cost(60000)},
      {"don't", 100},
      {"donut", 200},
      {"you're", 100},
      {"youthcare", 200},
      {"well", 100},
      {"we'll", 200},
      {"Apple", 100},
      {"apple", 110},
      {"apply", 200},
  }));
  FCITX_ASSERT(predictor.load(aliases));
  FCITX_ASSERT(!predictor.contains("cant"));
  FCITX_ASSERT(predictor.contains("can't"));
  FCITX_ASSERT(words(predictor.match({"c", "a", "n", "t"}, 10)) ==
               std::vector<std::string>({"can't"}));
  FCITX_ASSERT(!predictor.contains("youre"));
  FCITX_ASSERT(!predictor.isCommon("youre"));
  FCITX_ASSERT(predictor.contains("you're"));
  FCITX_ASSERT(predictor.isCommon("you're"));
  FCITX_ASSERT(predictor.historyPrefixLength("Wel") == 2);
  FCITX_ASSERT(predictor.historyPrefixLength("welcome") == 7);
  FCITX_ASSERT(predictor.historyPrefixLength("youre") == 3);
  FCITX_ASSERT(words(predictor.match({"y", "o", "u", "r", "e"}, 10)) ==
               std::vector<std::string>({"you're"}));
  FCITX_ASSERT(words(predictor.match({"y", "o", "u", "'", "r", "e"}, 10)) ==
               std::vector<std::string>({"you're"}));
  // Both keys outrank the next word. Deduplicate before taking the top two.
  FCITX_ASSERT(words(predictor.match({"d", "o", "n", "*", "t"}, 2)) ==
               std::vector<std::string>({"don't", "donut"}));
  FCITX_ASSERT(words(predictor.match({"y", "o", "u", "*", "r", "e"}, 2)) ==
               std::vector<std::string>({"you're", "youthcare"}));
  FCITX_ASSERT(words(predictor.match({"a", "p", "p"}, 2)) ==
               std::vector<std::string>({"apple", "apply"}));

  const std::vector<std::string> well{"w", "e", "l", "l"};
  FCITX_ASSERT(words(predictor.match(well, 2, {}, std::nullopt,
                                     {{"well", 1}, {"we'll", 2}})) ==
               std::vector<std::string>({"we'll", "well"}));
  FCITX_ASSERT(words(predictor.match(well, 2, {}, std::nullopt,
                                     {{"well", 2}, {"we'll", 1}})) ==
               std::vector<std::string>({"well", "we'll"}));
  auto contraction = std::string("you're");
  fcitx::EnglishInputCase("youRe*", 5).apply(contraction);
  FCITX_ASSERT(contraction == "you'Re");
  fcitx::EnglishInputCase("Yo*Re", 2).apply(contraction);
  FCITX_ASSERT(contraction == "You'Re");
  fcitx::EnglishInputCase("yoU'rE").apply(contraction);
  FCITX_ASSERT(contraction == "yoU'rE");
  FCITX_ASSERT(words(predictor.match({"w", "*"}, 1, {}, std::nullopt,
                                     {{"we'll", 1}})) ==
               std::vector<std::string>({"we'll"}));

  // Keep both length groups and prefer the best exact prefix with a trailing
  // star. A learned word in a later, lower-frequency branch can still win.
  std::istringstream ranked(dictionary({
      {"car", 20}, {"cat", 10}, {"carp", 30}, {"cart", 40},
      {"catalog", 300}, {"cats", 500}, {"catch", 600}, {"carpet", 200},
  }));
  FCITX_ASSERT(predictor.load(ranked));
  const std::vector<std::string> groupedStar{"c", "a", "rt", "*"};
  FCITX_ASSERT(words(predictor.match(groupedStar, 1, {}, 4)) ==
               std::vector<std::string>({"cats", "catalog"}));
  FCITX_ASSERT(words(predictor.match(groupedStar, 1, {}, 4, {{"catch", 5}})) ==
               std::vector<std::string>({"cats", "catch"}));
  FCITX_ASSERT(words(predictor.match({"c", "a", "*"}, 1, {}, 4)) ==
               std::vector<std::string>({"cat", "carpet"}));
  FCITX_ASSERT(words(predictor.match({"c", "a", "*"}, 1, {}, 4,
                                     {{"cats", 2}, {"catch", 1}})) ==
               std::vector<std::string>({"cats", "catch"}));

  // Failed reloads cannot retain a stale dictionary or partially parsed words.
  using Header = fcitx::SpellDictHeader;
  std::vector<std::string> invalid = {
      "",
      "FSCD9999",
      data.substr(0, 11),
      data.substr(0, sizeof(Header) - 1),
      data.substr(0, data.size() - 1),
      data + "unexpected trailing data",
      dictionary({{"", cost(12)}}),
      dictionary({{"", cost(12)}, {"will", 100}})};
  invalid.push_back(data);
  invalid.back()[0] = 'X';
  const auto corrupt = [&](size_t offset, uint32_t value) {
    invalid.push_back(data);
    setLittleEndian32(invalid.back(), offset, value);
  };
  Header header;
  std::memcpy(&header, data.data(), sizeof(header));
  corrupt(offsetof(Header, trieBytes), le32toh(header.trieBytes) + 1);
  corrupt(offsetof(Header, stringPoolBytes), 1);
  corrupt(sizeof(Header), 0); // Invalid trie node count.
  corrupt(offsetof(Header, maxKeyChars), std::numeric_limits<uint32_t>::max());
  corrupt(offsetof(Header, maxKeyChars), le32toh(header.maxKeyChars) - 1);
  auto impossibleCount = dictionary({});
  impossibleCount[offsetof(Header, trieBytes)] = char(255);
  invalid.push_back(std::move(impossibleCount));

  // Keep the file size consistent but leave the omitted key's reference
  // one byte past the pool. Separately corrupt the text without resizing it.
  const auto displayData = dictionary({{"can't", cost(60000)}});
  auto invalidPool = displayData;
  invalidPool.pop_back();
  setLittleEndian32(invalidPool, offsetof(Header, stringPoolBytes),
                    std::string_view("can't").size() - 1);
  invalid.push_back(std::move(invalidPool));
  invalid.push_back(displayData);
  invalid.back()[displayData.size() - 2] = '\0';

  const auto restore = [&] {
    std::istringstream input(data);
    FCITX_ASSERT(predictor.load(input));
    FCITX_ASSERT(predictor.contains("will"));
  };
  const auto checkEmpty = [&] {
    FCITX_ASSERT(!predictor.contains("will"));
    FCITX_ASSERT(!predictor.contains("cant"));
    FCITX_ASSERT(!predictor.contains("can't"));
    FCITX_ASSERT(!predictor.isCommon("ordinary"));
    FCITX_ASSERT(predictor.match({"w"}, 10).empty());
  };
  for (const auto &bytes : invalid) {
    restore();
    std::istringstream input(bytes);
    FCITX_ASSERT(!predictor.load(input));
    checkEmpty();
  }
  restore();
  FCITX_ASSERT(!predictor.load(fcitx::UnixFD{}));
  checkEmpty();

  // Exercise the same mapped file and descriptor lifetime as both engines.
  FCITX_ASSERT(
      predictor.load(fcitx::UnixFD::own(open(TEST_SPELL_DICT, O_RDONLY))));
  FCITX_ASSERT(predictor.contains("orange"));
  FCITX_ASSERT(predictor.isCommon("Orange", true));
  FCITX_ASSERT(!predictor.contains("youre"));
  const auto contractions = words(predictor.match({"d", "o", "n", "*", "t"}, 8));
  FCITX_ASSERT(std::ranges::count(contractions, "don't") == 1);
  FCITX_ASSERT(words(predictor.match({"io", "bn", "l;"}, 1)) ==
               std::vector<std::string>({"only"}));
  // A directory is a valid descriptor but cannot be mapped as a dictionary.
  auto directory = fcitx::UnixFD::own(open(".", O_RDONLY));
  FCITX_ASSERT(directory.isValid() && !predictor.load(directory));
  FCITX_ASSERT(!predictor.contains("orange"));
  checkEmpty();
  return 0;
}
