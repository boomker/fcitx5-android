/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.bar

import org.fxboomk.fcitx5.android.input.assistant.AiAssistant
import android.graphics.Color
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.text.InputType
import android.util.Size
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestion
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.FrameLayout
import android.widget.Toast
import android.widget.ViewAnimator
import android.widget.inline.InlineContentView
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.CapabilityFlag
import org.fxboomk.fcitx5.android.core.CapabilityFlags
import org.fxboomk.fcitx5.android.core.CandidateWord
import org.fxboomk.fcitx5.android.core.FcitxEvent
import org.fxboomk.fcitx5.android.core.FcitxEvent.CandidateListEvent
import org.fxboomk.fcitx5.android.data.clipboard.ClipboardManager
import org.fxboomk.fcitx5.android.data.clipboard.ClipboardKeywords
import org.fxboomk.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.data.prefs.ManagedPreference
import org.fxboomk.fcitx5.android.data.theme.ThemeManager
import org.fxboomk.fcitx5.android.input.bar.ExpandButtonStateMachine.State.ClickToAttachWindow
import org.fxboomk.fcitx5.android.input.bar.ExpandButtonStateMachine.State.ClickToDetachWindow
import org.fxboomk.fcitx5.android.input.bar.ExpandButtonStateMachine.State.Hidden
import org.fxboomk.fcitx5.android.input.bar.KawaiiBarStateMachine.BooleanKey.CandidateEmpty
import org.fxboomk.fcitx5.android.input.bar.KawaiiBarStateMachine.BooleanKey.PreeditEmpty
import org.fxboomk.fcitx5.android.input.bar.KawaiiBarStateMachine.State.Idle
import org.fxboomk.fcitx5.android.input.bar.KawaiiBarStateMachine.TransitionEvent.CandidatesUpdated
import org.fxboomk.fcitx5.android.input.bar.KawaiiBarStateMachine.TransitionEvent.ExtendedWindowAttached
import org.fxboomk.fcitx5.android.input.bar.KawaiiBarStateMachine.TransitionEvent.PreeditUpdated
import org.fxboomk.fcitx5.android.input.action.ButtonAction
import org.fxboomk.fcitx5.android.input.bar.KawaiiBarStateMachine.TransitionEvent.WindowDetached
import org.fxboomk.fcitx5.android.input.bar.ui.CandidateUi
import org.fxboomk.fcitx5.android.input.bar.ui.IdleUi
import org.fxboomk.fcitx5.android.input.bar.ui.TitleUi
import org.fxboomk.fcitx5.android.input.bar.ui.ToolButton
import org.fxboomk.fcitx5.android.input.status.ButtonsAdjustingWindow
import org.fxboomk.fcitx5.android.input.config.ButtonsLayoutConfig
import org.fxboomk.fcitx5.android.input.config.ConfigProviders
import org.fxboomk.fcitx5.android.input.config.ConfigurableButton
import org.fxboomk.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fxboomk.fcitx5.android.input.candidates.expanded.ExpandedCandidateStyle
import org.fxboomk.fcitx5.android.input.candidates.expanded.window.BaseExpandedCandidateWindow
import org.fxboomk.fcitx5.android.input.candidates.expanded.window.FlexboxExpandedCandidateWindow
import org.fxboomk.fcitx5.android.input.candidates.expanded.window.GridExpandedCandidateWindow
import org.fxboomk.fcitx5.android.input.candidates.floating.FloatingCandidatesMode
import org.fxboomk.fcitx5.android.input.candidates.horizontal.HorizontalCandidateComponent
import org.fxboomk.fcitx5.android.input.clipboard.ClipboardAdapter
import org.fxboomk.fcitx5.android.input.clipboard.ClipboardWindow
import org.fxboomk.fcitx5.android.input.dependency.UniqueViewComponent
import org.fxboomk.fcitx5.android.input.dependency.context
import org.fxboomk.fcitx5.android.input.dependency.fcitx
import org.fxboomk.fcitx5.android.input.dependency.inputMethodService
import org.fxboomk.fcitx5.android.input.dependency.theme
import org.fxboomk.fcitx5.android.input.dialog.VoiceInputPickerDialog
import org.fxboomk.fcitx5.android.input.editing.TextEditingWindow
import org.fxboomk.fcitx5.android.input.keyboard.CommonKeyActionListener
import org.fxboomk.fcitx5.android.input.keyboard.CustomGestureView
import org.fxboomk.fcitx5.android.input.keyboard.KeyboardWindow
import org.fxboomk.fcitx5.android.input.keyboard.TextKeyboard
import org.fxboomk.fcitx5.android.input.picker.PickerWindow
import org.fxboomk.fcitx5.android.input.predict.AiSuggestionStripComponent
import org.fxboomk.fcitx5.android.input.predict.LlmPrefs
import org.fxboomk.fcitx5.android.input.predict.hasCompletedAiResult
import org.fxboomk.fcitx5.android.input.predict.hasInteractiveAiContent
import org.fxboomk.fcitx5.android.input.voice.VoiceInputProviderManager
import org.fxboomk.fcitx5.android.input.voice.VoiceInputTrigger
import org.fxboomk.fcitx5.android.input.popup.PopupComponent
import org.fxboomk.fcitx5.android.input.preedit.CompositionAreaStyle
import org.fxboomk.fcitx5.android.input.preedit.PreeditUi
import org.fxboomk.fcitx5.android.input.status.StatusAreaWindow
import org.fxboomk.fcitx5.android.input.wm.InputWindow
import org.fxboomk.fcitx5.android.input.wm.InputWindowManager
import org.fxboomk.fcitx5.android.utils.AppUtil
import org.fxboomk.fcitx5.android.core.SubtypeManager
import org.fxboomk.fcitx5.android.daemon.launchOnReady
import org.fxboomk.fcitx5.android.utils.InputMethodUtil
import org.fxboomk.fcitx5.android.utils.alpha
import org.fxboomk.fcitx5.android.utils.borderDrawable
import org.mechdancer.dependency.DynamicScope
import org.mechdancer.dependency.manager.must
import splitties.bitflags.hasFlag
import splitties.dimensions.dp
import splitties.views.backgroundColor
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.horizontalPadding
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

