/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */

#ifndef FCITX5_ANDROID_ANDROIDFRONTEND_H
#define FCITX5_ANDROID_ANDROIDFRONTEND_H

#include <map>
#include <memory>
#include <optional>
#include <set>
#include <unordered_map>
#include <unordered_set>
#include <fcitx/instance.h>
#include <fcitx/addoninstance.h>
#include <fcitx-utils/i18n.h>

#include "androidfrontend_public.h"
#include "inputcontextcache.h"

namespace fcitx {

class AndroidInputContext;

class AndroidFrontend : public AddonInstance {
public:
    explicit AndroidFrontend(Instance *instance);

    void publishBlockedWords(const BlockedSnapshot &snapshot);
    bool prepareBlockedCandidates(const std::string &scheme, bool regular, bool prediction, bool add,
                                  BlockedCandidateUpdate &update);
    bool prepareBlockedWordReplacement(const std::string &scheme, bool prediction,
                                       const std::string &replacement, bool inPhrases,
                                       BlockedCandidateUpdate &update);
    const CandidateWord *currentCandidateForAction(int idx, bool allowOffPage = false) const;
    std::function<bool(const std::string &)> pinyinBlockFilter(
        InputContext *ic, uint64_t &version) const;
    std::optional<std::string> pinyinCandidateText(
        InputContext *ic, const std::string &scheme, bool prediction, const std::string &text,
        const std::vector<std::pair<size_t, bool>> &selections, bool rawTail, bool commit);
    std::string candidateBlockScope() const;
    std::string displayCandidateText(const std::string &text) const;
    bool blockCandidate(const std::string &scope, const std::string &text,
                        BlockedCandidateUpdate &update);

    Instance *instance() { return instance_; }

    void updateCandidateList(const std::vector<CandidateEntity> &candidates, int total);
    void commitString(const std::string &str, int cursor, bool replacesPendingPreedit);
    void updateClientPreedit(const Text &clientPreedit);
    void updateInputPanel(const Text &preedit, const Text &auxUp, const Text &auxDown,
                          const std::vector<CandidateActionEntity> &tabs,
                          const std::optional<std::vector<CandidateActionEntity>> &syllables);
    void releaseInputContext(int uid);
    void notifyDeletingInputContext(AndroidInputContext *ic);
    void updatePagedCandidate(const PagedCandidateEntity &paged);

