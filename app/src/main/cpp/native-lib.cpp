/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2024 Fcitx5 for Android Contributors
 */
#include <jni.h>

#include <sys/stat.h>

#include <atomic>
#include <memory>
#include <future>
#include <fstream>
#include <unordered_map>
#include <optional>
#include <string>
#include <utility>
#include <vector>

#include <android/log.h>

#include <libintl.h>

#include <uv.h>

#include <fcitx/instance.h>
#include <fcitx/addonmanager.h>
#include <fcitx/inputmethodentry.h>
#include <fcitx/inputmethodengine.h>
#include <fcitx/inputmethodmanager.h>
#include <fcitx/userinterfacemanager.h>
#include <fcitx/action.h>
#include <fcitx/inputpanel.h>
#include <fcitx/statusarea.h>
#include <fcitx-utils/i18n.h>
#include <fcitx-utils/event.h>
#include <fcitx-utils/eventdispatcher.h>
#include <fcitx-utils/standardpath.h>
#include <fcitx-utils/stringutils.h>
#include <fcitx-utils/utf8.h>
#include <fcitx-config/iniparser.h>

#include <luaaddon_public.h>
#include <quickphrase_public.h>
#include <unicode_public.h>
#include <clipboard_public.h>

#include <libime/pinyin/pinyindictionary.h>
#include <libime/table/tablebaseddictionary.h>

#include <boost/iostreams/device/file_descriptor.hpp>
#include <boost/iostreams/stream_buffer.hpp>
#include "customphrase.h"

#include "androidaddonloader/androidaddonloader.h"
#include "androidfrontend/androidfrontend_public.h"
#include "androidfrontend/blockedwordstore.h"
#include "jni-utils.h"
#include "luaplugins/loader.h"
#include "nativestreambuf.h"
#include "helper-types.h"
#include "object-conversion.h"


// Check the exact bytes compiled by the runtime, including the optional BOM.
// Reuse Android's SHA-256 implementation only on startup/reload.
static bool verifyLuaDigest(std::string_view source, std::string_view digest) {
    auto env = GlobalRef->AttachEnv();
    auto cls = JRef<jclass>(env, env->FindClass("java/security/MessageDigest"));
    auto factory = env->GetStaticMethodID(cls, "getInstance", "(Ljava/lang/String;)Ljava/security/MessageDigest;");
    auto compute = env->GetMethodID(cls, "digest", "([B)[B");
    auto algorithm = JString(env, "SHA-256");
    auto hasher = JRef(env, env->CallStaticObjectMethod(cls, factory, *algorithm));
    if (env->ExceptionCheck() || !*hasher) {
        env->ExceptionClear();
        return false;
    }
    auto input = JRef<jbyteArray>(env, env->NewByteArray(source.size()));
    if (!*input) {
        env->ExceptionClear();
        return false;
    }
    env->SetByteArrayRegion(input, 0, source.size(), reinterpret_cast<const jbyte *>(source.data()));
    auto output = JRef<jbyteArray>(env, env->CallObjectMethod(hasher, compute, *input));
    if (env->ExceptionCheck() || !*output || env->GetArrayLength(output) != 32) {
        env->ExceptionClear();
        return false;
    }
    jbyte bytes[32];
    env->GetByteArrayRegion(output, 0, 32, bytes);
    constexpr char hex[] = "0123456789abcdef";
    for (size_t i = 0; i < 32; ++i) {
        auto byte = static_cast<unsigned char>(bytes[i]);
        if (digest[i * 2] != hex[byte >> 4] || digest[i * 2 + 1] != hex[byte & 15]) return false;
    }
    return true;
}

class Fcitx {
public:
    Fcitx() = default;
    Fcitx(Fcitx const &) = delete;
    void operator=(Fcitx const &) = delete;

    static Fcitx &Instance() {
        static Fcitx instance;
        return instance;
    }

    static void setLogStream(std::ostream &stream, bool verbose) {
        fcitx::Log::setLogStream(stream);
        if (verbose) {
            fcitx::Log::setLogRule("*=5,notimedate");
        } else {
            fcitx::Log::setLogRule("notimedate");
        }
    }

    bool isRunning() {
        return p_instance != nullptr && p_dispatcher != nullptr && p_frontend != nullptr;
    }

    uv_loop_t *get_event_base() {
        fcitx::EventLoop &event_loop = p_instance->eventLoop();
        return static_cast<uv_loop_t *>(event_loop.nativeHandle());
    }

    int loopOnce() {
        return uv_run(get_event_base(), UV_RUN_ONCE);
    }

    void startup(const std::string &dataDir, const std::string &configDir,
                 const std::function<void(fcitx::AddonInstance *)> &setupCallback) {
        p_instance = std::make_unique<fcitx::Instance>(0, nullptr);
        p_instance->addonManager().registerLoader(std::make_unique<fcitx::AndroidSharedLibraryLoader>());
        p_instance->addonManager().registerLoader(
                std::make_unique<androidlua::Loader>(dataDir, configDir, verifyLuaDigest));
        p_dispatcher = std::make_unique<fcitx::EventDispatcher>();
        p_dispatcher->attach(&p_instance->eventLoop());
        p_instance->initialize();
        auto &addonMgr = p_instance->addonManager();
        p_frontend = addonMgr.addon("androidfrontend");
        p_quickphrase = addonMgr.addon("quickphrase");
        p_unicode = addonMgr.addon("unicode");
        p_clipboard = addonMgr.addon("clipboard", true);
        publishBlockedCandidates();
        setupCallback(p_frontend);
    }

    std::string reloadLuaPlugins() {
        auto *imeapi = p_instance->addonManager().addon("imeapi");
        if (!imeapi) {
            return {};
        }
        imeapi->reloadConfig();
        return imeapi->call<fcitx::ILuaAddon::invokeLuaFunction>(
                nullptr, "androidPluginSnapshot", fcitx::RawConfig{}).value();
    }

    void reloadConfig() {
        p_instance->reloadConfig();
        p_instance->refresh();
        auto &addonManager = p_instance->addonManager();
        for (const auto category: {fcitx::AddonCategory::InputMethod,
                                   fcitx::AddonCategory::Frontend,
                                   fcitx::AddonCategory::Loader,
                                   fcitx::AddonCategory::Module,
                                   fcitx::AddonCategory::UI}) {
            const auto names = addonManager.addonNames(category);
            for (const auto &name: names) {
                p_instance->reloadAddonConfig(name);
            }
        }
    }

    void sendKey(fcitx::Key key, bool up, int timestamp) {
        p_frontend->call<fcitx::IAndroidFrontend::keyEvent>(key, up, timestamp);
    }

    bool select(int idx) {
        return p_frontend->call<fcitx::IAndroidFrontend::selectCandidate>(idx);
    }

    bool setCandidateCursor(int idx) {
        return p_frontend->call<fcitx::IAndroidFrontend::setCandidateCursor>(idx);
    }

    bool isInputPanelEmpty() {
        return p_frontend->call<fcitx::IAndroidFrontend::isInputPanelEmpty>();
    }

    void resetInputContext() {
        p_frontend->call<fcitx::IAndroidFrontend::resetInputContext>();
    }

    void repositionCursor(int position) {
        p_frontend->call<fcitx::IAndroidFrontend::repositionCursor>(position);
    }

    void toggleInputMethod() {
        p_instance->toggle();
    }

    void nextInputMethod(bool forward) {
        p_instance->enumerate(forward);
    }

    bool isAddonEnabled(const fcitx::AddonInfo *addonInfo,
                        const std::unordered_set<std::string> &enabledSet,
                        const std::unordered_set<std::string> &disabledSet) {
        if (!addonInfo) {
            return false;
        }
        bool enabled = addonInfo->isDefaultEnabled();
        if (disabledSet.count(addonInfo->uniqueName())) {
            enabled = false;
        } else if (enabledSet.count(addonInfo->uniqueName())) {
            enabled = true;
        }
        return enabled;
    }

    std::vector<const fcitx::InputMethodEntry *> listInputMethods() {
        const auto &imMgr = p_instance->inputMethodManager();
        const auto &list = imMgr.currentGroup().inputMethodList();
        std::vector<const fcitx::InputMethodEntry *> entries;
        auto &globalConfig = p_instance->globalConfig();
        auto &addonManager = p_instance->addonManager();
        const auto &enabledAddons = globalConfig.enabledAddons();
        const std::unordered_set<std::string> enabledSet(enabledAddons.begin(), enabledAddons.end());
        const auto &disabledAddons = globalConfig.disabledAddons();
        const std::unordered_set<std::string> disabledSet(disabledAddons.begin(), disabledAddons.end());
        for (const auto &ime: list) {
            const auto *entry = imMgr.entry(ime.name());
            if (!entry) {
                continue;
            }
            const auto *addonInfo = addonManager.addonInfo(entry->addon());
            if (!isAddonEnabled(addonInfo, enabledSet, disabledSet)) {
                continue;
            }
            entries.emplace_back(entry);
        }
        return entries;
    }

    std::unique_ptr<InputMethodStatus> inputMethodStatus() {
        auto *ic = p_frontend->call<fcitx::IAndroidFrontend::activeInputContext>();
        if (!ic) return nullptr;
        auto *entry = p_instance->inputMethodEntry(ic);
        auto *engine = p_instance->inputMethodEngine(ic);
        // entry/engine may be null shortly after an input context is created
        // (before fcitx assigned the input method/engine to it); dereferencing
        // them would crash. Callers fall back to the cached entry on nullptr.
        if (!entry || !engine) return nullptr;
        return std::make_unique<InputMethodStatus>(entry, engine, ic);
    }

    void setInputMethod(const std::string &ime) {
        auto *ic = p_frontend->call<fcitx::IAndroidFrontend::activeInputContext>();
        if (!ic) return;
        // this method remembers input method for each InputContext,
        // while Instance::setCurrentInputMethod(std::string) doesn't
        p_instance->setCurrentInputMethod(ic, ime, true);
    }

    std::vector<const fcitx::InputMethodEntry *> availableInputMethods() {
        std::vector<const fcitx::InputMethodEntry *> entries;
        auto &globalConfig = p_instance->globalConfig();
        auto &addonManager = p_instance->addonManager();
        const auto &enabledAddons = globalConfig.enabledAddons();
        const std::unordered_set<std::string> enabledSet(enabledAddons.begin(), enabledAddons.end());
        const auto &disabledAddons = globalConfig.disabledAddons();
        const std::unordered_set<std::string> disabledSet(disabledAddons.begin(), disabledAddons.end());
        p_instance->inputMethodManager().foreachEntries([&](const auto &entry) {
            const auto *addonInfo = addonManager.addonInfo(entry.addon());
            if (!isAddonEnabled(addonInfo, enabledSet, disabledSet)) {
                return true;
            }
            entries.emplace_back(&entry);
            return true;
        });
        return entries;
    }

