/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
#include <fcitx/addonfactory.h>
#include <fcitx/addonmanager.h>
#include <fcitx/candidatelist.h>
#include <fcitx/focusgroup.h>
#include <fcitx/inputcontextmanager.h>
#include <fcitx/inputmethodengine.h>
#include <fcitx/inputmethodmanager.h>
#include <fcitx/inputpanel.h>
#include <fcitx/statusarea.h>
#include <fcitx-utils/event.h>
#include <fcitx-config/iniparser.h>

#include "androidfrontend.h"
#include "expandedcandidateorder.h"
#include <algorithm>
#include <atomic>
#include <stdexcept>
#include <string_view>
#include <unordered_map>
#include <unordered_set>

FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, candidateViewportPolicyEnabled,
                             bool(fcitx::InputContext *))
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, preeditSyllableActions,
                             std::vector<fcitx::CandidateAction>(fcitx::InputContext *))
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, candidateViewportGeneration,
                             std::uint64_t(fcitx::InputContext *))
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, candidatePinyinAnnotationOnTop,
                             bool(const fcitx::CandidateWord *))
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, candidateIsPreferredFallback,
                             bool(const fcitx::CandidateWord *))
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, candidateIsShuangpinCorrection,
                             bool(const fcitx::CandidateWord *))
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, candidateIsLua,
                             bool(const fcitx::CandidateWord *))
FCITX_ADDON_DECLARE_FUNCTION(
        PinyinEngine, filterAndroidCandidates,
        bool(fcitx::InputContext *, const std::function<bool(const fcitx::CandidateWord &)> &))
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, refreshAndroidCandidateFilter,
                             int(fcitx::InputContext *))
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, refreshCandidatePreedit,
                             void(fcitx::InputContext *))
FCITX_ADDON_DECLARE_FUNCTION(PinyinEngine, setCandidateViewport,
                             bool(fcitx::InputContext *, int,
                                  const std::vector<const fcitx::CandidateWord *> &,
                                  const fcitx::CandidateWord *, bool))

namespace fcitx {

namespace {
std::atomic<std::int64_t> candidateRevisionSequence{0};
constexpr char BlockedCandidatesPath[] = "conf/blocked-candidates.conf";

std::string blockScope(const std::string &scheme, bool prediction) {
    return (prediction ? "Prediction:" : "Candidate:") + scheme;
}

// The engine can clear the panel before committing the selected candidate.
// Keep the original type and scheme for the synchronous dispatch only.
template<typename T>
class ScopedValue {
public:
    ScopedValue(T &value, T temporary) : value_(value), previous_(std::exchange(value, temporary)) {}
    ~ScopedValue() { value_ = previous_; }
private:
    T &value_;
    T previous_;
};

bool isReturnKey(const Key &key) {
    switch (key.sym()) {
    case FcitxKey_Return:
    case FcitxKey_KP_Enter:
    case FcitxKey_ISO_Enter:
        return true;
    default:
        return false;
    }
}
} // namespace

class AndroidInputContext : public InputContextV2 {
    std::int64_t candidateRevision_ = 0;
    std::weak_ptr<CandidateList> filteredCommonList_;
    std::unordered_set<const CandidateWord *> hiddenCommonWords_;
    bool refreshBlockedPreedit_ = false;
    bool pinyinAnnotationPlacementApiMissing_ = false;
    bool pinyinPreferredFallbackApiMissing_ = false;
    bool pinyinLuaCandidateApiMissing_ = false;
    bool pinyinCorrectionApiMissing_ = false;
    std::weak_ptr<CandidateList> revisionCandidateList_;
    std::uint64_t viewportGeneration_ = 0;
    std::weak_ptr<CandidateList> viewportCandidateList_;
    int viewportCandidateTotal_ = -1;

public:
    AndroidInputContext(AndroidFrontend *frontend,
                        InputContextManager &inputContextManager,
                        int uid,
                        const std::string &pkgName)
            : InputContextV2(inputContextManager, pkgName),
              frontend_(frontend),
              uid_(uid) {
        created();
    }

    ~AndroidInputContext() override {
        frontend_->notifyDeletingInputContext(this);
        frontend_->releaseInputContext(uid_);
        destroy();
    }

    [[nodiscard]] const char *frontend() const override { return "androidfrontend"; }

    void commitStringImpl(const std::string &text) override {
        // A pending client preedit means this commit replaces the composition shown
        // in the editor, which is what the Kotlin layer treats as "from composition".
        frontend_->commitString(text, -1, !inputPanel().clientPreedit().empty());
    }

    void commitStringWithCursorImpl(const std::string &text, size_t cursor) override {
        frontend_->commitString(text, static_cast<int>(cursor),
                                !inputPanel().clientPreedit().empty());
    }

    void forwardKeyImpl(const ForwardKeyEvent &key) override {
        frontend_->forwardKey(key.rawKey(), key.isRelease());
    }

    void deleteSurroundingTextImpl(int offset, unsigned int size) override {
        const int before = -offset;
        const int after = offset + static_cast<int>(size);
        if (before < 0 || after < 0) {
            FCITX_WARN() << "Invalid deleteSurrounding request: offset=" << offset << ", size="
                         << size;
            return;
        }
        frontend_->deleteSurrounding(before, after);
    }

    void updatePreeditImpl() override {
        frontend_->updateClientPreedit(filterText(inputPanel().clientPreedit()));
    }

    void updateInputPanel() {
        const InputPanel &ip = inputPanel();
        if (std::exchange(refreshBlockedPreedit_, false) &&
            (!ip.preedit().empty() || !ip.clientPreedit().empty())) {
            refreshCandidatePreedit();
        }
        if (ip.empty()) {
          frontend_->updateInputPanel(/*preedit=*/{},
                                      /*auxUp=*/ip.overlayMessage(),
                                      /*auxDown=*/{},
                                      /*tabs=*/{}, /*syllables=*/std::nullopt);
          return;
        }
        std::vector<CandidateActionEntity> tabs;
        std::optional<std::vector<CandidateActionEntity>> syllables;
        auto list = ip.candidateList();
        if (list) {
            auto tabbed = ip.candidateList()->toTabbed();
            if (tabbed) {
                auto tabActions = tabbed->tabActions();
                for (const auto &a: tabActions) {
                    tabs.emplace_back(a);
                }
            }
        }
        if (auto *addon = candidateViewportAddon()) {
            try {
                const auto actions = addon->call<IPinyinEngine::preeditSyllableActions>(this);
                std::vector<CandidateActionEntity> projected;
                projected.reserve(actions.size());
                for (const auto &action : actions) {
                    projected.emplace_back(action);
                }
                syllables = std::move(projected);
            } catch (const std::runtime_error &error) {
                if (std::string_view(error.what()) !=
                    IPinyinEngine::preeditSyllableActions::Name::data()) {
                    throw;
                }
            }
        }
        frontend_->updateInputPanel(
                filterText(ip.preedit()),
                filterText(ip.auxUp()),
                filterText(ip.auxDown()),
                tabs,
                syllables
        );
    }

