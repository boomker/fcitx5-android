// SPDX-License-Identifier: LGPL-2.1-or-later
#include "loader.h"
#include <fcitx/addonmanager.h>
#include <fcitx/instance.h>
#include <luaaddon_public.h>
#include <quickphrase_public.h>

namespace androidlua {
namespace {
using namespace fcitx;

// Keep the ILuaAddon ABI used by PinyinEngine::luaCandidateTrigger.
class LuaAddon final : public AddonInstance {
  public:
    LuaAddon(AddonManager *manager, const std::filesystem::path &dataDir,
             const std::filesystem::path &configDir, Runtime::Verify verify)
        : instance_(manager->instance()), runtime_(dataDir, configDir, verify) {
        if (auto *quick = manager->addon("quickphrase")) {
            provider_ = quick->call<IQuickPhrase::addProvider>(
                [this](InputContext *ic, const std::string &input,
                       const QuickPhraseAddCandidateCallback &add) {
                    return quickPhrase(ic, input, add);
                });
        }
        reloadConfig();
    }

    void reloadConfig() override {
        snapshot_.clear();
        try {
            snapshot_ = runtime_.reload();
            if (snapshot_.empty()) FCITX_ERROR() << "Incomplete Lua plugin registry";
        } catch (const std::exception &e) {
            FCITX_ERROR() << "Lua reload failed: " << e.what();
        }
    }

  private:
    bool quickPhrase(InputContext *ic, const std::string &input,
                     const QuickPhraseAddCandidateCallback &add) {
        using Action = QuickPhraseAction;
        const auto result = runtime_.quickPhrase(input, instance_->inputMethod(ic));
        for (const auto &item : result.items) {
            add(item.text, item.help.empty() ? item.text : item.text + " [" + item.help + "]",
                item.suggest ? Action::TypeToBuffer : Action::Commit);
        }
        if (result.leading == "alpha") add("", "", Action::AlphaSelection);
        if (result.leading == "digit") add("", "", Action::DigitSelection);
        if (result.leading == "none") add("", "", Action::NoneSelection);
        return !result.command;
    }

    RawConfig invokeLuaFunction(InputContext *ic, const std::string &name, const RawConfig &config) {
        RawConfig result;
        if (!ic && name == "androidPluginSnapshot") {
            result.setValue(snapshot_);
        } else if (ic && (name == "candidateTrigger" || name == "androidCodeTrigger")) {
            const auto &method = instance_->inputMethod(ic);
            const auto items = (name == "androidCodeTrigger"
                                    ? runtime_.codeTrigger(config.value(), method)
                                    : runtime_.candidate(config.value(), method)).items;
            if (!items.empty()) {
                result["Length"].setValue(std::to_string(items.size()));
                for (size_t i = 0; i < items.size(); ++i)
                    result[std::to_string(i)].setValue(items[i].text);
            }
        }
        return result;
    }
    FCITX_ADDON_EXPORT_FUNCTION(LuaAddon, invokeLuaFunction);

    Instance *instance_;
    Runtime runtime_;
    std::string snapshot_;
    std::unique_ptr<HandlerTableEntry<QuickPhraseProviderCallback>> provider_;
};
} // namespace

fcitx::AddonInstance *Loader::load(const fcitx::AddonInfo &info, fcitx::AddonManager *manager) {
    if (info.uniqueName() != "imeapi" || info.category() != fcitx::AddonCategory::Module)
        return nullptr;
    return new LuaAddon(manager, dataDir_, configDir_, verify_);
}
} // namespace androidlua