    void setEnabledInputMethods(std::vector<std::string> &entries) {
        auto &imMgr = p_instance->inputMethodManager();
        fcitx::InputMethodGroup newGroup(imMgr.currentGroup().name());
        newGroup.setDefaultLayout("us");
        auto &list = newGroup.inputMethodList();
        for (const auto &e: entries) {
            list.emplace_back(e);
        }
        imMgr.setGroup(std::move(newGroup));
        imMgr.save();
    }

    void renameEnabledInputMethod(const std::string &previousName, const std::string &name) {
        auto &imMgr = p_instance->inputMethodManager();
        if (previousName == name || !imMgr.entry(name)) return;
        auto group = imMgr.currentGroup();
        bool renamed = false;
        for (auto &item : group.inputMethodList()) {
            if (item.name() != previousName) continue;
            const auto layout = item.layout();
            item = fcitx::InputMethodGroupItem(name);
            item.setLayout(layout);
            renamed = true;
        }
        if (!renamed) return;
        if (group.defaultInputMethod() == previousName) group.setDefaultInputMethod(name);
        imMgr.setGroup(std::move(group));
        imMgr.save();
    }

    static fcitx::RawConfig mergeConfigDesc(const fcitx::Configuration &conf) {
        fcitx::RawConfig topLevel;
        auto cfg = topLevel.get("cfg", true);
        conf.save(*cfg);
        auto desc = topLevel.get("desc", true);
        conf.dumpDescription(*desc);
        return topLevel;
    }

    std::unique_ptr<fcitx::RawConfig> getGlobalConfig() {
        const auto &configuration = p_instance->globalConfig().config();
        return std::make_unique<fcitx::RawConfig>(mergeConfigDesc(configuration));
    }

    void setGlobalConfig(const fcitx::RawConfig &config) {
        p_instance->globalConfig().load(config, true);
        if (p_instance->globalConfig().safeSave()) {
            p_instance->reloadConfig();
        }
    }

    fcitx::AddonInstance *getAddonInstance(const std::string &addon) {
        const auto *addonInfo = p_instance->addonManager().addonInfo(addon);
        if (!addonInfo || !addonInfo->isConfigurable()) {
            return nullptr;
        }
        return p_instance->addonManager().addon(addon, true);
    }

    std::unique_ptr<fcitx::RawConfig> getAddonConfig(const std::string &addonName) {
        const auto addonInstance = getAddonInstance(addonName);
        if (!addonInstance) {
            return nullptr;
        }
        const auto configuration = addonInstance->getConfig();
        if (!configuration) {
            return nullptr;
        }
        return std::make_unique<fcitx::RawConfig>(mergeConfigDesc(*configuration));
    }

    void setAddonConfig(const std::string &addonName, const fcitx::RawConfig &config) {
        auto addonInstance = getAddonInstance(addonName);
        if (!addonInstance) {
            return;
        }
        addonInstance->setConfig(config);
    }

    std::unique_ptr<fcitx::RawConfig> getAddonSubConfig(const std::string &addonName, const std::string &path) {
        const auto addonInstance = getAddonInstance(addonName);
        if (!addonInstance) {
            return nullptr;
        }
        const auto configuration = addonInstance->getSubConfig(path);
        if (!configuration) {
            return nullptr;
        }
        return std::make_unique<fcitx::RawConfig>(mergeConfigDesc(*configuration));
    }

    void setAddonSubConfig(const std::string &addonName, const std::string &path, const fcitx::RawConfig &config) {
        auto addonInstance = getAddonInstance(addonName);
        if (!addonInstance) {
            return;
        }
        addonInstance->setSubConfig(path, config);
    }

    std::unique_ptr<fcitx::RawConfig> getInputMethodConfig(const std::string &imName) {
        const auto *entry = p_instance->inputMethodManager().entry(imName);
        if (!entry || !entry->isConfigurable()) {
            return nullptr;
        }
        const auto *engine = p_instance->inputMethodEngine(imName);
        if (!engine) {
            return nullptr;
        }
        const auto configuration = engine->getConfigForInputMethod(*entry);
        if (!configuration) {
            return nullptr;
        }
        return std::make_unique<fcitx::RawConfig>(mergeConfigDesc(*configuration));
    }

    void setInputMethodConfig(const std::string &imName, const fcitx::RawConfig &config) {
        const auto *entry = p_instance->inputMethodManager().entry(imName);
        if (!entry || !entry->isConfigurable()) {
            return;
        }
        auto *engine = p_instance->inputMethodEngine(imName);
        if (!engine) {
            return;
        }
        engine->setConfigForInputMethod(*entry, config);
    }

    std::vector<AddonStatus> getAddons() {
        auto &globalConfig = p_instance->globalConfig();
        auto &addonManager = p_instance->addonManager();
        const auto &enabledAddons = globalConfig.enabledAddons();
        const std::unordered_set<std::string> enabledSet(enabledAddons.begin(), enabledAddons.end());
        const auto &disabledAddons = globalConfig.disabledAddons();
        const std::unordered_set<std::string>
                disabledSet(disabledAddons.begin(), disabledAddons.end());
        std::vector<AddonStatus> addons;
        for (const auto category: {fcitx::AddonCategory::InputMethod,
                                   fcitx::AddonCategory::Frontend,
                                   fcitx::AddonCategory::Loader,
                                   fcitx::AddonCategory::Module,
                                   fcitx::AddonCategory::UI}) {
            const auto names = addonManager.addonNames(category);
            for (const auto &name: names) {
                const auto *info = addonManager.addonInfo(name);
                if (!info) {
                    continue;
                }
                bool enabled = info->isDefaultEnabled();
                if (disabledSet.count(info->uniqueName())) {
                    enabled = false;
                } else if (enabledSet.count(info->uniqueName())) {
                    enabled = true;
                }
                addons.emplace_back(info, enabled);
            }
        }
        return addons;
    }

    void setAddonState(const std::map<std::string, bool> &state) {
        auto &globalConfig = p_instance->globalConfig();
        auto &addonManager = p_instance->addonManager();
        const auto &enabledAddons = globalConfig.enabledAddons();
        std::set<std::string> enabledSet(enabledAddons.begin(), enabledAddons.end());
        const auto &disabledAddons = globalConfig.disabledAddons();
        std::set<std::string> disabledSet(disabledAddons.begin(), disabledAddons.end());
        for (const auto &item: state) {
            const auto *info = addonManager.addonInfo(item.first);
            if (!info) {
                continue;
            }
            const bool enabled = item.second;
            const auto &uniqueName = info->uniqueName();
            if (enabled == info->isDefaultEnabled()) {
                enabledSet.erase(uniqueName);
                disabledSet.erase(uniqueName);
            } else if (enabled) {
                enabledSet.insert(uniqueName);
                disabledSet.erase(uniqueName);
            } else {
                enabledSet.erase(uniqueName);
                disabledSet.insert(uniqueName);
            }
        }
        globalConfig.setEnabledAddons({enabledSet.begin(), enabledSet.end()});
        globalConfig.setDisabledAddons({disabledSet.begin(), disabledSet.end()});
        globalConfig.safeSave();
        reloadConfig();
    }

    bool quickPhraseActive() {
        if (!p_quickphrase) return false;
        auto *ic = p_frontend->call<fcitx::IAndroidFrontend::activeInputContext>();
        return ic && p_quickphrase->call<fcitx::IQuickPhrase::isActive>(ic);
    }

    bool typeQuickPhraseText(const std::string &text) {
        if (!p_quickphrase) return false;
        auto *ic = p_frontend->call<fcitx::IAndroidFrontend::activeInputContext>();
        return ic && p_quickphrase->call<fcitx::IQuickPhrase::typeInput>(ic, text, false);
    }

    void triggerQuickPhrase() {
        if (!p_quickphrase) return;
        auto *ic = p_frontend->call<fcitx::IAndroidFrontend::activeInputContext>();
        if (!ic) return;
        p_quickphrase->call<fcitx::IQuickPhrase::trigger>(
                ic, "", "", "", "", fcitx::Key{FcitxKey_None}
        );
    }

    void triggerUnicode() {
        if (!p_unicode) return;
        auto *ic = p_frontend->call<fcitx::IAndroidFrontend::activeInputContext>();
        if (!ic) return;
        p_unicode->call<fcitx::IUnicode::trigger>(ic);
    }

    void setClipboard(const std::string &string, bool password) {
        if (!p_clipboard) return;
        p_clipboard->call<fcitx::IClipboard::setClipboardV2>("", string, password);
    }

    void focusInputContext(bool focus) {
        if (!p_frontend) return;
        p_frontend->call<fcitx::IAndroidFrontend::focusInputContext>(focus);
    }

    void activateInputContext(int uid, const std::string &pkgName) {
        if (!p_frontend) return;
        p_frontend->call<fcitx::IAndroidFrontend::activateInputContext>(uid, pkgName);
    }

    void deactivateInputContext(int uid) {
        if (!p_frontend) return;
        p_frontend->call<fcitx::IAndroidFrontend::deactivateInputContext>(uid);
    }

    void setCapabilityFlags(uint64_t flags) {
        if (!p_frontend) return;
        p_frontend->call<fcitx::IAndroidFrontend::setCapabilityFlags>(flags);
    }

    std::vector<ActionEntity> statusAreaActions() {
        auto actions = std::vector<ActionEntity>();
        auto *ic = p_frontend->call<fcitx::IAndroidFrontend::activeInputContext>();
        if (!ic) return actions;
        for (auto group: {fcitx::StatusGroup::BeforeInputMethod,
                          fcitx::StatusGroup::InputMethod,
                          fcitx::StatusGroup::AfterInputMethod}) {
            for (auto act: ic->statusArea().actions(group)) {
                actions.emplace_back(act, ic);
            }
        }
        return actions;
    }

    void activateAction(int id) {
        auto *ic = p_frontend->call<fcitx::IAndroidFrontend::activeInputContext>();
        if (!ic) return;
        auto action = p_instance->userInterfaceManager().lookupActionById(id);
        if (!action) return;
        action->activate(ic);
    }

    bool deployRime() {
        auto action = p_instance->userInterfaceManager().lookupAction("fcitx-rime-deploy");
        if (!action) return false;
        auto *ic = p_frontend->call<fcitx::IAndroidFrontend::activeInputContext>();
        action->activate(ic);
        return true;
    }

