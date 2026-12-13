// SPDX-License-Identifier: LGPL-2.1-or-later
#pragma once

#include "runtime.h"
#include <fcitx/addonloader.h>
#include <utility>

namespace androidlua {
// Register before Instance::initialize(). AddonManager keeps the first loader
// for a type, so upstream imeapi.lua never scans writable extension directories.
class Loader final : public fcitx::AddonLoader {
  public:
    Loader(std::filesystem::path dataDir, std::filesystem::path configDir, Runtime::Verify verify)
        : dataDir_(std::move(dataDir)), configDir_(std::move(configDir)), verify_(verify) {}
    std::string type() const override { return "Lua"; }
    fcitx::AddonInstance *load(const fcitx::AddonInfo &info, fcitx::AddonManager *manager) override;

  private:
    std::filesystem::path dataDir_, configDir_;
    Runtime::Verify verify_;
};
} // namespace androidlua
