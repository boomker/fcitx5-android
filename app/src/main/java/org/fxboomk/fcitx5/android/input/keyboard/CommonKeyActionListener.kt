/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2024 Fcitx5 for Android Contributors
 */

package org.fxboomk.fcitx5.android.input.keyboard

import android.view.KeyEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fxboomk.fcitx5.android.core.CapabilityFlag
import org.fxboomk.fcitx5.android.core.CapabilityFlags
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.core.FcitxKeyMapping
import org.fxboomk.fcitx5.android.core.KeyStates
import org.fxboomk.fcitx5.android.core.KeySym
import org.fxboomk.fcitx5.android.daemon.launchOnReady
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.input.broadcast.PreeditEmptyStateComponent
import org.fxboomk.fcitx5.android.input.candidates.horizontal.HorizontalCandidateComponent
import org.fxboomk.fcitx5.android.input.candidates.floating.FloatingCandidatesMode
import org.fxboomk.fcitx5.android.input.dependency.context
import org.fxboomk.fcitx5.android.input.dependency.fcitx
import org.fxboomk.fcitx5.android.input.dependency.inputMethodService
import org.fxboomk.fcitx5.android.input.dialog.AddMoreInputMethodsPrompt
import org.fxboomk.fcitx5.android.input.dialog.InputMethodPickerDialog
import org.fxboomk.fcitx5.android.input.editing.GestureEditingMode
import org.fxboomk.fcitx5.android.input.editing.GestureEditingWindow
import org.fxboomk.fcitx5.android.input.keyboard.CommonKeyActionListener.BackspaceSwipeState.Reset
import org.fxboomk.fcitx5.android.input.keyboard.CommonKeyActionListener.BackspaceSwipeState.Selection
import org.fxboomk.fcitx5.android.input.keyboard.CommonKeyActionListener.BackspaceSwipeState.Stopped
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction.CommitAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction.DeleteSelectionAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction.FcitxKeyAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction.LangSwitchAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction.MoveSelectionAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction.PickerSwitchAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction.QuickPhraseAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction.ShowInputMethodPickerAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction.SpaceLongPressAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction.SpaceSwipeVerticalAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction.SymAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction.UnicodeAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction.VoiceInputHoldEnd
import org.fxboomk.fcitx5.android.input.picker.PickerWindow
import org.fxboomk.fcitx5.android.input.predict.AiSuggestionStripComponent
import org.fxboomk.fcitx5.android.input.voice.VoiceInputProviderManager
import org.fxboomk.fcitx5.android.input.wm.InputWindowManager
import org.fxboomk.fcitx5.android.utils.InputMethodUtil
import org.fxboomk.fcitx5.android.utils.switchToNextIME
import org.mechdancer.dependency.Dependent
import org.mechdancer.dependency.UniqueComponent
import org.mechdancer.dependency.manager.ManagedHandler
import org.mechdancer.dependency.manager.managedHandler
import org.mechdancer.dependency.manager.must

// Private virtual-key metadata read from origKey() in the Pinyin engine.
// Key normalization strips this bit before ordinary modifier matching.
private const val PINYIN_NON_TAP_LETTER = 0x00800000u