    std::vector<fcitx::Action *> rimeSchemaMenuActions(fcitx::InputContext *ic) {
        if (!ic) return {};
        // availableInputMethods also checks the user's enabled/disabled addons.
        bool available = false;
        for (const auto *entry: availableInputMethods()) {
            if (entry->addon() == "rime") {
                available = true;
                break;
            }
        }
        if (!available || !p_instance->addonManager().addon("rime", true)) return {};

        auto *root = p_instance->userInterfaceManager().lookupAction("fcitx-rime-im");
        if (!root || !root->menu()) return {};
        // The plugin may retain its previous menu while deploying. Its status
        // action exposes an empty/disabled status until a session is available.
        const auto status = root->shortText(ic);
        if (status.empty() || status == "\xe2\x8c\x9b" ||
            root->icon(ic) == "fcitx_rime_disabled") return {};

        std::vector<fcitx::Action *> actions;
        bool skipLatinMode = true;
        for (auto *action: root->menu()->actions()) {
            // Rime's menu is Latin Mode, schemas, separator, maintenance actions.
            if (action->isSeparator()) return actions;
            if (skipLatinMode) {
                skipLatinMode = false;
                continue;
            }
            actions.push_back(action);
        }
        // Do not expose unknown plugin menu layouts as selectable schemas.
        return {};
    }

    std::vector<ActionEntity> rimeSchemaActions() {
        std::vector<ActionEntity> actions;
        rimeSchemaActionLifetimes.clear();
        auto *ic = p_frontend->call<fcitx::IAndroidFrontend::activeInputContext>();
        for (auto *action: rimeSchemaMenuActions(ic)) {
            actions.emplace_back(action, ic);
            rimeSchemaActionLifetimes.emplace(
                    action->id(), action->connect<fcitx::ObjectDestroyed>([](void *) {}));
        }
        return actions;
    }

    bool activateRimeSchemaAction(int id) {
        auto *ic = p_frontend->call<fcitx::IAndroidFrontend::activeInputContext>();
        if (!ic) return false;
        const auto lifetime = rimeSchemaActionLifetimes.find(id);
        // Fcitx recycles action IDs. A surviving connection proves this is the
        // same action that was listed, even if Rime redeployed in the meantime.
        if (lifetime == rimeSchemaActionLifetimes.end() ||
            !lifetime->second.connected()) return false;
        // Validate the current schema menu before changing the group or engine:
        // stale action IDs must never activate a maintenance action.
        fcitx::Action *schema = nullptr;
        for (auto *action: rimeSchemaMenuActions(ic)) {
            if (action->id() == id) {
                schema = action;
                break;
            }
        }
        if (!schema) return false;
        std::string rimeName;
        for (const auto *entry: listInputMethods()) {
            if (entry->addon() == "rime") {
                rimeName = entry->uniqueName();
                break;
            }
        }
        auto &imManager = p_instance->inputMethodManager();
        if (rimeName.empty()) {
            for (const auto *entry: availableInputMethods()) {
                if (entry->addon() == "rime") {
                    rimeName = entry->uniqueName();
                    break;
                }
            }
            if (rimeName.empty() || !lifetime->second.connected()) return false;
            // Selecting a schema explicitly enables its installed engine in the
            // current group. Copy the group to retain its order and layouts.
            auto group = imManager.currentGroup();
            group.inputMethodList().emplace_back(rimeName);
            imManager.setGroup(std::move(group));
            imManager.save();
            // Group notifications can rebuild actions before we switch engines.
            if (!lifetime->second.connected()) return false;
        }
        if (p_instance->inputMethod(ic) != rimeName &&
            imManager.currentGroup().inputMethodList().size() < 2) {
            return false;
        }
        setInputMethod(rimeName);
        const auto *entry = p_instance->inputMethodEntry(ic);
        if (!entry || entry->uniqueName() != rimeName) return false;
        // Switching engines can update the menu; resolve the ID again before use.
        for (auto *action: rimeSchemaMenuActions(ic)) {
            if (action->id() == id && lifetime->second.connected()) {
                const auto schemaName = action->shortText(ic);
                action->activate(ic);
                auto *root = p_instance->userInterfaceManager().lookupAction("fcitx-rime-im");
                return root && root->longText(ic) == schemaName;
            }
        }
        return false;
    }

    std::vector<CandidateEntity> getCandidates(int offset, int limit) {
        return p_frontend->call<fcitx::IAndroidFrontend::getCandidates>(offset, limit);
    }

    std::vector<std::string> getWubiCodes(const std::string &text) {
        if (text.empty() || !fcitx::utf8::validate(text)) return {};
        auto file = fcitx::StandardPaths::global().open(
                fcitx::StandardPathsType::PkgData, "table/wbx.main.dict");
        if (!file.isValid()) {
            FCITX_WARN() << "Cannot open table/wbx.main.dict for Wubi codes";
            return {};
        }
        try {
            boost::iostreams::stream_buffer<boost::iostreams::file_descriptor_source>
                    buffer(file.fd(), boost::iostreams::file_descriptor_flags::never_close_handle);
            std::istream in(&buffer);
            libime::TableBasedDictionary dict;
            dict.load(in, libime::TableFormat::Binary);
            std::vector<std::string> result(1);
            for (const auto character : fcitx::utf8::MakeUTF8StringViewRange(text)) {
                result.emplace_back(dict.reverseLookup(character));
            }
            if (result.size() == 2) {
                result.front() = result[1];
            } else {
                dict.generate(text, result.front());
            }
            return result;
        } catch (const std::exception &error) {
            FCITX_WARN() << "Cannot read Wubi codes: " << error.what();
            return {};
        }
    }

    std::vector<CandidateEntity> getExpandedCandidates(int offset, int limit, int firstHiddenIndex,
                                                      const std::vector<int> &excludedIndices,
                                                      const std::vector<int> &visibleIndices) {
        return p_frontend->call<fcitx::IAndroidFrontend::getExpandedCandidates>(
                offset, limit, firstHiddenIndex, excludedIndices, visibleIndices);
    }

    CandidateViewportEntity getCandidateViewportSnapshot(int limit, bool eligibleOnly) {
        return p_frontend->call<fcitx::IAndroidFrontend::getCandidateViewportSnapshot>(limit, eligibleOnly);
    }

    bool setCandidateViewportIfCurrent(std::int64_t revision, int firstPageSize,
                                      const std::vector<int> &firstPageIndices, int firstSymbolIndex) {
        return p_frontend->call<fcitx::IAndroidFrontend::setCandidateViewportIfCurrent>(
                revision, firstPageSize, firstPageIndices, firstSymbolIndex);
    }

    std::vector<CandidateActionEntity> getCandidateActions(int idx) {
        auto actions = std::vector<CandidateActionEntity>();
        for (const auto &a: p_frontend->call<fcitx::IAndroidFrontend::getCandidateActions>(idx)) {
            actions.emplace_back(a);
        }
        return actions;
    }

    void loadBlockedCandidates(const std::string &configDir) {
        blockedStore_.load(configDir);
    }

    // Called from background threads. Only touch the immutable publication,
    // never the dispatcher-owned instance, addon or input context.
    std::vector<std::string> readBlockedCandidates(
            const std::string &scheme, bool prediction, bool words, bool rules) const {
        const auto snapshot = std::atomic_load(&publishedBlocks_);
        if (!snapshot) return {};
        const auto it = snapshot->find(fcitx::blockScope(scheme, prediction));
        if (it == snapshot->end()) return {};
        const auto &list = it->second;
        std::vector<std::string> result;
        result.reserve((words ? list.hiddenCount : 0) + list.replacementCount * (rules ? 3 : 1)
                       + (words && rules ? 1 : 0));
        for (const auto &part : list.shards) {
            if (!part) continue;
            if (words) result.insert(result.end(), part->hidden.begin(), part->hidden.end());
        }
        // A combined read has a prefix of hidden words, then replacement triples.
        if (words && rules) result.emplace_back();
        for (const auto &part : list.shards) {
            if (!part) continue;
            for (const auto &[word, rule] : part->replacements) {
                result.push_back(word);
                if (rules) {
                    result.push_back(rule.text);
                    result.push_back(rule.inPhrases ? "1" : "0");
                }
            }
        }
        return result;
    }

    bool prepareBlockedWordReplacement(
            const std::string &scheme, bool prediction, const std::string &replacement,
            bool inPhrases) {
        return p_frontend->call<fcitx::IAndroidFrontend::prepareBlockedWordReplacement>(
                scheme, prediction, replacement, inPhrases, blockedUpdate_);
    }

    bool prepareBlockedCandidates(const std::string &scheme, bool regular, bool prediction, bool add) {
        return p_frontend->call<fcitx::IAndroidFrontend::prepareBlockedCandidates>(
                scheme, regular, prediction, add, blockedUpdate_);
    }

    // Serialized by Fcitx.blockedCandidateMutex through publication and cleanup.
    bool persistBlockedCandidates(BlockedCandidateUpdate::Selection selection,
                                  BlockedCandidateUpdate::Replacements replacements,
                                  const std::string &renameFrom) {
        if (!selection.empty()) blockedUpdate_.selection = std::move(selection);
        return blockedStore_.save(blockedUpdate_, replacements, renameFrom);
    }

    void publishBlockedCandidates() {
        const auto &snapshot = blockedStore_.snapshot();
        p_frontend->call<fcitx::IAndroidFrontend::publishBlockedWords>(snapshot);
        if (std::atomic_load(&publishedBlocks_) != snapshot) {
            std::atomic_store(&publishedBlocks_, snapshot);
            ++blockedRevision_;
        }
    }

    uint64_t blockedRevision() const {
        return blockedRevision_.load();
    }

    void releaseBlockedCandidateUpdate() {
        blockedUpdate_ = {};
        blockedStore_.releasePrevious();
    }

    static constexpr char BlockCandidateIcon[] = "block-candidate";

    std::optional<std::vector<CandidateActionEntity>> getCandidateActionsIfCurrent(
            int idx, const std::string &candidateText, bool allowOffPage) {
        if (idx < 0) return std::nullopt;
        auto *ic = p_frontend->call<fcitx::IAndroidFrontend::activeInputContext>();
        if (!ic) return std::nullopt;
        const auto list = ic->inputPanel().candidateList();
        if (!list) return std::nullopt;
        try {
            const auto *candidate =
                p_frontend->call<fcitx::IAndroidFrontend::currentCandidateForAction>(idx, allowOffPage);
            if (!candidate) return std::nullopt;
            const auto original = p_instance->outputFilter(ic, candidate->text()).toString();
            const auto display = candidate->isPlaceHolder() || candidate->sourceCandidate()
                    ? original : p_frontend->call<fcitx::IAndroidFrontend::displayCandidateText>(original);
            if (display != candidateText) return std::nullopt;
            std::vector<CandidateActionEntity> actions;
            if (const auto *actionable = list->toActionable()) {
                for (const auto &action : actionable->candidateActions(*candidate)) {
                    auto &entity = actions.emplace_back(action);
                    if (entity.icon == "pin-candidate" || entity.icon == "unpin-candidate") {
                        // The same text and index can represent another code, reading or
                        // scheme. Android supplies the label and returns this token on tap.
                        if (pinActionList_.lock() != list) {
                            pinActionList_ = list;
                            ++pinActionRevision_;
                        }
                        entity.text = std::to_string(pinActionRevision_);
                    }
                }
            }
            // A decorated replacement is already managed. Never save its display label as a word.
            if (original == candidateText && !candidateText.empty() && !candidate->isPlaceHolder() &&
                !candidate->sourceCandidate() &&
                (list->toModifiable() || dynamic_cast<fcitx::CommonCandidateList *>(list.get()))) {
                fcitx::CandidateAction block;
                block.setId(-1);
                block.setIcon(BlockCandidateIcon);
                // The localized menu label is supplied by Android. Use the checked
                // payload to reject stale actions even if the same word occupies
                // the same slot after a scheme or prediction change.
                const auto scope = p_frontend->call<fcitx::IAndroidFrontend::candidateBlockScope>();
                if (scope.empty()) return actions;
                block.setText(scope);
                actions.emplace_back(block);
            }
            return actions;
        } catch (const std::exception &) {
            return std::nullopt;
        }
    }

