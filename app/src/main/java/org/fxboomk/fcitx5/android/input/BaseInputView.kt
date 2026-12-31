/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2024-2026 Fcitx5 for Android Contributors
 */

@file:Suppress("ClickableViewAccessibility")
package org.fxboomk.fcitx5.android.input

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.PopupWindow
import androidx.appcompat.widget.PopupMenu
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.graphics.ColorUtils
import androidx.core.text.bold
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.allViews
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.CandidateAction
import org.fxboomk.fcitx5.android.core.FcitxEvent
import org.fxboomk.fcitx5.android.daemon.FcitxConnection
import org.fxboomk.fcitx5.android.data.InputFeedbacks
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.data.theme.Theme
import org.fxboomk.fcitx5.android.input.candidates.CandidateCardContent
import org.fxboomk.fcitx5.android.input.candidates.CandidateCharacterPopup
import org.fxboomk.fcitx5.android.input.candidates.CandidateInfoPopup
import org.fxboomk.fcitx5.android.input.candidates.CandidateItemUi
import org.fxboomk.fcitx5.android.input.candidates.candidatePopupCharacters
import org.fxboomk.fcitx5.android.input.candidates.candidateEdgeCharacters
import org.fxboomk.fcitx5.android.input.candidates.floating.LabeledCandidateItemUi
import org.fxboomk.fcitx5.android.input.candidates.foldedSymbolActions
import org.fxboomk.fcitx5.android.input.candidates.isCandidateFrequencyResetActionText
import org.fxboomk.fcitx5.android.input.keyboard.CustomGestureView
import org.fxboomk.fcitx5.android.ui.main.settings.SettingsRoute
import org.fxboomk.fcitx5.android.utils.AppUtil
import org.fxboomk.fcitx5.android.utils.item
import org.fxboomk.fcitx5.android.utils.navbarFrameHeight
import org.fxboomk.fcitx5.android.utils.setup
import org.fxboomk.fcitx5.android.utils.styledColorOrDefault
import org.fxboomk.fcitx5.android.utils.toast
import splitties.dimensions.dp
import splitties.views.dsl.core.withTheme
import kotlin.math.max
import kotlin.math.abs

