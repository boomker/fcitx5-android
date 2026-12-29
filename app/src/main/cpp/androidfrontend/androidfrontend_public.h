/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
#ifndef FCITX5_ANDROID_ANDROIDFRONTEND_PUBLIC_H
#define FCITX5_ANDROID_ANDROIDFRONTEND_PUBLIC_H

#include <functional>
#include <map>
#include <unordered_set>
#include <fcitx/text.h>
#include <fcitx/inputcontext.h>
#include <fcitx/candidateaction.h>
#include <fcitx-utils/key.h>

#include "../helper-types.h"

// The IO worker only reads a shared snapshot. The dispatcher publishes a
// change after the worker finishes and serializes it with edits and reloads.
struct BlockedCandidateUpdate {
    struct Replacement {
        std::string text;
        bool inPhrases;
        bool operator==(const Replacement &) const = default;
    };
    using Selection = std::unordered_set<std::string>;
    using Replacements = std::map<std::string, Replacement, std::less<>>;
    std::function<bool(Selection &, Replacements &)> save;
    std::function<void()> publish;
    Selection selection;
};

typedef std::function<void(const std::vector<CandidateEntity> &, const int)> CandidateListCallback;
typedef std::function<void(const std::string &, const int, bool)> CommitStringCallback;
typedef std::function<void(const fcitx::Text &)> ClientPreeditCallback;
typedef std::function<void(const fcitx::Text &, const fcitx::Text &, const fcitx::Text &, const std::vector<CandidateActionEntity> &, const std::optional<std::vector<CandidateActionEntity>> &)> InputPanelCallback;
typedef std::function<void(const int, const uint32_t, const uint32_t, const bool, const int)> KeyEventCallback;
typedef std::function<void(const InputMethodStatus &)> InputMethodChangeCallback;
typedef std::function<void(const std::vector<ActionEntity> &, const InputMethodStatus &)> StatusAreaUpdateCallback;
typedef std::function<void(const int, const int)> DeleteSurroundingCallback;
typedef std::function<void(const std::string &)> ToastCallback;
typedef std::function<void(const PagedCandidateEntity &)> PagedCandidateCallback;
typedef std::function<void(const int, const std::string &)> SwitchInputMethodCallback;

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, keyEvent,
                             void(const fcitx::Key &, bool isRelease, const int timestamp))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, selectCandidate,
                             bool(int idx))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setCandidateCursor,
                             bool(int idx))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, isInputPanelEmpty,
                             bool())

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, resetInputContext,
                             void())

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, repositionCursor,
                             void(int))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, focusInputContext,
                             void(bool))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, activateInputContext,
                             void(const int, const std::string &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, activeInputContext,
                             InputContext * ())

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, deactivateInputContext,
                             void(const int))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setCapabilityFlags,
                             void(uint64_t))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, getCandidates,
                             std::vector<CandidateEntity>(const int, const int))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, getExpandedCandidates,
                             std::vector<CandidateEntity>(int, int, int, const std::vector<int> &,
                                                          const std::vector<int> &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, getCandidateViewportSnapshot,
                             CandidateViewportEntity(int))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setCandidateViewportIfCurrent,
                             bool(std::int64_t, int, const std::vector<int> &, int))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, getCandidateActions,
                             std::vector<CandidateActionEntity>(const int))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, usesCandidateViewportPolicy, bool())

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, pinyinBlockedWords,
                             const std::unordered_set<std::string> *(fcitx::InputContext *, uint64_t &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, candidateBlockScope, std::string())
FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, displayCandidateText, std::string(const std::string &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, getBlockedCandidates,
                             std::vector<std::string>(const std::string &, bool))
FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, getBlockedWordReplacements,
                             std::vector<std::string>(const std::string &, bool))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, prepareBlockedCandidates,
                             bool(const std::string &, bool, bool, bool, BlockedCandidateUpdate &))
FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, prepareBlockedWordReplacement,
                             bool(const std::string &, bool, const std::string &, bool,
                                  BlockedCandidateUpdate &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, blockCandidate,
                             bool(const std::string &, const std::string &, BlockedCandidateUpdate &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, triggerCandidateAction,
                             void(const int, const int, const int))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, triggerTabAction,
                             void(const int))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, showToast,
                             void(const std::string &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setCandidatePagingMode,
                             void(const int))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, offsetCandidatePage,
                             void(int))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, triggerCandidateListTabAction,
                             void(int))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setCandidateListCallback,
                             void(const CandidateListCallback &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setCommitStringCallback,
                             void(const CommitStringCallback &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setPreeditCallback,
                             void(const ClientPreeditCallback &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setInputPanelCallback,
                             void(const InputPanelCallback &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setKeyEventCallback,
                             void(const KeyEventCallback &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setInputMethodChangeCallback,
                             void(const InputMethodChangeCallback &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setStatusAreaUpdateCallback,
                             void(const StatusAreaUpdateCallback &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setDeleteSurroundingCallback,
                             void(const DeleteSurroundingCallback &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setToastCallback,
                             void(const ToastCallback &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setPagedCandidateCallback,
                             void(const PagedCandidateCallback &))

FCITX_ADDON_DECLARE_FUNCTION(AndroidFrontend, setSwitchInputMethodCallback,
                             void(const SwitchInputMethodCallback &))

#endif // FCITX5_ANDROID_ANDROIDFRONTEND_PUBLIC_H
