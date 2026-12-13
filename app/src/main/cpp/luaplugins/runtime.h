// SPDX-License-Identifier: LGPL-2.1-or-later
#pragma once

#include <filesystem>
#include <memory>
#include <string>
#include <string_view>
#include <vector>

namespace androidlua {
constexpr size_t MaxBytes = 256 * 1024;
std::string validate(std::string_view id, std::string_view source);

struct Candidate {
    std::string text;
    std::string help;
    bool suggest;
};
struct Result {
    std::vector<Candidate> items;
    bool command = false;
    std::string leading;
};

class Runtime {
  public:
    using Verify = bool (*)(std::string_view source, std::string_view digest);
    Runtime(std::filesystem::path dataDir, std::filesystem::path configDir, Verify verify);
    ~Runtime();
    // An incomplete load returns an empty snapshot. Only the first load may
    // publish a partial registry. Later failures keep the live registry intact.
    std::string reload();
    Result candidate(std::string_view text, std::string_view inputMethod);
    Result codeTrigger(std::string_view code, std::string_view inputMethod);
    Result quickPhrase(std::string_view input, std::string_view inputMethod);

  private:
    struct Registry;
    std::unique_ptr<Registry> registry_;
    bool coldStart_ = true;
    const std::filesystem::path dataDir_, configDir_;
    const Verify verify_;
};
} // namespace androidlua