    // Keep the original words alive so Undo can restore the current composition.
    void filterBlockedCandidates(const std::unordered_set<std::string> &blocked, bool restore = false) {
        const auto list = inputPanel().candidateList();
        auto *bulk = list ? list->toBulk() : nullptr;
        if (!bulk || bulk->totalSize() < 0) return;
        if (list->toTabbed()) {
            if (auto *addon = candidateViewportAddon()) {
                try {
                    const int changed = addon->call<IPinyinEngine::refreshAndroidCandidateFilter>(this);
                    if (changed >= 0) {
                        if (changed) {
                            candidateRevision_ = 0;
                            refreshBlockedPreedit_ = true;
                        }
                        return;
                    }
                } catch (const std::runtime_error &error) {
                    if (std::string_view(error.what()) !=
                        IPinyinEngine::refreshAndroidCandidateFilter::Name::data()) throw;
                }
            }
        }
        const auto hidden = [&](const CandidateWord &word) {
            return !word.isPlaceHolder() && !word.sourceCandidate() &&
                   blocked.contains(filterString(word.text()));
        };
        // Predictions are short. Re-evaluate the original words so toggling
        // conversion can reveal a previously hidden word without resetting
        // the cursor when the visible sequence is unchanged.
        auto *common = dynamic_cast<CommonCandidateList *>(list.get());
        if (common && !list->toTabbed()) {
            std::unordered_set<const CandidateWord *> excluded;
            for (size_t i = 0; i < common->originSize(); ++i) {
                const auto &word = common->originCandidate(i);
                if (!blocked.empty() && hidden(word)) excluded.insert(&word);
            }
            if (excluded.empty()) {
                if (filteredCommonList_.lock() != list) return;
                common->clearFilter();
                filteredCommonList_.reset();
                hiddenCommonWords_.clear();
            } else {
                if (filteredCommonList_.lock() == list && excluded == hiddenCommonWords_) return;
                filteredCommonList_ = list;
                hiddenCommonWords_ = std::move(excluded);
                common->setFilter([this](const CandidateWord &word) {
                    return !hiddenCommonWords_.contains(&word);
                });
            }
            if (common->empty()) common->setGlobalCursorIndex(-1);
            else if (common->globalCursorIndex() < 0) common->setGlobalCursorIndex(0);
            candidateRevision_ = 0;
            refreshBlockedPreedit_ = true;
            return;
        }
        if (!restore) {
            int i = 0;
            while (i < bulk->totalSize() && !hidden(bulk->candidateFromAll(i))) ++i;
            if (i == bulk->totalSize()) return;
        }

        std::function<bool(const CandidateWord &)> visible;
        if (!blocked.empty()) visible = [&](const CandidateWord &word) { return !hidden(word); };
        bool filtered = false;
        if (!common || list->toTabbed()) {
            if (auto *addon = candidateViewportAddon()) {
                try {
                    filtered = addon->call<IPinyinEngine::filterAndroidCandidates>(this, visible);
                } catch (const std::runtime_error &error) {
                    if (std::string_view(error.what()) != IPinyinEngine::filterAndroidCandidates::Name::data()) {
                        throw;
                    }
                }
            }
        }
        if (!filtered && common) {
            if (visible) common->setFilter(visible);
            else common->clearFilter();
        } else if (!filtered) {
            // Compatibility with older optional engines without reversible filtering.
            auto *items = list->toModifiable();
            if (!items || restore) return;
            for (int i = items->totalSize() - 1; i >= 0; --i) {
                if (hidden(items->candidateFromAll(i))) items->remove(i);
            }
        }
        if (common && common->empty()) common->setGlobalCursorIndex(-1);
        candidateRevision_ = 0;
        refreshBlockedPreedit_ = true;
    }

    bool refreshCandidatePreedit() {
        auto *addon = candidateViewportAddon();
        if (!addon) return false;
        try {
            addon->call<IPinyinEngine::refreshCandidatePreedit>(this);
            return true;
        } catch (const std::runtime_error &error) {
            if (std::string_view(error.what()) != IPinyinEngine::refreshCandidatePreedit::Name::data()) {
                throw;
            }
            return false;
        }
    }

    void updateCandidatesBulk() {
        candidateRevision_ = ++candidateRevisionSequence;
        revisionCandidateList_ = inputPanel().candidateList();
        viewportGeneration_ = currentViewportGeneration().value_or(0);
        std::vector<CandidateEntity> candidates;
        int total = 0;
        const auto &list = inputPanel().candidateList();
        const auto *rules = frontend_->activeReplacements();
        if (list) {
            const auto &bulk = list->toBulk();
            if (bulk) {
                total = bulk->totalSize();
                // limit candidate count to 16 (for paging)
                const int limit = total < 0 ? 16 : std::min(total, 16);
                for (int i = 0; i < limit; i++) {
                    try {
                        // maybe unnecessary; I don't see anywhere using `CandidateWord::setPlaceHolder`
                        // if (candidate.isPlaceHolder()) continue;
                        candidates.emplace_back(candidateEntity(bulk->candidateFromAll(i), rules));
                    } catch (const std::invalid_argument &e) {
                        FCITX_WARN() << "updateCandidatesBulk(): " << e.what();
                        total = static_cast<int>(candidates.size());
                        break;
                    }
                }
            } else {
                total = list->size();
                for (int i = 0; i < total; i++) {
                    candidates.emplace_back(candidateEntity(list->candidate(i), rules));
                }
            }
        }
        frontend_->updateCandidateList(candidates, total);
    }

    void updateCandidatesPaged() {
        candidateRevision_ = ++candidateRevisionSequence;
        revisionCandidateList_ = inputPanel().candidateList();
        viewportGeneration_ = currentViewportGeneration().value_or(0);
        const auto &list = inputPanel().candidateList();
        if (!list) {
            frontend_->updatePagedCandidate(PagedCandidateEntity::Empty);
            return;
        }
        int cursorIndex = list->cursorIndex();
        CandidateLayoutHint layoutHint = list->layoutHint();
        bool hasPrev = false;
        bool hasNext = false;
        const auto &pageable = list->toPageable();
        if (pageable) {
            hasPrev = pageable->hasPrev();
            hasNext = pageable->hasNext();
        }
        int size = list->size();
        std::unordered_map<const CandidateWord *, int> nativeIndices;
        if (usesCandidateViewportPolicy()) {
            const auto *bulk = list->toBulk();
            const int total = bulk ? bulk->totalSize() : -1;
            for (int i = 0; i < total; ++i) {
                nativeIndices.emplace(&bulk->candidateFromAll(i), i);
            }
        }
        std::vector<CandidateEntity> candidates;
        candidates.reserve(size);
        const auto *rules = frontend_->activeReplacements();
        for (int i = 0; i < size; i++) {
            const auto &word = list->candidate(i);
            auto candidate = candidateEntityWithLabel(list->label(i), word, rules);
            const auto index = nativeIndices.find(&word);
            if (index != nativeIndices.end()) candidate.nativeIndex = index->second;
            candidates.push_back(std::move(candidate));
        }
        PagedCandidateEntity paged(candidates, cursorIndex, layoutHint, hasPrev, hasNext);
        frontend_->updatePagedCandidate(paged);
    }

    void selectWord(const CandidateWord &word) {
        const auto *rules = frontend_->activeReplacements();
        if (rules && (word.isPlaceHolder() || word.sourceCandidate())) rules = nullptr;
        ScopedValue selectedRules(frontend_->commitReplacements_, rules);
        word.select(this);
    }

    bool selectCandidateBulk(int idx) {
        const auto &list = inputPanel().candidateList();
        if (!list) {
            return false;
        }
        const auto &bulk = list->toBulk();
        try {
            if (bulk) {
                selectWord(bulk->candidateFromAll(idx));
            } else {
                selectWord(list->candidate(idx));
            }
        } catch (const std::invalid_argument &e) {
            FCITX_WARN() << "selectCandidate index out of range";
            return false;
        }
        return true;
    }

    bool selectCandidatePaged(int idx) {
        const auto &list = inputPanel().candidateList();
        if (!list) {
            return false;
        }
        try {
            if (idx >= list->size()) {
                const auto &bulk = list->toBulk();
                if (!bulk) {
                    FCITX_WARN() << "selectCandidate index out of range";
                    return false;
                }
                selectWord(bulk->candidateFromAll(idx));
            } else {
                selectWord(list->candidate(idx));
            }
        } catch (const std::invalid_argument &e) {
            FCITX_WARN() << "selectCandidate index out of range";
            return false;
        }
        return true;
    }