internal fun hasVisibleCandidateContent(candidates: Array<CandidateWord>): Boolean =
    candidates.any { it.textWithComment().isNotBlank() }

class KawaiiBarComponent : UniqueViewComponent<KawaiiBarComponent, FrameLayout>(),
    InputBroadcastReceiver {

    private val context by manager.context()
    private val theme by manager.theme()
    private val service by manager.inputMethodService()
    private val fcitx by manager.fcitx()
    private val windowManager: InputWindowManager by manager.must()
    private val horizontalCandidate: HorizontalCandidateComponent by manager.must()
    private val commonKeyActionListener: CommonKeyActionListener by manager.must()
    private val popup: PopupComponent by manager.must()

    var onFloatingToggleListener: (() -> Unit)? = null

    fun setFloatingState(isFloating: Boolean) {
        idleUi.buttonsUi.setFloatingState(isFloating)
    }

    fun setOneHandKeyboardState(isOneHanded: Boolean) {
        idleUi.buttonsUi.setOneHandKeyboardState(isOneHanded)
    }

    fun updateAiSuggestionAvailability(state: AiSuggestionStripComponent.PresentationState) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val predictionDisplayMode = LlmPrefs.currentPredictionDisplayMode(prefs)
        val nextAvailable =
            LlmPrefs.isEnabled(prefs) &&
                predictionDisplayMode != LlmPrefs.PredictionDisplayMode.FloatingWindow &&
                hasInteractiveAiContent(state)
        aiSuggestionExpandAvailable = nextAvailable
        candidateUi.expandButton.setActive(
            nextAvailable &&
                predictionDisplayMode != LlmPrefs.PredictionDisplayMode.FloatingWindow &&
                hasCompletedAiResult(state)
        )
        syncCandidateBarWithAiAvailability()
    }

    private val prefs = AppPrefs.getInstance()

    private val toolbarHeightPref = ThemeManager.prefs.toolbarHeight
    private val toolbarDynamicHeight by prefs.keyboard.toolbarDynamicHeight
    private val clipboardItemTimeout = prefs.clipboard.clipboardItemTimeout
    private val clipboardMaskSensitive by prefs.clipboard.clipboardMaskSensitive
    private val expandedCandidateStyle by prefs.keyboard.expandedCandidateStyle
    private val compositionAreaStyle = prefs.keyboard.compositionAreaStyle
    private val toolbarNumRowOnPassword by prefs.keyboard.toolbarNumRowOnPassword
    private val showVoiceInputButton by prefs.keyboard.showVoiceInputButton

    @Keep
    private val onVoiceInputSettingsChanged = ManagedPreference.OnChangeListener<Boolean> { _, enabled ->
        val current = loadButtonsConfig()
        val synced = if (enabled) {
            ToolbarVoiceInputPolicy.enableVoiceButton(current)
        } else {
            ToolbarVoiceInputPolicy.disableVoiceButton(current)
        }
        if (synced != current) {
            val layoutConfig = loadButtonsLayoutConfig()
            ConfigProviders.saveButtonsLayoutConfig(
                layoutConfig.copy(kawaiiBarButtons = synced)
            )
        }
    }

    private var clipboardTimeoutJob: Job? = null
    private var clipboardPreviewJob: Job? = null
    private var clipboardSuggestionEntry: ClipboardEntry? = null
    private var suggestedUrl: String? = null
    private var addressField = false
    private var dismissedClipboardTimestamp: Long? = null

    private fun refreshAddressSuggestion(entry: ClipboardEntry): Boolean {
        if (!addressField || entry.isUriEntry() || entry.sensitive ||
            entry.timestamp == dismissedClipboardTimestamp || clipboardItemTimeout.getValue() == 0) return false
        val now = System.currentTimeMillis()
        val url = ClipboardKeywords.recentUrl(entry.text, entry.timestamp, now)
            ?: return false
        clipboardTimeoutJob?.cancel()
        clipboardPreviewJob?.cancel()
        clipboardSuggestionEntry = entry
        suggestedUrl = url
        idleUi.clipboardUi.showText(url.take(42))
        isClipboardFresh = true
        clipboardTimeoutJob = service.lifecycleScope.launch {
            delay(ClipboardKeywords.URL_TIMEOUT_MILLIS - (now - entry.timestamp))
            clearClipboardSuggestion()
            evalIdleUiState()
        }
        evalIdleUiState()
        return true
    }

    private var isClipboardFresh: Boolean = false
    private var isInlineSuggestionPresent: Boolean = false
    private var isCapabilityFlagsPassword: Boolean = false
    private var isKeyboardLayoutNumber: Boolean = false
    private var aiSuggestionExpandAvailable: Boolean = false
    private var latestInputPanel = FcitxEvent.InputPanelEvent.Data()

    private enum class NumberRowState { Auto, ForceShow, ForceHide }

    private var numberRowState = NumberRowState.Auto

    // Reported by HorizontalCandidateComponent; 0 means the configured height is enough
    private var candidateRequiredHeightDp = 0

    @Keep
    private val onClipboardUpdateListener =
        ClipboardManager.OnClipboardUpdateListener {
            if (clipboardItemTimeout.getValue() == 0) return@OnClipboardUpdateListener
            service.lifecycleScope.launch {
                if (clipboardItemTimeout.getValue() == 0) return@launch
                clipboardPreviewJob?.cancel()
                if (refreshAddressSuggestion(it)) return@launch
                clipboardSuggestionEntry = it
                suggestedUrl = null
                if (it.text.isEmpty()) {
                    clearClipboardSuggestion()
                } else if (it.isUriEntry() && it.type.startsWith("image/")) {
                    idleUi.clipboardUi.showImagePreview(null)
                    isClipboardFresh = true
                    val previewKey = ClipboardAdapter.imagePreviewKey(it)
                    clipboardPreviewJob = launch {
                        val bitmap = ClipboardAdapter.loadImagePreview(context, it)
                        if (clipboardItemTimeout.getValue() != 0 &&
                            ClipboardAdapter.imagePreviewKey(ClipboardManager.lastEntry ?: return@launch) == previewKey
                        ) {
                            idleUi.clipboardUi.showImagePreview(bitmap)
                        }
                    }
                    launchClipboardTimeoutJob()
                } else {
                    idleUi.clipboardUi.showText(if (it.sensitive && clipboardMaskSensitive) {
                        ClipboardEntry.BULLET.repeat(min(42, it.text.length))
                    } else {
                        it.text.take(42)
                    })
                    isClipboardFresh = true
                    launchClipboardTimeoutJob()
                }
                evalIdleUiState()
            }
        }

    @Keep
    private val onClipboardTimeoutUpdateListener =
        ManagedPreference.OnChangeListener<Int> { _, timeout ->
            if (timeout == 0) {
                clearClipboardSuggestion()
                evalIdleUiState()
            } else if (isClipboardFresh) {
                if (clipboardSuggestionEntry?.let(::refreshAddressSuggestion) != true) launchClipboardTimeoutJob()
            }
        }

    private fun clearClipboardSuggestion() {
        isClipboardFresh = false
        clipboardSuggestionEntry = null
        suggestedUrl = null
        clipboardTimeoutJob?.cancel()
        clipboardTimeoutJob = null
        clipboardPreviewJob?.cancel()
        clipboardPreviewJob = null
        idleUi.clipboardUi.showText("")
    }

    private fun launchClipboardTimeoutJob() {
        clipboardTimeoutJob?.cancel()
        clipboardTimeoutJob = null
        val timeout = clipboardSuggestionTimeoutMillis(clipboardItemTimeout.getValue())
        if (timeout == 0L) {
            clearClipboardSuggestion()
            evalIdleUiState()
            return
        }
        // never transition to ClipboardTimedOut state when timeout < 0
        if (timeout < 0L) return
        clipboardTimeoutJob = service.lifecycleScope.launch {
            delay(timeout)
            isClipboardFresh = false
            clipboardTimeoutJob = null
            evalIdleUiState()
        }
    }

    private fun evalIdleUiState(fromUser: Boolean = false) {
        val newState = when {
            numberRowState == NumberRowState.ForceShow -> IdleUi.State.NumberRow
            isClipboardFresh && clipboardItemTimeout.getValue() != 0 -> IdleUi.State.Clipboard
            isInlineSuggestionPresent -> IdleUi.State.InlineSuggestion
            isCapabilityFlagsPassword && !isKeyboardLayoutNumber && numberRowState != NumberRowState.ForceHide -> IdleUi.State.NumberRow
            else -> IdleUi.State.Toolbar
        }
        if (newState == idleUi.currentState) return
        idleUi.updateState(newState, fromUser)
    }

    private fun syncCandidateBarWithAiAvailability() {
        val hasVisible = hasVisibleCandidateContent(horizontalCandidate.adapter.candidates)
        syncCandidateBarState(!hasVisible)
        syncExpandedCandidateState(
            hasExpandableCandidates = horizontalCandidate.hasExpandableDeferredCandidates() || hasVisible &&
                (
                    horizontalCandidate.adapter.total == -1 ||
                        horizontalCandidate.adapter.total >
                        horizontalCandidate.adapter.indexOffset + horizontalCandidate.adapter.candidates.size
                    )
        )
    }

    fun syncCandidateBarState(candidateEmpty: Boolean) {
        // When floating candidates window is active, always treat as empty
        // to prevent KawaiiBar from entering Candidate state
        val effectiveEmpty = when {
            isFloatingCandidatesActive() -> true
            // With the inline composition area, keep the candidate bar (and the typed code
            // in the inline preedit) visible while preedit is non-empty, even if no
            // candidate matches the code
            usesInlineCompositionArea && barStateMachine.getBooleanState(PreeditEmpty) == false -> false
            else -> candidateSurfaceIsEmpty(candidateEmpty, horizontalCandidate.hasExpandableDeferredCandidates())
        }
        barStateMachine.push(CandidatesUpdated, CandidateEmpty to effectiveEmpty)
    }

    fun syncExpandedCandidateState(hasExpandableCandidates: Boolean) {
        val expandedCandidatesEmpty = !aiSuggestionExpandAvailable && !hasExpandableCandidates
        expandButtonStateMachine.push(
            ExpandButtonStateMachine.TransitionEvent.ExpandedCandidatesUpdated,
            ExpandButtonStateMachine.BooleanKey.ExpandedCandidatesEmpty to expandedCandidatesEmpty
        )
    }

    fun restoreToolbarAfterPredictionCancelled() {
        numberRowState = NumberRowState.Auto
        showToolbarImmediately()
    }

    private fun showVoiceInputPicker() {
        val capFlags = CapabilityFlags.fromEditorInfo(service.currentInputEditorInfo)
        if (capFlags.has(CapabilityFlag.Password)) return
        service.showDialog(VoiceInputPickerDialog.build(context) { _ ->
            if (VoiceInputProviderManager.isActive()) {
                VoiceInputProviderManager.stop(service)
                service.clearVoiceComposingText()
                idleUi.hideVoiceStatus()
            }
            updateButtonsState()
        })
    }

    internal fun onVoiceInputButtonLongPress() {
        showVoiceInputPicker()
    }

    private fun showToolbarImmediately() {
        barStateMachine.setBooleanState(PreeditEmpty, true)
        barStateMachine.setBooleanState(CandidateEmpty, true)
        barStateMachine.unsafeJump(Idle)
        idleUi.updateState(IdleUi.State.Toolbar, fromUser = false)
    }

    private val hideKeyboardCallback = View.OnClickListener {
        service.requestHideSelf(0)
    }

    private val swipeDownExpandCallback = CustomGestureView.OnGestureListener { _, e ->
        if (e.type == CustomGestureView.GestureType.Up && e.totalY > 0) {
            service.requestHideSelf(0)
            true
        } else false
    }

    // Combined gesture: determine primary direction by comparing totalX and totalY.
    // - If horizontal is dominant and left, show number row (when allowed).
    // - If vertical is dominant and down, hide keyboard.
    private val swipeHideKeyboardCallback = CustomGestureView.OnGestureListener { v, e ->
        require(v is ToolButton)
        val numberRowAvailable = isCapabilityFlagsPassword && !isKeyboardLayoutNumber
        if (numberRowAvailable) {
            val dir = if (context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_LTR) 1 else -1
            // `e.x` and `e.y` are relative to the view's top-left corner.
            val centerX = e.x - v.width / 2f
            val centerY = e.y - v.height / 2f

            val distance = hypot(centerX, centerY)
            // the button is ↓, so apply -90 degrees offset
            var angle = Math.toDegrees(atan2(-centerX, centerY).toDouble()).toFloat()

            when (e.type) {
                CustomGestureView.GestureType.Move -> {
                    angle = if (angle in -45f..45f) {
                        angle.coerceIn(-10f, 10f)
                    } else abs(angle).coerceIn(90f - 10f, 90f + 10f) * dir
                    v.iconRotation = angle
                }
                CustomGestureView.GestureType.Up -> {
                    val handled = when (angle) {
                        in -45f..45f if distance > v.swipeThresholdX -> {
                            service.requestHideSelf(0)
                            true
                        }
                        !in -45f..45f if distance > v.swipeThresholdY -> {
                            v.iconRotation = 90f * dir
                            numberRowState = NumberRowState.ForceShow
                            evalIdleUiState(fromUser = true)
                            true
                        }
                        else -> false
                    }
                    v.iconRotation = 0f
                    return@OnGestureListener handled
                }
                else -> {}
            }
        }

        if (e.type == CustomGestureView.GestureType.Up && abs(e.totalY) > abs(e.totalX) && e.totalY > 0) {
            service.requestHideSelf(0)
            true
        } else false
    }

    private fun refreshHideKeyboardButtonState(
        ui: IdleUi = idleUi,
        capFlags: CapabilityFlags = CapabilityFlags.fromEditorInfo(service.currentInputEditorInfo)
    ) {
        isCapabilityFlagsPassword = toolbarNumRowOnPassword && capFlags.has(CapabilityFlag.Password)
        // The pinned end button always hides the keyboard. Voice input is a
        // regular toolbar button and therefore follows the user's order.
        ui.setHideKeyboardClickListener(hideKeyboardCallback)
    }

    // Load buttons config from file or use default
    private fun loadButtonsConfig(): List<ConfigurableButton> {
        val config = loadButtonsLayoutConfig()

        // The more button is fixed at the left edge and is rendered by IdleUi.
        // Keep it in the loaded config so its icon can be customized.
        return buildList {
            add(ButtonsLayoutConfig.moreButtonOrDefault(config.kawaiiBarButtons))
            addAll(config.kawaiiBarButtons.filter { it.id != "more" })
        }
    }

    private fun loadButtonsLayoutConfig(): ButtonsLayoutConfig =
        ConfigProviders.readButtonsLayoutConfig<ButtonsLayoutConfig>()?.value
            ?: ButtonsLayoutConfig.default()

    private var _idleUi: IdleUi? = null
    private var currentButtonsConfig: List<ConfigurableButton> = emptyList()

    private val idleUi: IdleUi
        get() {
            if (_idleUi == null) {
                currentButtonsConfig = loadButtonsConfig()
                _idleUi = IdleUi(
                    context,
                    theme,
                    popup,
                    commonKeyActionListener,
                    currentButtonsConfig,
                    loadButtonsLayoutConfig().resolvedHideKeyboardButton()
                )
                setupIdleUiCallbacks(_idleUi!!)
            }
            return _idleUi!!
        }

    private fun setupIdleUiCallbacks(ui: IdleUi) {
        fun restoreVirtualKeyboardMode() {
            service.restoreVirtualKeyboardForKawaiiBarAction()
        }

        ui.menuButton.setOnClickListener {
            restoreVirtualKeyboardMode()
            if (windowManager.currentWindowOrNull() is PickerWindow) {
                (windowManager.getEssentialWindow(KeyboardWindow) as KeyboardWindow)
                    .switchLayout(TextKeyboard.Name)
                // Match the picker's ABC key: attach only after the queued layout switch.
                ContextCompat.getMainExecutor(context).execute {
                    windowManager.attachWindow(KeyboardWindow)
                }
                return@setOnClickListener
            }
            if (idleUi.currentState == IdleUi.State.Clipboard) {
                clipboardTimeoutJob?.cancel()
                clipboardTimeoutJob = null
                isClipboardFresh = false
                showToolbarImmediately()
                return@setOnClickListener
            }
            // Open the same status area as a configurable "more" button.
            windowManager.attachWindow(StatusAreaWindow())
        }
        ui.menuButton.setOnLongClickListener {
            restoreVirtualKeyboardMode()
            // Ignore long presses while the adjusting overlay is already visible.
            if (service.inputView?.isButtonsAdjustingOverlayVisible == true) {
                return@setOnLongClickListener true
            }
            service.inputView?.showButtonsAdjustingOverlay()
            true
        }
        ui.hideKeyboardButton.apply {
            setOnClickListener {
                // No virtual-keyboard restore here: re-laying out InputView with the key
                // rows flashes them right before the IME window hides.
                hideKeyboardCallback.onClick(it)
            }
            swipeEnabled = true
            swipeThresholdY = dp(HEIGHT.toFloat())
            onGestureListener = swipeHideKeyboardCallback
        }
        ui.buttonsUi.apply {
            // Setup click listeners using ButtonAction
            ButtonAction.allConfigurableActions.forEach { action ->
                setOnClickListener(action.id) {
                    restoreVirtualKeyboardMode()
                    action.execute(
                        context = context,
                        service = service,
                        fcitx = fcitx,
                        windowManager = windowManager,
                        view = null,
                        onActionComplete = {
                            // Refresh UI state after action completion
                            when (action.id) {
                                "floating_toggle" -> evalIdleUiState()
                                "voice_input" -> updateButtonsState()
                                "one_handed_keyboard", "theme_toggle" -> {
                                    updateButtonsState()
                                    refreshHideKeyboardButtonState(ui)
                                }
                            }
                        }
                    )
                }
            }

            setOnLongClickListener("ai_assistant") {
                AiAssistant.configure(context)
                true
            }

            // Special handling for 'more' button
            setOnClickListener("more") {
                restoreVirtualKeyboardMode()
                windowManager.attachWindow(StatusAreaWindow())
            }

            setOnClickListener("floating_toggle") {
                restoreVirtualKeyboardMode()
                val action = ButtonAction.fromId("floating_toggle")
                if (onFloatingToggleListener != null) {
                    onFloatingToggleListener?.invoke()
                    updateButtonsState()
                } else {
                    action?.execute(
                        context = context,
                        service = service,
                        fcitx = fcitx,
                        windowManager = windowManager,
                        view = null,
                        onActionComplete = { updateButtonsState() }
                    )
                }
            }

            setOnLongClickListener("floating_toggle") {
                restoreVirtualKeyboardMode()
                ButtonAction.fromId("floating_toggle")?.onLongPress(
                    context = context,
                    service = service,
                    fcitx = fcitx,
                    windowManager = windowManager,
                    view = ui.buttonsUi.root
                )
                true
            }

            setOnLongClickListener("theme_toggle") {
                ButtonAction.fromId("theme_toggle")?.onLongPress(
                    context = context,
                    service = service,
                    fcitx = fcitx,
                    windowManager = windowManager,
                    view = ui.buttonsUi.root
                )
                true
            }

            setOnLongClickListener("voice_input") {
                restoreVirtualKeyboardMode()
                onVoiceInputButtonLongPress()
                true
            }

            // Keep language switch long-press behavior aligned with keyboard globe key.
            setOnLongClickListener("language_switch") {
                restoreVirtualKeyboardMode()
                ButtonAction.fromId("language_switch")?.onLongPress(
                    context = context,
                    service = service,
                    fcitx = fcitx,
                    windowManager = windowManager,
                    view = ui.buttonsUi.root
                )
                true
            }
            setOnLongClickListener("ai_candidates") { button ->
                ButtonAction.fromId("ai_candidates")?.onLongPress(
                    context = context,
                    service = service,
                    fcitx = fcitx,
                    windowManager = windowManager,
                    view = button
                )
                true
            }
            setOnLongClickListener("clipboard") {
                ButtonAction.fromId("clipboard")?.onLongPress(
                    context = context,
                    service = service,
                    fcitx = fcitx,
                    windowManager = windowManager,
                    view = ui.buttonsUi.root
                )
                true
            }
            updateButtonsState(service)
        }
        refreshHideKeyboardButtonState(ui)
        ui.numberRow.onCollapseListener = {
            numberRowState = NumberRowState.ForceHide
            evalIdleUiState(fromUser = true)
        }
        ui.clipboardUi.suggestionView.apply {
            setOnClickListener {
                val handled = clipboardSuggestionEntry?.let {
                    val url = suggestedUrl
                    if (url != null) {
                        if (ClipboardKeywords.recentUrl(it.text, it.timestamp, System.currentTimeMillis()) == null) {
                            clearClipboardSuggestion()
                            evalIdleUiState()
                            return@setOnClickListener
                        }
                        service.commitText(url)
                        dismissedClipboardTimestamp = it.timestamp
                        return@let true
                    }
                    if (it.isUriEntry()) {
                        service.pasteOrOpenClipboardContent(it.text)
                    } else {
                        service.commitText(it.text)
                        true
                    }
                } ?: false
                if (!handled) return@setOnClickListener
                clipboardTimeoutJob?.cancel()
                clipboardTimeoutJob = null
                isClipboardFresh = false
                evalIdleUiState()
            }
            setOnLongClickListener {
                clipboardSuggestionEntry?.let {
                    AppUtil.launchClipboardEdit(context, it.id, true)
                }
                true
            }
        }
        ui.voiceInputFinishButton.setOnClickListener {
            if (VoiceInputProviderManager.isActive() &&
                ToolbarVoiceInputPolicy.finishButtonAction() == ToolbarVoiceInputPolicy.FinishAction.FinishRecording
            ) {
                ui.showVoiceStatus(service.getString(R.string.voice_status_recognizing), VoiceInputTrigger.ToolbarTap)
                VoiceInputProviderManager.finish(service)
            } else {
                ui.hideVoiceStatus()
            }
        }
    }

    // Reload Kawaii Bar buttons config (called when config file changes)
    fun reloadButtonsConfig() {
        val newConfig = loadButtonsConfig()
        if (newConfig != currentButtonsConfig) {
            currentButtonsConfig = newConfig
            // Update the existing IdleUi with new config
            _idleUi?.updateConfig(newConfig)
            _idleUi?.updateHideKeyboardConfig(loadButtonsLayoutConfig().resolvedHideKeyboardButton())
            _idleUi?.let(::refreshHideKeyboardButtonState)
            updateButtonsState()
        }
    }

    private val candidateUi by lazy {
        CandidateUi(
            context,
            theme,
            horizontalCandidate.view,
            PreeditUi(
                context,
                theme,
                setupTextView = {
                    horizontalPadding = dp(8)
                },
                fontScale = 0.75f
            ),
            rowHeightPx = context.dp(candidateRowHeightDp)
        ).apply {
            expandButton.apply {
                swipeEnabled = true
                swipeThresholdY = dp(HEIGHT.toFloat())
                onGestureListener = swipeDownExpandCallback
            }
            setInlineMode(usesInlineCompositionArea)
        }
    }

    internal val usesInlineCompositionArea: Boolean
        get() = compositionAreaStyle.getValue() == CompositionAreaStyle.InlineCandidateBar &&
            !isFloatingCandidatesActive()

    internal val shouldDisplayStandalonePreedit: Boolean
        get() = !usesInlineCompositionArea && !isFloatingCandidatesActive()

    private val titleUi by lazy {
        TitleUi(context, theme)
    }

    private val barStateMachine = KawaiiBarStateMachine.new {
        switchUiByState(it)
    }

    val expandButtonStateMachine = ExpandButtonStateMachine.new {
        when (it) {
            ClickToAttachWindow -> {
                setExpandButtonToAttach()
                setExpandButtonEnabled(true)
            }

            ClickToDetachWindow -> {
                setExpandButtonToDetach()
                setExpandButtonEnabled(true)
            }

            Hidden -> {
                setExpandButtonEnabled(false)
            }
        }
    }

    // set expand candidate button to create expand candidate
    private fun setExpandButtonToAttach() {
        candidateUi.expandButton.setOnClickListener {
            service.restoreVirtualKeyboardForKawaiiBarAction()
            windowManager.attachWindow(
                when (expandedCandidateStyle) {
                    ExpandedCandidateStyle.Grid -> GridExpandedCandidateWindow()
                    ExpandedCandidateStyle.Flexbox -> FlexboxExpandedCandidateWindow()
                }
            )
        }
        candidateUi.expandButton.setIcon(R.drawable.ic_baseline_expand_more_24)
        candidateUi.expandButton.contentDescription = context.getString(R.string.expand_candidates_list)
    }

    // set expand candidate button to close expand candidate
    private fun setExpandButtonToDetach() {
        candidateUi.expandButton.setOnClickListener {
            service.restoreVirtualKeyboardForKawaiiBarAction()
            val currentWindow = windowManager.currentWindowOrNull()
            if (currentWindow is BaseExpandedCandidateWindow<*>) {
                currentWindow.dismissExpandedCandidateToToolbar()
            } else {
                windowManager.attachWindow(KeyboardWindow)
            }
        }
        candidateUi.expandButton.setIcon(R.drawable.ic_baseline_expand_less_24)
        candidateUi.expandButton.contentDescription = context.getString(R.string.hide_candidates_list)
    }

    // should be used with setExpandButtonToAttach or setExpandButtonToDetach
    private fun setExpandButtonEnabled(enabled: Boolean) {
        candidateUi.expandButton.visibility = if (enabled) View.VISIBLE else View.INVISIBLE
        if (!enabled) {
            candidateUi.expandButton.setActive(false)
        }
    }

    private fun switchUiByState(state: KawaiiBarStateMachine.State) {
        val index = state.ordinal
        if (view.displayedChild == index) return
        val new = view.getChildAt(index)
        if (new != titleUi.root) {
            titleUi.setReturnButtonOnClickListener { }
            titleUi.setTitle("")
            titleUi.removeExtension()
            titleUi.removeLeadingExtension()
        }
        view.displayedChild = index
    }

    private fun resolveBarBackgroundColor(): Int {
        return if (ThemeManager.prefs.keyBorder.getValue() ||
            ThemeManager.prefs.keyboardGlassEnabled.getValue()
        ) Color.TRANSPARENT else theme.barColor
    }

    private fun resolveBarBorderColor(backgroundColor: Int): Int {
        val keyShadow = theme.keyShadowColor
        if (Color.alpha(keyShadow) >= 0x26 && (keyShadow and 0x00ffffff) != (backgroundColor and 0x00ffffff)) {
            return keyShadow
        }

        val divider = theme.dividerColor
        if (Color.alpha(divider) >= 0x26 && (divider and 0x00ffffff) != (backgroundColor and 0x00ffffff)) {
            return divider
        }

        // Fallback to a high-contrast stroke, so navbar border is always visible across themes.
        return if (theme.isDark) Color.WHITE.alpha(0.30f) else Color.BLACK.alpha(0.22f)
    }

    override val view by lazy {
        ViewAnimator(context).apply {
            background = run {
                val backgroundColor = resolveBarBackgroundColor()
                if (ThemeManager.prefs.navbarBorder.getValue()) {
                    val cornerRadius = dp(ThemeManager.prefs.navbarRadius.getValue().toFloat())
                    android.graphics.drawable.InsetDrawable(
                        borderDrawable(
                            width = dp(1),
                            stroke = resolveBarBorderColor(backgroundColor),
                            background = backgroundColor,
                            cornerRadius = cornerRadius
                        ),
                        3, 0, 3, 0
                    )
                } else {
                    ColorDrawable(backgroundColor)
                }
            }
            add(idleUi.root, lParams(matchParent, matchParent))
            add(candidateUi.root, lParams(matchParent, matchParent))
            add(titleUi.root, lParams(matchParent, matchParent))
        }
    }

    fun updateCompositionAreaStyle() {
        horizontalCandidate.setInlineMode(usesInlineCompositionArea)
        candidateUi.updateRowHeight(context.dp(candidateRowHeightDp))
        idleUi.applyBarHeight(candidateRowHeightDp)
        candidateUi.setInlineMode(usesInlineCompositionArea)
        candidateUi.updateInlinePreedit(latestInputPanel)
    }

    /**
     * Toolbar height configured by the user (dp), shared by the toolbar and the
     * horizontal candidate bar.
     */
    val toolbarHeightDp: Int
        get() = toolbarHeightPref.getValue().coerceIn(MIN_TOOLBAR_HEIGHT, MAX_TOOLBAR_HEIGHT)

    /**
     * Adaptive height fits the configured candidate layout exactly. The saved
     * manual height remains independent and is restored when adaptation is off.
     */
    val candidateRowHeightDp: Int
        get() = if (toolbarDynamicHeight && candidateRequiredHeightDp > 0) {
            candidateRequiredHeightDp
        } else {
            toolbarHeightDp
        }

    /**
     * Fixed height for the current font and annotation configuration, reported by
     * [HorizontalCandidateComponent]. Candidate arrival and clearing do not change it.
     */
    fun setCandidateRequiredHeight(heightDp: Int) {
        if (heightDp == candidateRequiredHeightDp) return
        val previousRowHeight = candidateRowHeightDp
        candidateRequiredHeightDp = heightDp
        // Retain the calculated height while adaptation is disabled, without
        // resizing the keyboard for an unchanged visible height.
        if (candidateRowHeightDp != previousRowHeight) {
            onBarHeightChanged?.invoke()
        }
    }

    var onBarHeightChanged: (() -> Unit)? = null

    val barHeight: Int
        get() = candidateRowHeightDp +
            (if (usesInlineCompositionArea) INLINE_PREEDIT_HEIGHT else 0)

    override fun onScopeSetupFinished(scope: DynamicScope) {
        ClipboardManager.lastEntry?.let {
            val now = System.currentTimeMillis()
            if (isClipboardSuggestionFresh(it.timestamp, now, clipboardItemTimeout.getValue())) {
                onClipboardUpdateListener.onUpdate(it)
            }
        }
        ClipboardManager.addOnUpdateListener(onClipboardUpdateListener)
        clipboardItemTimeout.registerOnChangeListener(onClipboardTimeoutUpdateListener)
        prefs.keyboard.showVoiceInputButton.registerOnChangeListener(onVoiceInputSettingsChanged)
        val restoreToolbar: () -> Unit = {
            if (_idleUi?.hideVoiceStatus() == true) updateButtonsState()
        }
        VoiceInputProviderManager.setUiCallbacks(
            owner = this,
            status = { message, trigger -> _idleUi?.showVoiceStatus(message, trigger) },
            level = { rms -> _idleUi?.updateVoiceLevel(rms) },
            ready = { trigger ->
                _idleUi?.showVoiceStatus(context.getString(R.string.voice_status_listening), trigger)
                updateButtonsState()
            },
            finished = restoreToolbar,
            // Explicit stops and failed endStream calls also terminate the voice strip.
            sessionEnded = restoreToolbar,
            error = { message ->
                Toast.makeText(service, message, Toast.LENGTH_SHORT).show()
                _idleUi?.hideVoiceStatus()
                updateButtonsState()
            },
            floatingCommit = {
                _idleUi?.showVoiceStatus(context.getString(R.string.voice_status_committed))
                _idleUi?.hideVoiceStatus()
            }
        )
    }

    override fun onStartInput(info: EditorInfo, capFlags: CapabilityFlags, restarting: Boolean) {
        addressField = isAddressField(info)
        // Re-evaluate on editor changes; never commit a suggestion from the previous field.
        if (suggestedUrl != null) clearClipboardSuggestion()
        ClipboardManager.lastEntry?.let(::refreshAddressSuggestion)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            idleUi.privateMode(info.imeOptions.hasFlag(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
        }
        isInlineSuggestionPresent = false
        numberRowState = NumberRowState.Auto
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            idleUi.inlineSuggestionsBar.clear()
        }
        evalIdleUiState()
    }

    private fun isAddressField(info: EditorInfo): Boolean {
        if (info.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        if (variation == InputType.TYPE_TEXT_VARIATION_URI) return true
        // Some browsers (including Via) expose their omnibox as plain text with GO,
        // rather than TYPE_TEXT_VARIATION_URI. Do not apply this fallback to web
        // forms, passwords, multiline editors, or text fields in non-browser apps.
        if (variation != InputType.TYPE_TEXT_VARIATION_NORMAL ||
            info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0 ||
            info.imeOptions and EditorInfo.IME_MASK_ACTION != EditorInfo.IME_ACTION_GO
        ) return false
        val packageName = info.packageName ?: return false
        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage(packageName)
        return context.packageManager.queryIntentActivities(browserIntent, PackageManager.GET_RESOLVED_FILTER).any {
            it.activityInfo.packageName == packageName && it.filter?.countDataAuthorities() == 0
        }
    }

    override fun onInputPanelUpdate(data: FcitxEvent.InputPanelEvent.Data) {
        latestInputPanel = data
        candidateUi.updateInlinePreedit(data)
    }

    /**
     * Whether the floating candidates window is responsible for displaying candidates,
     * meaning KawaiiBar should NOT show its own candidate bar. With the physical-keyboard
     * bar enabled this still holds in "Always" mode: the toolbar keeps docking, but the
     * floating window shows the candidates (see InputDeviceManager).
     */
    private fun isFloatingCandidatesActive(): Boolean {
        val floatingMode = AppPrefs.getInstance().candidates.mode.getValue()
        return floatingMode == FloatingCandidatesMode.Always
    }

    override fun onPreeditEmptyStateUpdate(empty: Boolean) {
        // When floating candidates window handles display, force preedit empty
        // in the bar state machine so it never enters Candidate state
        barStateMachine.push(PreeditUpdated, PreeditEmpty to (empty || isFloatingCandidatesActive()))
    }

    override fun onCandidateUpdate(data: CandidateListEvent.Data) {
        syncCandidateBarState(candidateEmpty = !hasVisibleCandidateContent(data.candidates))
    }

    override fun onWindowAttached(window: InputWindow) {
        idleUi.setBackToKeyboardMode(window is PickerWindow)
        when (window) {
            is InputWindow.ExtendedInputWindow<*> -> {
                titleUi.setTitle(window.title)
                window.onCreateLeadingBarExtension()?.let { titleUi.addLeadingExtension(it) }
                window.onCreateBarExtension()?.let { titleUi.addExtension(it, window.showTitle) }
                val returnWindow = window.returnWindow
                val returnDescription = returnWindow?.let {
                    context.getString(R.string.back_to_panel, it.title)
                } ?: context.getString(R.string.back_to_keyboard)
                titleUi.setReturnButtonOnClickListener(returnDescription) {
                    if (returnWindow != null) {
                        windowManager.attachWindow(returnWindow)
                    } else {
                        windowManager.attachWindow(KeyboardWindow)
                    }
                }
                barStateMachine.push(ExtendedWindowAttached)
            }

            else -> {}
        }
        service.inputView?.requestBlurRefresh()
    }

    override fun onWindowDetached(window: InputWindow) {
        barStateMachine.push(WindowDetached)
        service.inputView?.requestBlurRefresh()
    }

    private val suggestionSize: Size
        get() = Size(ViewGroup.LayoutParams.WRAP_CONTENT, context.dp(toolbarHeightDp))

    private val directExecutor by lazy {
        Executor { it.run() }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun handleInlineSuggestions(response: InlineSuggestionsResponse): Boolean {
        val suggestions = response.inlineSuggestions
        if (suggestions.isEmpty()) {
            isInlineSuggestionPresent = false
            evalIdleUiState()
            idleUi.inlineSuggestionsBar.clear()
            return true
        }
        var pinned: InlineSuggestion? = null
        val scrollable = mutableListOf<InlineSuggestion>()
        var extraPinnedCount = 0
        suggestions.forEach {
            if (it.info.isPinned) {
                if (pinned == null) {
                    pinned = it
                } else {
                    scrollable.add(extraPinnedCount++, it)
                }
            } else {
                scrollable.add(it)
            }
        }
        service.lifecycleScope.launch {
            idleUi.inlineSuggestionsBar.setPinnedView(
                pinned?.let { inflateInlineContentView(it) }
            )
        }
        service.lifecycleScope.launch {
            val views = scrollable.map { s ->
                service.lifecycleScope.async {
                    inflateInlineContentView(s)
                }
            }.awaitAll()
            idleUi.inlineSuggestionsBar.setScrollableViews(views)
        }
        isInlineSuggestionPresent = true
        evalIdleUiState()
        return true
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun inflateInlineContentView(suggestion: InlineSuggestion): InlineContentView? {
        return suspendCoroutine { c ->
            // callback view might be null
            suggestion.inflate(context, suggestionSize, directExecutor) { v ->
                c.resume(v)
            }
        }
    }

    companion object {
        // Factory default height (dp) of the toolbar / horizontal candidate bar
        const val HEIGHT = 40
        const val INLINE_PREEDIT_HEIGHT = 22
        const val MIN_TOOLBAR_HEIGHT = 24
        const val MAX_TOOLBAR_HEIGHT = 80

        /**
         * Toolbar height currently configured in preferences (dp), for UI built
         * outside [KawaiiBarComponent] that must match the bar (adjusting overlay,
         * AI suggestion overlay, previews).
         */
        fun configuredHeightDp(): Int =
            ThemeManager.prefs.toolbarHeight.getValue()
                .coerceIn(MIN_TOOLBAR_HEIGHT, MAX_TOOLBAR_HEIGHT)
    }

    private fun updateButtonsState() {
        _idleUi?.buttonsUi?.updateButtonsState(service)
    }

    fun dispose() {
        prefs.keyboard.showVoiceInputButton.unregisterOnChangeListener(onVoiceInputSettingsChanged)
        VoiceInputProviderManager.releaseUiCallbacks(this)
        _idleUi?.dispose()
    }

    fun onKeyboardLayoutSwitched(isNumber: Boolean) {
        isKeyboardLayoutNumber = isNumber
        evalIdleUiState()
    }

}