    void keyEvent(const Key &key, bool isRelease, int timestamp);
    void forwardKey(const Key &key, bool isRelease);
    bool selectCandidate(int idx);
    bool setCandidateCursor(int idx);
    bool isInputPanelEmpty();
    void resetInputContext();
    void repositionCursor(int idx);
    void focusInputContext(bool focus);
    void activateInputContext(int uid, const std::string &pkgName);
    void deactivateInputContext(int uid);
    [[nodiscard]] InputContext *activeInputContext() const;
    void setCapabilityFlags(uint64_t flag);
    std::vector<CandidateEntity> getCandidates(int offset, int limit);
    std::vector<CandidateEntity> getExpandedCandidates(int offset, int limit, int firstHiddenIndex,
                                                       const std::vector<int> &excludedIndices = {},
                                                       const std::vector<int> &visibleIndices = {});
    CandidateViewportEntity getCandidateViewportSnapshot(int limit, bool eligibleOnly = false);
    bool setCandidateViewportIfCurrent(std::int64_t revision, int firstPageSize,
                                      const std::vector<int> &firstPageIndices, int firstSymbolIndex);
    std::vector<CandidateActionEntity> getCandidateActions(int idx);
    void triggerCandidateAction(int idx, int actionIdx, int isOnFirstPage);
    void triggerTabAction(int idx);
    void deleteSurrounding(int before, int after);
    void showToast(const std::string &s);
    void setCandidatePagingMode(int mode);
    void offsetCandidatePage(int delta);
    void triggerCandidateListTabAction(int id);
    void setCandidateListCallback(const CandidateListCallback &callback);
    void setCommitStringCallback(const CommitStringCallback &callback);
    void setPreeditCallback(const ClientPreeditCallback &callback);
    void setInputPanelCallback(const InputPanelCallback &callback);
    void setKeyEventCallback(const KeyEventCallback &callback);
    void setInputMethodChangeCallback(const InputMethodChangeCallback &callback);
    void setStatusAreaUpdateCallback(const StatusAreaUpdateCallback &callback);
    void setDeleteSurroundingCallback(const DeleteSurroundingCallback &callback);
    void setToastCallback(const ToastCallback &callback);
    void setPagedCandidateCallback(const PagedCandidateCallback &callback);
    void setSwitchInputMethodCallback(const SwitchInputMethodCallback &callback);

private:
    friend class AndroidInputContext;
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, keyEvent);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, selectCandidate);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, setCandidateCursor);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, isInputPanelEmpty);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, resetInputContext);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, repositionCursor);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, focusInputContext);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, activateInputContext);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, activeInputContext);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, deactivateInputContext);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, setCapabilityFlags);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, getCandidates);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, getExpandedCandidates);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, getCandidateViewportSnapshot);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, setCandidateViewportIfCurrent);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, getCandidateActions);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, currentCandidateForAction);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, pinyinBlockFilter);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, pinyinCandidateText);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, candidateBlockScope);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, displayCandidateText);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, publishBlockedWords);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, prepareBlockedCandidates);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, prepareBlockedWordReplacement);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, blockCandidate);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, triggerCandidateAction);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, triggerTabAction);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, showToast);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, setCandidatePagingMode);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, offsetCandidatePage);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, triggerCandidateListTabAction);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, setCandidateListCallback);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, setCommitStringCallback);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, setPreeditCallback);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, setInputPanelCallback);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, setKeyEventCallback);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, setInputMethodChangeCallback);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, setStatusAreaUpdateCallback);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, setDeleteSurroundingCallback);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, setToastCallback);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, setPagedCandidateCallback);
    FCITX_ADDON_EXPORT_FUNCTION(AndroidFrontend, setSwitchInputMethodCallback);

    uint64_t blockedVersion_ = 0;
    BlockedSnapshot blockedCandidates_ = std::make_shared<BlockedWords>();
    size_t replacementCount_ = 0;
    const BlockedList *activeReplacements() const;
    struct CandidateCommit {
        std::string original;
        std::string replacement;
    };
    const CandidateCommit *candidateCommit_ = nullptr;
    const std::string *pinyinCommit_ = nullptr;
    Instance *instance_;
    FocusGroup focusGroup_;
    AndroidInputContext *activeIC_;
    InputContextCache icCache_;
    std::vector<std::unique_ptr<HandlerTableEntry<EventHandler>>> eventHandlers_;
    int pagingMode_;
    bool selectingCandidate_;
    // Set while a Return key (optionally with Ctrl/Shift) is dispatched to the
    // engine, so a preedit it commits is treated like a candidate commit.
    bool committingViaReturn_;

    CandidateListCallback candidateListCallback = [](const std::vector<CandidateEntity> &, const int) {};
    CommitStringCallback commitStringCallback = [](const std::string &, const int, bool) {};
    ClientPreeditCallback preeditCallback = [](const Text &) {};
    InputPanelCallback inputPanelCallback = [](const fcitx::Text &, const fcitx::Text &, const Text &, const std::vector<CandidateActionEntity> &, const std::optional<std::vector<CandidateActionEntity>> &) {};
    KeyEventCallback keyEventCallback = [](const int, const uint32_t, const uint32_t, const bool, const int) {};
    InputMethodChangeCallback imChangeCallback = [](const InputMethodStatus &) {};
    StatusAreaUpdateCallback statusAreaUpdateCallback = [](const std::vector<ActionEntity> &, const InputMethodStatus &) {};
    DeleteSurroundingCallback deleteSurroundingCallback = [](const int, const int) {};
    ToastCallback toastCallback = [](const std::string &) {};
    PagedCandidateCallback pagedCandidateCallback = [](const PagedCandidateEntity &) {};
    SwitchInputMethodCallback switchInputMethodCallback = [](const int, const std::string &) {};

    InputMethodStatus makeInputMethodStatus(InputContext* ic);
    std::vector<ActionEntity> makeStatusAreaActions(InputContext* ic);
};
} // namespace fcitx

#endif //FCITX5_ANDROID_ANDROIDFRONTEND_H