    bool triggerCandidateActionIfCurrent(int idx, const std::string &candidateText,
                                        int actionId, const std::string &actionText,
                                        const std::string &actionIcon, bool allowOffPage) {
        // Validation and dispatch stay in this single native call, so a queued
        // key/page update cannot replace the candidate between these steps.
        const auto actions = getCandidateActionsIfCurrent(idx, candidateText, allowOffPage);
        if (!actions) return false;
        for (const auto &action : *actions) {
            if (!action.isSeparator && action.id == actionId &&
                action.text == actionText && action.icon == actionIcon) {
                if (actionIcon == BlockCandidateIcon) {
                    return p_frontend->call<fcitx::IAndroidFrontend::blockCandidate>(
                            actionText, candidateText, blockedUpdate_);
                }
                triggerCandidateAction(idx, actionId);
                return true;
            }
        }
        return false;
    }

    void triggerCandidateAction(int idx, int actionIdx, int isOnFirstPage = -1) {
        return p_frontend->call<fcitx::IAndroidFrontend::triggerCandidateAction>(idx, actionIdx, isOnFirstPage);
    }

    void setCandidatePagingMode(int mode) {
        return p_frontend->call<fcitx::IAndroidFrontend::setCandidatePagingMode>(mode);
    }

    void offsetCandidatePage(int delta) {
        return p_frontend->call<fcitx::IAndroidFrontend::offsetCandidatePage>(delta);
    }

    void triggerCandidateListTabAction(int id) {
        return p_frontend->call<fcitx::IAndroidFrontend::triggerCandidateListTabAction>(id);
    }

    void save() {
        p_instance->save();
    }

    // Settings may stop right after changing a frontend option. Rime's save()
    // releases all sessions and syncs user data, so keep the ordinary settings
    // exit path independent from Rime; shutdown and user-data export still save
    // every addon via save().
    void saveWithoutRime() {
        p_instance->inputMethodManager().save();
        auto &addonManager = p_instance->addonManager();
        const auto &loadedAddons = addonManager.loadedAddonNames();
        for (auto iter = loadedAddons.rbegin(), end = loadedAddons.rend();
             iter != end; iter++) {
            if (*iter == "rime") {
                continue;
            }
            if (auto *addon = addonManager.addon(*iter)) {
                addon->save();
            }
        }
    }

    void exit() {
        // Make sure that the exec doesn't get blocked
        uv_stop(get_event_base());
        // Normally, we would use exec to drive the event loop.
        // Since we are calling loopOnce in JVM repeatedly, we shouldn't have used this function.
        // However, exit events would lose chance to be called in this case.
        // To fix that, we call exec on exit to execute exit events.
        p_instance->eventLoop().exec();
        p_dispatcher->detach();
        p_instance->exit();
        resetGlobalPointers();
    }

    void scheduleEmpty() {
        p_dispatcher->schedule(nullptr);
    }

private:
    std::weak_ptr<fcitx::CandidateList> pinActionList_;
    uint64_t pinActionRevision_ = 0;
    BlockedCandidateUpdate blockedUpdate_;
    fcitx::BlockedWordStore blockedStore_;
    fcitx::BlockedSnapshot publishedBlocks_;
    std::atomic<uint64_t> blockedRevision_{0};
    std::unordered_map<int, fcitx::ScopedConnection> rimeSchemaActionLifetimes;
    std::unique_ptr<fcitx::Instance> p_instance;
    std::unique_ptr<fcitx::EventDispatcher> p_dispatcher;
    fcitx::AddonInstance *p_frontend = nullptr;
    fcitx::AddonInstance *p_quickphrase = nullptr;
    fcitx::AddonInstance *p_unicode = nullptr;
    fcitx::AddonInstance *p_clipboard = nullptr;

    void resetGlobalPointers() {
        std::atomic_store(&publishedBlocks_, fcitx::BlockedSnapshot{});
        p_instance.reset();
        p_dispatcher.reset();
        p_frontend = nullptr;
        p_quickphrase = nullptr;
        p_unicode = nullptr;
        p_clipboard = nullptr;
    }
};

#define DO_IF_NOT_RUNNING(expr) \
    if (!Fcitx::Instance().isRunning()) { \
        FCITX_WARN() << "Fcitx is not running!"; \
        expr; \
    }
#define RETURN_IF_NOT_RUNNING DO_IF_NOT_RUNNING(return)
#define RETURN_VALUE_IF_NOT_RUNNING(v) DO_IF_NOT_RUNNING(return (v))

GlobalRefSingleton *GlobalRef;

JNIEXPORT jint JNICALL
JNI_OnLoad(JavaVM *jvm, void * /* reserved */) {
    GlobalRef = new GlobalRefSingleton(jvm);
    // return supported JNI version; or it will crash
    return JNI_VERSION_1_6;
}