    std::vector<CandidateEntity> getCandidates(const int offset, const int limit) {
        std::vector<CandidateEntity> candidates;
        const auto &list = inputPanel().candidateList();
        if (list) {
            const auto *rules = frontend_->activeReplacements();
            const int last = offset + limit;
            const auto &bulk = list->toBulk();
            if (bulk) {
                const int totalSize = bulk->totalSize();
                const int end = totalSize < 0 ? last : std::min(totalSize, last);
                for (int i = offset; i < end; i++) {
                    try {
                        auto candidate = candidateEntity(bulk->candidateFromAll(i), rules);
                        candidate.nativeIndex = i;
                        candidates.push_back(std::move(candidate));
                    } catch (const std::invalid_argument &e) {
                        break;
                    }
                }
            } else {
                const int end = std::min(list->size(), last);
                for (int i = offset; i < end; i++) {
                    auto candidate = candidateEntityWithLabel(list->label(i), list->candidate(i), rules);
                    candidate.nativeIndex = i;
                    candidates.push_back(std::move(candidate));
                }
            }
        }
        return candidates;
    }

    AddonInstance *candidateViewportAddon() {
        const auto *entry = frontend_->instance()->inputMethodEntry(this);
        if (!entry || entry->addon() != "pinyin") return nullptr;
        return frontend_->instance()->addonManager().addon("pinyin", true);
    }

    bool usesCandidateViewportPolicy() {
        auto *addon = candidateViewportAddon();
        if (!addon) return false;
        try {
            return addon->call<IPinyinEngine::candidateViewportPolicyEnabled>(this) &&
                   currentViewportGeneration().has_value();
        } catch (const std::runtime_error &error) {
            // Older optional Pinyin addons do not expose this presentation API.
            if (std::string_view(error.what()) == IPinyinEngine::candidateViewportPolicyEnabled::Name::data()) {
                return false;
            }
            throw;
        }
    }

    std::optional<std::uint64_t> currentViewportGeneration() {
        auto *addon = candidateViewportAddon();
        if (!addon) return std::nullopt;
        try {
            return addon->call<IPinyinEngine::candidateViewportGeneration>(this);
        } catch (const std::runtime_error &error) {
            if (std::string_view(error.what()) == IPinyinEngine::candidateViewportGeneration::Name::data()) {
                return std::nullopt;
            }
            throw;
        }
    }

    void synchronizeCandidateRevision() {
        const auto list = inputPanel().candidateList();
        const auto generation = currentViewportGeneration().value_or(0);
        if (candidateRevision_ == 0 || revisionCandidateList_.lock() != list ||
            viewportGeneration_ != generation) {
            candidateRevision_ = ++candidateRevisionSequence;
            revisionCandidateList_ = list;
            viewportGeneration_ = generation;
        }
    }

    CandidateViewportEntity getCandidateViewportSnapshot(int limit) {
        CandidateViewportEntity snapshot;
        synchronizeCandidateRevision();
        const auto list = inputPanel().candidateList();
        snapshot.revision = candidateRevision_;
        viewportCandidateList_ = list;
        viewportCandidateTotal_ = -1;
        if (!list || limit <= 0) return snapshot;
        const auto *bulk = list->toBulk();
        snapshot.total = bulk ? bulk->totalSize() : list->size();
        viewportCandidateTotal_ = snapshot.total;
        snapshot.foldingEnabled = bulk && snapshot.total >= 0 && usesCandidateViewportPolicy();
        if (!snapshot.foldingEnabled) {
            snapshot.candidates = getCandidates(0, limit);
            for (size_t i = 0; i < snapshot.candidates.size(); ++i) {
                snapshot.candidates[i].nativeIndex = static_cast<int>(i);
            }
            return snapshot;
        }

        std::vector<const CandidateWord *> words;
        std::unordered_map<const CandidateWord *, int> indices;
        words.reserve(snapshot.total);
        for (int i = 0; i < snapshot.total; ++i) {
            const auto *word = &bulk->candidateFromAll(i);
            words.push_back(word);
            indices.emplace(word, i);
        }
        std::unordered_map<const CandidateWord *, int> sources;
        std::unordered_map<const CandidateWord *, int> counts;
        int orphanSource = snapshot.total;
        const auto *actionable = list->toActionable();
        for (const auto *word : words) {
            const auto *source = word->sourceCandidate();
            if (!source) continue;
            if (!sources.contains(source)) {
                const auto index = indices.find(source);
                sources.emplace(source, index == indices.end() ? orphanSource++ : index->second);
            }
            counts[source]++;
            if (actionable) {
                for (const auto &action : actionable->candidateActions(*word)) {
                    if (action.icon() == "folded-symbol") counts[source]++;
                }
            }
        }
        const int end = std::min(limit, snapshot.total);
        snapshot.candidates.reserve(end);
        const auto *rules = frontend_->activeReplacements();
        for (int i = 0; i < end; ++i) {
            auto candidate = candidateEntity(*words[i], rules);
            candidate.nativeIndex = i;
            if (const auto *source = words[i]->sourceCandidate()) {
                candidate.symbolSourceId = sources.at(source);
                candidate.symbolCount = counts.at(source);
            }
            snapshot.candidates.push_back(std::move(candidate));
        }
        // The measured row may pull a default correction or the best abbreviation
        // from beyond the prefix. Keep their score-ranked native identities.
        for (int i = end; i < snapshot.total; ++i) {
            if (!words[i]->isBestAbbreviation() && !words[i]->isFallback()) continue;
            auto candidate = candidateEntity(*words[i], rules);
            candidate.nativeIndex = i;
            snapshot.candidates.push_back(std::move(candidate));
        }
        return snapshot;
    }

    bool setCandidateViewportIfCurrent(std::int64_t revision, int firstPageSize,
                                      const std::vector<int> &firstPageIndices, int firstSymbolIndex) {
        synchronizeCandidateRevision();
        const auto list = inputPanel().candidateList();
        const auto snapshotList = viewportCandidateList_.lock();
        const auto *bulk = list ? list->toBulk() : nullptr;
        auto *addon = candidateViewportAddon();
        if (revision != candidateRevision_ || !snapshotList || snapshotList != list ||
            !bulk || bulk->totalSize() != viewportCandidateTotal_ || !addon ||
            !usesCandidateViewportPolicy()) return false;
        const int total = bulk->totalSize();
        const bool automatic = firstPageSize == 0;
        if (automatic) {
            if (!firstPageIndices.empty() || firstSymbolIndex != -2) return false;
        } else if (firstPageSize < 1 || firstPageSize > total || firstPageIndices.empty() ||
                   firstPageIndices.size() > static_cast<size_t>(firstPageSize) || firstSymbolIndex < -1) {
            return false;
        }
        std::vector<const CandidateWord *> firstPage;
        std::unordered_set<int> seen;
        int symbols = 0;
        for (const int index : firstPageIndices) {
            if (index < 0 || index >= total || !seen.insert(index).second) return false;
            const auto *word = &bulk->candidateFromAll(index);
            firstPage.push_back(word);
            if (word->sourceCandidate()) symbols++;
        }
        const CandidateWord *symbolSource = nullptr;
        if (firstSymbolIndex >= 0) {
            if (firstSymbolIndex >= total || !seen.contains(firstSymbolIndex) || symbols != 1) return false;
            symbolSource = bulk->candidateFromAll(firstSymbolIndex).sourceCandidate();
            if (!symbolSource) return false;
        } else if (!automatic && symbols != 0) {
            return false;
        }
        const bool accepted = addon->call<IPinyinEngine::setCandidateViewport>(
                this, firstPageSize, firstPage, symbolSource, automatic);
        synchronizeCandidateRevision();
        return accepted;
    }