class CommonKeyActionListener :
    UniqueComponent<CommonKeyActionListener>(), Dependent, ManagedHandler by managedHandler() {

    enum class BackspaceSwipeState {
        Stopped, Selection, Reset
    }

    private val context by manager.context()
    private val fcitx by manager.fcitx()
    private val service by manager.inputMethodService()
    private val preeditState: PreeditEmptyStateComponent by manager.must()
    private val horizontalCandidate: HorizontalCandidateComponent by manager.must()
    private val windowManager: InputWindowManager by manager.must()
    private val aiSuggestionStrip: AiSuggestionStripComponent by manager.must()

    private var lastPickerType by AppPrefs.getInstance().internal.lastPickerType

    private val kbdPrefs = AppPrefs.getInstance().keyboard

    private val spaceKeyLongPressBehavior by kbdPrefs.spaceKeyLongPressBehavior
    private val predictionSpaceBehavior by kbdPrefs.predictionSpaceBehavior
    private val predictionBackspaceBehavior by kbdPrefs.predictionBackspaceBehavior
    private val langSwitchKeyBehavior by kbdPrefs.langSwitchKeyBehavior
    private val langSwitchKeyLongPressBehavior by kbdPrefs.langSwitchKeyLongPressBehavior
    private val preferredVoiceInput by kbdPrefs.preferredVoiceInput
    private val floatingCandidatesMode by AppPrefs.getInstance().candidates.mode
    private val spaceSwipeVerticalBehavior by kbdPrefs.spaceSwipeVerticalBehavior
    private val spaceSwipeIdleBehavior by kbdPrefs.spaceSwipeIdleBehavior

    private var backspaceSwipeState = Stopped
    private var finishVoiceHold: (() -> Unit)? = null

    private fun FcitxKeyAction.verticalArrowDelta(): Int? =
        when (act.lowercase()) {
            "up" -> -1
            "down" -> 1
            else -> null
        }

    private fun moveVisibleCandidateHighlight(delta: Int) {
        service.lifecycleScope.launch(Dispatchers.Main.immediate) {
            service.moveVisibleCandidateHighlight(delta)
        }
    }

    private fun offsetVisibleCandidatePage(delta: Int) {
        service.postFcitxJob {
            offsetCandidatePage(delta)
        }
    }

    private suspend fun FcitxAPI.selectDisplayedCandidateForDigit(action: KeyAction): Boolean =
        selectCandidateForDigit(action) { index ->
            withContext(Dispatchers.Main.immediate) {
                horizontalCandidate.mappedNativeCandidateAt(index)
            }
        }

    private fun FcitxAPI.hasNativePredictionCandidatesVisible(): Boolean =
        service.hasVisibleNativeCandidates() &&
            clientPreeditCached.isEmpty() &&
            inputPanelCached.preedit.isEmpty()

    private fun FcitxAPI.hasPreedit(): Boolean =
        clientPreeditCached.isNotEmpty() || inputPanelCached.preedit.isNotEmpty()

    private suspend fun FcitxAPI.acceptsWildcardSwipe(): Boolean {
        if (!hasPreedit()) return false
        val ime = currentIme()
        val hints = when (ime.addon) {
            "pinyin" -> "SpellEnabled"
            "androidkeyboard" -> "EnableWordHint"
            else -> return false
        }
        val config = getImConfig(ime.uniqueName).findByName("cfg") ?: return false
        return config.findByName("EnglishWildcardEnabled")?.value == "True" &&
            config.findByName(hints)?.value == "True"
    }

    private fun FcitxAPI.isRimeInputMethod(): Boolean =
        inputMethodEntryCached.addon == "rime" || inputMethodEntryCached.icon == "fcitx-rime"

    /**
     * The built-in Pinyin engine exposes its own "Backspace behavior on prediction" option
     * in its input-method settings, which outranks the global app preference.
     */
    private fun FcitxAPI.hasEngineBackspaceBehaviorSetting(): Boolean =
        inputMethodEntryCached.addon == "pinyin"

    private suspend fun FcitxAPI.clearPredictionCandidates(resetNativeCandidates: Boolean) {
        if (resetNativeCandidates) {
            reset()
        }
        service.lifecycleScope.launch(Dispatchers.Main.immediate) {
            service.inputView?.restoreToolbarAfterPredictionCancelled()
            aiSuggestionStrip.suppressAfterBackspace()
        }
    }

    private fun deleteTextAfterPredictionBackspace() {
        service.lifecycleScope.launch(Dispatchers.Main.immediate) {
            service.handleBackspaceDirectly()
        }
    }

    private fun restoreToolbarAfterCompositionCleared() {
        service.lifecycleScope.launch(Dispatchers.Main.immediate) {
            aiSuggestionStrip.suppressAfterBackspace()
            service.inputView?.restoreToolbarAfterPredictionCancelled()
        }
    }

    // there should be a new fcitx API for this
    private suspend fun FcitxAPI.commitAndReset() {
        if (inputMethodEntryCached.languageCode.startsWith("zh")) {
            // Commit the visible highlight before a literal symbol/text action.
            // Check for candidates in prediction mode (preedit empty but candidates available)
            val hasCandidates = horizontalCandidate.adapter.total > 0
            if (clientPreeditCached.isNotEmpty() || inputPanelCached.preedit.isNotEmpty() || hasCandidates) {
                val index = withContext(Dispatchers.Main.immediate) {
                    service.highlightedNativeCandidateIndex()
                }
                select(index ?: 0)
            }
        } else {
            // Other languages: commit preedit as-is
            service.finishComposing()
        }
        reset()
    }

    private fun showInputMethodPicker(
        behavior: LangSwitchLongPressBehavior = LangSwitchLongPressBehavior.Default
    ) {
        fcitx.launchOnReady {
            service.lifecycleScope.launch {
                service.showDialog(InputMethodPickerDialog.build(it, service, context, behavior))
            }
        }
    }

    private fun preferredVoiceInputProviderAvailable(): Boolean =
        VoiceInputProviderManager.isProviderId(preferredVoiceInput) &&
            VoiceInputProviderManager.hasProvider(preferredVoiceInput, service)

    private fun switchToVoiceInput(): (() -> Unit)? {
        val isPasswordField = service.currentInputEditorInfo?.let {
            CapabilityFlags.fromEditorInfo(it).has(CapabilityFlag.Password)
        } ?: false
        if (isPasswordField) return null
        if (preferredVoiceInputProviderAvailable()) {
            return VoiceInputProviderManager.startHold(service, preferredVoiceInput)
        }
        val (id, subtype) = InputMethodUtil.findVoiceSubtype(preferredVoiceInput) ?: return null
        InputMethodUtil.switchInputMethod(service, id, subtype)
        return null
    }

    val listener by lazy {
        KeyActionListener { action, source ->
            when (action) {
                is FcitxKeyAction -> {
                    val delta = action.verticalArrowDelta()
                    when {
                        delta != null && service.hasVisibleCandidates() -> {
                            if (!action.up) {
                                moveVisibleCandidateHighlight(delta)
                            }
                        }
                        // A symbol forwarded while a candidate is highlighted — e.g. the "[" / "]"
                        // picked from the "k" / "l" long-press popup — should drive 以词定字 / forget
                        // on the highlighted candidate, like the physical keyboard, instead of acting
                        // on the engine's own candidate cursor.
                        !action.up && action.act.length == 1 && service.applyHighlightedCandidateActionKey(
                            action.act[0].code,
                            ctrl = action.states.ctrl,
                            alt = action.states.alt,
                            shift = action.states.shift,
                            meta = action.states.meta,
                        ) -> {}
                        else -> service.postFcitxJob {
                            if (selectDisplayedCandidateForDigit(action)) return@postFcitxJob
                            val returnSym = when (action.act) {
                                "Return" -> FcitxKeyMapping.FcitxKey_Return
                                "KP_Enter" -> FcitxKeyMapping.FcitxKey_KP_Enter
                                else -> null
                            }
                            if (returnSym != null) {
                                service.syncHighlightedPinyinCandidateForReturn(this, returnSym, action.up)
                            }
                            val states = if (source != KeyActionListener.Source.Keyboard &&
                                action.states.virtual && action.act.length == 1 &&
                                (action.act[0] in 'a'..'z' || action.act[0] in 'A'..'Z') &&
                                inputMethodEntryCached.addon == "pinyin"
                            ) {
                                action.states.states or PINYIN_NON_TAP_LETTER
                            } else action.states.states
                            sendKey(action.act, states, action.code, action.up)
                        }
                    }
                }
                is SymAction -> service.postFcitxJob {
                    if (selectDisplayedCandidateForDigit(action)) return@postFcitxJob
                    when {
                        action.sym.keyCode == KeyEvent.KEYCODE_ESCAPE && aiSuggestionStrip.hasVisibleSuggestions() -> {
                            service.lifecycleScope.launch { aiSuggestionStrip.dismissVisibleSuggestions() }
                        }
                        action.sym.keyCode == KeyEvent.KEYCODE_ESCAPE -> {
                            sendKey(action.sym, action.states)
                        }
                        action.sym.sym == FcitxKeyMapping.FcitxKey_Return &&
                            withContext(Dispatchers.Main.immediate) {
                                service.inputView?.commitPrimaryExpandedAiSuggestion() == true
                            } -> Unit
                        action.sym.sym == FcitxKeyMapping.FcitxKey_BackSpace -> {
                            val preeditVisible = hasPreedit()
                            val nativePredictionCandidatesVisible = hasNativePredictionCandidatesVisible()
                            when (
                                predictionBackspaceAction(
                                    hasPreedit = preeditVisible,
                                    hasNativePredictionCandidatesVisible = nativePredictionCandidatesVisible,
                                    hasAiPredictionCandidatesVisible = aiSuggestionStrip.hasVisibleSuggestions(),
                                    hasAiExpandedCandidateWindowVisible =
                                        service.inputView?.isAiSuggestionExpandedWindowVisible() == true,
                                    hasEngineBackspaceBehaviorSetting = hasEngineBackspaceBehaviorSetting(),
                                    predictionBackspaceBehavior = predictionBackspaceBehavior,
                                )
                            ) {
                                PredictionBackspaceAction.SendToFcitx -> {
                                    if (!preeditVisible) {
                                        service.inputView?.handleAiBackspaceUiExit()
                                        service.lifecycleScope.launch { aiSuggestionStrip.suppressAfterBackspace() }
                                    }
                                    sendKey(action.sym, action.states)
                                    if (preeditVisible && isEmpty()) {
                                        restoreToolbarAfterCompositionCleared()
                                    }
                                }
                                PredictionBackspaceAction.DeleteText ->
                                    deleteTextAfterPredictionBackspace()
                                PredictionBackspaceAction.ClearPredictionCandidates ->
                                    clearPredictionCandidates(nativePredictionCandidatesVisible)
                                PredictionBackspaceAction.ClearPredictionCandidatesAndDeleteText -> {
                                    clearPredictionCandidates(nativePredictionCandidatesVisible)
                                    deleteTextAfterPredictionBackspace()
                                }
                            }
                        }
                        action.sym.sym == FcitxKeyMapping.FcitxKey_space -> {
                            val aiPredictionVisible = !hasPreedit() && withContext(Dispatchers.Main.immediate) {
                                service.inputView?.hasVisibleAiSuggestions() == true
                            }
                            val nativePredictionVisible = hasNativePredictionCandidatesVisible()
                            when {
                                shouldCommitPredictionOnSpace(
                                    hasVisibleCandidates = service.hasVisibleCandidates(),
                                    hasNativePredictionCandidatesVisible = nativePredictionVisible,
                                    hasAiPredictionCandidatesVisible = aiPredictionVisible,
                                    predictionSpaceBehavior = predictionSpaceBehavior,
                                ) -> {
                                    val selected = withContext(Dispatchers.Main.immediate) {
                                        service.selectVisibleCandidateHighlight() ||
                                            (aiPredictionVisible &&
                                                service.inputView?.commitPrimaryAiSuggestion() == true)
                                    }
                                    if (!selected) {
                                        sendKey(action.sym, action.states)
                                    }
                                }
                                predictionSpaceBehavior == PredictionSpaceBehavior.CommitSpace &&
                                    (aiPredictionVisible || (isRimeInputMethod() && nativePredictionVisible)) -> {
                                    service.commitText(" ")
                                }
                                else -> sendKey(action.sym, action.states)
                            }
                        }
                        action.sym.sym == FcitxKeyMapping.FcitxKey_Up &&
                            service.hasVisibleCandidates() -> {
                            moveVisibleCandidateHighlight(-1)
                        }
                        action.sym.sym == FcitxKeyMapping.FcitxKey_Down &&
                            service.hasVisibleCandidates() -> {
                            moveVisibleCandidateHighlight(1)
                        }
                        else -> {
                            service.syncHighlightedPinyinCandidateForReturn(this, action.sym.sym)
                            sendKey(action.sym, action.states)
                        }
                    }
                }
                is CommitAction -> service.postFcitxJob {
                    if (selectDisplayedCandidateForDigit(action)) return@postFcitxJob
                    // A swipe may have captured the old numeric marker before candidates disappeared.
                    val actionText = if (candidateSelectionIndex(action) != null) {
                        action.text.removePrefix("\u0000")
                    } else action.text

                    if (inputPanelCached.quickPhraseActive && typeQuickPhraseText(actionText)) {
                        return@postFcitxJob
                    }

                    // Raw and follow-mode swipes normally bypass the engine.
                    if (action.swipeSymbol && actionText == "*" && acceptsWildcardSwipe()) {
                        sendKey("*", states = KeyStates.Virtual.states)
                        return@postFcitxJob
                    }

                    // 正常的 CommitAction 处理
                    val text = if (action.followPunctuationMode) {
                        val isPassword = service.currentInputEditorInfo?.let {
                            CapabilityFlags.fromEditorInfo(it).has(CapabilityFlag.Password)
                        } ?: false
                        resolveSwipePunctuation(
                            actionText,
                            currentIme(),
                            isPassword,
                            SwipeSymbolMappingStore.current()
                        )
                    } else actionText
                    commitAndReset()
                    service.lifecycleScope.launch { service.commitText(text) }
                }
                is QuickPhraseAction -> service.postFcitxJob {
                    if (!inputPanelCached.quickPhraseActive) commitAndReset()
                    triggerQuickPhrase()
                }
                is UnicodeAction -> service.postFcitxJob {
                    commitAndReset()
                    triggerUnicode()
                }
                is LangSwitchAction -> {
                    when (langSwitchKeyBehavior) {
                        LangSwitchBehavior.Enumerate -> {
                            service.postFcitxJob {
                                if (enabledIme().size < 2) {
                                    service.lifecycleScope.launch {
                                        service.showDialog(AddMoreInputMethodsPrompt.build(context))
                                    }
                                } else {
                                    enumerateIme()
                                }
                            }
                        }
                        LangSwitchBehavior.ToggleActivate -> {
                            service.postFcitxJob {
                                toggleIme()
                            }
                        }
                        LangSwitchBehavior.NextInputMethodApp -> {
                            service.switchToNextIME()
                        }
                        LangSwitchBehavior.SwitchToEnglish -> {
                            service.postFcitxJob {
                                switchToEnglishInputMode()
                            }
                        }
                    }
                }
                is ShowInputMethodPickerAction -> showInputMethodPicker(langSwitchKeyLongPressBehavior)
                is MoveSelectionAction -> {
                    when (backspaceSwipeState) {
                        Stopped -> {
                            backspaceSwipeState = if (
                                preeditState.isEmpty &&
                                horizontalCandidate.adapter.total <= 0 // total is -1 on initialization
                            ) {
                                service.applySelectionOffset(action.start, action.end)
                                Selection
                            } else {
                                Reset
                            }
                        }
                        Selection -> {
                            service.applySelectionOffset(action.start, action.end)
                        }
                        Reset -> {}
                    }
                }
                is DeleteSelectionAction -> {
                    when (backspaceSwipeState) {
                        Stopped -> {}
                        Selection -> service.deleteSelection()
                        Reset -> if (action.totalCnt < 0) { // swipe left
                            service.postFcitxJob {
                                reset()
                                restoreToolbarAfterCompositionCleared()
                            }
                        }
                    }
                    backspaceSwipeState = Stopped
                }
                is SpaceSwipeVerticalAction -> {
                    when (val swipeAction = spaceSwipeVerticalAction(
                        delta = action.delta,
                        hasPreedit = !preeditState.isEmpty,
                        hasCandidates = service.hasVisibleCandidates(),
                        composingBehavior = spaceSwipeVerticalBehavior,
                        idleBehavior = spaceSwipeIdleBehavior,
                        isMainKeyboard = source == KeyActionListener.Source.Keyboard &&
                            windowManager.currentWindowOrNull() is KeyboardWindow,
                        hasVisibleAiSuggestions = service.inputView?.hasVisibleAiSuggestions() == true,
                    )) {
                        SpaceSwipeVerticalActionType.CandidateHighlight -> moveVisibleCandidateHighlight(action.delta)
                        SpaceSwipeVerticalActionType.CandidateRows -> {
                            if (floatingCandidatesMode == FloatingCandidatesMode.Always &&
                                service.hasVisibleCandidates()
                            ) {
                                offsetVisibleCandidatePage(action.delta)
                            } else if (horizontalCandidate.hasRowSwipeCandidates()) {
                                service.postFcitxJob {
                                    horizontalCandidate.shiftDisplayedCandidateRow(action.delta)
                                }
                            }
                        }
                        SpaceSwipeVerticalActionType.ArrowKey -> service.postFcitxJob {
                            val sym = if (action.delta > 0) {
                                FcitxKeyMapping.FcitxKey_Down
                            } else {
                                FcitxKeyMapping.FcitxKey_Up
                            }
                            sendKey(KeySym(sym), KeyStates.Virtual)
                        }
                        SpaceSwipeVerticalActionType.TextSelection,
                        SpaceSwipeVerticalActionType.CursorMovement -> {
                            val mode = if (swipeAction == SpaceSwipeVerticalActionType.TextSelection) {
                                GestureEditingMode.Selection
                            } else {
                                GestureEditingMode.Cursor
                            }
                            // Finish dispatching the entry swipe before detaching its keyboard.
                            service.inputView?.post {
                                if (windowManager.currentWindowOrNull() is KeyboardWindow &&
                                    preeditState.isEmpty && !service.hasVisibleCandidates() &&
                                    service.inputView?.hasVisibleAiSuggestions() != true
                                ) {
                                    windowManager.attachWindow(GestureEditingWindow(mode))
                                }
                            }
                        }
                    }
                }
                is PickerSwitchAction -> {
                    // update lastSymbolType only when specified explicitly
                    val key = action.key?.also { k -> lastPickerType = k.name }
                        ?: PickerWindow.Key.ofName(lastPickerType)
                        ?: PickerWindow.Key.Emoji
                    ContextCompat.getMainExecutor(service).execute {
                        windowManager.attachWindow(key)
                    }
                }
                is SpaceLongPressAction -> {
                    when (spaceKeyLongPressBehavior) {
                        SpaceLongPressBehavior.None -> {}
                        SpaceLongPressBehavior.Enumerate -> service.postFcitxJob {
                            enumerateIme()
                        }
                        SpaceLongPressBehavior.ToggleActivate -> service.postFcitxJob {
                            toggleIme()
                        }
                        SpaceLongPressBehavior.RepeatSpace -> {
                            // Handled by the repeat binding of the space key.
                        }
                        SpaceLongPressBehavior.VoiceHold -> {
                            finishVoiceHold = switchToVoiceInput()
                        }
                        SpaceLongPressBehavior.SwitchToEnglish -> service.postFcitxJob {
                            switchToEnglishInputMode()
                        }
                    }
                }
                is VoiceInputHoldEnd -> {
                    val finish = finishVoiceHold
                    finishVoiceHold = null
                    finish?.invoke()
                }
                else -> {}
            }
        }
    }
}
