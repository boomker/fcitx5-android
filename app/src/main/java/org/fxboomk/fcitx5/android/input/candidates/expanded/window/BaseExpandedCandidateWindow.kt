/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */

package org.fxboomk.fcitx5.android.input.candidates.expanded.window

import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
import android.view.View
import androidx.lifecycle.lifecycleScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.fxboomk.fcitx5.android.core.CandidateAction
import org.fxboomk.fcitx5.android.core.FcitxEvent
import org.fxboomk.fcitx5.android.daemon.launchOnReady
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.input.bar.ExpandButtonStateMachine.BooleanKey.ExpandedCandidatesEmpty
import org.fxboomk.fcitx5.android.input.bar.ExpandButtonStateMachine.TransitionEvent.ExpandedCandidatesAttached
import org.fxboomk.fcitx5.android.input.bar.ExpandButtonStateMachine.TransitionEvent.ExpandedCandidatesDetached
import org.fxboomk.fcitx5.android.input.bar.KawaiiBarComponent
import org.fxboomk.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fxboomk.fcitx5.android.input.broadcast.ReturnKeyDrawableComponent
import org.fxboomk.fcitx5.android.input.candidates.CandidateViewHolder
import org.fxboomk.fcitx5.android.input.candidates.expanded.CandidateTabActionsAdapter
import org.fxboomk.fcitx5.android.input.candidates.expanded.CandidatesPagingSource
import org.fxboomk.fcitx5.android.input.candidates.expanded.ExpandedCandidateLayout
import org.fxboomk.fcitx5.android.input.candidates.expanded.PagingCandidateViewAdapter
import org.fxboomk.fcitx5.android.input.candidates.horizontal.HorizontalCandidateComponent
import org.fxboomk.fcitx5.android.input.dependency.fcitx
import org.fxboomk.fcitx5.android.input.dependency.inputMethodService
import org.fxboomk.fcitx5.android.input.dependency.inputView
import org.fxboomk.fcitx5.android.input.dependency.theme
import org.fxboomk.fcitx5.android.input.keyboard.CommonKeyActionListener
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyActionListener
import org.fxboomk.fcitx5.android.input.keyboard.KeyboardWindow
import org.fxboomk.fcitx5.android.input.predict.AiSuggestionStripComponent
import org.fxboomk.fcitx5.android.input.predict.LlmPrefs
import org.fxboomk.fcitx5.android.input.predict.hasInteractiveAiContent
import org.fxboomk.fcitx5.android.input.wm.InputWindow
import org.fxboomk.fcitx5.android.input.wm.InputWindowManager
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import splitties.views.recyclerview.verticalLayoutManager
import kotlin.math.max