    std::vector<CandidateEntity> getExpandedCandidates(
            int offset, int limit, int firstHiddenIndex,
            const std::vector<int> &excludedIndices, const std::vector<int> &visibleIndices) {
        if (offset < firstHiddenIndex || firstHiddenIndex < 0 || limit <= 0) return {};
        const auto &list = inputPanel().candidateList();
        if (!list) return {};
        const auto *bulk = list->toBulk();
        const int total = bulk ? bulk->totalSize() : -1;
        const auto *entry = frontend_->instance()->inputMethodEntry(this);
        if (total < 0 || !entry || entry->addon() != "pinyin") {
            auto candidates = getCandidates(offset, limit);
            for (size_t i = 0; i < candidates.size(); ++i) {
                candidates[i].nativeIndex = offset + static_cast<int>(i);
            }
            return candidates;
        }

        std::vector<const CandidateWord *> words;
        std::unordered_map<const CandidateWord *, int> indices;
        words.reserve(total);
        indices.reserve(total);
        for (int i = 0; i < total; ++i) {
            const auto *candidate = &bulk->candidateFromAll(i);
            words.push_back(candidate);
            indices.emplace(candidate, i);
        }
        std::vector<int> sources(total, -1);
        for (int i = 0; i < total; ++i) {
            const auto source = indices.find(words[i]->sourceCandidate());
            if (source != indices.end()) sources[i] = source->second;
        }
        const auto order = expandedCandidateOrder(
                sources, firstHiddenIndex, excludedIndices, visibleIndices,
                [&](int index) { return isLuaCandidate(*words[index]); });
        const size_t start = static_cast<size_t>(offset - firstHiddenIndex);
        const int lastVisibleIndex = visibleIndices.empty() ? firstHiddenIndex - 1 : visibleIndices.back();
        std::vector<CandidateEntity> projected;
        projected.reserve(order.size());
        const auto *rules = frontend_->activeReplacements();
        const auto *actionable = list->toActionable();
        for (size_t i = 0; i < order.size(); ++i) {
            const int index = order[i];
            auto candidate = candidateEntity(*words[index], rules);
            candidate.nativeIndex = index;
            const int source = sources[index];
            std::vector<CandidateAction> foldedActions;
            if (source >= 0 && source < index && sources[source] < 0) {
                const bool sourceExcluded =
                        std::find(excludedIndices.begin(), excludedIndices.end(), source) != excludedIndices.end();
                const bool sourceHidden = source >= firstHiddenIndex && !sourceExcluded;
                // Every item in this presentation is beyond the actual first
                // page, even when its source still fits in the horizontal bar.
                if (candidate.comment == "…" && actionable) {
                    auto actions = actionable->candidateActions(*words[index]);
                    for (auto &action : actions) {
                        if (action.icon() == "folded-symbol") foldedActions.push_back(std::move(action));
                    }
                }
                if (!foldedActions.empty()) candidate.displayComment = "";
                if (sourceHidden && (candidate.comment != "…" || !foldedActions.empty())) {
                    candidate.displayComment = "";
                } else if (!sourceHidden && (candidate.comment.empty() || !foldedActions.empty()) &&
                           (!projected.empty() || source != lastVisibleIndex)) {
                    candidate.displayComment = "(" + filterString(words[source]->text()) + ")";
                    candidate.spaceBetweenComment = false;
                }
            }
            projected.push_back(candidate);
            for (const auto &action : foldedActions) {
                auto alternative = candidate;
                alternative.text = action.text();
                alternative.selectionActionId = action.id();
                alternative.actionSourceText = candidate.text;
                projected.push_back(std::move(alternative));
            }
        }
        // Folded alternatives add presentation positions, not engine indices.
        // Slice after expanding them so later pages cannot drop tail candidates.
        const size_t end = std::min(projected.size(), start + static_cast<size_t>(limit));
        std::vector<CandidateEntity> candidates;
        if (start >= end) return candidates;
        candidates.reserve(end - start);
        for (size_t i = start; i < end; ++i) candidates.push_back(std::move(projected[i]));
        return candidates;
    }

    std::vector<CandidateActionEntity> getCandidateAction(const int idx) {
        std::vector<CandidateActionEntity> actions;
        const auto &list = inputPanel().candidateList();
        if (list) {
            const auto &actionable = list->toActionable();
            if (actionable) {
                if (usesCandidateViewportPolicy() || idx >= list->size()) {
                    const auto &bulk = list->toBulk();
                    if (bulk) {
                        try {
                            const auto &c = bulk->candidateFromAll(idx);
                            for (const auto &a: actionable->candidateActions(c)) {
                                actions.emplace_back(a);
                            }
                        } catch (const std::exception &e) {
                            FCITX_WARN() << "getCandidateAction(" << idx << ") failed:" << e.what();
                        }
                    }
                } else {
                    const auto &c = list->candidate(idx);
                    for (const auto &a: actionable->candidateActions(c)) {
                        actions.emplace_back(a);
                    }
                }
            }
        }
        return actions;
    }

    void triggerCandidateAction(const int idx, const int actionIdx, const int isOnFirstPage) {
        const auto &list = inputPanel().candidateList();
        if (!list) return;
        const auto &actionable = list->toActionable();
        if (!actionable) return;
        const auto trigger = [&](const CandidateWord &candidate) {
            if (auto *contextual = dynamic_cast<ContextualActionableCandidateList *>(actionable)) {
                CandidateActionContext context;
                if (isOnFirstPage == 0 || isOnFirstPage == 1) {
                    context.isOnFirstPage = isOnFirstPage == 1;
                }
                contextual->triggerAction(candidate, actionIdx, context);
            } else {
                actionable->triggerAction(candidate, actionIdx);
            }
        };
        if (usesCandidateViewportPolicy() || idx >= list->size()) {
            const auto &bulk = list->toBulk();
            if (bulk) {
                try {
                    const auto &c = bulk->candidateFromAll(idx);
                    trigger(c);
                } catch (const std::exception &e) {
                    FCITX_WARN() << "triggerCandidateAction(" << idx << ") failed:" << e.what();
                }
            }
        } else {
            const auto &c = list->candidate(idx);
            trigger(c);
        }
    }

    void triggerTabAction(const int idx) {
        const auto &list = inputPanel().candidateList();
        if (!list) return;
        const auto &tabbed = list->toTabbed();
        if (!tabbed) return;
        try {
            tabbed->triggerTabAction(idx);
        } catch (const std::exception &e) {
            FCITX_WARN() << "triggerTabAction(" << idx << ") failed:" << e.what();
        }
    }

    void offsetCandidatePage(int delta) {
        if (delta == 0) {
            return;
        }
        const auto &list = inputPanel().candidateList();
        if (!list) {
            return;
        }
        const auto &pageable = list->toPageable();
        if (!pageable) {
            return;
        }
        if (delta > 0 && pageable->hasNext()) {
            pageable->next();
            updateUserInterface(UserInterfaceComponent::InputPanel);
        } else if (delta < 0 && pageable->hasPrev()) {
            pageable->prev();
            updateUserInterface(UserInterfaceComponent::InputPanel);
        }
    }

private:
    AndroidFrontend *frontend_;
    int uid_;

    inline Text filterText(const Text &orig) {
        return frontend_->instance()->outputFilter(this, orig);
    }

    inline std::string filterString(const Text &orig) {
        return filterText(orig).toString();
    }