#pragma GCC diagnostic push
#pragma GCC diagnostic ignored "-Wunused-parameter"

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_setupLogStream(JNIEnv *env, jclass clazz, jboolean verbose) {
    static native_streambuf log_streambuf;
    static std::ostream stream(&log_streambuf);
    Fcitx::setLogStream(stream, verbose);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_startupFcitx(
        JNIEnv *env, jclass clazz,
        jstring locale,
        jstring flagRegion,
        jstring appData,
        jstring appLib,
        jstring extData,
        jstring extCache,
        jobjectArray extDomains) {
    if (Fcitx::Instance().isRunning()) {
        FCITX_ERROR() << "Fcitx is already running!";
        return;
    }
    // Fcitx can restart without terminating the Android process. libintl-lite
    // keeps loaded catalogs process-wide, so drop the previous locale's
    // catalogs before setting the locale for this instance.
    closeAllLoadedMessageCatalogs();
    FCITX_INFO() << "Starting...";

    auto locale_ = CString(env, locale);
    auto flagRegion_ = CString(env, flagRegion);
    auto appData_ = CString(env, appData);
    auto appLib_ = CString(env, appLib);
    auto extData_ = CString(env, extData);
    auto extCache_ = CString(env, extCache);

    const std::string lang_ = fcitx::stringutils::split(*locale_, ":")[0];
    const std::string config_home = fcitx::stringutils::joinPath(*extData_, "config");
    const std::string data_home = fcitx::stringutils::joinPath(*extData_, "data");
    const std::string usr_share = fcitx::stringutils::joinPath(*appData_, "usr", "share");
    const std::string locale_dir = fcitx::stringutils::joinPath(usr_share, "locale");
    const std::string libime_data = fcitx::stringutils::concat(
            fcitx::stringutils::joinPath(*extData_, "data", "libime"), ":",
            fcitx::stringutils::joinPath(usr_share, "libime")
    );
    const std::string lua_path = fcitx::stringutils::concat(
            fcitx::stringutils::joinPath(data_home, "lua", "?.lua"), ";",
            fcitx::stringutils::joinPath(data_home, "lua", "?", "init.lua"), ";",
            fcitx::stringutils::joinPath(usr_share, "lua", "5.4", "?.lua"), ";",
            fcitx::stringutils::joinPath(usr_share, "lua", "5.4", "?", "init.lua"), ";",
            ";" // double semicolon, for default path defined in luaconf.h
    );
    const std::string lua_cpath = fcitx::stringutils::concat(
            fcitx::stringutils::joinPath(data_home, "lua", "?.so"), ";",
            fcitx::stringutils::joinPath(usr_share, "lua", "5.4", "?.so"), ";",
            ";"
    );

    // prevent StandardPath from resolving it's hardcoded installation path
    // setenv("SKIP_FCITX_PATH", "1", 1);
    // for fcitx default profile [DefaultInputMethod]
    setenv("LANG", lang_.c_str(), 1);
    // for libintl-lite loading gettext .mo translations
    setenv("LANGUAGE", locale_, 1);
    // for fcitx i18nstring loading translations in .conf files
    setenv("FCITX_LOCALE", locale_, 1);
    setenv("FCITX_FLAG_REGION", flagRegion_, 1);
    setenv("HOME", extData_, 1);
    // system StandardPath::Type::Data
    setenv("XDG_DATA_DIRS", usr_share.c_str(), 1);
    // user StandardPath::Type::PkgConfig
    setenv("FCITX_CONFIG_HOME", config_home.c_str(), 1);
    // user StandardPath::Type::PkgData
    setenv("FCITX_DATA_HOME", data_home.c_str(), 1);
    // system StandardPath::Type::Addon
    setenv("FCITX_ADDON_DIRS", appLib_, 1);
    // libime language model dir
    setenv("LIBIME_MODEL_DIRS", libime_data.c_str(), 1);
    // user StandardPath::Type::Data
    setenv("XDG_DATA_HOME", data_home.c_str(), 1);
    // user StandardPath::Type::Cache
    setenv("XDG_CACHE_HOME", extCache_, 1);
    // user StandardPath::Type::Config
    setenv("XDG_CONFIG_HOME", config_home.c_str(), 1);
    // user StandardPath::Type::Runtime
    setenv("XDG_RUNTIME_DIR", extCache_, 1);
    setenv("LUA_PATH", lua_path.c_str(), 1);
    setenv("LUA_CPATH", lua_cpath.c_str(), 1);

    const char *locale_dir_char = locale_dir.c_str();
    const char *domains[] = {
        "fcitx5",
        "fcitx5-lua",
        "fcitx5-chinese-addons",
        "fcitx5-android",
    };
    for (const auto *domain : domains) {
        bindtextdomain(domain, locale_dir_char);
        fcitx::registerDomain(domain, locale_dir_char);
    }

    const int extDomainsSize = env->GetArrayLength(extDomains);
    for (int i = 0; i < extDomainsSize; i++) {
        auto domain = JRef<jstring>(env, env->GetObjectArrayElement(extDomains, i));
        const auto domainName = *CString(env, domain);
        bindtextdomain(domainName, locale_dir_char);
        fcitx::registerDomain(domainName, locale_dir_char);
    }

    auto candidateListCallback = [](const std::vector<CandidateEntity> &candidates, const int total) {
        auto env = GlobalRef->AttachEnv();
        auto candidatesArray = JRef<jobjectArray>(env, env->NewObjectArray(static_cast<int>(candidates.size()), GlobalRef->Candidate, nullptr));
        int i = 0;
        for (const auto &candidate: candidates) {
            env->SetObjectArrayElement(candidatesArray, i++, candidateEntityToObject(env, candidate));
        }
        auto vararg = JRef<jobjectArray>(env, env->NewObjectArray(2, GlobalRef->Object, nullptr));
        auto candidatesCount = JRef(env, env->NewObject(GlobalRef->Integer, GlobalRef->IntegerInit, total));
        env->SetObjectArrayElement(vararg, 0, *candidatesCount);
        env->SetObjectArrayElement(vararg, 1, *candidatesArray);
        env->CallStaticVoidMethod(GlobalRef->Fcitx, GlobalRef->HandleFcitxEvent, 0, *vararg);
    };
    auto commitStringCallback = [](const std::string &str, const int cursor, const bool fromComposition) {
        auto env = GlobalRef->AttachEnv();
        auto stringCursor = JRef(env, env->NewObject(GlobalRef->Integer, GlobalRef->IntegerInit, cursor));
        auto fromCompositionObj = JRef(env, env->NewObject(GlobalRef->Boolean, GlobalRef->BooleanInit, fromComposition));
        auto vararg = JRef<jobjectArray>(env, env->NewObjectArray(3, GlobalRef->Object, nullptr));
        env->SetObjectArrayElement(vararg, 0, JString(env, str));
        env->SetObjectArrayElement(vararg, 1, stringCursor);
        env->SetObjectArrayElement(vararg, 2, fromCompositionObj);
        env->CallStaticVoidMethod(GlobalRef->Fcitx, GlobalRef->HandleFcitxEvent, 1, *vararg);
    };
    auto preeditCallback = [](const fcitx::Text &clientPreedit) {
        auto env = GlobalRef->AttachEnv();
        auto vararg = JRef<jobjectArray>(env, env->NewObjectArray(1, GlobalRef->FormattedText, nullptr));
        env->SetObjectArrayElement(vararg, 0, fcitxTextToJObject(env, clientPreedit));
        env->CallStaticVoidMethod(GlobalRef->Fcitx, GlobalRef->HandleFcitxEvent, 2, *vararg);
    };
    auto inputPanelCallback = [](const fcitx::Text &preedit, const fcitx::Text &auxUp, const fcitx::Text &auxDown, const std::vector<CandidateActionEntity> &tabs, const std::optional<std::vector<CandidateActionEntity>> &syllables) {
        auto env = GlobalRef->AttachEnv();
        // Only QuickPhrase panels need the extra field. The prompt itself is localized.
        const bool quickPhrase = !auxUp.empty() && Fcitx::Instance().quickPhraseActive();
        auto vararg = JRef<jobjectArray>(env, env->NewObjectArray(quickPhrase ? 6 : 5, GlobalRef->Object, nullptr));
        if (quickPhrase) {
            auto active = JRef(env, env->NewObject(GlobalRef->Boolean, GlobalRef->BooleanInit, true));
            env->SetObjectArrayElement(vararg, 5, active);
        }
        env->SetObjectArrayElement(vararg, 0, fcitxTextToJObject(env, preedit));
        env->SetObjectArrayElement(vararg, 1, fcitxTextToJObject(env, auxUp));
        env->SetObjectArrayElement(vararg, 2, fcitxTextToJObject(env, auxDown));
        auto tabsArray = JRef<jobjectArray>(env, env->NewObjectArray(static_cast<int>(tabs.size()), GlobalRef->CandidateAction, nullptr));
        int i = 0;
        for (const auto &tab: tabs) {
            env->SetObjectArrayElement(tabsArray, i++, fcitxCandidateActionToObject(env, tab));
        }
        env->SetObjectArrayElement(vararg, 3, *tabsArray);
        if (syllables) {
            auto syllablesArray = JRef<jobjectArray>(env, env->NewObjectArray(static_cast<int>(syllables->size()), GlobalRef->CandidateAction, nullptr));
            int j = 0;
            for (const auto &syllable : *syllables) {
                env->SetObjectArrayElement(syllablesArray, j++, fcitxCandidateActionToObject(env, syllable));
            }
            env->SetObjectArrayElement(vararg, 4, *syllablesArray);
        }
        env->CallStaticVoidMethod(GlobalRef->Fcitx, GlobalRef->HandleFcitxEvent, 3, *vararg);
    };
    auto readyCallback = []() {
        auto env = GlobalRef->AttachEnv();
        auto vararg = JRef<jobjectArray>(env, env->NewObjectArray(0, GlobalRef->Object, nullptr));
        env->CallStaticVoidMethod(GlobalRef->Fcitx, GlobalRef->HandleFcitxEvent, 4, *vararg);
    };
    auto keyEventCallback = [](const int sym, const uint32_t states, const uint32_t unicode, const bool up, const int timestamp) {
        auto env = GlobalRef->AttachEnv();
        auto vararg = JRef<jobjectArray>(env, env->NewObjectArray(5, GlobalRef->Object, nullptr));
        env->SetObjectArrayElement(vararg, 0, env->NewObject(GlobalRef->Integer, GlobalRef->IntegerInit, sym));
        env->SetObjectArrayElement(vararg, 1, env->NewObject(GlobalRef->Integer, GlobalRef->IntegerInit, states));
        env->SetObjectArrayElement(vararg, 2, env->NewObject(GlobalRef->Integer, GlobalRef->IntegerInit, unicode));
        env->SetObjectArrayElement(vararg, 3, env->NewObject(GlobalRef->Boolean, GlobalRef->BooleanInit, up));
        env->SetObjectArrayElement(vararg, 4, env->NewObject(GlobalRef->Integer, GlobalRef->IntegerInit, timestamp));
        env->CallStaticVoidMethod(GlobalRef->Fcitx, GlobalRef->HandleFcitxEvent, 5, *vararg);
    };
    auto imChangeCallback = [](const InputMethodStatus &status) {
        auto env = GlobalRef->AttachEnv();
        auto vararg = JRef<jobjectArray>(env, env->NewObjectArray(2, GlobalRef->Object, nullptr));
        auto obj = JRef(env, fcitxInputMethodStatusToJObject(env, status));
        env->SetObjectArrayElement(vararg, 0, obj);
        env->CallStaticVoidMethod(GlobalRef->Fcitx, GlobalRef->HandleFcitxEvent, 6, *vararg);
    };
    auto statusAreaUpdateCallback = [](const std::vector<ActionEntity> &actions, const InputMethodStatus &status) {
        auto env = GlobalRef->AttachEnv();
        auto vararg = JRef<jobjectArray>(env, env->NewObjectArray(2, GlobalRef->Object, nullptr));
        auto actionArray = JRef<jobjectArray>(env, env->NewObjectArray(static_cast<int>(actions.size()), GlobalRef->Action, nullptr));
        int i = 0;
        for (const auto &a: actions) {
            auto obj = JRef(env, fcitxActionToJObject(env, a));
            env->SetObjectArrayElement(actionArray, i++, obj);
        }
        env->SetObjectArrayElement(vararg, 0, actionArray);
        auto statusObj = JRef(env, fcitxInputMethodStatusToJObject(env, status));
        env->SetObjectArrayElement(vararg, 1, statusObj);
        env->CallStaticVoidMethod(GlobalRef->Fcitx, GlobalRef->HandleFcitxEvent, 7, *vararg);
    };
    auto deleteSurroundingCallback = [](const int before, const int after) {
        std::array<int, 2> arr{before, after};
        auto env = GlobalRef->AttachEnv();
        auto vararg = JRef<jobjectArray>(env, env->NewObjectArray(1, GlobalRef->Object, nullptr));
        auto intArray = JRef<jintArray>(env, env->NewIntArray(2));
        env->SetIntArrayRegion(intArray, 0, 2, arr.data());
        env->SetObjectArrayElement(vararg, 0, intArray);
        env->CallStaticVoidMethod(GlobalRef->Fcitx, GlobalRef->HandleFcitxEvent, 8, *vararg);
    };
    auto pagedCandidateCallback = [](const PagedCandidateEntity &paged) {
        auto env = GlobalRef->AttachEnv();
        const int size = static_cast<int>(paged.candidates.size());
        if (size == 0 && !paged.hasNext && !paged.hasPrev) {
            auto vararg = JRef<jobjectArray>(env, env->NewObjectArray(0, GlobalRef->Object, nullptr));
            env->CallStaticVoidMethod(GlobalRef->Fcitx, GlobalRef->HandleFcitxEvent, 9, *vararg);
            return;
        }
        auto candidatesArray = JRef<jobjectArray>(env, env->NewObjectArray(size, GlobalRef->Candidate, nullptr));
        for (int i = 0; i < size; ++i) {
            env->SetObjectArrayElement(candidatesArray, i, candidateEntityToObject(env, paged.candidates[i]));
        }
        auto cursorIndex = JRef(env, env->NewObject(GlobalRef->Integer, GlobalRef->IntegerInit, paged.cursorIndex));
        auto layoutHint = JRef(env, env->NewObject(GlobalRef->Integer, GlobalRef->IntegerInit, static_cast<int>(paged.layoutHint)));
        auto hasPrev = JRef(env, env->NewObject(GlobalRef->Boolean, GlobalRef->BooleanInit, paged.hasPrev));
        auto hasNext = JRef(env, env->NewObject(GlobalRef->Boolean, GlobalRef->BooleanInit, paged.hasNext));
        auto vararg = JRef<jobjectArray>(env, env->NewObjectArray(5, GlobalRef->Object, nullptr));
        env->SetObjectArrayElement(vararg, 0, candidatesArray);
        env->SetObjectArrayElement(vararg, 1, cursorIndex);
        env->SetObjectArrayElement(vararg, 2, layoutHint);
        env->SetObjectArrayElement(vararg, 3, hasPrev);
        env->SetObjectArrayElement(vararg, 4, hasNext);
        env->CallStaticVoidMethod(GlobalRef->Fcitx, GlobalRef->HandleFcitxEvent, 9, *vararg);
    };
    auto switchInputMethodCallback = [](const int reason, const std::string &oldIM) {
        auto env = GlobalRef->AttachEnv();
        auto vararg = JRef<jobjectArray>(env, env->NewObjectArray(2, GlobalRef->Object, nullptr));
        auto reasonInteger = JRef(env, env->NewObject(GlobalRef->Integer, GlobalRef->IntegerInit, reason));
        env->SetObjectArrayElement(vararg, 0, reasonInteger);
        env->SetObjectArrayElement(vararg, 1, JString(env, oldIM));
        env->CallStaticVoidMethod(GlobalRef->Fcitx, GlobalRef->HandleFcitxEvent, 10, *vararg);
    };
    auto toastCallback = [](const std::string &s) {
        auto env = GlobalRef->AttachEnv();
        env->CallStaticVoidMethod(GlobalRef->Fcitx, GlobalRef->ShowToast, *JString(env, s));
    };

    umask(007);
    fcitx::StandardPaths::global().syncUmask();

    Fcitx::Instance().startup(*appData_, config_home, [&](auto *androidfrontend) {
        FCITX_INFO() << "Setting up callback";
        readyCallback();
        androidfrontend->template call<fcitx::IAndroidFrontend::setCandidateListCallback>(candidateListCallback);
        androidfrontend->template call<fcitx::IAndroidFrontend::setCommitStringCallback>(commitStringCallback);
        androidfrontend->template call<fcitx::IAndroidFrontend::setPreeditCallback>(preeditCallback);
        androidfrontend->template call<fcitx::IAndroidFrontend::setInputPanelCallback>(inputPanelCallback);
        androidfrontend->template call<fcitx::IAndroidFrontend::setKeyEventCallback>(keyEventCallback);
        androidfrontend->template call<fcitx::IAndroidFrontend::setInputMethodChangeCallback>(imChangeCallback);
        androidfrontend->template call<fcitx::IAndroidFrontend::setStatusAreaUpdateCallback>(statusAreaUpdateCallback);
        androidfrontend->template call<fcitx::IAndroidFrontend::setDeleteSurroundingCallback>(deleteSurroundingCallback);
        androidfrontend->template call<fcitx::IAndroidFrontend::setPagedCandidateCallback>(pagedCandidateCallback);
        androidfrontend->template call<fcitx::IAndroidFrontend::setSwitchInputMethodCallback>(switchInputMethodCallback);
        androidfrontend->template call<fcitx::IAndroidFrontend::setToastCallback>(toastCallback);
    });
    FCITX_INFO() << "Finishing startup";
}

extern "C"
JNIEXPORT jstring JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_getFcitxTranslation(JNIEnv *env, jclass clazz, jstring domain, jstring str) {
    const char *t = fcitx::translateDomain(*CString(env, domain), *CString(env, str));
    return env->NewStringUTF(t);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_exitFcitx(JNIEnv *env, jclass clazz) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().exit();
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_setRecentFlagRegion(
        JNIEnv *env, jclass clazz, jstring region) {
    setenv("FCITX_RECENT_FLAG_REGION", CString(env, region), 1);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_saveFcitxState(JNIEnv *env, jclass clazz) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().save();
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_saveFcitxStateWithoutRime(JNIEnv *env, jclass clazz) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().saveWithoutRime();
}

extern "C"
JNIEXPORT jstring JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_validateFcitxLuaPlugin(
        JNIEnv *env, jclass, jstring id, jbyteArray source) {
    try {
        if (!id || !source || env->GetArrayLength(source) > static_cast<jsize>(androidlua::MaxBytes))
            return env->NewStringUTF("Invalid Lua plugin");
        std::string bytes(env->GetArrayLength(source), '\0');
        env->GetByteArrayRegion(source, 0, bytes.size(), reinterpret_cast<jbyte *>(bytes.data()));
        if (env->ExceptionCheck()) return nullptr;
        auto name = CString(env, id);
        return env->NewStringUTF(androidlua::validate(*name, bytes).c_str());
    } catch (const std::exception &) {
        return env->NewStringUTF("Lua validation failed");
    }
}

extern "C"
JNIEXPORT jstring JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_reloadFcitxLuaPlugins(JNIEnv *env, jclass) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    try {
        return env->NewStringUTF(Fcitx::Instance().reloadLuaPlugins().c_str());
    } catch (const std::exception &e) {
        FCITX_ERROR() << "Failed to reload imeapi: " << e.what();
        return nullptr;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_reloadFcitxConfig(JNIEnv *env, jclass clazz) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().reloadConfig();
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_sendKeyToFcitxString(JNIEnv *env, jclass clazz, jstring key, jint state, jint code, jboolean up, jint timestamp) {
    RETURN_IF_NOT_RUNNING
    fcitx::Key parsedKey{fcitx::Key::keySymFromString(CString(env, key)),
                         fcitx::KeyStates(static_cast<uint32_t>(state)),
                         code + /* evdev offset */ 8};
    Fcitx::Instance().sendKey(parsedKey, up, timestamp);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_sendKeyToFcitxChar(JNIEnv *env, jclass clazz, jchar c, jint state, jint code, jboolean up, jint timestamp) {
    RETURN_IF_NOT_RUNNING
    const fcitx::Key parsedKey{fcitx::Key::keySymFromString(reinterpret_cast<const char *>(&c)),
                               fcitx::KeyStates(static_cast<uint32_t>(state)),
                               code + /* evdev offset */ 8};
    Fcitx::Instance().sendKey(parsedKey, up, timestamp);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_sendKeySymToFcitx(JNIEnv *env, jclass clazz, jint sym, jint state, jint code, jboolean up, jint timestamp) {
    RETURN_IF_NOT_RUNNING
    fcitx::Key key{fcitx::KeySym(static_cast<uint32_t>(sym)),
                   fcitx::KeyStates(static_cast<uint32_t>(state)),
                   code + /* evdev offset */ 8};
    Fcitx::Instance().sendKey(key, up, timestamp);
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_selectCandidate(JNIEnv *env, jclass clazz, jint idx) {
    RETURN_VALUE_IF_NOT_RUNNING(false)
    return Fcitx::Instance().select(idx);
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_setCandidateCursorNative(JNIEnv *env, jclass clazz, jint idx) {
    RETURN_VALUE_IF_NOT_RUNNING(false)
    return Fcitx::Instance().setCandidateCursor(idx);
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_isInputPanelEmpty(JNIEnv *env, jclass clazz) {
    RETURN_VALUE_IF_NOT_RUNNING(true)
    return Fcitx::Instance().isInputPanelEmpty();
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_resetInputContext(JNIEnv *env, jclass clazz) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().resetInputContext();
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_repositionCursor(JNIEnv *env, jclass clazz, jint position) {
    FCITX_DEBUG() << "repositionCursor: to " << position;
    Fcitx::Instance().repositionCursor(position);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_toggleInputMethod(JNIEnv *env, jclass clazz) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().toggleInputMethod();
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_nextInputMethod(JNIEnv *env, jclass clazz, jboolean forward) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().nextInputMethod(forward == JNI_TRUE);
}

extern "C"
JNIEXPORT jobjectArray JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_listInputMethods(JNIEnv *env, jclass clazz) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    const auto entries = Fcitx::Instance().listInputMethods();
    return fcitxInputMethodEntriesToJObjectArray(env, entries);
}

extern "C"
JNIEXPORT jobject JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_inputMethodStatus(JNIEnv *env, jclass clazz) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    auto status = Fcitx::Instance().inputMethodStatus();
    if (!status) return nullptr;
    return fcitxInputMethodStatusToJObject(env, *status);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_setInputMethod(JNIEnv *env, jclass clazz, jstring ime) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().setInputMethod(CString(env, ime));
}

extern "C"
JNIEXPORT jobjectArray JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_availableInputMethods(JNIEnv *env, jclass clazz) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    auto entries = Fcitx::Instance().availableInputMethods();
    return fcitxInputMethodEntriesToJObjectArray(env, entries);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_setEnabledInputMethods(JNIEnv *env, jclass clazz, jobjectArray array) {
    RETURN_IF_NOT_RUNNING
    int size = env->GetArrayLength(array);
    std::vector<std::string> entries;
    for (int i = 0; i < size; i++) {
        auto string = JRef<jstring>(env, env->GetObjectArrayElement(array, i));
        entries.emplace_back(CString(env, string));
    }
    Fcitx::Instance().setEnabledInputMethods(entries);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_renameEnabledInputMethod(
        JNIEnv *env, jclass clazz, jstring previousName, jstring name) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().renameEnabledInputMethod(CString(env, previousName), CString(env, name));
}

extern "C"
JNIEXPORT jobject JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_getFcitxGlobalConfig(JNIEnv *env, jclass clazz) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    auto cfg = Fcitx::Instance().getGlobalConfig();
    return fcitxRawConfigToJObject(env, *cfg);
}

extern "C"
JNIEXPORT jobject JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_getFcitxAddonConfig(JNIEnv *env, jclass clazz, jstring addon) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    auto result = Fcitx::Instance().getAddonConfig(CString(env, addon));
    return result ? fcitxRawConfigToJObject(env, *result) : nullptr;
}

extern "C"
JNIEXPORT jobject JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_getFcitxAddonSubConfig(JNIEnv *env, jclass clazz, jstring addon, jstring path) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    auto result = Fcitx::Instance().getAddonSubConfig(CString(env, addon), CString(env, path));
    return result ? fcitxRawConfigToJObject(env, *result) : nullptr;
}

extern "C"
JNIEXPORT jobject JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_getFcitxInputMethodConfig(JNIEnv *env, jclass clazz, jstring im) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    auto result = Fcitx::Instance().getInputMethodConfig(CString(env, im));
    return result ? fcitxRawConfigToJObject(env, *result) : nullptr;
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_setFcitxGlobalConfig(JNIEnv *env, jclass clazz, jobject config) {
    RETURN_IF_NOT_RUNNING
    auto rawConfig = jobjectToRawConfig(env, config);
    Fcitx::Instance().setGlobalConfig(rawConfig);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_setFcitxAddonConfig(JNIEnv *env, jclass clazz, jstring addon, jobject config) {
    RETURN_IF_NOT_RUNNING
    auto rawConfig = jobjectToRawConfig(env, config);
    Fcitx::Instance().setAddonConfig(CString(env, addon), rawConfig);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_setFcitxAddonSubConfig(JNIEnv *env, jclass clazz, jstring addon, jstring path, jobject config) {
    RETURN_IF_NOT_RUNNING
    auto rawConfig = jobjectToRawConfig(env, config);
    Fcitx::Instance().setAddonSubConfig(CString(env, addon), CString(env, path), rawConfig);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_setFcitxInputMethodConfig(JNIEnv *env, jclass clazz, jstring im, jobject config) {
    RETURN_IF_NOT_RUNNING
    auto rawConfig = jobjectToRawConfig(env, config);
    Fcitx::Instance().setInputMethodConfig(CString(env, im), rawConfig);
}

extern "C"
JNIEXPORT jobjectArray JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_getFcitxAddons(JNIEnv *env, jclass clazz) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    const auto &addons = Fcitx::Instance().getAddons();
    jobjectArray array = env->NewObjectArray(static_cast<int>(addons.size()), GlobalRef->AddonInfo, nullptr);
    int i = 0;
    for (const auto addon: addons) {
        auto obj = JRef(env, fcitxAddonStatusToJObject(env, addon));
        env->SetObjectArrayElement(array, i++, obj);
    }
    return array;
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_setFcitxAddonState(JNIEnv *env, jclass clazz, jobjectArray name, jbooleanArray state) {
    RETURN_IF_NOT_RUNNING
    int nameLength = env->GetArrayLength(name);
    int stateLength = env->GetArrayLength(state);
    if (nameLength != stateLength) {
        FCITX_WARN() << "Addon name and state length mismatch!";
        return;
    }
    std::map<std::string, bool> map;
    const auto enabled = env->GetBooleanArrayElements(state, nullptr);
    for (int i = 0; i < nameLength; i++) {
        auto jName = JRef<jstring>(env, env->GetObjectArrayElement(name, i));
        map.emplace(CString(env, jName), enabled[i]);
    }
    env->ReleaseBooleanArrayElements(state, enabled, JNI_ABORT);
    Fcitx::Instance().setAddonState(map);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_triggerQuickPhraseInput(JNIEnv *env, jclass clazz) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().triggerQuickPhrase();
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_triggerUnicodeInput(JNIEnv *env, jclass clazz) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().triggerUnicode();
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_setFcitxClipboard(JNIEnv *env, jclass clazz, jstring string, jboolean password) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().setClipboard(CString(env, string), password == JNI_TRUE);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_focusInputContext(JNIEnv *env, jclass clazz, jboolean focus) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().focusInputContext(focus);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_focusInputContextOutIn(JNIEnv *env, jclass clazz) {
    RETURN_IF_NOT_RUNNING
    auto &instance = Fcitx::Instance();
    instance.focusInputContext(false);
    instance.focusInputContext(true);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_activateInputContext(JNIEnv *env, jclass clazz, jint uid, jstring pkg_name) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().activateInputContext(uid, CString(env, pkg_name));
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_deactivateInputContext(JNIEnv *env, jclass clazz, jint uid) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().deactivateInputContext(uid);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_setCapabilityFlags(JNIEnv *env, jclass clazz, jlong flags) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().setCapabilityFlags(static_cast<uint64_t>(flags));
}

extern "C"
JNIEXPORT jobjectArray JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_getFcitxStatusAreaActions(JNIEnv *env, jclass clazz) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    const auto actions = Fcitx::Instance().statusAreaActions();
    int size = static_cast<int>(actions.size());
    jobjectArray array = env->NewObjectArray(size, GlobalRef->Action, nullptr);
    for (int i = 0; i < size; i++) {
        auto obj = JRef(env, fcitxActionToJObject(env, actions[i]));
        env->SetObjectArrayElement(array, i, obj);
    }
    return array;
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_activateUserInterfaceAction(JNIEnv *env, jclass clazz, jint id) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().activateAction(static_cast<int>(id));
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_deployFcitxRime(JNIEnv *env, jclass clazz) {
    RETURN_VALUE_IF_NOT_RUNNING(false)
    return Fcitx::Instance().deployRime();
}

extern "C"
JNIEXPORT jobjectArray JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_getFcitxRimeSchemaActions(JNIEnv *env, jclass clazz) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    try {
        const auto actions = Fcitx::Instance().rimeSchemaActions();
        const auto size = static_cast<int>(actions.size());
        jobjectArray array = env->NewObjectArray(size, GlobalRef->Action, nullptr);
        for (int i = 0; i < size; i++) {
            auto obj = JRef(env, fcitxActionToJObject(env, actions[i]));
            env->SetObjectArrayElement(array, i, obj);
        }
        return array;
    } catch (const std::exception &e) {
        FCITX_WARN() << "Failed to list Rime schemas: " << e.what();
        return nullptr;
    }
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_activateFcitxRimeSchemaAction(JNIEnv *env, jclass clazz, jint id) {
    RETURN_VALUE_IF_NOT_RUNNING(false)
    try {
        return Fcitx::Instance().activateRimeSchemaAction(static_cast<int>(id));
    } catch (const std::exception &e) {
        FCITX_WARN() << "Failed to activate Rime schema: " << e.what();
        return false;
    }
}

extern "C"
JNIEXPORT jobjectArray JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_getFcitxCandidates(JNIEnv *env, jclass clazz, jint offset, jint limit) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    auto candidates = Fcitx::Instance().getCandidates(static_cast<int>(offset), static_cast<int>(limit));
    int size = static_cast<int>(candidates.size());
    jobjectArray array = env->NewObjectArray(size, GlobalRef->Candidate, nullptr);
    for (int i = 0; i < size; i++) {
        auto obj = JRef(env, candidateEntityToObject(env, candidates[i]));
        env->SetObjectArrayElement(array, i, obj);
    }
    return array;
}

extern "C"
JNIEXPORT jobject JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_getFcitxCandidateViewportSnapshot(
        JNIEnv *env, jclass clazz, jint limit, jboolean eligibleOnly) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    return candidateViewportEntityToObject(env, Fcitx::Instance().getCandidateViewportSnapshot(limit, eligibleOnly));
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_setFcitxCandidateViewportIfCurrent(
        JNIEnv *env, jclass clazz, jlong revision, jint firstPageSize,
        jintArray firstPageIndices, jint firstSymbolIndex) {
    RETURN_VALUE_IF_NOT_RUNNING(false)
    std::vector<int> indices;
    if (firstPageIndices) {
        const auto size = env->GetArrayLength(firstPageIndices);
        indices.resize(size);
        if (size > 0) env->GetIntArrayRegion(firstPageIndices, 0, size, indices.data());
    }
    return Fcitx::Instance().setCandidateViewportIfCurrent(revision, firstPageSize, indices, firstSymbolIndex);
}

extern "C"
JNIEXPORT jobjectArray JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_getFcitxExpandedCandidates(
        JNIEnv *env, jclass clazz, jint offset, jint limit, jint firstHiddenIndex,
        jintArray excludedIndices, jintArray visibleIndices) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    const auto readIndices = [env](jintArray array) {
        std::vector<int> indices;
        if (array) {
            const auto size = env->GetArrayLength(array);
            indices.resize(size);
            if (size > 0) env->GetIntArrayRegion(array, 0, size, indices.data());
        }
        return indices;
    };
    const auto candidates = Fcitx::Instance().getExpandedCandidates(
            offset, limit, firstHiddenIndex, readIndices(excludedIndices), readIndices(visibleIndices));
    const auto size = static_cast<int>(candidates.size());
    auto array = env->NewObjectArray(size, GlobalRef->Candidate, nullptr);
    for (int i = 0; i < size; i++) {
        auto obj = JRef(env, candidateEntityToObject(env, candidates[i]));
        env->SetObjectArrayElement(array, i, obj);
    }
    return array;
}

extern "C"
JNIEXPORT jobjectArray JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_getFcitxCandidateActions(JNIEnv *env, jclass clazz, jint idx) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    auto actions = Fcitx::Instance().getCandidateActions(idx);
    int size = static_cast<int>(actions.size());
    jobjectArray array = env->NewObjectArray(size, GlobalRef->CandidateAction, nullptr);
    for (int i = 0; i < size; i++) {
        auto obj = JRef(env, fcitxCandidateActionToObject(env, actions[i]));
        env->SetObjectArrayElement(array, i, obj);
    }
    return array;
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_triggerFcitxCandidateAction(JNIEnv *env, jclass clazz, jint idx, jint action_idx, jint is_on_first_page) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().triggerCandidateAction(idx, action_idx, is_on_first_page);
}

namespace {

std::string utf8FromByteArray(JNIEnv *env, jbyteArray bytes) {
    std::string text(env->GetArrayLength(bytes), '\0');
    env->GetByteArrayRegion(bytes, 0, static_cast<jsize>(text.size()),
                           reinterpret_cast<jbyte *>(text.data()));
    return text;
}

} // namespace

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_typeQuickPhraseInput(
        JNIEnv *env, jclass, jbyteArray text) {
    RETURN_VALUE_IF_NOT_RUNNING(false)
    return Fcitx::Instance().typeQuickPhraseText(utf8FromByteArray(env, text));
}

extern "C"
JNIEXPORT jobjectArray JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_getFcitxWubiCodes(
        JNIEnv *env, jclass clazz, jbyteArray text) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    const auto codes = Fcitx::Instance().getWubiCodes(utf8FromByteArray(env, text));
    auto array = env->NewObjectArray(static_cast<jsize>(codes.size()), GlobalRef->String, nullptr);
    for (jsize i = 0; i < static_cast<jsize>(codes.size()); ++i) {
        env->SetObjectArrayElement(array, i, *JString(env, codes[i]));
    }
    return array;
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_loadBlockedCandidates(
        JNIEnv *env, jclass, jstring configDir) {
    try {
        Fcitx::Instance().loadBlockedCandidates(*CString(env, configDir));
    } catch (const std::exception &error) {
        FCITX_ERROR() << "Failed to load blocked candidates: " << error.what();
    }
}

extern "C"
JNIEXPORT jlong JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_blockedWordRevision(JNIEnv *, jclass) {
    return static_cast<jlong>(Fcitx::Instance().blockedRevision());
}

extern "C"
JNIEXPORT jobjectArray JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_readFcitxBlockedCandidates(
        JNIEnv *env, jclass, jbyteArray scheme, jboolean prediction, jboolean words, jboolean rules) {
    const auto values = Fcitx::Instance().readBlockedCandidates(
            utf8FromByteArray(env, scheme), prediction, words, rules);
    auto array = env->NewObjectArray(static_cast<jsize>(values.size()), GlobalRef->String, nullptr);
    if (!array) return nullptr;
    for (jsize i = 0; i < static_cast<jsize>(values.size()); ++i) {
        env->SetObjectArrayElement(array, i, *JString(env, values[i]));
        if (env->ExceptionCheck()) return nullptr;
    }
    return array;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_prepareFcitxBlockedWordReplacement(
        JNIEnv *env, jclass, jbyteArray scheme, jboolean prediction,
        jbyteArray replacement, jboolean inPhrases) {
    RETURN_VALUE_IF_NOT_RUNNING(false)
    return Fcitx::Instance().prepareBlockedWordReplacement(
            utf8FromByteArray(env, scheme), prediction, utf8FromByteArray(env, replacement), inPhrases);
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_prepareFcitxBlockedCandidates(
        JNIEnv *env, jclass, jbyteArray scheme, jboolean regular, jboolean prediction, jboolean add) {
    RETURN_VALUE_IF_NOT_RUNNING(false)
    return Fcitx::Instance().prepareBlockedCandidates(
            utf8FromByteArray(env, scheme), regular, prediction, add);
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_persistBlockedCandidates(
        JNIEnv *env, jclass, jobjectArray words, jobjectArray replacements, jbooleanArray inPhrases,
        jbyteArray renameFrom) {
    // Decode and deduplicate the batch on IO, not on the key event dispatcher.
    try {
        BlockedCandidateUpdate::Selection selection;
        BlockedCandidateUpdate::Replacements rules;
        const auto size = env->GetArrayLength(words);
        std::vector<jboolean> flags;
        if (replacements) {
            if (!inPhrases || env->GetArrayLength(replacements) != size ||
                env->GetArrayLength(inPhrases) != size) return false;
            flags.resize(size);
            env->GetBooleanArrayRegion(inPhrases, 0, size, flags.data());
            if (env->ExceptionCheck()) return false;
        }
        selection.reserve(size);
        for (jsize i = 0; i < size; ++i) {
            auto bytes = JRef<jbyteArray>(env, env->GetObjectArrayElement(words, i));
            if (!*bytes) return false;
            auto word = utf8FromByteArray(env, bytes);
            if (word.empty() || word.find('\0') != std::string::npos) return false;
            if (replacements) {
                auto value = JRef<jbyteArray>(env, env->GetObjectArrayElement(replacements, i));
                if (*value) {
                    auto text = utf8FromByteArray(env, value);
                    if (text.empty() || text.size() > 4096 || text.find('\0') != std::string::npos) return false;
                    rules.try_emplace(std::move(word), std::move(text), flags[i] == JNI_TRUE);
                    continue;
                }
            }
            selection.insert(std::move(word));
        }
        const auto original = renameFrom ? utf8FromByteArray(env, renameFrom) : std::string{};
        if (renameFrom && (original.empty() || original.find('\0') != std::string::npos)) return false;
        return Fcitx::Instance().persistBlockedCandidates(std::move(selection), std::move(rules), original);
    } catch (const std::exception &error) {
        FCITX_ERROR() << "Failed to persist blocked candidates: " << error.what();
        return false;
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_publishBlockedCandidates(JNIEnv *, jclass) {
    Fcitx::Instance().publishBlockedCandidates();
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_releaseBlockedCandidateUpdate(JNIEnv *, jclass) {
    Fcitx::Instance().releaseBlockedCandidateUpdate();
}

extern "C"
JNIEXPORT jobjectArray JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_getFcitxCandidateActionsIfCurrent(
        JNIEnv *env, jclass clazz, jint idx, jbyteArray candidate_text, jboolean allow_off_page) {
    RETURN_VALUE_IF_NOT_RUNNING(nullptr)
    const auto actions = Fcitx::Instance().getCandidateActionsIfCurrent(
            idx, utf8FromByteArray(env, candidate_text), allow_off_page == JNI_TRUE);
    if (!actions) return nullptr;
    const auto size = static_cast<jsize>(actions->size());
    jobjectArray array = env->NewObjectArray(size, GlobalRef->CandidateAction, nullptr);
    for (jsize i = 0; i < size; i++) {
        auto obj = JRef(env, fcitxCandidateActionToObject(env, (*actions)[i]));
        env->SetObjectArrayElement(array, i, obj);
    }
    return array;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_triggerFcitxCandidateActionIfCurrent(
        JNIEnv *env, jclass clazz, jint idx, jbyteArray candidate_text,
        jint action_id, jbyteArray action_text, jbyteArray action_icon, jboolean allow_off_page) {
    RETURN_VALUE_IF_NOT_RUNNING(false)
    return Fcitx::Instance().triggerCandidateActionIfCurrent(
            idx, utf8FromByteArray(env, candidate_text), action_id,
            utf8FromByteArray(env, action_text), utf8FromByteArray(env, action_icon), allow_off_page == JNI_TRUE);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_setFcitxCandidatePagingMode(JNIEnv *env, jclass clazz, jint mode) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().setCandidatePagingMode(mode);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_offsetFcitxCandidatePage(JNIEnv *env, jclass clazz, jint delta) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().offsetCandidatePage(delta);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_triggerFcitxCandidateListTabAction(JNIEnv *env, jclass clazz, jint id) {
    RETURN_IF_NOT_RUNNING
    Fcitx::Instance().triggerCandidateListTabAction(id);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_loopOnce(JNIEnv *env, jclass clazz) {
    Fcitx::Instance().loopOnce();
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_core_Fcitx_scheduleEmpty(JNIEnv *env, jclass clazz) {
    Fcitx::Instance().scheduleEmpty();
}

extern "C"
JNIEXPORT jobject JNICALL
Java_org_fxboomk_fcitx5_android_core_Key_parse(JNIEnv *env, jclass clazz, jstring raw) {
    fcitx::Key key(*CString(env, raw));
    return env->NewObject(
            GlobalRef->Key,
            GlobalRef->KeyInit,
            key.sym(),
            key.states(),
            *JString(env, key.toString(fcitx::KeyStringFormat::Portable)),
            *JString(env, key.toString(fcitx::KeyStringFormat::Localized))
    );
}

extern "C"
JNIEXPORT jobject JNICALL
Java_org_fxboomk_fcitx5_android_core_Key_create(JNIEnv *env, jclass clazz, jint sym, jint states) {
    fcitx::Key key{fcitx::KeySym(static_cast<uint32_t>(sym)),
                   fcitx::KeyStates(static_cast<uint32_t>(states))};
    return env->NewObject(
            GlobalRef->Key,
            GlobalRef->KeyInit,
            key.sym(),
            key.states(),
            *JString(env, key.toString(fcitx::KeyStringFormat::Portable)),
            *JString(env, key.toString(fcitx::KeyStringFormat::Localized))
    );
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_data_pinyin_PinyinDictManager_pinyinDictConv(JNIEnv *env, jclass clazz, jstring src, jstring dest, jboolean mode) {
    using namespace libime;
    PinyinDictionary dict;
    try {
        dict.load(PinyinDictionary::SystemDict, *CString(env, src),
                  mode == JNI_TRUE ? PinyinDictFormat::Binary : PinyinDictFormat::Text);
        if (mode != JNI_TRUE && dict.trie(PinyinDictionary::SystemDict)->empty()) {
            throw std::invalid_argument("Dictionary contains no valid entries");
        }
        // LibIME copies the stream format to a bufferless ios when exporting text.
        // An exception mask including badbit would make that copy itself throw.
        std::ofstream out(*CString(env, dest), std::ios::out | std::ios::binary);
        if (!out) throw std::ios_base::failure("Cannot open dictionary output");
        dict.save(PinyinDictionary::SystemDict, out,
                  mode == JNI_TRUE ? PinyinDictFormat::Text : PinyinDictFormat::Binary);
        out.close();
        if (!out) throw std::ios_base::failure("Cannot write dictionary output");
    } catch (const std::exception &e) {
        throwJavaException(env, e.what());
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_data_pinyin_PinyinDictManager_pinyinDictValidate(JNIEnv *env, jclass clazz, jstring src) {
    try {
        libime::PinyinDictionary dict;
        dict.load(libime::PinyinDictionary::SystemDict, *CString(env, src),
                  libime::PinyinDictFormat::Binary);
        if (dict.trie(libime::PinyinDictionary::SystemDict)->empty()) {
            throw std::invalid_argument("Dictionary contains no valid entries");
        }
    } catch (const std::exception &e) {
        throwJavaException(env, e.what());
    }
}

extern "C"
JNIEXPORT jobjectArray JNICALL
Java_org_fxboomk_fcitx5_android_data_pinyin_CustomPhraseManager_loadNative(JNIEnv *env, jclass clazz) {
    auto fp = fcitx::StandardPaths::global().open(fcitx::StandardPathsType::PkgData, "pinyin/customphrase");
    if (fp.fd() < 0) {
        FCITX_INFO() << "cannot open pinyin/customphrase";
        return nullptr;
    }
    boost::iostreams::stream_buffer<boost::iostreams::file_descriptor_source>
            buffer(fp.fd(), boost::iostreams::file_descriptor_flags::never_close_handle);
    std::istream in(&buffer);
    fcitx::CustomPhraseDict dict;
    dict.load(in, true);
    int size = 0;
    dict.foreach([&](const std::string &key, std::vector<fcitx::CustomPhrase> &items) {
        FCITX_UNUSED(key);
        size += static_cast<int>(items.size());
    });
    int i = 0;
    jobjectArray array = env->NewObjectArray(size, GlobalRef->PinyinCustomPhrase, nullptr);
    dict.foreach([&](const std::string &key, std::vector<fcitx::CustomPhrase> &items) {
        for (const auto &item: items) {
            env->SetObjectArrayElement(array, i++,
                                       JRef(env, env->NewObject(GlobalRef->PinyinCustomPhrase, GlobalRef->PinyinCustomPhraseInit,
                                                                *JString(env, key),
                                                                item.order(),
                                                                *JString(env, item.value()),
                                                                static_cast<jboolean>(item.autoFollow())
                                            )
                                       )
            );
        }
    });
    return array;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_org_fxboomk_fcitx5_android_data_pinyin_CustomPhraseManager_saveNative(JNIEnv *env, jclass clazz, jobjectArray items) {
    fcitx::CustomPhraseDict dict;
    const int size = env->GetArrayLength(items);
    for (int i = 0; i < size; i++) {
        auto phrase = JRef(env, env->GetObjectArrayElement(items, i));
        auto phraseKey = JRef<jstring>(env, env->GetObjectField(phrase, GlobalRef->PinyinCustomPhraseKey));
        auto phraseOrder = env->GetIntField(phrase, GlobalRef->PinyinCustomPhraseOrder);
        auto phraseValue = JRef<jstring>(env, env->GetObjectField(phrase, GlobalRef->PinyinCustomPhraseValue));
        dict.addPhrase(*CString(env, phraseKey),
                       *CString(env, phraseValue),
                       static_cast<int>(phraseOrder),
                       env->GetBooleanField(phrase, GlobalRef->PinyinCustomPhraseAutoFollow));
    }
    return fcitx::StandardPaths::global().safeSave(
            fcitx::StandardPathsType::PkgData, "pinyin/customphrase",
            [&](int fd) {
                boost::iostreams::stream_buffer<boost::iostreams::file_descriptor_sink>
                        buffer(fd, boost::iostreams::file_descriptor_flags::never_close_handle);
                std::ostream out(&buffer);
                dict.save(out);
                return static_cast<bool>(out.flush());
            });
}

extern "C"
JNIEXPORT jobject JNICALL
Java_org_fxboomk_fcitx5_android_utils_Ini_readFromIni(JNIEnv *env, jclass clazz, jstring src) {
    fcitx::RawConfig config;
    FILE *fp = std::fopen(*CString(env, src), "rb");
    if (!fp) {
        return nullptr;
    }
    fcitx::readFromIni(config, fp);
    std::fclose(fp);
    return fcitxRawConfigToJObject(env, config);
}

extern "C"
JNIEXPORT void JNICALL
Java_org_fxboomk_fcitx5_android_utils_Ini_writeAsIni(JNIEnv *env, jclass clazz, jstring dest, jobject value) {
    FILE *fp = std::fopen(*CString(env, dest), "wb");
    if (!fp) {
        throwJavaException(env, "Unable to open file");
        return;
    }
    auto config = jobjectToRawConfig(env, value);
    fcitx::writeAsIni(config, fp);
    std::fclose(fp);
}

#pragma GCC diagnostic pop