abstract class BaseInputView(
    val service: FcitxInputMethodService,
    val fcitx: FcitxConnection,
    val theme: Theme
) : ConstraintLayout(service) {

    /**
     * Update UI (from cached events in FcitxAPI) to match fcitx's state, before ready to receive real events
     */
    protected abstract fun onStartHandleFcitxEvent()

    protected abstract fun handleFcitxEvent(it: FcitxEvent<*>)

    private var eventHandlerJob: Job? = null

    private fun setupFcitxEventHandler() {
        eventHandlerJob = service.lifecycleScope.launch {
            fcitx.runImmediately { eventFlow }.collect {
                handleFcitxEvent(it)
            }
        }
    }

    var handleEvents = false
        set(value) {
            field = value
            if (field) {
                onStartHandleFcitxEvent()
                if (eventHandlerJob == null) {
                    setupFcitxEventHandler()
                }
            } else {
                eventHandlerJob?.cancel()
                eventHandlerJob = null
            }
        }

    private fun triggerCandidateAction(idx: Int, actionIdx: Int, isOnFirstPage: Boolean? = null) {
        fcitx.runIfReady { triggerCandidateAction(idx, actionIdx, isOnFirstPage) }
    }

    private fun commitCandidateCharacter(character: String) {
        service.postFcitxJob {
            reset()
            withContext(Dispatchers.Main.immediate) {
                service.commitText(character)
            }
        }
    }

    private var candidateCharacterPopup: CandidateCharacterPopup? = null
    private var candidateInfoPopup: CandidateInfoPopup? = null
    private var candidateInfoRequestJob: Job? = null
    private var candidateInfoRequestAnchor: View? = null
    private var candidateInfoRequestVersion = 0L
    private var candidateActionRequestJob: Job? = null
    private var candidateActionRequestAnchor: View? = null
    private var candidateActionRequestVersion = 0L
    private var candidatePhraseRequestAnchor: View? = null
    private var candidatePhraseRequestVersion = 0L

    private fun cancelCandidatePhraseRequest(anchor: View? = null) {
        if (anchor != null && candidatePhraseRequestAnchor !== anchor) return
        candidatePhraseRequestAnchor = null
        candidatePhraseRequestVersion++
    }

    private fun cancelCandidateActionRequest(anchor: View? = null) {
        if (anchor != null && candidateActionRequestAnchor !== anchor) return
        candidateActionRequestVersion++
        candidateActionRequestJob?.cancel()
        candidateActionRequestJob = null
        candidateActionRequestAnchor = null
    }

    private var menuAnchor: View? = null
    private val highlightedItems = mutableListOf<View>()

    private fun showMenuHighlight(anchor: View) {
        clearMenuHighlight()
        menuAnchor = anchor
        // Expanded candidates share the highlight with the row above them.
        // Walk attached views only on long press, never while typing.
        for (view in allViews) {
            when (val ui = view.tag) {
                is CandidateItemUi -> ui.setMenuHighlight(view === anchor)
                is LabeledCandidateItemUi -> ui.setMenuHighlight(view === anchor)
                else -> continue
            }
            highlightedItems += view
        }
    }

    private fun clearMenuHighlight(anchor: View? = null) {
        if (menuAnchor == null || (anchor != null && menuAnchor !== anchor)) return
        menuAnchor = null
        for (view in highlightedItems) {
            when (val ui = view.tag) {
                is CandidateItemUi -> ui.setMenuHighlight(null)
                is LabeledCandidateItemUi -> ui.setMenuHighlight(null)
            }
        }
        highlightedItems.clear()
    }

    private fun releaseMenuAnchor(view: View) {
        if (menuAnchor !== view) return
        candidateActionMenu?.dismiss()
        clearMenuHighlight(view)
    }

    internal fun dismissExpandedCandidateActions(list: ViewGroup) {
        menuAnchor?.takeIf { it.parent === list }?.let { anchor ->
            cancelCandidateActionRequest(anchor)
            releaseMenuAnchor(anchor)
            dismissCandidateCharacterPopup()
        }
        candidateInfoRequestAnchor?.takeIf { it.parent === list }?.let { dismissCandidateInfoPopup(it) }
    }

    private fun loadCandidateActions(
        idx: Int,
        candidateText: String,
        view: View,
        allowOffPage: Boolean,
        onLoaded: (Array<CandidateAction>) -> Unit,
    ) {
        cancelCandidateActionRequest()
        cancelCandidatePhraseRequest()
        showMenuHighlight(view)
        candidateActionRequestAnchor = view
        val version = candidateActionRequestVersion
        candidateActionRequestJob = service.lifecycleScope.launch {
            val actions = fcitx.runOnReady {
                getCandidateActionsIfCurrent(idx, candidateText, allowOffPage = allowOffPage)
            }
            if (version != candidateActionRequestVersion) return@launch
            if (!view.isAttachedToWindow) {
                clearMenuHighlight(view)
                return@launch
            }
            candidateActionRequestJob = null
            onLoaded(actions ?: emptyArray<CandidateAction>())
        }
    }

    private fun showFoldedSymbolPopup(
        idx: Int,
        candidateText: String,
        view: View,
        actions: List<CandidateAction>,
        allowOffPage: Boolean,
    ): CandidateCharacterPopup {
        dismissCandidateCharacterPopup()
        return CandidateCharacterPopup(view, actions.map { it.text }, theme) { selected ->
            triggerFoldedSymbolAction(idx, candidateText, actions[selected], allowOffPage)
            dismissCandidateCharacterPopup()
        }.also {
            candidateCharacterPopup = it
            it.show()
            InputFeedbacks.hapticFeedback(view, longPress = true)
        }
    }

    private fun triggerFoldedSymbolAction(
        idx: Int, candidateText: String, action: CandidateAction, allowOffPage: Boolean,
    ) {
        fcitx.runIfReady {
            triggerCandidateActionIfCurrent(idx, candidateText, action.id, action.text, action.icon, allowOffPage)
        }
    }

    /**
     * Binds candidate actions on the candidate bar, expanded panel and floating window.
     * Folded symbol alternatives open a bubble during the hold and commit the highlighted
     * alternative on release.
     *
     * The decompose ("拆字") popup and the reset-frequency ("重置词频") action are both gated
     * behind a long press: the user must long press the candidate first, then drag the finger
     * up (decompose) or down (reset frequency). A plain up/down drag no longer triggers these
     * actions, so it stays available for scrolling wherever the candidate view lives inside a
     * scrollable container.
     *
     * The original long-press action menu is preserved. Because a focusable [PopupMenu] steals
     * the ongoing touch stream (the framework delivers ACTION_CANCEL once it grabs focus), the
     * menu cannot be shown mid-hold while still tracking a follow-up drag. It is therefore shown
     * on release on the candidate bar, when no directional drag was recognized. Expanded panels
     * disable directional actions and keep their ordinary menu at the long-press timeout.
     */
    fun bindCandidateGesture(
        view: CustomGestureView,
        idx: Int,
        text: String,
        allowDirectionalActions: Boolean = true,
        commitText: String = text,
        allowOffPage: Boolean = false,
    ) {
        cancelCandidatePhraseRequest(view)
        releaseMenuAnchor(view)
        view.cancelGestures()
        dismissCandidateInfoPopup(view)
        if (candidateActionRequestAnchor === view) {
            cancelCandidateActionRequest(view)
            dismissCandidateCharacterPopup()
        }
        // Most rows never receive a long press. Split only on the first upward drag.
        val characters by lazy(LazyThreadSafetyMode.NONE) { commitText.candidatePopupCharacters() }
        val directionThreshold = resources.displayMetrics.density * 16f
        val touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
        var touching = false
        var longPressArmed = false
        var actionsPending = false
        var menuAfterRelease = false
        var pendingDirectionalDrag = false
        var actionTriggered = false
        var resetFrequency = false
        var loadedActions: Array<CandidateAction>? = null
        var symbolActions: List<CandidateAction>? = null
        var popup: CandidateCharacterPopup? = null
        var downY = 0f
        var lastX = 0f
        var lastY = 0f
        var longPressX = 0f
        var longPressY = 0f
        var symbolPointerMoved = false

        // Swipe detection is handled manually below and gated behind the long press, so a plain
        // vertical drag falls through to the parent (e.g. RecyclerView) for scrolling.
        view.swipeEnabled = false

        fun updateLongPress(x: Float, y: Float): Boolean {
            val deltaY = y - downY
            if (actionsPending) {
                if (allowDirectionalActions && (deltaY > directionThreshold ||
                        deltaY < -directionThreshold && characters.isNotEmpty())) {
                    pendingDirectionalDrag = true
                }
                return true
            }
            return when {
                popup != null -> {
                    popup?.updateFocus(x, y)
                    true
                }

                allowDirectionalActions && !actionTriggered &&
                    deltaY < -directionThreshold && characters.isNotEmpty() -> {
                    actionTriggered = true
                    popup = CandidateCharacterPopup(view, characters, theme).also {
                        candidateCharacterPopup = it
                        it.show()
                        it.updateFocus(x, y)
                    }
                    InputFeedbacks.hapticFeedback(view, longPress = true)
                    true
                }

                allowDirectionalActions && !actionTriggered && deltaY > directionThreshold -> {
                    actionTriggered = true
                    resetFrequency = true
                    InputFeedbacks.hapticFeedback(view, longPress = true)
                    true
                }

                else -> actionTriggered
            }
        }

        view.setOnLongClickListener {
            if (!touching) {
                // Accessibility long clicks have no held pointer; the bubble supports clicks too.
                showCandidateActionMenu(idx, text, view, commitText, allowOffPage)
                return@setOnLongClickListener true
            }
            longPressArmed = true
            longPressX = lastX
            longPressY = lastY
            view.parent?.requestDisallowInterceptTouchEvent(true)
            actionsPending = true
            loadCandidateActions(idx, text, view, allowOffPage) { actions ->
                actionsPending = false
                loadedActions = actions
                val folded = actions.foldedSymbolActions()
                if (!longPressArmed || !touching) {
                    // Ordinary menus may finish loading after release. A folded bubble is
                    // useful only while its pointer is still held.
                    if (menuAfterRelease && folded.isEmpty()) {
                        menuAfterRelease = false
                        showCandidateActions(idx, text, view, actions, commitText, allowOffPage)
                    } else {
                        clearMenuHighlight(view)
                    }
                    return@loadCandidateActions
                }
                if (folded.isNotEmpty()) {
                    actionTriggered = true
                    symbolActions = folded
                    popup = showFoldedSymbolPopup(idx, text, view, folded, allowOffPage).also {
                        if (symbolPointerMoved) it.updateFocus(lastX, lastY)
                    }
                } else if (!allowDirectionalActions) {
                    // Expanded candidates keep their ordinary long-press menu and scrolling.
                    actionTriggered = true
                    showCandidateActions(idx, text, view, actions, commitText, allowOffPage)
                } else {
                    updateLongPress(lastX, lastY)
                }
            }
            true
        }

        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelCandidateActionRequest()
                    candidateActionMenu?.dismiss()
                    clearMenuHighlight()
                    touching = true
                    longPressArmed = false
                    actionsPending = false
                    menuAfterRelease = false
                    pendingDirectionalDrag = false
                    symbolPointerMoved = false
                    actionTriggered = false
                    resetFrequency = false
                    loadedActions = null
                    symbolActions = null
                    popup = null
                    downY = event.y
                    lastX = event.x
                    lastY = event.y
                    dismissCandidateInfoPopup()
                    dismissCandidateCharacterPopup()
                    false
                }

                MotionEvent.ACTION_MOVE -> {
                    lastX = event.x
                    lastY = event.y
                    if (!longPressArmed) return@setOnTouchListener false
                    if (abs(event.x - longPressX) > touchSlop || abs(event.y - longPressY) > touchSlop) {
                        symbolPointerMoved = true
                    }
                    updateLongPress(event.x, event.y)
                }

                MotionEvent.ACTION_UP -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    if (!touching) {
                        // A rebind ended the old stream; this release must not click the new item.
                        view.cancelGestures()
                        return@setOnTouchListener true
                    }
                    val armed = longPressArmed
                    val pending = actionsPending
                    touching = false
                    longPressArmed = false
                    menuAfterRelease = armed && pending && !actionTriggered && !pendingDirectionalDrag
                    if (!menuAfterRelease) cancelCandidateActionRequest(view)
                    val shownPopup = popup
                    when {
                        shownPopup != null -> {
                            if (symbolActions != null) {
                                if (symbolPointerMoved || abs(event.x - longPressX) > touchSlop ||
                                    abs(event.y - longPressY) > touchSlop) {
                                    shownPopup.updateFocus(event.x, event.y)
                                    shownPopup.selectedIndex()?.let { selected ->
                                        symbolActions?.getOrNull(selected)?.let { action ->
                                            triggerFoldedSymbolAction(idx, text, action, allowOffPage)
                                        }
                                    }
                                }
                            } else {
                                shownPopup.updateFocus(event.x, event.y)
                                shownPopup.selectedCharacter()?.let(::commitCandidateCharacter)
                            }
                            dismissCandidateCharacterPopup()
                            popup = null
                        }

                        resetFrequency -> resetCandidateFrequency(idx)

                        armed && !pending && !actionTriggered && !pendingDirectionalDrag -> loadedActions?.let { actions ->
                            showCandidateActions(idx, text, view, actions, commitText, allowOffPage)
                        }
                    }
                    actionsPending = false
                    resetFrequency = false
                    actionTriggered = false
                    if (!menuAfterRelease && candidateActionMenu == null) clearMenuHighlight(view)
                    // Return false so CustomGestureView still runs its ACTION_UP housekeeping
                    // (state reset + click suppression). performClick only fires for a plain tap,
                    // since an armed long press sets longPressTriggered and suppresses the click.
                    false
                }

                MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    touching = false
                    longPressArmed = false
                    actionsPending = false
                    menuAfterRelease = false
                    pendingDirectionalDrag = false
                    cancelCandidateActionRequest(view)
                    // A focusable popup can cancel the touch that opened it.
                    if (candidateActionMenu == null) clearMenuHighlight(view)
                    resetFrequency = false
                    actionTriggered = false
                    popup = null
                    dismissCandidateCharacterPopup()
                    false
                }

                else -> false
            }
        }
    }

    fun unbindCandidateGesture(view: CustomGestureView) {
        cancelCandidatePhraseRequest(view)
        releaseMenuAnchor(view)
        view.cancelGestures()
        dismissCandidateInfoPopup(view)
        cancelCandidateActionRequest(view)
        dismissCandidateCharacterPopup()
        view.setOnTouchListener(null)
        view.setOnLongClickListener(null)
        view.onGestureListener = null
        view.swipeEnabled = false
        view.parent?.requestDisallowInterceptTouchEvent(false)
    }

    private fun dismissCandidateCharacterPopup() {
        candidateCharacterPopup?.dismiss()
        candidateCharacterPopup = null
    }

    private fun dismissCandidateInfoPopup(anchor: View? = null) {
        if (anchor != null && candidateInfoRequestAnchor !== anchor) return
        candidateInfoRequestVersion++
        candidateInfoRequestJob?.cancel()
        candidateInfoRequestJob = null
        candidateInfoRequestAnchor = null
        candidateInfoPopup?.dismiss()
        candidateInfoPopup = null
    }

    private fun resetCandidateFrequency(idx: Int) {
        val isOnFirstPage = service.inputView?.wasCandidateOnFirstPage(idx)
        service.lifecycleScope.launch {
            val triggered = runCatching {
                fcitx.runOnReady {
                    val action = getCandidateActions(idx).firstOrNull {
                        !it.isSeparator && it.text.isCandidateFrequencyResetActionText()
                    } ?: return@runOnReady false
                    triggerCandidateAction(idx, action.id, isOnFirstPage)
                    true
                }
            }.getOrDefault(false)
            if (triggered) {
                withContext(Dispatchers.Main.immediate) {
                    context.toast(R.string.candidate_frequency_reset)
                }
            }
        }
    }

    private var blockSnackbar: Snackbar? = null

    private fun showBlockUndo(text: String, scheme: String, prediction: Boolean) {
        if (!isAttachedToWindow || windowVisibility != VISIBLE) return
        blockSnackbar?.dismiss()
        // A floating IME only accepts touches inside its keyboard bounds. Give
        // the bar a non-focusable window so Undo also works above those bounds.
        val ctx = context.withTheme(R.style.InputViewSnackbarTheme)
        val host = CoordinatorLayout(ctx)
        val window = PopupWindow(
            host, minOf(rootView.width, ctx.dp(480)), ViewGroup.LayoutParams.WRAP_CONTENT, false
        ).apply { animationStyle = 0 }
        val message = context.getString(R.string.candidate_blocked, text)
        val bar = Snackbar.make(ctx, host, message, Snackbar.LENGTH_LONG)
            .setBackgroundTint(theme.popupBackgroundColor)
            .setTextColor(theme.popupTextColor)
            .setActionTextColor(theme.genericActiveBackgroundColor)
            .setAction(R.string.undo) {
                fcitx.runIfReady {
                    if (!unblockCandidate(scheme, prediction, text)) {
                        withContext(Dispatchers.Main.immediate) { context.toast(R.string.save_failed) }
                    }
                }
            }
            .addCallback(object : Snackbar.Callback() {
                override fun onDismissed(transientBottomBar: Snackbar, event: Int) {
                    window.dismiss()
                    if (blockSnackbar === transientBottomBar) blockSnackbar = null
                }
            })
        blockSnackbar = bar
        window.showAtLocation(this, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, ctx.dp(32))
        bar.show()
    }

    private var candidateActionMenu: PopupMenu? = null

    val themedContext = context.withTheme(R.style.Theme_InputViewTheme)

    fun showCandidateActionMenu(
        idx: Int, text: String, view: View, commitText: String = text, allowOffPage: Boolean = false,
    ) {
        candidateActionMenu?.dismiss()
        candidateActionMenu = null
        dismissCandidateInfoPopup()
        dismissCandidateCharacterPopup()
        loadCandidateActions(idx, text, view, allowOffPage) { actions ->
            showCandidateActions(idx, text, view, actions, commitText, allowOffPage)
        }
    }

    private fun candidateMenuAccent(surface: Int): Int {
        val background = ColorUtils.setAlphaComponent(surface, 255)
        val accent = ColorUtils.setAlphaComponent(theme.genericActiveBackgroundColor, 255)
        val target = if (ColorUtils.calculateContrast(Color.BLACK, background) >
            ColorUtils.calculateContrast(Color.WHITE, background)) Color.BLACK else Color.WHITE
        for (step in 0..20) {
            val color = ColorUtils.blendARGB(accent, target, step / 20f)
            if (ColorUtils.calculateContrast(color, background) >= 4.5) return color
        }
        return target
    }

    private fun showCandidateActions(
        idx: Int,
        text: String,
        view: View,
        actions: Array<CandidateAction>,
        commitText: String,
        allowOffPage: Boolean,
    ) {
        val folded = actions.foldedSymbolActions()
        if (folded.isNotEmpty()) {
            clearMenuHighlight(view)
            showFoldedSymbolPopup(idx, text, view, folded, allowOffPage)
            return
        }
        val edgeCharacters = commitText.candidateEdgeCharacters()
        InputFeedbacks.hapticFeedback(view, longPress = true)
        val menuContext = context.withTheme(
            if (theme.isDark) androidx.appcompat.R.style.Theme_AppCompat_NoActionBar
            else androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar
        )
        val surface = menuContext.styledColorOrDefault(
            androidx.appcompat.R.attr.colorBackgroundFloating, theme.popupBackgroundColor
        )
        val accent = candidateMenuAccent(surface)
        val iconTint = menuContext.styledColorOrDefault(android.R.attr.colorControlNormal, accent)
        candidateActionMenu = PopupMenu(menuContext, view).apply {
            setForceShowIcon(true)
            menu.item(buildSpannedString {
                bold { color(accent) { append(text) } }
            }, R.drawable.ic_baseline_format_quote_24, accent).isEnabled = false
            menu.item(R.string.candidate_card_details, R.drawable.ic_baseline_info_24, iconTint) {
                showCandidateInfo(commitText, view)
            }
            if (commitText.isNotEmpty()) {
                menu.add(0, R.string.save_as_custom_phrase, 0, R.string.save_as_custom_phrase)
                    .setup(R.drawable.ic_baseline_add_24, iconTint, false) {
                        // The expanded menu can cancel the touch that opened it. Start
                        // validating the selection only when the current menu is clicked.
                        if (candidateActionMenu !== this) return@setup Unit
                        val requestVersion = candidateActionRequestVersion
                        candidatePhraseRequestAnchor = view
                        val phraseRequestVersion = ++candidatePhraseRequestVersion
                        service.lifecycleScope.launch {
                            // Recheck native identity after the menu has been held, before
                            // leaving the IME. This action never selects or resets input.
                            val current = fcitx.runOnReady {
                                getCandidateActionsIfCurrent(idx, text, allowOffPage = allowOffPage)
                            }
                            if (phraseRequestVersion == candidatePhraseRequestVersion) candidatePhraseRequestAnchor = null
                            if (requestVersion != candidateActionRequestVersion ||
                                phraseRequestVersion != candidatePhraseRequestVersion ||
                                !view.isAttachedToWindow || !view.isShown || current == null || !current.contentEquals(actions)) {
                                return@launch
                            }
                            AppUtil.launchMainToRoute(context, SettingsRoute.AddPinyinCustomPhrase(commitText))
                        }
                    }
            }
            edgeCharacters?.let { characters ->
                menu.item(R.string.commit_first_candidate_character, R.drawable.ic_baseline_first_page_24, iconTint) {
                    commitCandidateCharacter(characters.first)
                }
                menu.item(R.string.commit_last_candidate_character, R.drawable.ic_baseline_last_page_24, iconTint) {
                    commitCandidateCharacter(characters.last)
                }
            }
            actions.forEach { action ->
                if (action.icon == "block-candidate") {
                    val prediction = action.text.startsWith("Prediction:")
                    val label = if (prediction) R.string.block_prediction else R.string.block_candidate
                    menu.add(0, label, 0, label)
                        .setup(R.drawable.ic_block_candidate_24, iconTint, false, null)
                        .setOnMenuItemClickListener {
                            fcitx.runIfReady {
                                val blocked = triggerCandidateActionIfCurrent(
                                    idx, text, action.id, action.text, action.icon, allowOffPage
                                )
                                withContext(Dispatchers.Main.immediate) {
                                    if (blocked) {
                                        showBlockUndo(text, action.text.substringAfter(':'), prediction)
                                    } else context.toast(R.string.save_failed)
                                }
                            }
                            true
                        }
                    return@forEach
                }
                val reset = action.text.isCandidateFrequencyResetActionText()
                val marker = action.icon.ifEmpty {
                    when (action.text) {
                        "Pin to top as custom phrase", "以自定义词组的方式置顶", "作為自訂字詞置頂",
                        "Закрепить вверху как пользовательскую фразу" -> "pin-candidate"
                        "Delete from custom phrase", "从自定义词组中删除", "從自訂字詞中刪除",
                        "Удалить из пользовательской фразы" -> "unpin-candidate"
                        else -> ""
                    }
                }
                val (label, icon) = when (marker) {
                    "pin-candidate" -> context.getString(R.string.pin_candidate) to R.drawable.ic_baseline_push_pin_24
                    "unpin-candidate" -> context.getString(R.string.unpin_candidate) to R.drawable.ic_baseline_push_pin_off_24
                    else -> action.text to if (reset) R.drawable.ic_baseline_settings_backup_restore_24
                        else R.drawable.ic_baseline_more_horiz_24
                }
                menu.item(label, icon, iconTint) {
                    if (marker == "pin-candidate" || marker == "unpin-candidate") {
                        fcitx.runIfReady {
                            triggerCandidateActionIfCurrent(idx, text, action.id, action.text, action.icon, allowOffPage)
                        }
                    } else {
                        val isOnFirstPage = if (reset) service.inputView?.wasCandidateOnFirstPage(idx) else null
                        triggerCandidateAction(idx, action.id, isOnFirstPage)
                    }
                }
            }
            setOnDismissListener {
                if (candidateActionMenu === it) {
                    candidateActionMenu = null
                    clearMenuHighlight(view)
                }
            }
        }
        candidateActionMenu?.show()
    }

    private fun showCandidateInfo(candidateText: String, view: View) {
        candidateActionMenu?.dismiss()
        candidateActionMenu = null
        dismissCandidateInfoPopup()
        dismissCandidateCharacterPopup()
        candidateInfoRequestAnchor = view
        val requestVersion = candidateInfoRequestVersion
        val (ime, preedit) = fcitx.runImmediately {
            inputMethodEntryCached to if (inputMethodEntryCached.addon == "pinyin") {
                inputPanelCached.preedit.toString().ifBlank { clientPreeditCached.toString() }
            } else null
        }
        candidateInfoRequestJob = service.lifecycleScope.launch {
            try {
                val wubiCodes = if (ime.addon == "table" && ime.uniqueName == "wbx") {
                    fcitx.runOnReady { getWubiCodes(candidateText) }.toList().ifEmpty { listOf("") }
                } else emptyList()
                val card = withContext(Dispatchers.IO) {
                    CandidateCardContent.load(context, candidateText, preedit, wubiCodes)
                }
                if (requestVersion != candidateInfoRequestVersion || !view.isAttachedToWindow) return@launch

                val popup = CandidateInfoPopup(
                    anchor = view,
                    card = card,
                    theme = theme,
                    onCommit = { content ->
                        dismissCandidateInfoPopup()
                        commitCandidateCharacter(content)
                    },
                    onCopy = ::copyCandidateText,
                    onDismiss = {
                        candidateInfoPopup = null
                        candidateInfoRequestAnchor = null
                    }
                )
                candidateInfoPopup = popup
                popup.show()
            } finally {
                if (requestVersion == candidateInfoRequestVersion) {
                    candidateInfoRequestJob = null
                    if (candidateInfoPopup == null) candidateInfoRequestAnchor = null
                }
            }
        }
    }

    private fun copyCandidateText(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(text, text))
        context.toast(R.string.candidate_card_copied)
    }

    protected fun getNavBarBottomInset(windowInsets: WindowInsets): Int {
        val insets = WindowInsetsCompat.toWindowInsetsCompat(windowInsets)
        // use navigation bar insets when available
        val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
        // in case navigation bar insets goes wrong (eg. on LineageOS 21+ with gesture navigation)
        // use mandatory system gesture insets
        val mandatory = insets.getInsets(WindowInsetsCompat.Type.mandatorySystemGestures())
        var insetsBottom = max(navBars.bottom, mandatory.bottom)
        if (insetsBottom <= 0) {
            // check system gesture insets and fallback to navigation_bar_frame_height just in case
            val gesturesBottom = insets.getInsets(WindowInsetsCompat.Type.systemGestures()).bottom
            if (gesturesBottom > 0) {
                insetsBottom = max(gesturesBottom, context.navbarFrameHeight())
            }
        }
        return insetsBottom
    }

    private val ignoreSystemWindowInsets by AppPrefs.getInstance().advanced.ignoreSystemWindowInsets

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (ignoreSystemWindowInsets) {
            // suppress view's own onApplyWindowInsets
            setOnApplyWindowInsetsListener { _, insets -> insets }
        } else {
            // on API 35+, we must call requestApplyInsets() manually after replacing views,
            // otherwise View#onApplyWindowInsets won't be called. ¯\_(ツ)_/¯
            requestApplyInsets()
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) blockSnackbar?.dismiss()
    }

    override fun onDetachedFromWindow() {
        blockSnackbar?.dismiss()
        cancelCandidatePhraseRequest()
        cancelCandidateActionRequest()
        candidateActionMenu?.dismiss()
        clearMenuHighlight()
        dismissCandidateInfoPopup()
        dismissCandidateCharacterPopup()
        handleEvents = false
        super.onDetachedFromWindow()
    }
}