    CandidateEntity candidateEntity(const CandidateWord &candidate, const AndroidFrontend::BlockedList *rules) {
        auto entity = CandidateEntity("", filterString(candidate.text()), filterString(candidate.comment()),
                                      candidate.spaceBetweenComment(), candidate.isFallback(), candidate.isDeferredFallback());
        if (rules && !candidate.isPlaceHolder() && !candidate.sourceCandidate()) {
            auto display = rules->replace(entity.text, true);
            if (display != entity.text) {
                entity.replacementText = rules->replace(entity.text, false);
                entity.text = std::move(display);
            }
        }
        entity.isAbbreviation = candidate.isAbbreviation();
        entity.isBestAbbreviation = candidate.isBestAbbreviation();
        if (auto *addon = pinyinAnnotationPlacementApiMissing_
                              ? nullptr
                              : candidateViewportAddon()) {
            try {
                entity.isPinyinAnnotationOnTop =
                    addon->call<IPinyinEngine::candidatePinyinAnnotationOnTop>(&candidate);
            } catch (const std::runtime_error &error) {
                // Older optional Pinyin addons keep the existing right-side presentation.
                if (std::string_view(error.what()) !=
                    IPinyinEngine::candidatePinyinAnnotationOnTop::Name::data()) {
                    throw;
                }
                pinyinAnnotationPlacementApiMissing_ = true;
                FCITX_WARN() << "Pinyin addon does not provide candidatePinyinAnnotationOnTop; "
                                "keeping pinyin annotations on the right.";
            }
        }
        if (auto *addon = pinyinPreferredFallbackApiMissing_
                              ? nullptr
                              : candidateViewportAddon()) {
            try {
                entity.isPreferredFallback =
                    addon->call<IPinyinEngine::candidateIsPreferredFallback>(&candidate);
            } catch (const std::runtime_error &error) {
                if (std::string_view(error.what()) !=
                    IPinyinEngine::candidateIsPreferredFallback::Name::data()) {
                    throw;
                }
                pinyinPreferredFallbackApiMissing_ = true;
                FCITX_WARN() << "Pinyin addon does not provide candidateIsPreferredFallback; "
                                "keeping normal correction placement.";
            }
        }
        if (entity.isDeferredFallback && !pinyinCorrectionApiMissing_) {
            if (auto *addon = candidateViewportAddon()) {
                try {
                    entity.isDeferredCorrection =
                        addon->call<IPinyinEngine::candidateIsShuangpinCorrection>(&candidate);
                } catch (const std::runtime_error &error) {
                    if (std::string_view(error.what()) !=
                        IPinyinEngine::candidateIsShuangpinCorrection::Name::data()) {
                        throw;
                    }
                    // Older optional addons still supply the off-page flag.
                    pinyinCorrectionApiMissing_ = true;
                    FCITX_WARN() << "Pinyin addon does not provide candidateIsShuangpinCorrection; "
                                    "deferred candidates retain placement without correction metadata.";
                }
            }
        }
        entity.isLuaCandidate = isLuaCandidate(candidate);
        return entity;
    }

    bool isLuaCandidate(const CandidateWord &candidate) {
        if (auto *addon = pinyinLuaCandidateApiMissing_
                              ? nullptr
                              : candidateViewportAddon()) {
            try {
                return addon->call<IPinyinEngine::candidateIsLua>(&candidate);
            } catch (const std::runtime_error &error) {
                if (std::string_view(error.what()) !=
                    IPinyinEngine::candidateIsLua::Name::data()) {
                    throw;
                }
                pinyinLuaCandidateApiMissing_ = true;
            }
        }
        return false;
    }