abstract class BaseExpandedCandidateWindow<T : BaseExpandedCandidateWindow<T>> :
    InputWindow.SimpleInputWindow<T>(), InputBroadcastReceiver {

    private data class AiExpandedPresentation(
        val visible: Boolean,
        val occupyFullHeight: Boolean,
        val values: List<String>,
    )

    protected val service by manager.inputMethodService()
    protected val theme by manager.theme()
    protected val fcitx by manager.fcitx()
    protected val inputView by manager.inputView()
    private val commonKeyActionListener: CommonKeyActionListener by manager.must()
    private val bar: KawaiiBarComponent by manager.must()
    private val horizontalCandidate: HorizontalCandidateComponent by manager.must()
    private val windowManager: InputWindowManager by manager.must()
    private val returnKeyDrawable: ReturnKeyDrawableComponent by manager.must()

    protected val disableAnimation by AppPrefs.getInstance().advanced.disableAnimation

    private lateinit var candidateLayout: ExpandedCandidateLayout
    private var shownPanel: FcitxEvent.InputPanelEvent.Data? = null

    protected val dividerDrawable by lazy {
        ShapeDrawable(RectShape()).apply {
            val intrinsicSize = max(1, context.dp(1))
            intrinsicWidth = intrinsicSize
            intrinsicHeight = intrinsicSize
            paint.color = theme.dividerColor
        }
    }

    abstract fun onCreateCandidateLayout(): ExpandedCandidateLayout

    final override fun onCreateView(): View {
        candidateLayout = onCreateCandidateLayout().apply {
            recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dx != 0 || dy != 0) inputView.dismissExpandedCandidateActions(recyclerView)
                }
            })
            scrollableTabs.apply {
                adapter = tabsAdapter
                layoutManager = verticalLayoutManager()
            }
            pinnedTabs.apply {
                adapter = pinnedTabsAdapter
                layoutManager = verticalLayoutManager()
            }
        }
        return candidateLayout
    }

    private val keyActionListener = KeyActionListener { it, source ->
        if (it is KeyAction.LayoutSwitchAction) {
            when (it.act) {
                ExpandedCandidateLayout.Keyboard.UpBtnLabel -> {
                    if (shouldKeepExpandedForAiSuggestion()) {
                        candidateLayout.aiSuggestionUi.scrollByPage(-1)
                    } else {
                        prevPage()
                    }
                }
                ExpandedCandidateLayout.Keyboard.DownBtnLabel -> {
                    if (shouldKeepExpandedForAiSuggestion()) {
                        candidateLayout.aiSuggestionUi.scrollByPage(1)
                    } else {
                        nextPage()
                    }
                }
            }
        } else {
            commonKeyActionListener.listener.onKeyAction(it, source)
        }
    }

    abstract val adapter: PagingCandidateViewAdapter
    abstract val layoutManager: RecyclerView.LayoutManager

    val tabsAdapter by lazy {
        object : CandidateTabActionsAdapter(theme, false) {
            override fun onTriggerTabAction(id: Int) {
                triggerTabAction(id)
            }
        }
    }

    val pinnedTabsAdapter by lazy {
        object : CandidateTabActionsAdapter(theme, true) {
            override fun onTriggerTabAction(id: Int) {
                triggerTabAction(id)
            }
        }
    }

    private fun triggerTabAction(id: Int) {
        val panel = shownPanel ?: return
        fcitx.launchOnReady {
            // Identical labels can represent the next pair after a confirmation.
            if (it.inputPanelCached === panel) it.triggerCandidateListTabAction(id)
        }
    }

    private fun updateTabs(panel: FcitxEvent.InputPanelEvent.Data) {
        shownPanel = panel
        val newTabs = panel.tabs
        val tabs = newTabs.takeWhile { !it.isSeparator }
        val pinnedTabs = newTabs.drop(tabs.size + 1).filter { !it.isSeparator }
        if (tabs.isEmpty() && pinnedTabs.isEmpty()) {
            candidateLayout.tabsContainer.visibility = View.GONE
        } else {
            candidateLayout.tabsContainer.visibility = View.VISIBLE
        }
        tabsAdapter.updateTabs(tabs)
        pinnedTabsAdapter.updateTabs(pinnedTabs)
    }

    private var offsetJob: Job? = null
    private var expandedCandidateRow = HorizontalCandidateComponent.ExpandedCandidateRow()

    private val candidatesPager by lazy {
        Pager(
            config = PagingConfig(
                pageSize = 48,
                enablePlaceholders = false
            ),
            pagingSourceFactory = {
                val row = expandedCandidateRow
                CandidatesPagingSource(
                    fcitx,
                    total = horizontalCandidate.adapter.total,
                    offset = row.offset,
                    excludedIndices = row.excludedIndices,
                    visibleIndices = row.visibleIndices.toIntArray(),
                )
            }
        )
    }
    private var candidatesSubmitJob: Job? = null

    abstract fun prevPage()

    abstract fun nextPage()

    override fun onAttached() {
        bar.expandButtonStateMachine.push(ExpandedCandidatesAttached)
        candidateLayout.embeddedKeyboard.also {
            it.onAttach()
            it.onReturnDrawableUpdate(returnKeyDrawable.resourceId)
            it.keyActionListener = keyActionListener
        }
        updateTabs(fcitx.runImmediately { inputPanelCached })
        offsetJob = service.lifecycleScope.launch {
            // A menu highlight can relayout the horizontal row. Refreshing the same
            // page would recycle the pressed anchor and immediately dismiss its menu.
            horizontalCandidate.expandedCandidateRow.distinctUntilChanged().collect { row ->
                inputView.dismissExpandedCandidateActions(candidateLayout.recyclerView)
                if (row.offset <= 0 && !horizontalCandidate.hasNativeCandidates() && !shouldKeepExpandedForAiSuggestion()) {
                    windowManager.attachWindow(KeyboardWindow)
                } else {
                    expandedCandidateRow = row
                    candidateLayout.resetPosition()
                    adapter.refreshWithOffset(row.offset)
                }
            }
        }
        candidatesSubmitJob = service.lifecycleScope.launch(Dispatchers.Main.immediate) {
            candidatesPager.flow.collectLatest {
                adapter.submitData(it)
            }
        }
        inputView.setAiSuggestionPresentationListener { state ->
            renderAiSuggestionState(state)
        }
        renderAiSuggestionState(inputView.currentAiSuggestionPresentationState())
    }

    fun bindCandidateUiViewHolder(holder: CandidateViewHolder) {
        holder.itemView.setOnClickListener {
            val candidate = holder.candidate
            val nativeIndex = holder.idx
            fcitx.launchOnReady {
                val sourceText = candidate.actionSourceText
                if (candidate.selectionActionId >= 0) {
                    if (sourceText != null) {
                        it.triggerCandidateActionIfCurrent(
                            nativeIndex, sourceText, candidate.selectionActionId,
                            candidate.text, "folded-symbol", allowOffPage = true,
                        )
                    }
                } else {
                    it.select(nativeIndex)
                }
            }
        }
        if (holder.candidate.comment == "…" && holder.candidate.displayComment != null) {
            // These alternatives are already unfolded outside the first page.
            inputView.unbindCandidateGesture(holder.ui.root)
        } else {
            inputView.bindCandidateGesture(
                holder.ui.root, holder.idx, holder.text, allowDirectionalActions = false,
                commitText = holder.candidate.commitText, allowOffPage = true,
            )
        }
    }

    fun recycleCandidateViewHolder(holder: CandidateViewHolder) {
        holder.itemView.setOnClickListener(null)
        holder.itemView.setOnLongClickListener(null)
        inputView.unbindCandidateGesture(holder.ui.root)
    }

    override fun onDetached() {
        inputView.dismissExpandedCandidateActions(candidateLayout.recyclerView)
        shownPanel = null
        bar.expandButtonStateMachine.push(
            ExpandedCandidatesDetached,
            ExpandedCandidatesEmpty to (horizontalCandidate.adapter.total == adapter.offset)
        )
        candidatesSubmitJob?.cancel()
        offsetJob?.cancel()
        candidateLayout.embeddedKeyboard.keyActionListener = null
        inputView.setAiSuggestionPresentationListener(null)
        bar.updateAiSuggestionAvailability(inputView.currentAiSuggestionPresentationState())
    }

    override fun onPreeditEmptyStateUpdate(empty: Boolean) {
        if (empty && !shouldKeepExpandedForAiSuggestion()) {
            dismissExpandedCandidateToToolbar()
        }
    }

    override fun onInputPanelUpdate(data: FcitxEvent.InputPanelEvent.Data) {
        updateTabs(data)
    }

    fun dismissExpandedCandidateToToolbar() {
        windowManager.attachWindow(KeyboardWindow)
    }

    private fun renderAiSuggestionState(state: AiSuggestionStripComponent.PresentationState) {
        val config = LlmPrefs.read(context)
        val presentation = resolveAiExpandedPresentation(config, state)
        candidateLayout.recyclerView.visibility = when {
            !presentation.visible -> View.VISIBLE
            presentation.occupyFullHeight -> View.GONE
            else -> View.VISIBLE
        }
        candidateLayout.setAiSuggestionExpandedStyle(
            fillAvailableHeight = presentation.occupyFullHeight
        )
        candidateLayout.aiSuggestionUi.updateContent(
            visible = presentation.visible,
            values = presentation.values,
            singleTextCommitValue = state.singleTextCommitText,
            isLongFormEnabled = state.isLongFormEnabled,
            isSingleTextMode = state.isSingleTextMode,
            isLoading = state.isLoading,
            loadingLabel = state.loadingLabel,
            isQuestionAnswerEnabled = state.isQuestionAnswerEnabled,
            isTranslateEnabled = state.isTranslateEnabled,
            errorMessage = state.errorMessage,
        )
    }

    private fun resolveAiExpandedPresentation(
        config: LlmPrefs.Config,
        state: AiSuggestionStripComponent.PresentationState,
    ): AiExpandedPresentation {
        if (!config.enabled || config.predictionDisplayMode == LlmPrefs.PredictionDisplayMode.FloatingWindow) {
            return AiExpandedPresentation(
                visible = false,
                occupyFullHeight = false,
                values = emptyList(),
            )
        }

        val overlayValues =
            if (state.panelSuggestions.isNotEmpty()) state.panelSuggestions else state.suggestions
        val hasAiState = hasInteractiveAiContent(state)
        return when (config.predictionDisplayMode) {
            LlmPrefs.PredictionDisplayMode.FloatingWindow -> AiExpandedPresentation(
                visible = false,
                occupyFullHeight = false,
                values = emptyList(),
            )
            LlmPrefs.PredictionDisplayMode.CandidateExpanded -> {
                val appendedAiValues = horizontalCandidate.currentExpandedAiSuggestions()
                when {
                    state.isPanelOpen && (
                        state.isSingleTextMode ||
                            state.isLoading ||
                            state.errorMessage != null ||
                            overlayValues.isNotEmpty()
                        ) -> AiExpandedPresentation(
                        visible = hasAiState,
                        occupyFullHeight = true,
                        values = overlayValues,
                    )
                    appendedAiValues.isNotEmpty() -> AiExpandedPresentation(
                        visible = true,
                        occupyFullHeight = !horizontalCandidate.hasExpandedNativeCandidates(),
                        values = appendedAiValues,
                    )
                    hasAiState -> AiExpandedPresentation(
                        visible = true,
                        occupyFullHeight = !horizontalCandidate.hasExpandedNativeCandidates(),
                        values = emptyList(),
                    )
                    else -> AiExpandedPresentation(
                        visible = false,
                        occupyFullHeight = false,
                        values = emptyList(),
                    )
                }
            }
        }
    }

    private fun shouldKeepExpandedForAiSuggestion(): Boolean {
        val state = inputView.currentAiSuggestionPresentationState()
        return resolveAiExpandedPresentation(LlmPrefs.read(context), state).visible
    }

}