    CandidateEntity candidateEntityWithLabel(const Text &label, const CandidateWord &candidate,
                                              const AndroidFrontend::BlockedList *rules) {
        auto entity = candidateEntity(candidate, rules);
        entity.label = filterString(label);
        return entity;
    }
};

AndroidFrontend::AndroidFrontend(Instance *instance)
        : instance_(instance),
          focusGroup_("android", instance->inputContextManager()),
          activeIC_(nullptr),
          icCache_(),
          eventHandlers_(),
          pagingMode_(0),
          selectingCandidate_(false),
          committingViaReturn_(false) {
    reloadConfig();
    eventHandlers_.emplace_back(instance_->watchEvent(
            EventType::InputContextUpdateUI, EventWatcherPhase::Default,
            [this](Event &event) {
                auto &e = static_cast<InputContextUpdateUIEvent &>(event);
                if (blockedCandidates_->empty() || !activeIC_ || e.inputContext() != activeIC_ ||
                    e.component() != UserInterfaceComponent::InputPanel) return;
                const auto it = blockedCandidates_->find(candidateBlockScope());
                if (it != blockedCandidates_->end() && !it->second.hidden.empty()) {
                    activeIC_->filterBlockedCandidates(it->second.hidden);
                }
            }
    ));
    eventHandlers_.emplace_back(instance_->watchEvent(
            EventType::InputContextInputMethodActivated,
            EventWatcherPhase::Default,
            [this](Event &event) {
                auto &e = static_cast<InputMethodActivatedEvent &>(event);
                if (e.inputContext() != activeIC_) return;
                imChangeCallback(makeInputMethodStatus(activeIC_));
            }
    ));
    eventHandlers_.emplace_back(instance_->watchEvent(
            EventType::InputContextSwitchInputMethod,
            EventWatcherPhase::Default,
            [this](Event &event) {
                auto &e = static_cast<InputContextSwitchInputMethodEvent &>(event);
                if (e.inputContext() != activeIC_) return;
                const auto &reason = static_cast<std::underlying_type<InputMethodSwitchedReason>::type>(e.reason());
                const std::string &oldIM = e.oldInputMethod();
                switchInputMethodCallback(reason, oldIM);
            }
    ));
    eventHandlers_.emplace_back(instance_->watchEvent(
            EventType::InputContextFlushUI,
            EventWatcherPhase::Default,
            [this](Event &event) {
                auto &e = static_cast<InputContextFlushUIEvent &>(event);
                if (e.inputContext() != activeIC_) return;
                switch (e.component()) {
                    case UserInterfaceComponent::InputPanel: {
                        activeIC_->updateInputPanel();
                        if (pagingMode_ == 0) {
                            activeIC_->updateCandidatesBulk();
                        } else {
                            activeIC_->updateCandidatesPaged();
                        }
                        break;
                    }
                    case UserInterfaceComponent::StatusArea: {
                        statusAreaUpdateCallback(makeStatusAreaActions(activeIC_), makeInputMethodStatus(activeIC_));
                        break;
                    }
                }
            }
    ));
}

void AndroidFrontend::reloadConfig() {
    RawConfig config;
    readAsIni(config, BlockedCandidatesPath);
    ++blockedVersion_;
    const auto previous = std::exchange(blockedCandidates_, std::make_shared<BlockedWords>());
    replacementCount_ = 0;
    for (const auto &scope : config.subItems()) {
        const auto &section = config[scope];
        auto &list = (*blockedCandidates_)[scope];
        for (const auto &key : section.subItems()) {
            const auto item = section.get(key);
            const auto &word = item->value();
            if (word.empty()) continue;
            // Old files only have numbered values. Store optional metadata under
            // the same key so words and replacement text both use INI escaping.
            const auto replacement = item->get("Replacement");
            if (!replacement || replacement->value().empty()) {
                list.hidden.insert(word);
            } else {
                const auto phrases = item->get("InPhrases");
                list.replacements[word] = {replacement->value(), phrases && phrases->value() == "True"};
            }
        }
        list.indexPhrases();
        replacementCount_ += list.replacements.size();
    }
    if (!activeIC_ || !previous) return;
    const auto scope = candidateBlockScope();
    const auto current = blockedCandidates_->find(scope);
    if (previous->contains(scope) &&
        (current == blockedCandidates_->end() || current->second.hidden.empty())) {
        activeIC_->filterBlockedCandidates({}, true);
    }
    if (previous->contains(scope) || current != blockedCandidates_->end()) {
        activeIC_->updateUserInterface(UserInterfaceComponent::InputPanel);
    }
}

bool AndroidFrontend::usesCandidateViewportPolicy() const {
    return activeIC_ && activeIC_->usesCandidateViewportPolicy();
}

// Borrowed only during a synchronous Pinyin callback on the engine thread.
// The panel preedit has not been populated yet when a new list is built.
const std::unordered_set<std::string> *AndroidFrontend::pinyinBlockedWords(
        InputContext *ic, uint64_t &version) const {
    version = blockedVersion_;
    if (blockedCandidates_->empty() || ic != activeIC_) return nullptr;
    const auto *entry = instance_->inputMethodEntry(ic);
    if (!entry) return nullptr;
    const auto it = blockedCandidates_->find(blockScope(entry->uniqueName(), false));
    return it == blockedCandidates_->end() || it->second.hidden.empty() ? nullptr : &it->second.hidden;
}

std::string AndroidFrontend::candidateBlockScope() const {
    if (!activeIC_) return {};
    const auto *entry = instance_->inputMethodEntry(activeIC_);
    if (!entry || entry->uniqueName().find_first_of("/[]\r\n") != std::string::npos) return {};
    // Match Fcitx.selectPrediction: composing text may live in either preedit.
    const auto &panel = activeIC_->inputPanel();
    const bool prediction = panel.preedit().empty() && panel.clientPreedit().empty();
    return blockScope(entry->uniqueName(), prediction);
}

std::vector<std::string> AndroidFrontend::getBlockedCandidates(
        const std::string &scheme, bool prediction) const {
    const auto it = blockedCandidates_->find(blockScope(scheme, prediction));
    if (it == blockedCandidates_->end()) return {};
    const auto &list = it->second;
    std::vector<std::string> words;
    words.reserve(list.hidden.size() + list.replacements.size());
    words.insert(words.end(), list.hidden.begin(), list.hidden.end());
    for (const auto &[word, _] : list.replacements) words.push_back(word);
    return words;
}

std::vector<std::string> AndroidFrontend::getBlockedWordReplacements(
        const std::string &scheme, bool prediction) const {
    const auto it = blockedCandidates_->find(blockScope(scheme, prediction));
    if (it == blockedCandidates_->end()) return {};
    std::vector<std::string> result;
    result.reserve(it->second.replacements.size() * 3);
    for (const auto &[word, replacement] : it->second.replacements) {
        result.push_back(word);
        result.push_back(replacement.text);
        result.push_back(replacement.inPhrases ? "1" : "0");
    }
    return result;
}

void AndroidFrontend::BlockedList::indexPhrases() {
    phraseLengths.clear();
    for (const auto &[word, rule] : replacements) {
        if (rule.inPhrases) phraseLengths.insert(word.size());
    }
}

std::string AndroidFrontend::BlockedList::replace(const std::string &text, bool display) const {
    const auto exact = replacements.find(text);
    if (exact != replacements.end()) {
        const auto &value = exact->second.text;
        return display ? value + "(" + text + ")" : value;
    }
    if (phraseLengths.empty()) return text;
    // Match the longest original at each UTF-8 boundary. Never scan inserted
    // text again, even if it is itself another configured source word.
    std::string result;
    const std::string_view input(text);
    size_t copied = 0;
    for (size_t offset = 0; offset < text.size();) {
        const auto tail = input.substr(offset);
        auto length = phraseLengths.upper_bound(tail.size());
        auto match = replacements.end();
        while (length != phraseLengths.begin()) {
            const auto it = replacements.find(tail.substr(0, *--length));
            if (it != replacements.end() && it->second.inPhrases) {
                match = it;
                break;
            }
        }
        if (match == replacements.end()) {
            do { ++offset; } while (offset < text.size() && (text[offset] & 0xc0) == 0x80);
            continue;
        }
        result.append(text, copied, offset - copied);
        result.append(match->second.text);
        if (display) result.append("(").append(match->first).append(")");
        offset += match->first.size();
        copied = offset;
    }
    if (!copied) return text;
    result.append(text, copied);
    return result;
}

const AndroidFrontend::BlockedList *AndroidFrontend::activeReplacements() const {
    if (!replacementCount_) return nullptr;
    const auto it = blockedCandidates_->find(candidateBlockScope());
    return it == blockedCandidates_->end() || it->second.replacements.empty() ? nullptr : &it->second;
}

std::string AndroidFrontend::displayCandidateText(const std::string &text) const {
    const auto *rules = activeReplacements();
    return rules ? rules->replace(text, true) : text;
}

bool AndroidFrontend::prepareBlockedCandidates(
        const std::string &scheme, bool regular, bool prediction, bool add,
        BlockedCandidateUpdate &update) {
    if (scheme.empty() || scheme.find_first_of("/[]\r\n") != std::string::npos) return false;
    if ((!regular && !prediction) || (!add && regular && prediction)) return false;
    std::vector<std::string> scopes;
    if (regular) scopes.push_back(blockScope(scheme, false));
    if (prediction) scopes.push_back(blockScope(scheme, true));
    return prepareBlockedCandidate(std::move(scopes), add, update);
}

bool AndroidFrontend::blockCandidate(const std::string &scope, const std::string &text,
                                     BlockedCandidateUpdate &update) {
    if (scope.empty() || scope != candidateBlockScope() ||
        text.empty() || text.find('\0') != std::string::npos) return false;
    update.selection.insert(text);
    return prepareBlockedCandidate({scope}, true, update);
}

bool AndroidFrontend::prepareBlockedWordReplacement(
        const std::string &scheme, bool prediction, const std::string &replacement,
        bool inPhrases, BlockedCandidateUpdate &update) {
    if (scheme.empty() || scheme.find_first_of("/[]\r\n") != std::string::npos ||
        replacement.find('\0') != std::string::npos) return false;
    return prepareBlockedCandidate({blockScope(scheme, prediction)}, false, update,
                                   BlockedReplacement{replacement, inPhrases});
}

bool AndroidFrontend::prepareBlockedCandidate(
        std::vector<std::string> scopes, bool add, BlockedCandidateUpdate &update,
        std::optional<BlockedReplacement> replacement) {
    // Build changed lists and phrase indexes on IO. The dispatcher only swaps
    // complete lists after the atomic save succeeds.
    auto changes = std::make_shared<BlockedWords>();
    update.save = [snapshot = std::shared_ptr<const BlockedWords>(blockedCandidates_),
                   scopes = std::move(scopes), add, replacement = std::move(replacement), changes]
                  (BlockedCandidateUpdate::Selection &selection,
                   BlockedCandidateUpdate::Replacements &imported) {
        for (const auto &scope : scopes) {
            const auto existing = snapshot->find(scope);
            auto &next = (*changes)[scope];
            if (existing != snapshot->end()) next = existing->second;
            bool changed = false;
            if (add && existing == snapshot->end() && scope == scopes.back()) {
                next.hidden.swap(selection);
                next.replacements.swap(imported);
                next.indexPhrases();
                continue;
            }
            for (const auto &[word, rule] : imported) {
                const auto it = next.replacements.find(word);
                if (it != next.replacements.end() && it->second == rule) continue;
                next.hidden.erase(word);
                next.replacements.insert_or_assign(word, rule);
                changed = true;
            }
            for (const auto &word : selection) {
                if (replacement) {
                    auto rule = next.replacements.find(word);
                    if (rule == next.replacements.end() && !next.hidden.contains(word)) return false;
                    if (replacement->text.empty()) {
                        if (rule == next.replacements.end()) continue;
                        next.replacements.erase(rule);
                        next.hidden.insert(word);
                    } else {
                        if (rule != next.replacements.end() && rule->second == *replacement) continue;
                        next.hidden.erase(word);
                        next.replacements[word] = *replacement;
                    }
                    changed = true;
                } else if (add) {
                    if (!next.replacements.contains(word) && next.hidden.insert(word).second) changed = true;
                } else if (next.hidden.erase(word) || next.replacements.erase(word)) {
                    changed = true;
                }
            }
            if (!changed) changes->erase(scope);
            else if (!add || !imported.empty()) next.indexPhrases();
        }
        if (changes->empty()) return true;

        RawConfig config;
        const auto writeSection = [&](const auto &name, const BlockedList &list) {
            int index = 0;
            for (const auto &word : list.hidden) {
                config[name][std::to_string(index++)] = word;
            }
            for (const auto &[word, rule] : list.replacements) {
                auto &item = config[name][std::to_string(index++)];
                item = word;
                item["Replacement"] = rule.text;
                if (rule.inPhrases) item["InPhrases"] = "True";
            }
        };
        for (const auto &[name, entries] : *snapshot) {
            if (!changes->contains(name)) writeSection(name, entries);
        }
        for (const auto &[name, entries] : *changes) writeSection(name, entries);
        return safeSaveAsIni(config, BlockedCandidatesPath);
    };
    update.publish = [this, add, changes] {
        if (changes->empty()) return;
        const auto activeScope = candidateBlockScope();
        // Restoring a live list can synchronously query the pinyin block cache.
        ++blockedVersion_;
        for (auto &[scope, next] : *changes) {
            auto &current = (*blockedCandidates_)[scope];
            replacementCount_ -= current.replacements.size();
            std::swap(current, next);
            replacementCount_ += current.replacements.size();
            // An import may turn a hidden word back into a visible candidate.
            if (activeIC_ && scope == activeScope &&
                (!add || current.replacements.size() > next.replacements.size())) {
                activeIC_->filterBlockedCandidates(current.hidden, true);
            }
            if (current.hidden.empty() && current.replacements.empty()) blockedCandidates_->erase(scope);
        }
        if (activeIC_ && changes->contains(activeScope)) {
            activeIC_->updateUserInterface(UserInterfaceComponent::InputPanel);
        }
    };
    return true;
}

void AndroidFrontend::keyEvent(const Key &key, bool isRelease, const int timestamp) {
    if (!activeIC_) return;
    const auto sym = key.sym();
    const bool compactKey = (sym >= 0x0200e000 && sym <= 0x0200e011) ||
                            sym == 0x0200e100 || sym == 0x0200e101 ||
                            (sym >= 0x0200e200 && sym <= 0x0200e2ff) ||
                            (sym >= 0x0200e300 && sym <= 0x0200e31a) ||
                            (sym >= 0x0200e500 && sym <= 0x0200e519);
    if (compactKey) {
        // Check the actual native IM, since Kotlin's IM update can be queued
        // behind a key. Protocol keys never fall through as application input.
        const auto *entry = instance_->inputMethodEntry(activeIC_);
        if (!key.isVirtual() || !entry || entry->addon() != "pinyin" ||
            (entry->uniqueName() != "shuangpin" &&
             entry->uniqueName().compare(0, 10, "shuangpin-") != 0)) {
            return;
        }
        if (sym >= 0x0200e200 && sym <= 0x0200e2ff) {
            // Configuration must reach Pinyin even while a temporary addon
            // mode owns key routing. It only stores the desired partition;
            // a later mode/group event activates it through ordinary routing.
            if (auto *engine = instance_->inputMethodEngine(activeIC_)) {
                KeyEvent configuration(activeIC_, key, isRelease);
                engine->keyEvent(*entry, configuration);
            }
            return;
        }
    }
    KeyEvent keyEvent(activeIC_, key, isRelease);
    // A Return key (optionally with Ctrl/Shift) can make the active engine commit
    // the preedit as-is; flag commits emitted during that key so the Kotlin layer
    // pads Chinese/English just like it does for a candidate selection.
    ScopedValue returnGuard(committingViaReturn_, !isRelease && isReturnKey(key));
    ScopedValue rules(commitReplacements_, replacementCount_ && !isRelease && activeIC_->inputPanel().candidateList()
            ? activeReplacements() : nullptr);
    activeIC_->keyEvent(keyEvent);
    if (!keyEvent.accepted() && !compactKey) {
        auto sym = key.sym();
        keyEventCallback(sym, key.states(), Key::keySymToUnicode(sym), isRelease, timestamp);
    }
}

void AndroidFrontend::forwardKey(const Key &key, bool isRelease) {
    auto sym = key.sym();
    keyEventCallback(sym, key.states(), Key::keySymToUnicode(sym), isRelease, -1);
}

void AndroidFrontend::commitString(const std::string &str, const int cursor,
                                   const bool replacesPendingPreedit) {
    // Whether to pad the commit with spaces is decided in the Kotlin layer, which
    // owns the "insert space between Chinese and English" preference. Here we only
    // report whether this commit finalizes the composition — a candidate selection
    // or a Return-committed preedit — i.e. the cases that layer should pad.
    // Picking a candidate with a number key on a hardware keyboard is handled inside
    // the engine and sets neither flag below, but the commit still replaces the
    // client preedit in the editor, which the input context reports explicitly.
    const bool composition = selectingCandidate_ || committingViaReturn_ || replacesPendingPreedit;
    // A punctuation key can commit both the default candidate and punctuation.
    // Only the candidate commit inherits the selection's replacement rules.
    if (const auto *rules = std::exchange(commitReplacements_, nullptr); rules && cursor < 0) {
        commitStringCallback(rules->replace(str, false), cursor, composition);
    } else {
        commitStringCallback(str, cursor, composition);
    }
}

void AndroidFrontend::updateCandidateList(const std::vector<CandidateEntity> &candidates, const int size) {
    candidateListCallback(candidates, size);
}

void AndroidFrontend::updateClientPreedit(const Text &clientPreedit) {
    preeditCallback(clientPreedit);
}

void AndroidFrontend::updateInputPanel(const Text &preedit, const Text &auxUp, const Text &auxDown,
                                       const std::vector<CandidateActionEntity> &tabs,
                                       const std::optional<std::vector<CandidateActionEntity>> &syllables) {
    inputPanelCallback(preedit, auxUp, auxDown, tabs, syllables);
}

void AndroidFrontend::releaseInputContext(const int uid) {
    icCache_.release(uid);
}

void AndroidFrontend::notifyDeletingInputContext(AndroidInputContext *ic) {
    if (activeIC_ != ic) {
        return;
    }
    activeIC_ = nullptr;
}

bool AndroidFrontend::selectCandidate(int idx) {
    if (!activeIC_) return false;
    ScopedValue guard(selectingCandidate_, true);
    if (pagingMode_ && !activeIC_->usesCandidateViewportPolicy()) {
        return activeIC_->selectCandidatePaged(idx);
    } else {
        return activeIC_->selectCandidateBulk(idx);
    }
}

bool AndroidFrontend::setCandidateCursor(int idx) {
    if (!activeIC_ || idx < 0) return false;
    const auto &list = activeIC_->inputPanel().candidateList();
    if (!list) return false;
    try {
        // Normalized viewports use bulk identities even for a sparse page.
        if (pagingMode_ && !activeIC_->usesCandidateViewportPolicy() && idx < list->size()) {
            auto *cursor = list->toCursorModifiable();
            if (!cursor) return false;
            cursor->setCursorIndex(idx);
        } else {
            auto *bulk = list->toBulk();
            auto *cursor = list->toBulkCursor();
            if (!bulk || !cursor || (bulk->totalSize() >= 0 && idx >= bulk->totalSize())) return false;
            bulk->candidateFromAll(idx);
            cursor->setGlobalCursorIndex(idx);
        }
    } catch (const std::invalid_argument &) {
        return false;
    }
    // Publish only composing text. Candidate UI would reset Android's
    // local highlight and change the revision before the next key.
    if (activeIC_->refreshCandidatePreedit()) activeIC_->updateInputPanel();
    return true;
}

std::vector<CandidateActionEntity> AndroidFrontend::getCandidateActions(const int idx) {
    if (!activeIC_) return {};
    return activeIC_->getCandidateAction(idx);
}

void AndroidFrontend::triggerCandidateAction(const int idx, const int actionIdx, const int isOnFirstPage) {
    if (!activeIC_) return;
    activeIC_->triggerCandidateAction(idx, actionIdx, isOnFirstPage);
}

void AndroidFrontend::triggerTabAction(const int idx) {
    if (!activeIC_) return;
    activeIC_->triggerTabAction(idx);
}

bool AndroidFrontend::isInputPanelEmpty() {
    if (!activeIC_) return true;
    return activeIC_->inputPanel().empty();
}

void AndroidFrontend::resetInputContext() {
    if (!activeIC_) return;
    activeIC_->reset();
}

void AndroidFrontend::repositionCursor(int position) {
    if (!activeIC_) return;
    InvokeActionEvent event(InvokeActionEvent::Action::LeftClick, position, activeIC_);
    activeIC_->invokeAction(event);
}

void AndroidFrontend::focusInputContext(bool focus) {
    if (!activeIC_) return;
    if (focus) {
        activeIC_->focusIn();
    } else {
        activeIC_->focusOut();
    }
}

void AndroidFrontend::activateInputContext(const int uid, const std::string &pkgName) {
    auto *ptr = icCache_.find(uid);
    if (ptr) {
        activeIC_ = dynamic_cast<AndroidInputContext *>(ptr->get());
    } else {
        auto *ic = new AndroidInputContext(this, instance_->inputContextManager(), uid, pkgName);
        activeIC_ = ic;
        icCache_.insert(uid, ic);
        ic->setFocusGroup(&focusGroup_);
    }
}

InputContext *AndroidFrontend::activeInputContext() const {
    return activeIC_;
}

void AndroidFrontend::deactivateInputContext(const int uid) {
    auto *ptr = icCache_.find(uid);
    if (!ptr) return;
    auto *ic = ptr->get();
    // Only release the context that is being deactivated. A late deactivation
    // for a context that is no longer active (an IME window unbinding after
    // another context was activated) must not drop the current context's focus
    // or leave the frontend without an active context, which discards keys.
    if (focusGroup_.focusedInputContext() == ic) {
        focusGroup_.setFocusedInputContext(nullptr);
    }
    if (activeIC_ == ic) {
        activeIC_ = nullptr;
    }
}

void AndroidFrontend::setCapabilityFlags(uint64_t flag) {
    if (!activeIC_) return;
    activeIC_->setCapabilityFlags(CapabilityFlags(flag));
}

void AndroidFrontend::setCandidateListCallback(const CandidateListCallback &callback) {
    candidateListCallback = callback;
}

std::vector<CandidateEntity> AndroidFrontend::getCandidates(const int offset, const int limit) {
    if (!activeIC_) return {};
    return activeIC_->getCandidates(offset, limit);
}

std::vector<CandidateEntity> AndroidFrontend::getExpandedCandidates(
        int offset, int limit, int firstHiddenIndex,
        const std::vector<int> &excludedIndices, const std::vector<int> &visibleIndices) {
    if (!activeIC_) return {};
    return activeIC_->getExpandedCandidates(offset, limit, firstHiddenIndex, excludedIndices, visibleIndices);
}

CandidateViewportEntity AndroidFrontend::getCandidateViewportSnapshot(int limit) {
    if (!activeIC_) return {};
    return activeIC_->getCandidateViewportSnapshot(limit);
}

bool AndroidFrontend::setCandidateViewportIfCurrent(
        std::int64_t revision, int firstPageSize, const std::vector<int> &firstPageIndices, int firstSymbolIndex) {
    if (!activeIC_) return false;
    return activeIC_->setCandidateViewportIfCurrent(revision, firstPageSize, firstPageIndices, firstSymbolIndex);
}

void AndroidFrontend::deleteSurrounding(const int before, const int after) {
    deleteSurroundingCallback(before, after);
}

void AndroidFrontend::showToast(const std::string &s) {
    toastCallback(s);
}

void AndroidFrontend::setCandidatePagingMode(const int mode) {
    pagingMode_ = mode;
    if (!activeIC_) {
        return;
    }
    if (mode == 0) {
        activeIC_->updateCandidatesBulk();
    } else {
        activeIC_->updateCandidatesPaged();
    }
}

void AndroidFrontend::updatePagedCandidate(const PagedCandidateEntity &paged) {
    pagedCandidateCallback(paged);
}

void AndroidFrontend::offsetCandidatePage(int delta) {
    if (!activeIC_) return;
    activeIC_->offsetCandidatePage(delta);
}

void AndroidFrontend::triggerCandidateListTabAction(int id) {
    if (!activeIC_) return;
    activeIC_->triggerTabAction(id);
}

void AndroidFrontend::setCommitStringCallback(const CommitStringCallback &callback) {
    commitStringCallback = callback;
}

void AndroidFrontend::setPreeditCallback(const ClientPreeditCallback &callback) {
    preeditCallback = callback;
}

void AndroidFrontend::setInputPanelCallback(const InputPanelCallback &callback) {
    inputPanelCallback = callback;
}

void AndroidFrontend::setKeyEventCallback(const KeyEventCallback &callback) {
    keyEventCallback = callback;
}

void AndroidFrontend::setInputMethodChangeCallback(const InputMethodChangeCallback &callback) {
    imChangeCallback = callback;
}

void AndroidFrontend::setStatusAreaUpdateCallback(const StatusAreaUpdateCallback &callback) {
    statusAreaUpdateCallback = callback;
}

void AndroidFrontend::setDeleteSurroundingCallback(const DeleteSurroundingCallback &callback) {
    deleteSurroundingCallback = callback;
}

void AndroidFrontend::setToastCallback(const ToastCallback &callback) {
    toastCallback = callback;
}

void AndroidFrontend::setPagedCandidateCallback(const PagedCandidateCallback &callback) {
    pagedCandidateCallback = callback;
}

void AndroidFrontend::setSwitchInputMethodCallback(const SwitchInputMethodCallback &callback) {
    switchInputMethodCallback = callback;
}

InputMethodStatus AndroidFrontend::makeInputMethodStatus(InputContext *ic) {
    auto *entry = instance_->inputMethodEntry(ic);
    auto *engine = instance_->inputMethodEngine(ic);
    return {entry, engine, ic};
}

std::vector<ActionEntity> AndroidFrontend::makeStatusAreaActions(fcitx::InputContext *ic) {
    auto actions = std::vector<ActionEntity>();
    for (auto group: {fcitx::StatusGroup::BeforeInputMethod,
                      fcitx::StatusGroup::InputMethod,
                      fcitx::StatusGroup::AfterInputMethod}) {
        for (auto act: ic->statusArea().actions(group)) {
            actions.emplace_back(act, ic);
        }
    }
    return actions;
}

class AndroidFrontendFactory : public AddonFactory {
public:
    AddonInstance *create(AddonManager *manager) override {
        return new AndroidFrontend(manager->instance());
    }
};

} // namespace fcitx

FCITX_ADDON_FACTORY(fcitx::AndroidFrontendFactory)
