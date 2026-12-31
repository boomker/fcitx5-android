/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */

package org.fxboomk.fcitx5.android.input

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.util.LruCache
import android.util.SparseIntArray
import android.util.Size
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.InputDevice
import android.graphics.Rect
import android.graphics.Region
import android.inputmethodservice.InputMethodService.Insets
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodSubtype
import android.widget.FrameLayout
import android.widget.inline.InlinePresentationSpec
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.common.ImageViewStyle
import androidx.autofill.inline.common.TextViewStyle
import androidx.autofill.inline.common.ViewStyle
import androidx.autofill.inline.v1.InlineSuggestionUi
import androidx.core.content.ContextCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.common.ipc.VoiceInputIpc
import org.fxboomk.fcitx5.android.BuildConfig
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.CapabilityFlag
import org.fxboomk.fcitx5.android.core.CapabilityFlags
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.core.FcitxEvent
import org.fxboomk.fcitx5.android.core.FcitxKeyMapping
import org.fxboomk.fcitx5.android.core.FormattedText
import org.fxboomk.fcitx5.android.core.Key
import org.fxboomk.fcitx5.android.core.KeyState
import org.fxboomk.fcitx5.android.core.KeyStates
import org.fxboomk.fcitx5.android.core.KeySym
import org.fxboomk.fcitx5.android.core.RawConfig
import org.fxboomk.fcitx5.android.core.ScancodeMapping
import org.fxboomk.fcitx5.android.core.SubtypeManager
import org.fxboomk.fcitx5.android.core.TextFormatFlag
import org.fxboomk.fcitx5.android.daemon.FcitxConnection
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.data.CountryFlagHistory
import org.fxboomk.fcitx5.android.data.InputFeedbacks
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.input.calculator.CalculatorExpression
import org.fxboomk.fcitx5.android.input.candidates.candidateCharacters
import org.fxboomk.fcitx5.android.input.candidates.candidateEdgeCharacters
import org.fxboomk.fcitx5.android.input.candidates.isCandidateFrequencyResetActionText
import org.fxboomk.fcitx5.android.input.candidates.floating.FloatingCandidatesMode
import org.fxboomk.fcitx5.android.data.prefs.ManagedPreference
import org.fxboomk.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fxboomk.fcitx5.android.data.theme.Theme
import org.fxboomk.fcitx5.android.data.theme.ThemeManager
import org.fxboomk.fcitx5.android.input.cursor.CursorRange
import org.fxboomk.fcitx5.android.input.cursor.CursorTracker
import org.fxboomk.fcitx5.android.input.keyboard.TextKeyboard
import org.fxboomk.fcitx5.android.input.keyboard.KeyboardLayoutState
import org.fxboomk.fcitx5.android.input.keyboard.shouldResetCapsStateOnHardwareTyping
import org.fxboomk.fcitx5.android.input.keyboard.AutoCloseBracket
import org.fxboomk.fcitx5.android.input.keyboard.resolveHardwarePredictionDigit
import org.fxboomk.fcitx5.android.input.keyboard.shouldHardwareSpaceCommitPrediction
import org.fxboomk.fcitx5.android.input.keyboard.HardwarePredictionSession
import org.fxboomk.fcitx5.android.input.keyboard.isHardwarePredictionDismissKey
import org.fxboomk.fcitx5.android.input.keyboard.isHardwarePredictionSelectionKey
import org.fxboomk.fcitx5.android.input.keyboard.shouldConsumeHardwarePredictionDismiss
import org.fxboomk.fcitx5.android.input.voice.VoiceInputProviderManager
import org.fxboomk.fcitx5.android.input.plugin.js.app.JsAppInputConnection
import org.fxboomk.fcitx5.android.utils.InputMethodUtil
import org.fxboomk.fcitx5.android.utils.ClipboardSharedContent
import org.fxboomk.fcitx5.android.utils.ClipboardUriStore
import org.fxboomk.fcitx5.android.utils.alpha
import org.fxboomk.fcitx5.android.utils.forceShowSelf
import org.fxboomk.fcitx5.android.utils.inputMethodManager
import org.fxboomk.fcitx5.android.utils.isTypeNull
import org.fxboomk.fcitx5.android.utils.monitorCursorAnchor
import org.fxboomk.fcitx5.android.utils.styledColorOrDefault
import org.fxboomk.fcitx5.android.utils.styledFloat
import org.fxboomk.fcitx5.android.utils.withBatchEdit
import splitties.bitflags.hasFlag
import splitties.dimensions.dp
import timber.log.Timber
import kotlin.math.max

internal fun canApplyAiInsertionUndo(
    currentText: String,
    insertedText: String,
    selectionStart: Int,
): Boolean {
    if (selectionStart < 0) return false
    val insertedEnd = selectionStart + insertedText.length
    if (insertedEnd > currentText.length) return false
    return currentText.substring(selectionStart, insertedEnd) == insertedText
}

internal fun applyAiInsertionUndo(
    currentText: String,
    insertedText: String,
    replacedText: String,
    selectionStart: Int,
): String {
    require(canApplyAiInsertionUndo(currentText, insertedText, selectionStart))
    return buildString {
        append(currentText.substring(0, selectionStart))
        append(replacedText)
        append(currentText.substring(selectionStart + insertedText.length))
    }
}

internal fun shouldSyncPinyinCandidateForReturn(
    sym: Int,
    addon: String,
    hasPreedit: Boolean,
    up: Boolean,
): Boolean = !up && hasPreedit && addon == "pinyin" &&
    (sym == FcitxKeyMapping.FcitxKey_Return || sym == FcitxKeyMapping.FcitxKey_KP_Enter)

internal inline fun dispatchCombinationKeys(
    code: Int,
    alt: Boolean,
    ctrl: Boolean,
    shift: Boolean,
    down: (Int, Int) -> Unit,
    up: (Int, Int) -> Unit,
) {
    // Each event reports the modifiers held after that key changes state.
    val afterAlt = if (alt) KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON else 0
    val afterCtrl = if (ctrl) afterAlt or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON else afterAlt
    val afterShift = if (shift) afterCtrl or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else afterCtrl
    if (alt) down(KeyEvent.KEYCODE_ALT_LEFT, afterAlt)
    if (ctrl) down(KeyEvent.KEYCODE_CTRL_LEFT, afterCtrl)
    if (shift) down(KeyEvent.KEYCODE_SHIFT_LEFT, afterShift)
    down(code, afterShift)
    up(code, afterShift)
    if (shift) up(KeyEvent.KEYCODE_SHIFT_LEFT, afterCtrl)
    if (ctrl) up(KeyEvent.KEYCODE_CTRL_LEFT, afterAlt)
    if (alt) up(KeyEvent.KEYCODE_ALT_LEFT, 0)
}

class FcitxInputMethodService : LifecycleInputMethodService() {

    private lateinit var originalBaseContext: Context
    private var localizedBaseContext: Context? = null

    private val appLanguageChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != org.fxboomk.fcitx5.android.utils.AppLanguage.ACTION_LANGUAGE_CHANGED) return
            localizedBaseContext = org.fxboomk.fcitx5.android.utils.AppLanguage.wrap(originalBaseContext)
            if (this@FcitxInputMethodService::lastKnownConfig.isInitialized) {
                lastKnownConfig = Configuration(resources.configuration)
            }
            refreshInputViewsForAppLanguage()
        }
    }

    private fun refreshInputViewsForAppLanguage() {
        if (!this::contentView.isInitialized) return
        if (!canApplyPendingThemeNow()) {
            pendingThemeUpdate = ThemeManager.activeTheme
            return
        }
        contentView.post {
            if (!canApplyPendingThemeNow()) {
                pendingThemeUpdate = ThemeManager.activeTheme
                return@post
            }
            replaceInputViews(ThemeManager.activeTheme)
            inputView?.syncImeFromCache()
        }
    }

    override fun attachBaseContext(newBase: Context) {
        originalBaseContext = newBase
        localizedBaseContext = org.fxboomk.fcitx5.android.utils.AppLanguage.wrap(newBase)
        // Framework navigation buttons need an InputMethodService inflater context to
        // dispatch Back. Keep that context here and localize through getResources().
        super.attachBaseContext(newBase)
    }

    override fun getResources() = localizedBaseContext?.resources ?: super.getResources()

    internal lateinit var fcitx: FcitxConnection

    private var jobs = Channel<Job>(capacity = Channel.UNLIMITED)
    private var inputBindingGeneration = 0
    private var inputSessionGeneration = 0
    internal val editorSession = EditorSessionTracker()
    internal val keyboardLayoutState = KeyboardLayoutState()

    private fun endEditorWork() {
        if (VoiceInputProviderManager.isActive()) VoiceInputProviderManager.stop(this)
        jsAppDismiss?.invoke()
    }

    private var pendingCandidatePagingMode: Int? = null
    private var appliedCandidatePagingMode: Int? = null
    private var candidatePagingModeJob: Job? = null

    /**
     * Marks if we're in a critical input lifecycle phase to delay theme changes and avoid race conditions.
     */
    private var isInInputLifecycleCriticalPhase = false

    /**
     * Keep latest theme change while input lifecycle is unstable, and apply once it's safe.
     */
    private var pendingThemeUpdate: Theme? = null

    private val cachedKeyEvents = LruCache<Int, KeyEvent>(78)
    private val cachedScancodes = SparseIntArray(64)
    private var cachedKeyEventIndex = 0

    /**
     * Saves MetaState produced by hardware keyboard with "sticky" modifier keys, to clear them in order.
     * See also [InputConnection#clearMetaKeyStates(int)](https://developer.android.com/reference/android/view/inputmethod/InputConnection#clearMetaKeyStates(int))
     */
    private var lastMetaState: Int = 0

    private lateinit var pkgNameCache: PackageNameCache

    private lateinit var decorView: View
    private lateinit var contentView: FrameLayout
    internal var inputView: InputView? = null
    private var candidatesView: CandidatesView? = null

    private val navbarMgr = NavigationBarManager()
    private fun refreshCursorAnchorMonitoring(): Boolean =
        currentInputConnection?.monitorCursorAnchor(true) == true

    internal val inputDeviceManager = InputDeviceManager(
        onChange = { isVirtualKeyboard ->
            requestCandidatePagingMode(1)
            refreshCursorAnchorMonitoring()
            window.window?.let {
                navbarMgr.evaluate(it, isVirtualKeyboard)
            }
            // Update candidates position when virtual keyboard visibility changes
            if (AppPrefs.getInstance().candidates.mode.getValue() == FloatingCandidatesMode.Always) {
                updateCandidatesViewPagingAndBounds()
            }
            if (isVirtualKeyboard) {
                hideStatusIcon()
            } else {
                showStatusIcon(StatusIconMapping.fromEntry(fcitx.runImmediately { inputMethodEntryCached }))
            }
        },
        floatingModeProvider = {
            AppPrefs.getInstance().candidates.mode.getValue()
        }
    )

    internal fun restoreVirtualKeyboardForKawaiiBarAction() {
        if (!inputDeviceManager.isPhysicalCandidateBarMode) return
        inputDeviceManager.forceVirtualKeyboardForKawaiiBarAction()
    }

    /**
     * Listener for floating candidates mode changes
     * Reset state when switching away from "Always" mode
     */
    @Keep
    private val onFloatingModeChangeListener = ManagedPreference.OnChangeListener<FloatingCandidatesMode> { _, newMode ->
        // Reset state when switching away from "Always" mode
        if (newMode != FloatingCandidatesMode.Always) {
            // Keep paged candidate mode for consistent highlight + page behavior.
            requestCandidatePagingMode(1)
        } else {
            // Switching to "Always" mode: enable paging mode for digit key selection
            requestCandidatePagingMode(1)
            // Update candidates view position
            updateCandidatesViewPagingAndBounds()
        }
        refreshCursorAnchorMonitoring()
        if (inputDeviceManager.isVirtualKeyboard) {
            hideStatusIcon()
        } else {
            showStatusIcon(StatusIconMapping.fromEntry(fcitx.runImmediately { inputMethodEntryCached }))
        }
        // Re-configure InputView and CandidatesView based on the new mode
        inputDeviceManager.onFloatingModeChanged()
    }

    /**
     * Update CandidatesView with keyboard bounds for floating candidates positioning
     */
    private fun updateCandidatesViewKeyboardBounds() {
        val cv = candidatesView ?: return
        val iv = inputView ?: return
        val keyboardView = iv.keyboardView

        // Ensure views have valid dimensions
        if (contentView.width <= 0 || contentView.height <= 0 || 
            keyboardView.width <= 0 || keyboardView.height <= 0) {
            Timber.tag("CandidatesPos").d("Views not ready: contentView=${contentView.width}x${contentView.height}, keyboardView=${keyboardView.width}x${keyboardView.height}")
            return
        }
        
        val keyboardLocation = IntArray(2)
        keyboardView.getLocationInWindow(keyboardLocation)
        val keyboardLeft = keyboardLocation[0].toFloat()
        val keyboardTop = keyboardLocation[1].toFloat()
        val keyboardRight = keyboardLeft + keyboardView.width
        val keyboardBottom = keyboardTop + keyboardView.height
        
        val parentWidth = contentView.width.toFloat()
        val parentHeight = contentView.height.toFloat()

        // Get cursor Y position from InputView
        // This is the Y coordinate of the text input area (where text appears)
        val cursorY = iv.getInputFieldTopY()

        // Check if virtual keyboard is visible
        val isKeyboardVisible = inputDeviceManager.isVirtualKeyboard

        Timber.tag("CandidatesPos").d("updateKeyboardBounds: keyboard=($keyboardLeft,$keyboardTop,$keyboardRight,$keyboardBottom), cursorY=$cursorY, parent=${parentWidth}x${parentHeight}, isKeyboardVisible=$isKeyboardVisible")

        cv.updateKeyboardBounds(
            floatArrayOf(keyboardLeft, keyboardTop, keyboardRight, keyboardBottom),
            floatArrayOf(parentWidth, parentHeight),
            cursorY,
            isKeyboardVisible
        )
    }
    
    /**
     * Update paging mode and cursor anchor for "Always" floating mode
     */
    internal fun updateCandidatesViewPagingAndBounds() {
        val floatingMode = AppPrefs.getInstance().candidates.mode.getValue()
        val useFloatingAlways = floatingMode == FloatingCandidatesMode.Always
        
        Timber.tag("FloatingCandidates").d("updateCandidatesViewPagingAndBounds: mode=$floatingMode")
        
        // Enable candidate paging mode for "Always" floating mode
        if (useFloatingAlways) {
            Timber.tag("FloatingCandidates").d("setCandidatePagingMode: 1")
            requestCandidatePagingMode(1)
        }
        
        // Enable cursor anchor monitoring to get actual cursor position from app
        // This will trigger onUpdateCursorAnchorInfo callback
        currentInputConnection?.monitorCursorAnchor(true)
        
        // Also update position immediately with current anchor info
        updateCursorAnchorForFloatingCandidates()
    }
    
    /**
     * Update cursor anchor position for floating candidates in "Always" mode
     */
    private fun updateCursorAnchorForFloatingCandidates() {
        val cv = candidatesView ?: return
        val iv = inputView ?: return

        val parentWidth = contentView.width.toFloat()
        val parentHeight = contentView.height.toFloat()

        // Use the anchor position from system cursor anchor info
        // This is updated by onUpdateCursorAnchorInfo with the actual cursor position
        // anchorPosition[1] = cursor bottom, anchorPosition[3] = cursor top
        var cursorBottom = anchorPosition[1]
        var cursorTop = anchorPosition[3]

        // Get keyboard top position for reference
        // This is used to position candidates near keyboard when cursor is far away
        val keyboardTop = iv.getInputFieldTopY()

        // Check if virtual keyboard is visible
        val isKeyboardVisible = inputDeviceManager.isVirtualKeyboard

        // Fallback: if system doesn't provide valid cursor position, use keyboard top
        // (NaN comparisons are always false, so non-finite values must be caught explicitly)
        if (cursorTop <= 0f || cursorBottom <= 0f ||
            cursorTop.isNaN() || cursorBottom.isNaN()
        ) {
            // Assume cursor is near keyboard top
            cursorBottom = keyboardTop
            cursorTop = keyboardTop
        }

        Timber.tag("CandidatesPos").d("updateCursorAnchorForFloatingCandidates: cursorTop=$cursorTop, cursorBottom=$cursorBottom, keyboardTop=$keyboardTop, parent=${parentWidth}x${parentHeight}, isKeyboardVisible=$isKeyboardVisible")

        // Pass keyboard top as additional reference for positioning
        cv.updateCursorAnchorForFloating(
            floatArrayOf(anchorPosition[0], cursorBottom, cursorTop),
            floatArrayOf(parentWidth, parentHeight),
            keyboardTop,
            isKeyboardVisible
        )
    }
    
    private val anchorPositionForFloating = floatArrayOf(0f, 0f, 0f, 0f)

    private var capabilityFlags = CapabilityFlags.DefaultFlags

    private val selection = CursorTracker()

    val currentInputSelection: CursorRange
        get() = if (jsAppInputConnection != null)
            (jsAppInputConnection as? JsAppInputConnection)?.selection ?: CursorRange()
        else selection.latest

    sealed interface AiCommitUndoSnapshot {
        data class Insertion(
            val insertedText: String,
            val replacedText: String,
            val selectionStart: Int,
            val selectionEnd: Int,
        ) : AiCommitUndoSnapshot

        data class FullTextRewrite(
            val beforeCursor: String,
            val afterCursor: String,
            val selectionStart: Int,
            val selectionEnd: Int,
        ) : AiCommitUndoSnapshot
    }

    private val composing = CursorRange()
    private var composingText = FormattedText.Empty
    private var isClipboardPreview = false
    private var clipboardPreviewInterrupted = false
    private var pendingAiCommitUndoSnapshot: AiCommitUndoSnapshot? = null
    private var keepPendingAiCommitUndoForNextCommit = false

    private fun resetComposingState() {
        isClipboardPreview = false
        composing.clear()
        composingText = FormattedText.Empty
    }

    private var cursorUpdateIndex: Int = 0

    private var highlightColor: Int = DefaultHighlightColor.alpha(0.4f)

    private val prefs = AppPrefs.getInstance()
    private val inlineSuggestions by prefs.keyboard.inlineSuggestions
    private val ignoreSystemCursor by prefs.advanced.ignoreSystemCursor

    private val recreateInputViewPrefs: Array<ManagedPreference<*>> = arrayOf(
        prefs.candidates.candidateHighlightRadius,
        prefs.keyboard.expandKeypressArea,
        prefs.keyboard.spaceKeyLongPressBehavior,
        prefs.advanced.disableAnimation,
        prefs.advanced.ignoreSystemWindowInsets,
    )

    /**
     * Receives partial/final transcripts from a plugin's optional FloatingService.
     *
     * The AIDL provider path feeds text back over [org.fcitx.fcitx5.android.common.ipc.IVoiceInputCallback];
     * the floating fallback used by plugins that only expose a FloatingService returns its
     * results through this exported broadcast instead. The payload is only applied when the
     * session token matches the currently active floating session
     * (see [VoiceInputProviderManager.deliverFloatingResult]).
     */
    private val voiceInputCommitReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val message = intent ?: return
            val final = when (message.action) {
                BuildConfig.APPLICATION_ID + VoiceInputIpc.PARTIAL_ACTION_SUFFIX -> false
                BuildConfig.APPLICATION_ID + VoiceInputIpc.COMMIT_ACTION_SUFFIX -> true
                else -> return
            }
            val payload = runCatching {
                val token = message.getStringExtra(VoiceInputIpc.EXTRA_FLOATING_SESSION_TOKEN) ?: return
                val text = message.getStringExtra(
                    if (final) VoiceInputIpc.EXTRA_COMMIT_TEXT else VoiceInputIpc.EXTRA_PARTIAL_TEXT
                )?.takeIf { it.isNotBlank() } ?: return
                token to text
            }.getOrNull() ?: return
            VoiceInputProviderManager.deliverFloatingResult(payload.first, final) {
                val text = payload.second
                Timber.i("floating voice result accepted final=$final len=${text.length}")
                if (final) {
                    commitVoiceText(text)
                    VoiceInputProviderManager.floatingCommitListener?.invoke(text)
                } else {
                    updateVoiceComposingText(text)
                }
            }
        }
    }

    private fun replaceInputView(theme: Theme): InputView {
        // Read cached panel data before construction detaches the old view and clears its scope.
        // Merge so panels not opened in the outgoing view keep their earlier selections.
        inputView?.savePickerGroupSelections()?.let(keyboardLayoutState.pickerGroupSelections::putAll)
        val statusAreaPage = inputView?.saveStatusAreaPage()
        val newInputView = InputView(this, fcitx, theme)
        setInputView(newInputView)
        inputDeviceManager.setInputView(newInputView)
        inputView = newInputView
        statusAreaPage?.let(newInputView::restoreStatusAreaPage)
        return newInputView
    }

    private fun replaceCandidateView(theme: Theme): CandidatesView {
        val newCandidatesView = CandidatesView(this, fcitx, theme)
        // replace CandidatesView manually
        contentView.removeView(candidatesView)
        // put CandidatesView directly under content view
        contentView.addView(newCandidatesView)
        inputDeviceManager.setCandidatesView(newCandidatesView)
        candidatesView = newCandidatesView
        return newCandidatesView
    }

    private fun hasFloatingCandidates(): Boolean = candidatesView?.hasCandidates() == true

    fun hasVisibleCandidates(): Boolean =
        hasFloatingCandidates() || inputView?.hasHorizontalCandidates() == true

    fun hasVisibleNativeCandidates(): Boolean =
        hasFloatingCandidates() || inputView?.hasHorizontalNativeCandidates() == true

    fun moveVisibleCandidateHighlight(delta: Int, syncEngine: Boolean = false): Boolean =
        when {
            hasFloatingCandidates() -> candidatesView?.moveActiveCandidate(delta, syncEngine) == true
            inputView?.hasHorizontalCandidates() == true -> inputView?.moveHorizontalCandidateHighlight(delta, syncEngine) == true
            else -> false
        }

    fun selectVisibleCandidateHighlight(): Boolean =
        when {
            hasFloatingCandidates() -> candidatesView?.selectActiveCandidate() == true
            inputView?.hasHorizontalCandidates() == true -> inputView?.selectHorizontalCandidateHighlight() == true
            else -> false
        }

    /**
     * Move the engine candidate cursor without depending on the user's own key bindings.
     * Pinyin keeps fcitx's Tab/Shift+Tab candidate-navigation fallback (its Up/Down are
     * bound to paging instead), so it is driven with Tab. Rime overrides that fallback and
     * moves the highlight with the arrow keys, as do the remaining engines.
     */
    internal fun postCandidateCursorNavigation(delta: Int): Job {
        require(delta != 0)
        return postFcitxJob {
            val entry = inputMethodEntryCached
            // Rime moves the candidate highlight with the arrow keys, not Tab; only Pinyin
            // and look-alikes keep fcitx's Tab/Shift+Tab candidate-navigation fallback.
            val tabNavigation = entry.addon == "pinyin" ||
                entry.uniqueName.contains("pinyin", ignoreCase = true) ||
                entry.name.contains("pinyin", ignoreCase = true)
            val sym = if (tabNavigation) {
                FcitxKeyMapping.FcitxKey_Tab
            } else if (delta < 0) {
                FcitxKeyMapping.FcitxKey_Up
            } else {
                FcitxKeyMapping.FcitxKey_Down
            }
            val states = if (tabNavigation && delta < 0) {
                KeyStates(KeyState.Shift, KeyState.Virtual)
            } else {
                KeyStates.Virtual
            }
            repeat(kotlin.math.abs(delta)) {
                sendKey(KeySym(sym), states)
            }
        }
    }

    internal fun highlightedNativeCandidateIndex(): Int? =
        candidatesView?.highlightedNativeCandidateIndex()
            ?: inputView?.takeIf { it.isShown }?.highlightedNativeCandidateIndex()

    internal fun highlightedCandidateText(): String? =
        candidatesView?.highlightedCandidateText()
            ?: inputView?.takeIf { it.isShown }?.highlightedCandidateText()

    /** Keep local candidate browsing intact; synchronize only when committing its code. */
    internal suspend fun syncHighlightedPinyinCandidateForReturn(api: FcitxAPI, sym: Int, up: Boolean = false) {
        if (!shouldSyncPinyinCandidateForReturn(
                sym,
                api.inputMethodEntryCached.addon,
                api.clientPreeditCached.isNotEmpty() || api.inputPanelCached.preedit.isNotEmpty(),
                up,
            )
        ) return
        val index = withContext(Dispatchers.Main.immediate) {
            highlightedNativeCandidateIndex()
        } ?: return
        api.setCandidateCursor(index)
    }

    private fun moveVisibleCandidateHighlightOnMain(delta: Int, syncEngine: Boolean = false) {
        lifecycleScope.launch(Dispatchers.Main.immediate) {
            moveVisibleCandidateHighlight(delta, syncEngine)
        }
    }

    private fun visibleCandidateArrowDelta(keyCode: Int): Int? =
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> -1
            KeyEvent.KEYCODE_DPAD_DOWN -> 1
            else -> null
        }

    private fun handleVisibleCandidateArrowKey(keyCode: Int): Boolean {
        val delta = visibleCandidateArrowDelta(keyCode) ?: return false
        if (!hasVisibleCandidates()) return false
        moveVisibleCandidateHighlightOnMain(delta)
        return true
    }

    /**
     * Rime moves its own candidate highlight with the arrow keys, so its engine cursor is
     * kept in step with the UI highlight. Built-in engines leave their candidate cursor
     * alone and only move the highlight background.
     */
    private fun arrowHighlightSyncsEngineCursor(): Boolean =
        fcitx.runImmediately { inputMethodEntryCached }.let {
            it.addon == "rime" || it.icon == "fcitx-rime"
        }

    private fun handleVisibleCandidateArrowKeyEvent(event: KeyEvent): Boolean {
        val delta = visibleCandidateArrowDelta(event.keyCode) ?: return false
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return false
        if (
            event.isShiftPressed ||
            event.isAltPressed ||
            event.isCtrlPressed ||
            event.isMetaPressed ||
            !hasVisibleCandidates()
        ) {
            return false
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            // Physical arrow keys own the highlight here. Built-in engines move nothing but
            // the highlight background; Rime keeps fcitx's candidate cursor in step so a
            // forwarded combination key (e.g. Ctrl+T) still acts on the highlighted
            // candidate instead of the engine's first one.
            moveVisibleCandidateHighlightOnMain(
                delta,
                syncEngine = arrowHighlightSyncsEngineCursor(),
            )
        }
        return true
    }

    // Physical keys consumed to drive an engine candidate action against the UI-highlighted
    // candidate; tracked by (deviceId, keyCode) so the matching key-up and auto-repeat are
    // swallowed instead of leaking to the engine.
    private val highlightedCandidateActionKeys = mutableSetOf<Pair<Int, Int>>()

    // A configured fcitx shortcut reduced to the parts we can match against a pressed key.
    private class ActionKey(
        val sym: Int,
        val ctrl: Boolean,
        val alt: Boolean,
        val shift: Boolean,
        val meta: Boolean,
    ) {
        fun matches(sym: Int, ctrl: Boolean, alt: Boolean, shift: Boolean, meta: Boolean): Boolean =
            this.sym == sym && this.ctrl == ctrl && this.alt == alt &&
                this.shift == shift && this.meta == meta

        companion object {
            fun of(key: Key): ActionKey? = key.sym.takeIf { it != 0 }?.let {
                val states = KeyStates.of(key.states)
                ActionKey(key.sym, states.ctrl, states.alt, states.shift, states.meta)
            }
        }
    }

    // The highlighted-candidate action shortcuts read from one engine's fcitx config.
    // selectCharFromPhrase is ordered: the N-th key picks the N-th character of the word.
    private class CandidateActionKeys(
        val addon: String,
        val forgetWord: List<ActionKey>,
        val selectCharFromPhrase: List<ActionKey>,
        val selectLastCharFromPhrase: ActionKey?,
    )

    // fcitx Pinyin defaults (ForgetWord=Control+7, ChooseCharFromPhrase=[, ChooseLastChar=]),
    // used until the active engine's own config has been read, and for engines that don't expose
    // these options. 0x37='7', 0x5b='[', 0x5d=']'.
    private val defaultCandidateActionKeys = CandidateActionKeys(
        addon = "",
        forgetWord = listOf(ActionKey(0x37, ctrl = true, alt = false, shift = false, meta = false)),
        selectCharFromPhrase = listOf(ActionKey(0x5b, ctrl = false, alt = false, shift = false, meta = false)),
        selectLastCharFromPhrase = ActionKey(0x5d, ctrl = false, alt = false, shift = false, meta = false),
    )

    @Volatile
    private var candidateActionKeys: CandidateActionKeys? = null
    @Volatile
    private var candidateActionKeysRequestedAddon: String? = null

    /**
     * Built-in engines (e.g. Pinyin) move only the UI highlight with the arrow keys / space swipe
     * and leave fcitx's candidate cursor on the first candidate, so a raw shortcut forwarded to the
     * engine would act on that first candidate rather than the highlighted one. This matches a
     * pressed [sym] + modifiers against the active engine's configured shortcuts and applies the
     * action to the highlighted candidate (by absolute index), reusing the long-press candidate
     * menu's paths; it returns true when the key was consumed:
     *   - the "Forget word" key forgets the highlighted word directly (the engine's native key is a
     *     two-step "pick which to forget" mode; acting on the highlight is the intent here).
     *   - the "Choose character from phrase" keys commit the N-th / last character of the
     *     highlighted word ("以词定字").
     *
     * Shortcuts are read from the active engine's fcitx config (so a remapped key is honored),
     * falling back to the Pinyin defaults. Rime keeps its candidate cursor in step with the
     * highlight (see [arrowHighlightSyncsEngineCursor]) and is left to flow through untouched.
     * Shared by the physical keyboard ([handleHighlightedCandidateActionKeyEvent]) and the virtual
     * keyboard (popup "[" / "]"). Must be called on the main thread (reads the UI highlight).
     */
    internal fun applyHighlightedCandidateActionKey(
        sym: Int,
        ctrl: Boolean = false,
        alt: Boolean = false,
        shift: Boolean = false,
        meta: Boolean = false,
    ): Boolean {
        val entry = fcitx.runImmediately {
            if (inputPanelCached.quickPhraseActive) null else inputMethodEntryCached
        } ?: return false
        if (entry.addon == "rime" || entry.icon == "fcitx-rime") return false
        // Prefetch this engine's configured shortcuts so a later action key matches the user's own
        // key bindings rather than only the defaults.
        if (candidateActionKeysRequestedAddon != entry.addon) refreshCandidateActionKeys(entry.addon)
        if (!hasVisibleCandidates()) return false
        val nativeIndex = highlightedNativeCandidateIndex() ?: return false
        val keys = candidateActionKeys?.takeIf { it.addon == entry.addon } ?: defaultCandidateActionKeys

        // Forget the highlighted word.
        if (keys.forgetWord.any { it.matches(sym, ctrl, alt, shift, meta) }) {
            forgetHighlightedCandidate(nativeIndex)
            return true
        }
        // 以词定字: commit the N-th / last character of the highlighted word. Match the key first
        // (cheap) and bail before reading the candidate text, so unrelated keystrokes — this runs on
        // every virtual-keyboard key — cost nothing.
        val selectLast = keys.selectLastCharFromPhrase?.matches(sym, ctrl, alt, shift, meta) == true
        val selectNth = if (selectLast) -1 else keys.selectCharFromPhrase.indexOfFirst {
            it.matches(sym, ctrl, alt, shift, meta)
        }
        if (!selectLast && selectNth < 0) return false
        // Only genuine multi-character words qualify; single-char / punctuation / symbol candidates
        // fall through to the engine.
        val chars = highlightedCandidateText()
            ?.takeIf { it.candidateEdgeCharacters() != null }
            ?.candidateCharacters()
            ?: return false
        val charIndex = if (selectLast) chars.lastIndex else selectNth
        if (charIndex !in chars.indices) return false
        commitHighlightedCandidateCharacter(chars[charIndex])
        return true
    }

    /**
     * Physical-keyboard entry point: a key-down whose key matches an engine action shortcut is
     * applied to the highlighted candidate, and its key-up / auto-repeat are swallowed so the raw
     * key never reaches the engine.
     */
    private fun handleHighlightedCandidateActionKeyEvent(event: KeyEvent): Boolean {
        val key = event.deviceId to event.keyCode
        if (key in highlightedCandidateActionKeys) {
            if (event.action == KeyEvent.ACTION_UP) highlightedCandidateActionKeys.remove(key)
            return true
        }
        if (inputDeviceManager.isVirtualKeyboard) return false
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val sym = KeySym.fromKeyEvent(event)?.sym ?: return false
        if (!applyHighlightedCandidateActionKey(
                sym,
                ctrl = event.isCtrlPressed,
                alt = event.isAltPressed,
                shift = event.isShiftPressed,
                meta = event.isMetaPressed,
            )
        ) {
            return false
        }
        highlightedCandidateActionKeys.add(key)
        return true
    }

    /** Trigger the engine's forget/reset-frequency action on the candidate at [nativeIndex]. */
    private fun forgetHighlightedCandidate(nativeIndex: Int) {
        val isOnFirstPage = inputView?.wasCandidateOnFirstPage(nativeIndex)
        postFcitxJob {
            val action = getCandidateActions(nativeIndex).firstOrNull {
                !it.isSeparator && it.text.isCandidateFrequencyResetActionText()
            } ?: return@postFcitxJob
            triggerCandidateAction(nativeIndex, action.id, isOnFirstPage)
        }
    }

    /** Reset the composition, then commit a single character picked from the highlighted word. */
    private fun commitHighlightedCandidateCharacter(character: String) {
        postFcitxJob {
            reset()
            withContext(Dispatchers.Main.immediate) {
                commitText(character)
            }
        }
    }

    /** Read the given engine addon's config and cache the highlighted-candidate action shortcuts. */
    private fun refreshCandidateActionKeys(addon: String) {
        candidateActionKeysRequestedAddon = addon
        postFcitxJob {
            val config = runCatching { getAddonConfig(addon) }.getOrElse {
                // Allow a later retry; the defaults keep the feature working meanwhile.
                if (candidateActionKeysRequestedAddon == addon) candidateActionKeysRequestedAddon = null
                return@postFcitxJob
            }
            val forgetWord = config.findActionKeys("ForgetWord")
            val selectCharFromPhrase = config.findActionKeys("ChooseCharFromPhrase")
            val selectLastCharFromPhrase = config.findActionKeys("ChooseLastCharFromPhrase").firstOrNull()
            // Null means "this engine doesn't expose these options" — the handler then uses the
            // Pinyin defaults, so a config-read quirk can't silently disable the feature.
            candidateActionKeys = if (
                forgetWord.isEmpty() && selectCharFromPhrase.isEmpty() && selectLastCharFromPhrase == null
            ) {
                null
            } else {
                CandidateActionKeys(addon, forgetWord, selectCharFromPhrase, selectLastCharFromPhrase)
            }
        }
    }

    // Depth-first search for a named Key / KeyList option anywhere in the config tree, parsing its
    // value(s) into matchable shortcuts. Returns empty when the option is absent or unbound.
    private fun RawConfig.findActionKeys(name: String): List<ActionKey> {
        findByName(name)?.let { node ->
            val values = node.subItems?.takeIf { it.isNotEmpty() }?.map { it.value }
                ?: listOf(node.value)
            return values.filter { it.isNotEmpty() }.mapNotNull { ActionKey.of(Key.parse(it)) }
        }
        subItems?.forEach { child ->
            child.findActionKeys(name).let { if (it.isNotEmpty()) return it }
        }
        return emptyList()
    }

    private fun hasPreeditCached(): Boolean = fcitx.runImmediately {
        clientPreeditCached.isNotEmpty() || inputPanelCached.preedit.isNotEmpty()
    }

    internal val hardwarePredictionSession = HardwarePredictionSession()
    private val selectedHardwarePredictionKeys = mutableSetOf<Pair<Int, Int>>()
    // Accessed only by the sequential fcitx job queue, including the matching key-up.
    private val dismissedHardwarePredictionKeys = mutableSetOf<Pair<Int, Int>>()

    internal fun shouldSuppressHardwarePredictionCandidates(): Boolean =
        hardwarePredictionSession.blocksCandidates(hasPreeditCached())

    private fun onPredictionTextCommitted(text: String) {
        if (hardwarePredictionSession.onTextCommitted(text)) {
            inputView?.resumeHardwarePredictionAfterCommit()
        }
    }

    /**
     * Hardware-key shortcuts over visible prediction items while a physical keyboard drives the
     * session: a digit key commits the candidate bar item carrying the matching index
     * label, and space commits the highlighted item regardless of the prediction
     * space behavior setting (which keeps governing the virtual keyboard).
     */
    private fun handleHardwarePredictionKeyEvent(event: KeyEvent): Boolean {
        val key = event.deviceId to event.keyCode
        if (key in selectedHardwarePredictionKeys) {
            if (event.action == KeyEvent.ACTION_UP) selectedHardwarePredictionKeys.remove(key)
            return true
        }
        if (inputDeviceManager.isVirtualKeyboard) return false
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (
            event.isShiftPressed ||
            event.isAltPressed ||
            event.isCtrlPressed ||
            event.isMetaPressed
        ) {
            return false
        }
        val hasPreedit = hasPreeditCached()
        if (hardwarePredictionSession.blocksCandidates(hasPreedit)) return false
        val selected = if (event.keyCode == KeyEvent.KEYCODE_SPACE) {
            if (
                !shouldHardwareSpaceCommitPrediction(
                    hasFloatingCandidates = candidatesView?.hasVisiblePredictionCandidate() == true,
                    hasCandidateBarItems = inputView?.hasDisplayedCandidates() == true,
                    hasAiPredictionCandidatesVisible = inputView?.hasVisibleAiSuggestions() == true,
                )
            ) {
                return false
            }
            if (hasPreedit) {
                // Arrow navigation changes the UI highlight independently of the engine.
                // Normal candidates need select(), since selectPrediction() rejects preedit.
                when {
                    candidatesView?.hasVisiblePredictionCandidate() == true ->
                        candidatesView?.selectActiveCandidate() == true
                    inputView?.hasDisplayedCandidates() == true ->
                        inputView?.selectHorizontalCandidateHighlight() == true
                    else -> false
                }
            } else {
                // Prefer the highlighted native/AI candidate, then a visible AI panel item.
                candidatesView?.selectVisiblePredictionCandidate() == true ||
                    inputView?.selectVisiblePredictionCandidate() == true ||
                    inputView?.commitPrimaryAiSuggestion() == true
            }
        } else {
            val digit = resolveHardwarePredictionDigit(event.keyCode) ?: return false
            if (hasPreedit) {
                inputDeviceManager.isPhysicalCandidateBarMode &&
                    inputView?.hasVisiblePredictionCandidate(digit) == true &&
                    inputView?.selectHorizontalCandidateByDigit(digit) == true
            } else {
                candidatesView?.selectVisiblePredictionCandidate(digit) == true ||
                    (inputDeviceManager.isPhysicalCandidateBarMode &&
                        inputView?.selectVisiblePredictionCandidate(digit) == true)
            }
        }
        if (selected) selectedHardwarePredictionKeys.add(key)
        return selected
    }

    private fun refreshViewsForFontChange() {
        val theme = ThemeManager.activeTheme
        inputView?.let {
            replaceInputView(theme)
        }
        candidatesView?.let {
            replaceCandidateView(theme)
        }
    }

    private fun replaceInputViews(theme: Theme) {
        window.window?.let {
            navbarMgr.evaluate(it, inputDeviceManager.isVirtualKeyboard)
        }
        replaceInputView(theme)
        replaceCandidateView(theme)
    }

    /**
     * Theme-driven InputView replacement should only happen when IME window is stable.
     * Applying it too early (eg. during config/input lifecycle transitions) may race with
     * framework initViews/reset flow and leave virtual keyboard in a bad state.
     */
    private fun canApplyPendingThemeNow(): Boolean {
        if (!this::contentView.isInitialized) return false
        if (isInInputLifecycleCriticalPhase) return false
        if (currentInputBinding == null) return false
        if (!isInputViewShown) return false
        return window.window?.decorView?.isAttachedToWindow == true
    }

    private fun applyPendingThemeIfPossible() {
        if (!canApplyPendingThemeNow()) return
        contentView.post {
            if (!canApplyPendingThemeNow()) return@post
            val theme = pendingThemeUpdate ?: return@post
            pendingThemeUpdate = null
            replaceInputViews(theme)
            inputView?.syncImeFromCache()
        }
    }

    @Keep
    private val recreateInputViewListener = ManagedPreference.OnChangeListener<Any> { _, _ ->
        replaceInputView(ThemeManager.activeTheme)
    }

    @Keep
    private val recreateCandidatesViewListener = ManagedPreferenceProvider.OnChangeListener {
        replaceCandidateView(ThemeManager.activeTheme)
    }

    /**
     * Theme change listener that delays InputView replacement during critical lifecycle phases.
     */
    @Keep
    private val onThemeChangeListener = ThemeManager.OnThemeChangeListener { theme ->
        if (!this::contentView.isInitialized) return@OnThemeChangeListener
        pendingThemeUpdate = theme
        applyPendingThemeIfPossible()
    }

    /**
     * Post a fcitx operation to [jobs] to be executed
     *
     * Unlike `fcitx.runOnReady` or `fcitx.launchOnReady` where
     * subsequent operations can start if the prior operation is not finished (suspended),
     * [postFcitxJob] ensures that operations are executed sequentially.
     */
    fun postFcitxJob(block: suspend FcitxAPI.() -> Unit): Job {
        val job = fcitx.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            runCatching {
                fcitx.runOnReady(block)
            }.onFailure { error ->
                if (error is IllegalStateException && error.message?.contains("is disconnected") == true) {
                    Timber.i("Skip fcitx job after service disconnect: ${error.message}")
                } else {
                    throw error
                }
            }
        }
        jobs.trySend(job)
        return job
    }

    private suspend fun FcitxAPI.applyCandidatePagingModeIfNeeded(mode: Int) {
        if (appliedCandidatePagingMode == mode) return
        setCandidatePagingMode(mode)
        appliedCandidatePagingMode = mode
    }

    private fun resetCandidatePagingModeCache() {
        pendingCandidatePagingMode = null
        appliedCandidatePagingMode = null
    }

    private fun requestCandidatePagingMode(mode: Int) {
        pendingCandidatePagingMode = mode
        if (candidatePagingModeJob?.isActive == true) return
        val job = postFcitxJob {
            while (true) {
                val nextMode = pendingCandidatePagingMode ?: break
                pendingCandidatePagingMode = null
                applyCandidatePagingModeIfNeeded(nextMode)
            }
        }
        candidatePagingModeJob = job
        job.invokeOnCompletion {
            if (candidatePagingModeJob === job) {
                candidatePagingModeJob = null
            }
            pendingCandidatePagingMode?.let { nextMode ->
                requestCandidatePagingMode(nextMode)
            }
        }
    }

    private fun postFcitxBindingJob(
        expectedGeneration: Int,
        block: suspend FcitxAPI.() -> Unit
    ): Job = postFcitxJob {
        if (expectedGeneration != inputBindingGeneration) return@postFcitxJob
        block()
    }

    private fun postFcitxSessionJob(
        expectedGeneration: Int,
        block: suspend FcitxAPI.() -> Unit
    ): Job = postFcitxJob {
        if (expectedGeneration != inputSessionGeneration) return@postFcitxJob
        block()
    }

    override fun onCreate() {
        fcitx = FcitxDaemon.connect(javaClass.name)
        lifecycleScope.launch {
            jobs.consumeEach { it.join() }
        }
        lifecycleScope.launch {
            fcitx.runImmediately { eventFlow }.collect {
                handleFcitxEvent(it)
            }
        }
        pkgNameCache = PackageNameCache(this)
        recreateInputViewPrefs.forEach {
            it.registerOnChangeListener(recreateInputViewListener)
        }
        prefs.candidates.registerOnChangeListener(recreateCandidatesViewListener)
        // Register listener for floating mode changes to reset state when switching away from "Always" mode
        prefs.candidates.mode.registerOnChangeListener(onFloatingModeChangeListener)
        ThemeManager.addOnChangedListener(onThemeChangeListener)
        val voiceIntentFilter = IntentFilter().apply {
            addAction(BuildConfig.APPLICATION_ID + VoiceInputIpc.COMMIT_ACTION_SUFFIX)
            addAction(BuildConfig.APPLICATION_ID + VoiceInputIpc.PARTIAL_ACTION_SUFFIX)
        }
        ContextCompat.registerReceiver(
            this, voiceInputCommitReceiver, voiceIntentFilter,
            BuildConfig.APPLICATION_ID + ".permission.PLUGIN", null,
            ContextCompat.RECEIVER_EXPORTED
        )
        ContextCompat.registerReceiver(
            this,
            appLanguageChangedReceiver,
            IntentFilter(org.fxboomk.fcitx5.android.utils.AppLanguage.ACTION_LANGUAGE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            postFcitxJob {
                SubtypeManager.syncWith(enabledIme())
            }
        }
        super.onCreate()
        decorView = window.window!!.decorView
        contentView = decorView.findViewById(android.R.id.content)
        lastKnownConfig = Configuration(resources.configuration)
    }

    private fun handleFcitxEvent(event: FcitxEvent<*>) {
        if (inputView?.handleClipboardSearchEvent(event) == true) {
            if (event is FcitxEvent.KeyEvent && !event.data.states.virtual) {
                cachedKeyEvents.remove(event.data.timestamp)
            }
            return
        }
        if (inputView?.handleEmojiSearchEvent(event) == true) {
            if (event is FcitxEvent.KeyEvent && !event.data.states.virtual) {
                cachedKeyEvents.remove(event.data.timestamp)
            }
            return
        }
        when (event) {
            is FcitxEvent.CandidateListEvent -> {
                if (event.data.candidates.isNotEmpty()) clearSuppressedNativePrediction()
            }
            is FcitxEvent.PagedCandidateEvent -> {
                if (event.data.candidates.isNotEmpty()) clearSuppressedNativePrediction()
            }
            is FcitxEvent.ReadyEvent -> {
                resetCandidatePagingModeCache()
            }
            is FcitxEvent.CommitStringEvent -> {
                commitCandidateText(event.data.text, event.data.cursor, event.data.fromComposition)
            }
            is FcitxEvent.KeyEvent -> event.data.let event@{
                if (it.states.virtual) {
                    // KeyEvent from virtual keyboard
                    when (it.sym.sym) {
                        FcitxKeyMapping.FcitxKey_BackSpace -> handleBackspaceKey()
                        FcitxKeyMapping.FcitxKey_Return -> handleReturnKey()
                        FcitxKeyMapping.FcitxKey_Left -> handleArrowKey(KeyEvent.KEYCODE_DPAD_LEFT)
                        FcitxKeyMapping.FcitxKey_Right -> handleArrowKey(KeyEvent.KEYCODE_DPAD_RIGHT)
                        FcitxKeyMapping.FcitxKey_Up -> handleArrowKey(KeyEvent.KEYCODE_DPAD_UP)
                        FcitxKeyMapping.FcitxKey_Down -> handleArrowKey(KeyEvent.KEYCODE_DPAD_DOWN)
                        else -> if (it.unicode > 0) {
                            commitText(Character.toString(it.unicode))
                        } else {
                            Timber.w("Unhandled Virtual KeyEvent: $it")
                        }
                    }
                } else {
                    // KeyEvent from physical keyboard (or input method engine forwardKey)
                    // use cached event if available
                    cachedKeyEvents.remove(it.timestamp)?.let { keyEvent ->
                        /**
                         * intercept the KeyEvent which would cause the default [android.text.method.QwertyKeyListener]
                         * to show a Gingerbread-style CharacterPickerDialog
                         */
                        if (keyEvent.unicodeChar == KeyCharacterMap.PICKER_DIALOG_INPUT.code) {
                            currentInputConnection?.sendKeyEvent(
                                KeyEvent(
                                    keyEvent.downTime, keyEvent.eventTime,
                                    keyEvent.action, keyEvent.keyCode,
                                    keyEvent.repeatCount, keyEvent.metaState, -1,
                                    keyEvent.scanCode, keyEvent.flags, keyEvent.source
                                )
                            )
                            return@event
                        }
                        val sent = currentInputConnection?.sendKeyEvent(keyEvent) == true
                        if (sent && keyEvent.action == KeyEvent.ACTION_DOWN &&
                            keyEvent.unicodeChar > 0 && !keyEvent.isCtrlPressed &&
                            !keyEvent.isAltPressed && !keyEvent.isMetaPressed
                        ) {
                            onPredictionTextCommitted(Character.toString(keyEvent.unicodeChar))
                        }
                        if (KeyEvent.isModifierKey(keyEvent.keyCode)) {
                            when (keyEvent.action) {
                                KeyEvent.ACTION_DOWN -> {
                                    // save current metaState when modifier key down
                                    lastMetaState = keyEvent.metaState
                                }
                                KeyEvent.ACTION_UP -> {
                                    // only clear metaState that would be missing when this modifier key up
                                    currentInputConnection?.clearMetaKeyStates(lastMetaState xor keyEvent.metaState)
                                    lastMetaState = keyEvent.metaState
                                }
                            }
                        }
                        return@event
                    }
                    // simulate key event
                    val keyCode = it.sym.keyCode
                    if (keyCode != KeyEvent.KEYCODE_UNKNOWN) {
                        // recognized keyCode
                        val eventTime = SystemClock.uptimeMillis()
                        if (it.up) {
                            sendUpKeyEvent(eventTime, keyCode, it.states.metaState)
                        } else {
                            sendDownKeyEvent(eventTime, keyCode, it.states.metaState)
                        }
                    } else {
                        // no matching keyCode, commit character once on key down
                        if (!it.up && it.unicode > 0) {
                            commitText(Character.toString(it.unicode))
                        } else {
                            Timber.w("Unhandled Fcitx KeyEvent: $it")
                        }
                    }
                }
            }
            is FcitxEvent.ClientPreeditEvent -> {
                updateComposingText(event.data)
            }
            is FcitxEvent.DeleteSurroundingEvent -> {
                val (before, after) = event.data
                handleDeleteSurrounding(before, after)
            }
            is FcitxEvent.IMChangeEvent -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val im = event.data.uniqueName
                    val subtype = SubtypeManager.subtypeOf(im) ?: return
                    skipNextSubtypeChange = im
                    // [^1]: notify system that input method subtype has changed
                    switchInputMethod(InputMethodUtil.componentName, subtype)
                }
                if (inputDeviceManager.evaluateOnInputMethodActivate()) {
                    showStatusIcon(StatusIconMapping.fromEntry(event.data))
                }
                // Update space key label in "Always" floating mode
                inputView?.updateSpaceLabelOnFloatingMode()
            }
            is FcitxEvent.SwitchInputMethodEvent -> {
                val (reason) = event.data
                if (reason != FcitxEvent.SwitchInputMethodEvent.Reason.CapabilityChanged &&
                    reason != FcitxEvent.SwitchInputMethodEvent.Reason.Other
                ) {
                    if (inputDeviceManager.evaluateOnInputMethodSwitch()) {
                        // show inputView for [CandidatesView] when input method switched by user
                        forceShowSelf()
                    }
                }
            }
            else -> {}
        }
    }

    private fun handleDeleteSurrounding(before: Int, after: Int) {
        clearCalculatorSuggestion()
        val ic = currentInputConnection ?: return
        if (before > 0) {
            selection.predictOffset(-before)
        }
        ic.deleteSurroundingTextInCodePoints(before, after)
        refreshInputViewSelectionAfterEdit()
    }

    private fun handleBackspaceKey() {
        handleBackspaceDirectly()
    }

    fun handleBackspaceDirectly() {
        if (jsAppInputConnection != null) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            return
        }
        clearCalculatorSuggestion()
        val ic = currentInputConnection ?: return
        // 自动补全成对符号：删除「左半边」时，若其右侧紧邻对应的「右半边」，一并删除。
        if (tryDeleteAutoClosedPair(ic)) {
            refreshInputViewSelectionAfterEdit()
            return
        }
        val editorInfo = currentInputEditorInfo
        val isTypeNull = editorInfo.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_NULL
        val lastSelection = selection.latest
        val hasSelection = lastSelection.isNotEmpty()
        if (hasSelection) {
            selection.predict(lastSelection.start)
        } else if (lastSelection.start > 0) {
            selection.predictOffset(-1)
        }
        // In practice nobody (apart from ourselves) would set `privateImeOptions` to our
        // `DeleteSurroundingFlag`, leading to a behavior of simulating backspace key pressing
        // in almost every EditText.
        if (editorInfo.privateImeOptions != DeleteSurroundingFlag || isTypeNull) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            refreshInputViewSelectionAfterEdit()
            return
        }
        if (!hasSelection) {
            if (lastSelection.start <= 0) {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                refreshInputViewSelectionAfterEdit()
                return
            }
            ic.deleteSurroundingTextInCodePoints(1, 0)
        } else {
            ic.commitText("", 0)
        }
        refreshInputViewSelectionAfterEdit()
    }

    /**
     * 「自动补全成对符号」：若开关开启、无选区且光标紧跟在一个「左半边」符号之后、其右侧
     * 又紧邻对应的「右半边」，则一次删掉这对符号并返回 true；其余情况返回 false，交回正常删除流程。
     */
    private fun tryDeleteAutoClosedPair(ic: InputConnection): Boolean {
        if (!prefs.keyboard.autoCloseBrackets.getValue()) return false
        if (composing.isNotEmpty()) return false
        return deleteAdjacentAutoClosedPair(ic)
    }

    /**
     * 条件满足（非 TYPE_NULL、无选区、光标前是「左半边」且其后紧邻对应「右半边」）时，
     * 一次删掉这对符号并返回 true；否则不改动并返回 false。软键盘与实体键盘退格共用。
     */
    private fun deleteAdjacentAutoClosedPair(ic: InputConnection): Boolean {
        val editorInfo = currentInputEditorInfo ?: return false
        // TYPE_NULL（如终端）不一定支持 deleteSurroundingText，交回按键删除路径处理。
        if (editorInfo.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_NULL) return false
        val sel = selection.latest
        if (sel.isNotEmpty() || sel.start <= 0) return false
        val before = ic.getTextBeforeCursor(1, 0) ?: return false
        val after = ic.getTextAfterCursor(1, 0) ?: return false
        if (before.isEmpty() || after.isEmpty()) return false
        if (!AutoCloseBracket.isPair(before[0], after[0])) return false
        selection.predictOffset(-1)
        ic.deleteSurroundingTextInCodePoints(1, 1)
        return true
    }

    /**
     * 实体键盘退格的「自动补全成对符号」删除：实体退格不走 [handleBackspaceDirectly]，而是经
     * [onKeyDown] -> [forwardKeyEvent] 直达编辑器。此处在转发前拦截：无编码/预编辑、光标夹在一对
     * 符号中间时，一并删除两半并消费该按键；其余情况返回 false 交回原转发流程。
     */
    private fun tryHardwareBackspaceAutoClosePair(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_DEL || event.action != KeyEvent.ACTION_DOWN) return false
        if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return false
        if (!prefs.keyboard.autoCloseBrackets.getValue()) return false
        if (composing.isNotEmpty() || hasPreeditCached()) return false
        val ic = currentInputConnection ?: return false
        if (!deleteAdjacentAutoClosedPair(ic)) return false
        refreshInputViewSelectionAfterEdit()
        return true
    }

    private fun handleReturnKey() {
        if (jsAppInputConnection != null) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            return
        }
        clearCalculatorSuggestion()
        val ic = currentInputConnection ?: run {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            return
        }
        val editorInfo = currentInputEditorInfo
        val inputType = editorInfo.inputType
        val imeOptions = editorInfo.imeOptions
        if (inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_NULL ||
            imeOptions.hasFlag(EditorInfo.IME_FLAG_NO_ENTER_ACTION)
        ) {
            sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            return
        }
        val actionId = editorInfo.actionId
        if (editorInfo.actionLabel?.isNotEmpty() == true && actionId != EditorInfo.IME_ACTION_UNSPECIFIED) {
            ic.performEditorAction(actionId)
            return
        }
        when (val action = imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_UNSPECIFIED,
            EditorInfo.IME_ACTION_NONE -> sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            else -> ic.performEditorAction(action)
        }
    }

    private fun handleArrowKey(keyCode: Int) {
        if (jsAppInputConnection != null) {
            sendDownUpKeyEvents(keyCode)
            return
        }
        if (handleVisibleCandidateArrowKey(keyCode)) return
        val ic = currentInputConnection ?: run {
            sendDownUpKeyEvents(keyCode)
            return
        }
        val editorInfo = currentInputEditorInfo
        val type = editorInfo.inputType and InputType.TYPE_MASK_CLASS
        val variation = editorInfo.inputType and InputType.TYPE_MASK_VARIATION
        if (type == InputType.TYPE_NULL ||
            // confirm URL suggestion in browser location bar
            type == InputType.TYPE_CLASS_TEXT && variation == InputType.TYPE_TEXT_VARIATION_URI
        ) {
            sendDownUpKeyEvents(keyCode)
            return
        }
        val (start, end) = currentInputSelection
        val offset = if (start == end) 1 else 0
        val target = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> start - offset
            KeyEvent.KEYCODE_DPAD_RIGHT -> end + offset
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                // For up/down, just send the key event to move by line
                sendDownUpKeyEvents(keyCode)
                return
            }
            else -> return
        }
        ic.setSelection(target, target)
    }

    /**
     * Calculator suggestion is '=' triggered: only a commit ending with '=' needs to
     * fetch text before cursor (a synchronous Binder call); any other commit simply
     * invalidates the previously shown suggestion without any IPC.
     */
    private fun afterCommitUpdateCalculatorSuggestion(text: String) {
        if (!text.trimEnd().endsWith('=')) {
            clearCalculatorSuggestion()
            return
        }
        // post to let the editor apply the committed text before fetching context
        contentView.post {
            refreshCalculatorSuggestion()
        }
    }

    /**
     * Compute the calculator suggestion from the text before the cursor and fan it out to
     * every candidate surface: the horizontal bar (via [InputView]) and the floating
     * [CandidatesView] used in "Floating window" mode. Only invoked after a commit ending
     * with '=', keeping the typing hot path free of synchronous getTextBeforeCursor Binder calls.
     */
    private fun refreshCalculatorSuggestion() {
        val textBeforeCursor = currentInputConnection
            ?.getTextBeforeCursor(CALCULATOR_CONTEXT_CHARS, 0)
            ?.toString()
        updateCalculatorSuggestion(textBeforeCursor?.let(CalculatorExpression::extractSuggestion))
    }

    private fun clearCalculatorSuggestion() {
        updateCalculatorSuggestion(null)
    }

    private fun updateCalculatorSuggestion(suggestion: String?) {
        inputView?.updateCalculatorSuggestion(suggestion)
        candidatesView?.updateCalculatorSuggestion(suggestion)
    }

    /**
     * 「自动补全成对符号」：当本次提交的 [text] 恰好是一个「左半边」符号、且处于可补全的场景
     * （开关开启、光标在提交文本末尾、无选区）时，返回应补全的「右半边」，
     * 否则返回 null（走原有提交流程，行为完全不变）。
     *
     * 光标在末尾既可能是 -1（普通 commitString），也可能是显式 cursor == text.length
     * （Fcitx 通过 CommitStringWithCursor 上屏标点时的常见情况，如双拼长按符号气泡）。
     *
     * 提交时 `composing` 可能仍然非空：Fcitx 内置拼音 / 双拼的标点候选（如 `[` 弹出的
     * 「【」「「」列表）是先提交、后清空预编辑，本函数看到的预编辑还是旧的，但该提交会替换
     * 这段预编辑（与下方主提交流程的处理一致），光标最终仍紧跟在 [text] 之后。因此这里不再
     * 因 `composing` 非空而拒绝补全；否则用数字键选择「非首个」标点候选时不会补全。
     */
    private fun autoClosePairCloserFor(text: String, cursor: Int): String? {
        val enabled = prefs.keyboard.autoCloseBrackets.getValue()
        val selectionNow = selection.latest
        return if (!enabled || selectionNow.isNotEmpty()) {
            null
        } else {
            AutoCloseBracket.closerForCommit(text, cursor)
        }
    }

    fun commitText(text: String, cursor: Int = -1) {
        jsAppInputConnection?.let {
            it.commitText(text, 1)
            return
        }
        val ic = currentInputConnection ?: return
        if (keepPendingAiCommitUndoForNextCommit) {
            keepPendingAiCommitUndoForNextCommit = false
        } else {
            pendingAiCommitUndoSnapshot = null
        }
        // when composing text equals commit content, finish composing text as-is
        if (composing.isNotEmpty() && composingText.toString() == text) {
            val c = if (cursor == -1) text.length else cursor
            val target = composing.start + c
            // The preedit is already exactly `text`, so finishing composing leaves the caret
            // right after it. Treat it like an end-of-text commit for auto-close: this happens
            // when a punctuation candidate equals the preedit (e.g. the first punc candidate).
            val autoPairCloser = if (
                prefs.keyboard.autoCloseBrackets.getValue() && selection.latest.isEmpty()
            ) {
                AutoCloseBracket.closerForCommit(text, cursor)
            } else {
                null
            }
            resetComposingState()
            if (autoPairCloser != null) {
                // Replace the preedit with text + closer in one commit, like the normal branch.
                // `target` was computed before resetComposingState(), which zeroes `composing`.
                val caret = target
                selection.predict(caret)
                ic.withBatchEdit {
                    ic.commitText(text + autoPairCloser, 1)
                    ic.setSelection(caret, caret)
                }
            } else {
                ic.withBatchEdit {
                    if (selection.current.start != target) {
                        selection.predict(target)
                        ic.setSelection(target, target)
                    }
                    ic.finishComposingText()
                }
            }
            refreshInputViewSelectionAfterEdit()
            onPredictionTextCommitted(text)
            afterCommitUpdateCalculatorSuggestion(text)
            return
        }
        // committed text should replace composing (if any), replace selected range (if any),
        // or simply prepend before cursor
        val autoPairCloser = autoClosePairCloserFor(text, cursor)
        val start = if (composing.isEmpty()) selection.latest.start else composing.start
        val replaceWebPreview = isClipboardPreview && '\n' in text && currentInputEditorInfo.isWebTextEditor()
        resetComposingState()
        if (autoPairCloser != null) {
            // 自动补全成对符号：提交「左半边」时补全「右半边」，并把光标停在二者中间。
            val caret = start + text.length
            selection.predict(caret)
            ic.withBatchEdit {
                commitText(text + autoPairCloser, 1)
                setSelection(caret, caret)
            }
            refreshInputViewSelectionAfterEdit()
            onPredictionTextCommitted(text)
            afterCommitUpdateCalculatorSuggestion(text)
            return
        }
        if (cursor == -1) {
            selection.predict(start + text.length)
            if (replaceWebPreview) ic.commitWebClipboardText(text) else ic.commitText(text, 1)
        } else {
            val target = start + cursor
            selection.predict(target)
            ic.withBatchEdit {
                commitText(text, 1)
                setSelection(target, target)
            }
        }
        refreshInputViewSelectionAfterEdit()
        onPredictionTextCommitted(text)
        afterCommitUpdateCalculatorSuggestion(text)
    }

    private fun refreshInputViewSelectionAfterEdit() {
        contentView.post {
            val latest = selection.latest
            inputView?.updateSelection(latest.start, latest.end)
        }
    }

    private fun clearSuppressedNativePrediction() {
        if (!shouldSuppressHardwarePredictionCandidates()) return
        postFcitxJob {
            // A commit or fresh composition may have arrived while this job was queued.
            if (shouldSuppressHardwarePredictionCandidates() && !isEmpty()) reset()
        }
    }

    private fun commitCandidateText(text: String, cursor: Int, fromComposition: Boolean) {
        val insertSpace = fromComposition &&
            prefs.keyboard.insertSpaceBetweenChineseAndEnglish.getValue()
        val commit = if (insertSpace) {
            ChineseEnglishSpacing.pad(text, cursor, codePointBeforeCommit())
        } else {
            ChineseEnglishSpacing.PaddedCommit(text, cursor)
        }
        commitText(commit.text, commit.cursor)
        CountryFlagHistory.shared.remember(text)
    }

    /**
     * Code point right before the position the next commit lands at.
     *
     * The composing text is already in the editor, so the characters just before
     * the cursor can be the preedit itself (always so when Return commits it);
     * those get skipped to reach the text the commit actually follows.
     */
    private fun codePointBeforeCommit(): Int? {
        val ic = currentInputConnection ?: return null
        val composingBeforeCursor = if (composing.isEmpty()) {
            0
        } else {
            (selection.latest.start - composing.start).coerceAtLeast(0)
        }
        val before = ic.getTextBeforeCursor(composingBeforeCursor + 2, 0)?.toString() ?: return null
        if (before.length <= composingBeforeCursor) return null
        return before.dropLast(composingBeforeCursor).codePointBeforeOrNull()
    }

    private fun String.codePointBeforeOrNull(): Int? =
        if (isEmpty()) null else codePointBefore(length)

    private fun EditorInfo.isWebTextEditor() =
        inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
            inputType and InputType.TYPE_MASK_VARIATION == InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT

    private fun InputConnection.commitWebClipboardText(text: String) = withBatchEdit {
        // Replacing a live WebView composition with LF can leave both copies behind.
        setComposingText("", 1)
        val info = currentInputEditorInfo
        if (info.inputType.hasFlag(InputType.TYPE_TEXT_FLAG_MULTI_LINE) &&
            info.imeOptions and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_NONE
        ) {
            // ColorOS Notes adds a paragraph before the remaining text if LF shares a write
            // with other characters. Only write LF alone where Enter has no editor action.
            text.lineSequence().forEachIndexed { index, line ->
                if (index > 0) commitText("\n", 1)
                if (line.isNotEmpty()) commitText(line, 1)
            }
        } else {
            commitText(text, 1)
        }
    }

    fun commitClipboardEntry(text: String): Boolean {
        return commitUriContent(text) || run {
            commitText(text)
            false
        }
    }

    fun pasteOrOpenClipboardContent(text: String): Boolean {
        val staged = ClipboardUriStore.stageForCommit(this, text) ?: return false
        if (commitUriContent(staged)) return true
        return shareClipboardContent(staged)
    }

    fun shareClipboardContent(text: String): Boolean {
        val staged = ClipboardUriStore.stageForCommit(this, text) ?: return false
        return shareClipboardContent(staged)
    }

    private fun shareClipboardContent(staged: ClipboardSharedContent): Boolean {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = staged.mimeType
            putExtra(Intent.EXTRA_STREAM, staged.uri)
            clipData = ClipData.newUri(contentResolver, "clipboard", staged.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, null).apply {
            clipData = sendIntent.clipData
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching {
            startActivity(chooser)
            true
        }.onFailure {
            Timber.w(it, "Unable to share clipboard content: %s", staged.uri)
        }.getOrDefault(false)
    }

    fun recordAiInsertionUndoSnapshot(
        insertedText: String,
        replacedText: String,
        selectionStart: Int = currentInputSelection.start,
        selectionEnd: Int = currentInputSelection.end,
    ) {
        pendingAiCommitUndoSnapshot = AiCommitUndoSnapshot.Insertion(
            insertedText = insertedText,
            replacedText = replacedText,
            selectionStart = selectionStart,
            selectionEnd = selectionEnd,
        )
        keepPendingAiCommitUndoForNextCommit = true
    }

    fun recordAiRewriteUndoSnapshot(
        beforeCursor: String,
        afterCursor: String,
        selectionStart: Int = currentInputSelection.start,
        selectionEnd: Int = currentInputSelection.end,
    ) {
        pendingAiCommitUndoSnapshot = AiCommitUndoSnapshot.FullTextRewrite(
            beforeCursor = beforeCursor,
            afterCursor = afterCursor,
            selectionStart = selectionStart,
            selectionEnd = selectionEnd,
        )
        keepPendingAiCommitUndoForNextCommit = true
    }

    fun undoLastAiCommit(): Boolean {
        val snapshot = pendingAiCommitUndoSnapshot ?: return false
        val ic = currentInputConnection ?: return false
        resetComposingState()
        pendingAiCommitUndoSnapshot = null
        keepPendingAiCommitUndoForNextCommit = false
        val insertionRestore = if (snapshot is AiCommitUndoSnapshot.Insertion) {
            val currentText = ic.getTextBeforeCursor(20_000, 0)?.toString().orEmpty() +
                ic.getTextAfterCursor(20_000, 0)?.toString().orEmpty()
            if (!canApplyAiInsertionUndo(currentText, snapshot.insertedText, snapshot.selectionStart)) {
                return false
            }
            applyAiInsertionUndo(
                currentText = currentText,
                insertedText = snapshot.insertedText,
                replacedText = snapshot.replacedText,
                selectionStart = snapshot.selectionStart,
            )
        } else {
            null
        }
        ic.withBatchEdit {
            finishComposingText()
            when (snapshot) {
                is AiCommitUndoSnapshot.Insertion -> {
                    performContextMenuAction(android.R.id.selectAll)
                    commitText(insertionRestore.orEmpty(), 1)
                    setSelection(snapshot.selectionStart, snapshot.selectionEnd)
                }
                is AiCommitUndoSnapshot.FullTextRewrite -> {
                    performContextMenuAction(android.R.id.selectAll)
                    commitText(snapshot.beforeCursor + snapshot.afterCursor, 1)
                    setSelection(snapshot.selectionStart, snapshot.selectionEnd)
                }
            }
        }
        when (snapshot) {
            is AiCommitUndoSnapshot.Insertion ->
                selection.predict(snapshot.selectionStart, snapshot.selectionEnd)
            is AiCommitUndoSnapshot.FullTextRewrite ->
                selection.predict(snapshot.selectionStart, snapshot.selectionEnd)
        }
        return true
    }

    private fun commitUriContent(text: String): Boolean {
        val staged = ClipboardUriStore.stageForCommit(this, text) ?: return false
        return commitUriContent(staged)
    }

    private fun commitUriContent(staged: ClipboardSharedContent): Boolean {
        val editorInfo = currentInputEditorInfo ?: return false
        val inputConnection = currentInputConnection ?: return false
        val packageName = editorInfo.packageName
        if (!packageName.isNullOrEmpty()) {
            grantUriPermission(packageName, staged.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val description = ClipDescription(staged.uri.lastPathSegment ?: "clipboard", arrayOf(staged.mimeType))
        return InputConnectionCompat.commitContent(
            inputConnection,
            editorInfo,
            InputContentInfoCompat(staged.uri, description, null),
            InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
            null
        )
    }

    private fun sendDownKeyEvent(eventTime: Long, keyEventCode: Int, metaState: Int = 0) {
        val ic = currentInputConnection ?: return
        val scanCode = getCachedScancode(keyEventCode)
        ic.sendKeyEvent(
            KeyEvent(
                eventTime,
                eventTime,
                KeyEvent.ACTION_DOWN,
                keyEventCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                scanCode,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
            )
        )
    }

    private fun sendUpKeyEvent(eventTime: Long, keyEventCode: Int, metaState: Int = 0) {
        val ic = currentInputConnection ?: return
        val scanCode = getCachedScancode(keyEventCode)
        ic.sendKeyEvent(
            KeyEvent(
                eventTime,
                SystemClock.uptimeMillis(),
                KeyEvent.ACTION_UP,
                keyEventCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                scanCode,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
            )
        )
    }

    private fun getCachedScancode(keyCode: Int): Int {
        val uncached = Int.MIN_VALUE
        val cached = cachedScancodes.get(keyCode, uncached)
        if (cached != uncached) return cached
        return ScancodeMapping.keyCodeToScancode(keyCode).also {
            cachedScancodes.put(keyCode, it)
        }
    }

    fun deleteSelection() {
        if (jsAppInputConnection != null) {
            (jsAppInputConnection as? JsAppInputConnection)?.deleteSelection()
            return
        }
        val lastSelection = selection.latest
        if (lastSelection.isEmpty()) return
        clearCalculatorSuggestion()
        selection.predict(lastSelection.start)
        currentInputConnection?.commitText("", 1)
        refreshInputViewSelectionAfterEdit()
    }

    fun sendCombinationKeyEvents(
        keyEventCode: Int,
        alt: Boolean = false,
        ctrl: Boolean = false,
        shift: Boolean = false
    ) {
        if (!alt && !ctrl && !shift && handleVisibleCandidateArrowKey(keyEventCode)) return
        val eventTime = SystemClock.uptimeMillis()
        dispatchCombinationKeys(
            keyEventCode, alt, ctrl, shift,
            down = { code, state -> sendDownKeyEvent(eventTime, code, state) },
            up = { code, state -> sendUpKeyEvent(eventTime, code, state) },
        )
    }

    /** Move the editor directly, even if predictions arrive while the touchpad is open. */
    fun sendGestureEditingDirection(keyEventCode: Int, selecting: Boolean) {
        val eventTime = SystemClock.uptimeMillis()
        val metaState = if (selecting) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
        if (selecting) sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_SHIFT_LEFT)
        sendDownKeyEvent(eventTime, keyEventCode, metaState)
        sendUpKeyEvent(eventTime, keyEventCode, metaState)
        if (selecting) sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_SHIFT_LEFT)
    }

    fun applySelectionOffset(offsetStart: Int, offsetEnd: Int = 0) {
        if (jsAppInputConnection != null) {
            (jsAppInputConnection as? JsAppInputConnection)?.offsetSelection(offsetStart, offsetEnd)
            return
        }
        val lastSelection = selection.latest
        currentInputConnection?.also {
            val start = max(lastSelection.start + offsetStart, 0)
            val end = max(lastSelection.end + offsetEnd, 0)
            if (start > end) return
            selection.predict(start, end)
            it.setSelection(start, end)
        }
    }

    fun cancelSelection() {
        if (jsAppInputConnection != null) {
            (jsAppInputConnection as? JsAppInputConnection)?.cancelSelection()
            return
        }
        val lastSelection = selection.latest
        if (lastSelection.isEmpty()) return
        val end = lastSelection.end
        selection.predict(end)
        currentInputConnection?.setSelection(end, end)
    }

    // Resources can update their Configuration before this service receives the callback.
    private lateinit var lastKnownConfig: Configuration

    override fun onConfigurationChanged(newConfig: Configuration) {
        localizedBaseContext = org.fxboomk.fcitx5.android.utils.AppLanguage.wrap(
            originalBaseContext,
            newConfig
        )
        // The window context can report changes before onCreate initializes the IME.
        if (!::lastKnownConfig.isInitialized) return
        /**
         * skip keyboard|keyboardHidden changes, because we have [inputDeviceManager]
         * skip uiMode (system light/dark mode) changes, because we have [onThemeChangeListener]
         * to replace InputView(s) when needed
         * [android.inputmethodservice.InputMethodService.onConfigurationChanged] would call
         * resetStateForNewConfiguration() which calls initViews() causes InputView(s) to be replaced again
         * https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r36/core/java/android/inputmethodservice/InputMethodService.java#1984
         */
        val f = ActivityInfo.CONFIG_KEYBOARD or
                ActivityInfo.CONFIG_KEYBOARD_HIDDEN or
                ActivityInfo.CONFIG_UI_MODE
        val diff = lastKnownConfig.diff(newConfig)
        Timber.d("onConfigurationChanged diff=$diff")
        val hasMeaningfulDiff = diff and f != diff
        if (hasMeaningfulDiff) {
            keyboardLayoutState.onConfigurationChanged(currentInputEditorInfo?.let {
                EditorSessionTracker.Editor(it.packageName, it.fieldId, it.inputType, it.imeOptions)
            })
            postFcitxJob { reset() }
        } else {
            Timber.d("onConfigurationChanged: skip reset for keyboard/uiMode-only diff=$diff")
        }
        /**
         * perform `super.onConfigurationChanged` only when `newConfig` diff fall outside "skipped" flags
         * we have to calculate the mask ourselves because nobody knows how `handledConfigChanges` works
         * https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r36/core/java/android/inputmethodservice/InputMethodService.java#1876
         */
        if (hasMeaningfulDiff) {
            super.onConfigurationChanged(newConfig)
        }
        lastKnownConfig = Configuration(newConfig)
    }

    override fun onWindowShown() {
        super.onWindowShown()
        highlightColor =
            styledColorOrDefault(android.R.attr.colorAccent, DefaultHighlightColor).alpha(0.4f)
        InputFeedbacks.syncSystemPrefs()
        applyPendingThemeIfPossible()
    }

    override fun onCreateInputView(): View? {
        replaceInputViews(ThemeManager.activeTheme)
        // We will call `setInputView` by ourselves. This is fine.
        return null
    }

    override fun setInputView(view: View) {
        super.setInputView(view)
        // input method layout has not changed in 11 years:
        // https://android.googlesource.com/platform/frameworks/base/+/ae3349e1c34f7aceddc526cd11d9ac44951e97b6/core/res/res/layout/input_method.xml
        // expand inputArea to fullscreen
        contentView.findViewById<FrameLayout>(android.R.id.inputArea)
            .updateLayoutParams<ViewGroup.LayoutParams> {
                height = ViewGroup.LayoutParams.MATCH_PARENT
            }
        /**
         * expand InputView to fullscreen, since [android.inputmethodservice.InputMethodService.setInputView]
         * would set InputView's height to [ViewGroup.LayoutParams.WRAP_CONTENT]
         */
        view.updateLayoutParams<ViewGroup.LayoutParams> {
            height = ViewGroup.LayoutParams.MATCH_PARENT
        }
    }

    override fun onConfigureWindow(win: Window, isFullscreen: Boolean, isCandidatesOnly: Boolean) {
        win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private var inputViewLocation = intArrayOf(0, 0)

    override fun onEvaluateFullscreenMode(): Boolean {
        // Always return false to prevent "Extract View" mode which hides the app.
        // We handle full screen window size manually via onConfigureWindow.
        return false
    }

    override fun onComputeInsets(outInsets: Insets) {
        val inputView = this.inputView
        if (inputView?.isFloating == true && !inputView.isPhysicalCandidateBarMode) {
            // Floating mode: allow app to be full screen (insets.contentTopInsets = screen height)
            // But we need to handle touches.
             outInsets.contentTopInsets = inputView.height
             outInsets.visibleTopInsets = inputView.height

             outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
             inputView.getFloatingKeyboardRegion(outInsets.touchableRegion)
             return
        }

        if (inputView?.isPhysicalCandidateBarMode == true) {
            val top = inputView.getDockedContentTop()

            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
            inputView.getDockedKeyboardRegion(outInsets.touchableRegion)

            if (top > 0) {
                outInsets.contentTopInsets = top
                outInsets.visibleTopInsets = top
            } else {
                val h = decorView.height
                outInsets.contentTopInsets = h
                outInsets.visibleTopInsets = h
            }
            return
        }

        if (inputDeviceManager.isVirtualKeyboard) {
            val top = inputView?.getDockedContentTop() ?: 0

            // In fixed mode, use TOUCHABLE_INSETS_REGION to explicitly define touchable area
            // to avoid any ambiguity about full screen blocking.
            outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
            inputView?.getDockedKeyboardRegion(outInsets.touchableRegion)

            // Also set contentTopInsets to where the keyboard starts
            if (top > 0) {
                outInsets.contentTopInsets = top
                 outInsets.visibleTopInsets = top
            } else {
                 // Fallback
                 val h = decorView.height
                 outInsets.contentTopInsets = h
                 outInsets.visibleTopInsets = h
            }
        } else {
            val n = decorView.findViewById<View>(android.R.id.navigationBarBackground)?.height ?: 0
            val h = decorView.height - n
            outInsets.apply {
                contentTopInsets = h
                visibleTopInsets = h
                touchableInsets = Insets.TOUCHABLE_INSETS_VISIBLE
            }
        }
    }

    // always show InputView since we delegate CandidatesView's visibility to it
    @SuppressLint("MissingSuperCall")
    override fun onEvaluateInputViewShown() = true

    fun superEvaluateInputViewShown() = super.onEvaluateInputViewShown()

    fun toggleOneHandKeyboard() {
        inputView?.toggleOneHandMode()
    }

    fun isOneHandKeyboardEnabled(): Boolean {
        return inputView?.isOneHanded == true
    }

    // override fun onEvaluateFullscreenMode() = false // Removed duplicate

    private fun forwardKeyEvent(event: KeyEvent, preserveModifierState: Boolean = false): Boolean {
        // reason to use a self increment index rather than timestamp:
        // KeyUp and KeyDown events actually can happen on the same time
        val timestamp = cachedKeyEventIndex++
        val forwardedEvent = if (simulatedCapsLockOn && !event.isCapsLockOn) {
            KeyEvent(
                event.downTime,
                event.eventTime,
                event.action,
                event.keyCode,
                event.repeatCount,
                event.metaState or KeyEvent.META_CAPS_LOCK_ON,
                event.deviceId,
                event.scanCode,
                event.flags,
                event.source
            )
        } else {
            event
        }
        val hardware = !inputDeviceManager.isVirtualKeyboard
        val dismissPrediction = hardware && isHardwarePredictionDismissKey(event.keyCode)
        val hadAiPrediction = if (dismissPrediction && event.action == KeyEvent.ACTION_DOWN) {
            hardwarePredictionSession.cancel()
            val hadPrediction = inputView?.cancelHardwarePrediction() == true
            if (!hasPreeditCached()) {
                candidatesView?.clearPredictionCandidates()
                inputView?.restoreToolbarAfterPredictionCancelled()
            }
            hadPrediction
        } else false
        if (handleVisibleCandidateArrowKeyEvent(forwardedEvent)) {
            return true
        }
        if (handleHardwarePredictionKeyEvent(forwardedEvent)) {
            return true
        }
        if (handleHighlightedCandidateActionKeyEvent(forwardedEvent)) {
            return true
        }
        // 自动补全成对符号：实体键盘退格删除「左半边」时一并删除紧邻的「右半边」。
        // 置于候选/预测处理之后、转发给引擎之前，避免影响既有按键语义。
        if (tryHardwareBackspaceAutoClosePair(forwardedEvent)) {
            return true
        }
        cachedKeyEvents.put(timestamp, forwardedEvent)
        val sym = KeySym.fromKeyEvent(forwardedEvent)
        Timber.v("forwardKeyEvent: keyCode=%d scanCode=%d action=%d unicodeChar=%d sym=%s",
            forwardedEvent.keyCode, forwardedEvent.scanCode, forwardedEvent.action, forwardedEvent.unicodeChar, sym)
        if (sym != null) {
            var states = if (preserveModifierState) {
                keyStatesFromEventRaw(forwardedEvent)
            } else {
                KeyStates.fromKeyEvent(forwardedEvent)
            }
            if (simulatedCapsLockOn && !states.has(KeyState.CapsLock)) {
                states = KeyStates(states.states or KeyState.CapsLock.state)
            }
            val adjustedSym = adjustAlphabetSymForCaps(sym, states)
            val up = forwardedEvent.action == KeyEvent.ACTION_UP
            postFcitxJob {
                val key = forwardedEvent.deviceId to forwardedEvent.keyCode
                if (key in dismissedHardwarePredictionKeys) {
                    if (up) dismissedHardwarePredictionKeys.remove(key)
                    cachedKeyEvents.remove(timestamp)
                    return@postFcitxJob
                }
                val hasPreedit = clientPreeditCached.isNotEmpty() || inputPanelCached.preedit.isNotEmpty()
                if (dismissPrediction && !up) {
                    val hasNativePrediction = !hasPreedit && !isEmpty()
                    if (hasNativePrediction) reset()
                    if (shouldConsumeHardwarePredictionDismiss(
                            hasPreedit = hasPreedit,
                            hasNativeCandidates = hasNativePrediction,
                            hasAiRequestOrCandidates = hadAiPrediction,
                            hasModifiers = forwardedEvent.isShiftPressed || forwardedEvent.isAltPressed ||
                                forwardedEvent.isCtrlPressed || forwardedEvent.isMetaPressed,
                        )
                    ) {
                        dismissedHardwarePredictionKeys.add(key)
                        cachedKeyEvents.remove(timestamp)
                        return@postFcitxJob
                    }
                }
                // Visible predictions were selected above. Never let an engine select
                // a hidden (or not-yet-rendered) prediction from a raw digit/space event.
                if (hardware && !up && !hasPreedit &&
                    isHardwarePredictionSelectionKey(forwardedEvent.keyCode)
                ) {
                    reset()
                }
                syncHighlightedPinyinCandidateForReturn(this, adjustedSym.sym, up)
                sendKey(adjustedSym, states, forwardedEvent.scanCode, up, timestamp)
            }
            return true
        }
        Timber.v("Skipped KeyEvent: $forwardedEvent")
        return false
    }

    private fun keyStatesFromEventRaw(event: KeyEvent): KeyStates {
        var states = KeyState.NoState.state
        if (event.isAltPressed) states = states or KeyState.Alt.state
        if (event.isCtrlPressed) states = states or KeyState.Ctrl.state
        if (event.isShiftPressed) states = states or KeyState.Shift.state
        if (event.isCapsLockOn) states = states or KeyState.CapsLock.state
        if (event.isNumLockOn) states = states or KeyState.NumLock.state
        if (event.isMetaPressed) states = states or KeyState.Meta.state
        return KeyStates(states)
    }

    private fun adjustAlphabetSymForCaps(sym: KeySym, states: KeyStates): KeySym {
        val code = sym.sym
        if (code !in 'a'.code..'z'.code && code !in 'A'.code..'Z'.code) return sym
        val shouldUpper = states.capsLock.xor(states.shift)
        val adjusted = if (shouldUpper) {
            code.toChar().uppercaseChar().code
        } else {
            code.toChar().lowercaseChar().code
        }
        return KeySym(adjusted)
    }

    /**
     * Send simulated KeyEvent (for macros)
     * Route through the physical-keyboard path so Rime can recognize it correctly
     */
    private var simulatedCapsLockOn = false
    private var simulatedNumLockOn = false
    private var simulatedCapsLockPressed = false
    private var simulatedNumLockPressed = false
    private var simulatedShiftPressedCount = 0
    private var simulatedCtrlPressedCount = 0
    private var simulatedAltPressedCount = 0
    private var simulatedMetaPressedCount = 0
    private var simulatedFunctionPressedCount = 0
    private var simulatedAltRightPressedCount = 0
    private var simulatedCapsLockPressedFromMacro = false
    private var simulatedCapsLockOnByMacroTap = false
    private var virtualShiftLockOn = false

    public fun isSimulatedCapsLockOn(): Boolean = simulatedCapsLockOn
    public fun isSimulatedCapsLockOnByMacroTap(): Boolean = simulatedCapsLockOnByMacroTap
    public fun isVirtualShiftLockOn(): Boolean = virtualShiftLockOn

    public fun setVirtualCapsLockState(enabled: Boolean) {
        if (simulatedCapsLockOn == enabled) return
        simulatedCapsLockOn = enabled
        simulatedCapsLockPressed = false
        simulatedCapsLockPressedFromMacro = false
        simulatedCapsLockOnByMacroTap = false
        TextKeyboard.refreshCapsPresentationOnAll()
    }

    public fun setVirtualShiftLockState(enabled: Boolean) {
        if (virtualShiftLockOn == enabled) return
        virtualShiftLockOn = enabled
        TextKeyboard.refreshCapsPresentationOnAll()
    }

    private fun onHardwareTypingModeEnter(event: KeyEvent) {
        if (event.keyCode == KeyEvent.KEYCODE_CAPS_LOCK) return
        if (event.unicodeChar == 0) return
        if (!shouldResetCapsStateOnHardwareTyping(simulatedCapsLockOnByMacroTap)) return
        TextKeyboard.clearCapsStateOnAll()
        setVirtualShiftLockState(false)
        setVirtualCapsLockState(event.isCapsLockOn)
    }

    public fun sendSimulatedKeyEvent(keyCode: Int, scanCode: Int, action: Int, fromMacro: Boolean = false) {
        val eventTime = SystemClock.uptimeMillis()
        if (action == KeyEvent.ACTION_DOWN) {
            when (keyCode) {
                KeyEvent.KEYCODE_CAPS_LOCK -> {
                    simulatedCapsLockPressed = true
                    simulatedCapsLockPressedFromMacro = fromMacro
                }
                KeyEvent.KEYCODE_NUM_LOCK -> simulatedNumLockPressed = true
                KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> simulatedShiftPressedCount += 1
                KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> simulatedCtrlPressedCount += 1
                KeyEvent.KEYCODE_ALT_LEFT -> simulatedAltPressedCount += 1
                KeyEvent.KEYCODE_ALT_RIGHT -> {
                    simulatedAltPressedCount += 1
                    simulatedAltRightPressedCount += 1
                }
                KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT -> simulatedMetaPressedCount += 1
                KeyEvent.KEYCODE_FUNCTION -> simulatedFunctionPressedCount += 1
            }
        } else if (action == KeyEvent.ACTION_UP) {
            when (keyCode) {
                KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> {
                    simulatedShiftPressedCount = (simulatedShiftPressedCount - 1).coerceAtLeast(0)
                }
                KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> {
                    simulatedCtrlPressedCount = (simulatedCtrlPressedCount - 1).coerceAtLeast(0)
                }
                KeyEvent.KEYCODE_ALT_LEFT -> {
                    simulatedAltPressedCount = (simulatedAltPressedCount - 1).coerceAtLeast(0)
                }
                KeyEvent.KEYCODE_ALT_RIGHT -> {
                    simulatedAltPressedCount = (simulatedAltPressedCount - 1).coerceAtLeast(0)
                    simulatedAltRightPressedCount = (simulatedAltRightPressedCount - 1).coerceAtLeast(0)
                }
                KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT -> {
                    simulatedMetaPressedCount = (simulatedMetaPressedCount - 1).coerceAtLeast(0)
                }
                KeyEvent.KEYCODE_FUNCTION -> {
                    simulatedFunctionPressedCount = (simulatedFunctionPressedCount - 1).coerceAtLeast(0)
                }
            }
        }
        var metaState = 0
        if (simulatedCapsLockOn) metaState = metaState or KeyEvent.META_CAPS_LOCK_ON
        if (simulatedNumLockOn) metaState = metaState or KeyEvent.META_NUM_LOCK_ON
        if (simulatedShiftPressedCount > 0) metaState = metaState or KeyEvent.META_SHIFT_ON
        if (simulatedCtrlPressedCount > 0) metaState = metaState or KeyEvent.META_CTRL_ON
        if (simulatedAltPressedCount > 0) metaState = metaState or KeyEvent.META_ALT_ON
        if (simulatedMetaPressedCount > 0) metaState = metaState or KeyEvent.META_META_ON
        if (simulatedFunctionPressedCount > 0) metaState = metaState or KeyEvent.META_FUNCTION_ON
        if (simulatedAltRightPressedCount > 0) metaState = metaState or KeyEvent.META_ALT_RIGHT_ON
        // Use InputDevice.SOURCE_KEYBOARD so the system uses the physical keyboard KeyCharacterMap
        // This makes function keys (F1-F12) return unicodeChar = 0 and follow the keyCodeToSym path
        val event = KeyEvent(
            eventTime, // downTime
            eventTime, // eventTime
            action,
            keyCode,
            0, // repeatCount
            metaState,
            0, // deviceId
            scanCode,
            KeyEvent.FLAG_FROM_SYSTEM, // flags: mark as coming from system hardware
            InputDevice.SOURCE_KEYBOARD // source: physical keyboard
        )
        Timber.v("sendSimulatedKeyEvent: keyCode=%d scanCode=%d action=%d unicodeChar=%d",
            keyCode, scanCode, action, event.unicodeChar)
        forwardKeyEvent(event, preserveModifierState = true)

        if (action == KeyEvent.ACTION_UP) {
            when (keyCode) {
                KeyEvent.KEYCODE_CAPS_LOCK -> {
                    val old = simulatedCapsLockOn
                    if (simulatedCapsLockPressed) {
                        simulatedCapsLockOn = !simulatedCapsLockOn
                        simulatedCapsLockOnByMacroTap =
                            simulatedCapsLockOn && simulatedCapsLockPressedFromMacro
                    }
                    simulatedCapsLockPressed = false
                    simulatedCapsLockPressedFromMacro = false
                    if (old != simulatedCapsLockOn) {
                        TextKeyboard.refreshCapsPresentationOnAll()
                    }
                }
                KeyEvent.KEYCODE_NUM_LOCK -> {
                    if (simulatedNumLockPressed) {
                        simulatedNumLockOn = !simulatedNumLockOn
                    }
                    simulatedNumLockPressed = false
                }
            }
        }
    }

    /**
     * True while a key event originated on the IME's own window (e.g. the system
     * navigation collapse button) is being dispatched. The editor tool-type update fired
     * from such events must not flip the keyboard mode: that re-lays out InputView with
     * the full keyboard right before the IME hides, which flashes on screen.
     *
     * Known issue (observed 2026-10-07, unresolved): with the physical-keyboard
     * candidate bar enabled and the toolbar docked, tapping the system collapse button
     * (the down-chevron of the IME navigation bar) briefly raises the full virtual
     * keyboard and collapses it again — a visible flash. The tool-type flip is
     * suppressed here, yet the flash persists, so the framework's collapse flow must
     * re-lay out the input view through at least one more path that has not been
     * identified. The crash this flow also triggered (NaN anchor positions reaching
     * CandidatesView) is fixed; see onUpdateCursorAnchorInfo.
     */
    private var handlingImeWindowKeyEvent = false

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_CAPS_LOCK) {
            simulatedCapsLockPressed = true
            simulatedCapsLockPressedFromMacro = false
        }
        onHardwareTypingModeEnter(event)
        // request to show floating CandidatesView when pressing physical keyboard
        if (inputDeviceManager.evaluateOnKeyDown(event)) {
            postFcitxJob {
                focus(true)
            }
            forceShowSelf()
        }
        handlingImeWindowKeyEvent = true
        try {
            return forwardKeyEvent(event) || super.onKeyDown(keyCode, event)
        } finally {
            handlingImeWindowKeyEvent = false
        }
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_CAPS_LOCK) {
            val old = simulatedCapsLockOn
            simulatedCapsLockOn = event.isCapsLockOn
            simulatedCapsLockPressed = false
            simulatedCapsLockPressedFromMacro = false
            simulatedCapsLockOnByMacroTap = false
            if (old != simulatedCapsLockOn) {
                TextKeyboard.refreshCapsPresentationOnAll()
            }
        }
        handlingImeWindowKeyEvent = true
        try {
            return forwardKeyEvent(event) || super.onKeyUp(keyCode, event)
        } finally {
            handlingImeWindowKeyEvent = false
        }
    }

    public fun sendSimulatedCapsLockTapFromMacro() {
        val keyCode = KeyEvent.KEYCODE_CAPS_LOCK
        val scanCode = run {
            try {
                getCachedScancode(keyCode).takeIf { it != 0 } ?: 0
            } catch (e: Exception) {
                Timber.w("keyCodeToScancode failed for keyCode=$keyCode: ${e.message}")
                0
            }
        }
        sendSimulatedKeyEvent(keyCode, scanCode, KeyEvent.ACTION_DOWN, fromMacro = true)
        sendSimulatedKeyEvent(keyCode, scanCode, KeyEvent.ACTION_UP, fromMacro = true)
    }

    // Added in API level 14, deprecated in 29
    // it's needed because editors still use it even on API 36
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onViewClicked(focusChanged: Boolean) {
        super.onViewClicked(focusChanged)
        inputDeviceManager.evaluateOnViewClicked(this)
    }

    @RequiresApi(34)
    override fun onUpdateEditorToolType(toolType: Int) {
        super.onUpdateEditorToolType(toolType)
        // Key events from the IME's own window (system collapse button) carry a touch
        // tool type; honoring them would flip to the virtual keyboard and flash the
        // key rows right before the IME hides.
        if (handlingImeWindowKeyEvent) return
        inputDeviceManager.evaluateOnUpdateEditorToolType(toolType, this)
    }

    private var firstBindInput = true

    override fun onBindInput() {
        resetCandidatePagingModeCache()
        val uid = currentInputBinding.uid
        val pkgName = pkgNameCache.forUid(uid)
        val bindingGeneration = ++inputBindingGeneration
        Timber.d("onBindInput: uid=$uid pkg=$pkgName")
        postFcitxBindingJob(bindingGeneration) {
            // ensure InputContext has been created before focusing it
            activate(uid, pkgName)
        }
        if (firstBindInput) {
            firstBindInput = false
            // only use input method from subtype for the first `onBindInput`, because
            // 1. fcitx has `ShareInputState` option, thus reading input method from subtype
            //    everytime would ruin `ShareInputState=Program`
            // 2. im from subtype should be read once, when user changes input method from other
            //    app to a subtype of ours via system input method picker (on 34+)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val subtype = inputMethodManager.currentInputMethodSubtype ?: return
                val im = SubtypeManager.inputMethodOf(subtype)
                postFcitxJob {
                    activateIme(im)
                }
            }
        }
    }

    /**
     * When input method changes internally (eg. via language switch key or keyboard shortcut),
     * we want to notify system that subtype has changed (see [^1]), then ignore the incoming
     * [onCurrentInputMethodSubtypeChanged] callback.
     * Input method should only be changed when user changes subtype in system input method picker
     * manually.
     */
    private var skipNextSubtypeChange: String? = null

    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val im = SubtypeManager.inputMethodOf(newSubtype)
            Timber.d("onCurrentInputMethodSubtypeChanged: im=$im")
            // don't change input method if this "subtype change" was our notify to system
            // see [^1]
            if (skipNextSubtypeChange == im) {
                skipNextSubtypeChange = null
                return
            }
            postFcitxJob {
                activateIme(im)
            }
        }
    }

    override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
        jsAppDismiss?.invoke()
        val editor = EditorSessionTracker.Editor(
            attribute.packageName, attribute.fieldId, attribute.inputType, attribute.imeOptions
        )
        keyboardLayoutState.onStartInput(editor, restarting)
        if (editorSession.start(
                editor,
                restarting,
            )
        ) {
            endEditorWork()
        }
        isInInputLifecycleCriticalPhase = true
        try {
            if (!restarting) hardwarePredictionSession.reset()
            selectedHardwarePredictionKeys.clear()
            postFcitxJob { dismissedHardwarePredictionKeys.clear() }
            val inputSessionGeneration = ++this.inputSessionGeneration
            selection.resetTo(attribute.initialSelStart, attribute.initialSelEnd)
            // A host rewrite can restart input without first reporting a lost composition.
            clipboardPreviewInterrupted = restarting && (isClipboardPreview || clipboardPreviewInterrupted)
            resetComposingState()
            clearCalculatorSuggestion()
            val flags = CapabilityFlags.fromEditorInfo(attribute)
            capabilityFlags = flags
            inputDeviceManager.notifyOnStartInput(attribute)
            Timber.d("onStartInput: initialSel=${selection.current}, restarting=$restarting")
            val isNullType = attribute.isTypeNull()
            postFcitxSessionJob(inputSessionGeneration) {
                if (restarting) {
                    focus(false)
                }
                setCapFlags(flags)
                if (!isNullType) {
                    focus(true)
                }
            }
        } finally {
            contentView.post {
                isInInputLifecycleCriticalPhase = false
                applyPendingThemeIfPossible()
            }
        }
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        isInInputLifecycleCriticalPhase = true
        try {
            val inputSessionGeneration = this.inputSessionGeneration
            Timber.d("onStartInputView: restarting=$restarting")
            if (org.fxboomk.fcitx5.android.input.font.FontProviders.needsRefresh()) {
                refreshViewsForFontChange()
            }
            postFcitxSessionJob(inputSessionGeneration) {
                focus(true)
                // Keep paged candidate mode enabled so candidate cursor/highlight is available.
                applyCandidatePagingModeIfNeeded(1)
            }
            if (inputDeviceManager.evaluateOnStartInputView(info, this) ||
                inputDeviceManager.isPhysicalCandidateBarMode
            ) {
                inputView?.startInput(info, capabilityFlags, restarting)
            }
            if (!refreshCursorAnchorMonitoring()) {
                if (!decorLocationUpdated) {
                    updateDecorLocation()
                }
                // anchor CandidatesView to bottom-left corner in case InputConnection does not
                // support monitoring CursorAnchorInfo
                candidatesView?.updateCursorAnchor(contentSize)
                inputView?.updateAiSuggestionCursorAnchor(null, contentSize)
            }
        } finally {
            contentView.post {
                isInInputLifecycleCriticalPhase = false
                applyPendingThemeIfPossible()
            }
            if (!inputDeviceManager.isVirtualKeyboard) {
                showStatusIcon(StatusIconMapping.fromEntry(fcitx.runImmediately { inputMethodEntryCached }))
            }
        }
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        if (jsAppInputConnection != null) return
        // onUpdateSelection can left behind when user types quickly enough, eg. long press backspace
        cursorUpdateIndex += 1
        val selfPredicted = handleCursorUpdate(
            newSelStart,
            newSelEnd,
            candidatesStart,
            candidatesEnd,
            cursorUpdateIndex
        )
        if (!selfPredicted) {
            // cursor moved by the user or the app: previously shown calculator suggestion
            // (anchored to the old cursor position) is stale, drop it without any IPC
            clearCalculatorSuggestion()
        }
        inputView?.updateSelection(newSelStart, newSelEnd)
    }

    private val contentSize = floatArrayOf(0f, 0f)
    private val decorLocation = floatArrayOf(0f, 0f)
    private val decorLocationInt = intArrayOf(0, 0)
    private var decorLocationUpdated = false

    private fun updateDecorLocation() {
        contentSize[0] = contentView.width.toFloat()
        contentSize[1] = contentView.height.toFloat()
        decorView.getLocationOnScreen(decorLocationInt)
        decorLocation[0] = decorLocationInt[0].toFloat()
        decorLocation[1] = decorLocationInt[1].toFloat()
        // contentSize and decorLocation can be completely wrong,
        // when measuring right after the very first onStartInputView() of an IMS' lifecycle
        if (contentSize[0] > 0 && contentSize[1] > 0) {
            decorLocationUpdated = true
        }
    }

    private val anchorPosition = floatArrayOf(0f, 0f, 0f, 0f)

    override fun onUpdateCursorAnchorInfo(info: CursorAnchorInfo) {
        val bounds = info.getCharacterBounds(0)
        if (bounds != null) {
            // anchor to start of composing span instead of insertion mark if available
            val horizontal =
                if (candidatesView?.layoutDirection == View.LAYOUT_DIRECTION_RTL) bounds.right else bounds.left
            anchorPosition[0] = horizontal
            anchorPosition[1] = bounds.bottom
            anchorPosition[2] = horizontal
            anchorPosition[3] = bounds.top
        } else {
            anchorPosition[0] = info.insertionMarkerHorizontal
            anchorPosition[1] = info.insertionMarkerBottom
            anchorPosition[2] = info.insertionMarkerHorizontal
            anchorPosition[3] = info.insertionMarkerTop
        }
        // avoid calling `decorView.getLocationOnScreen` repeatedly
        if (!decorLocationUpdated) {
            updateDecorLocation()
        }
        // params of `Matrix.mapPoints` must be [x0, y0, x1, y1]
        info.matrix.mapPoints(anchorPosition)
        if (anchorPosition.any(Float::isNaN)) {
            // a degenerate editor matrix can make the mapping produce NaN even from
            // finite inputs; anchor the candidates view to the bottom-left corner
            // instead of persisting NaN into the anchor state
            candidatesView?.updateCursorAnchor(contentSize)
            inputView?.updateAiSuggestionCursorAnchor(null, contentSize)
            return
        }
        val (xOffset, yOffset) = decorLocation
        anchorPosition[0] -= xOffset
        anchorPosition[1] -= yOffset
        anchorPosition[2] -= xOffset
        anchorPosition[3] -= yOffset
        
        // Update candidates view with cursor anchor
        candidatesView?.updateCursorAnchor(anchorPosition, contentSize)
        inputView?.updateAiSuggestionCursorAnchor(anchorPosition.copyOf(), contentSize.copyOf())

        // Also update floating candidates position in "Always" mode
        val floatingMode = AppPrefs.getInstance().candidates.mode.getValue()
        if (floatingMode == FloatingCandidatesMode.Always) {
            updateCursorAnchorForFloatingCandidates()
        }
    }

    /**
     * @return true when the selection update matches a prediction made by ourselves
     * (eg. caused by our own commit), false when it was caused by the user or the app
     */
    private fun handleCursorUpdate(
        newSelStart: Int,
        newSelEnd: Int,
        newComposingStart: Int,
        newComposingEnd: Int,
        updateIndex: Int
    ): Boolean {
        if (selection.consume(newSelStart, newSelEnd)) {
            // try restore composing range in case it was dropped by InputFilter
            // but only when prediction matches, since InputFilter can also change editor content
            // ref:
            // https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r36/core/java/android/widget/Editor.java#2083
            // https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r36/core/java/android/widget/TextView.java#7351
            if (newComposingStart == -1 && newComposingEnd == -1 && composing.isNotEmpty()) {
                val ic = currentInputConnection ?: return true
                if (isClipboardPreview) {
                    // An unchanged cursor also matches consume(). Never claim the original
                    // text after a rejected insertion, or act on an older drag update.
                    if (newSelStart != composing.end || newSelEnd != composing.end) return true
                    if (ic.getTextBeforeCursor(composingText.length, 0)?.toString() != composingText.toString()) {
                        resetComposingState()
                        clipboardPreviewInterrupted = true
                        return true
                    }
                }
                ic.setComposingRegion(composing.start, composing.end)
            }
            return true // do nothing if prediction matches
        } else {
            // cursor update can't match any prediction: it's treated as a user input
            selection.resetTo(newSelStart, newSelEnd)
        }
        if (isClipboardPreview) {
            // Moving the caret normally commits a preedit. Discard only our own preview,
            // translating the user's new selection back to the original text.
            if (composing.rangeEquals(newComposingStart, newComposingEnd)) {
                fun withoutPreview(offset: Int) =
                    offset - (offset - composing.start).coerceIn(0, composingText.length)
                val start = withoutPreview(newSelStart)
                val end = withoutPreview(newSelEnd)
                currentInputConnection?.withBatchEdit {
                    setComposingText("", 1)
                    setSelection(start, end)
                    selection.predict(start, end)
                }
            } else {
                // The editor took over. Further drag updates must not append fresh previews.
                clipboardPreviewInterrupted = true
            }
            resetComposingState()
            return false
        }
        // skip selection range update, we only care about selection cursor (zero width) here
        if (newSelStart != newSelEnd) return false
        // do reset if composing is empty && input panel is not empty
        if (composing.isEmpty()) {
            postFcitxJob {
                if (!isEmpty() && (clientPreeditCached.isNotEmpty() || inputPanelCached.preedit.isNotEmpty())) {
                    Timber.d("handleCursorUpdate: reset")
                    reset()
                }
            }
            return false
        }
        // check if cursor inside composing text
        if (composing.contains(newSelStart)) {
            if (ignoreSystemCursor) return false
            // fcitx cursor position is relative to client preedit (composing text)
            val position = newSelStart - composing.start
            // move fcitx cursor when cursor position changed
            if (position != composingText.cursor) {
                // cursor in InvokeActionEvent counts by "UTF-8 characters"
                val codePointPosition = composingText.codePointCountUntil(position)
                postFcitxJob {
                    if (updateIndex != cursorUpdateIndex) return@postFcitxJob
                    Timber.d("handleCursorUpdate: move fcitx cursor to $codePointPosition")
                    moveCursor(codePointPosition)
                }
            }
        } else {
            Timber.d("handleCursorUpdate: focus out/in")
            resetComposingState()
            // cursor outside composing range, finish composing as-is
            currentInputConnection?.finishComposingText()
            // `fcitx.reset()` here would commit preedit after new cursor position
            // since we have `ClientUnfocusCommit`, focus out and in would do the trick
            postFcitxJob {
                focusOutIn()
            }
        }
        return false
    }

    // because setComposingText(text, cursor) can only put cursor at end of composing,
    // sometimes onUpdateSelection would receive event with wrong cursor position.
    // those events need to be filtered.
    // because of https://android.googlesource.com/platform/frameworks/base.git/+/refs/tags/android-11.0.0_r45/core/java/android/view/inputmethod/BaseInputConnection.java#851
    // it's not possible to set cursor inside composing text
    private fun updateComposingText(text: FormattedText, clipboardPreview: Boolean = false) {
        jsAppInputConnection?.let {
            (it as? JsAppInputConnection)?.updateComposition(text.toSpannedString(highlightColor), text.cursor)
            return
        }
        val ic = currentInputConnection ?: return
        isClipboardPreview = clipboardPreview
        val lastSelection = selection.latest
        if (composingText.spanEquals(text)) {
            // composing text content is up-to-date
            // update cursor only when it's not empty AND cursor position is valid
            if (text.length > 0 && text.cursor >= 0) {
                val p = text.cursor + composing.start
                if (p != lastSelection.start) {
                    ic.setSelection(p, p)
                    selection.predict(p)
                }
            }
            composingText = text
            return
        }
        // composing text content changed
        if (text.isEmpty()) {
            if (composing.isEmpty()) {
                // do not reset saved selection range when incoming composing
                // and saved composing range are both empty:
                // composing.start is invalid when it's empty.
                selection.predict(lastSelection.start)
            } else {
                // clear composing text, put cursor at start of original composing
                selection.predict(composing.start)
                composing.clear()
            }
            ic.setComposingText("", 1)
            composingText = text
            return
        }
        val start = if (composing.isEmpty()) lastSelection.start else composing.start
        composing.update(start, start + text.length)
        // skip cursor reposition when:
        // - preedit cursor is at the end
        // - cursor position is invalid
        if (text.cursor == text.length || text.cursor < 0) {
            selection.predict(composing.end)
            ic.setComposingText(text.toSpannedString(highlightColor), 1)
        } else {
            val p = text.cursor + composing.start
            selection.predict(p)
            // batch edit is only needed when both composing text and cursor change
            ic.beginBatchEdit()
            ic.setComposingText(text.toSpannedString(highlightColor), 1)
            ic.setSelection(p, p)
            ic.endBatchEdit()
        }
        composingText = text
    }

    internal fun updateClipboardPreview(text: String) {
        if (text.isEmpty()) {
            clearClipboardPreview()
            return
        }
        // Starting a composition over selected text would discard it even on Cancel.
        if (clipboardPreviewInterrupted || jsAppInputConnection != null || currentInputConnection == null ||
            !capabilityFlags.has(CapabilityFlag.Preedit) ||
            capabilityFlags.has(CapabilityFlag.Password) || capabilityFlags.has(CapabilityFlag.Sensitive) ||
            capabilityFlags.has(CapabilityFlag.Number) ||
            selection.latest.isNotEmpty() || selection.latest.start < 0 ||
            (composing.isNotEmpty() && !isClipboardPreview)
        ) return
        // WebView rich editors can split a paragraph and commit the previous composition
        // on LF. Keep the preview in one composition. Submit still uses the original text.
        val preview = if (currentInputEditorInfo.isWebTextEditor()) {
            text.replace('\n', '\u2028')
        } else text
        updateComposingText(
            FormattedText(arrayOf(preview), intArrayOf(TextFormatFlag.Underline.flag), -1),
            clipboardPreview = true,
        )
    }

    internal fun clearClipboardPreview() {
        clipboardPreviewInterrupted = false
        if (!isClipboardPreview) return
        updateComposingText(FormattedText.Empty)
    }

    fun updateVoiceComposingText(text: String) {
        if (text.isBlank()) {
            clearVoiceComposingText()
            return
        }
        updateComposingText(
            FormattedText(
                arrayOf(text),
                intArrayOf(TextFormatFlag.Underline.flag),
                -1,
            ),
        )
    }

    fun clearVoiceComposingText() {
        val ic = currentInputConnection ?: return
        if (composing.isEmpty()) return
        resetComposingState()
        ic.setComposingText("", 1)
    }

    /**
     * Finish the voice preview and turn it into ordinary committed text.
     * This is used when a session ends normally or is stopped by the user;
     * the text must not remain underlined as an inline composition.
     */
    fun commitAndClearVoiceComposingText() {
        val ic = currentInputConnection
        if (composing.isEmpty()) return
        if (ic != null) {
            selection.predict(composing.start + composingText.length)
            ic.finishComposingText()
        }
        resetComposingState()
    }

    fun commitVoiceText(text: String) {
        if (text.isBlank()) {
            clearVoiceComposingText()
            return
        }
        if (composing.isNotEmpty() && composingText.toString() == text) {
            val ic = currentInputConnection ?: return
            selection.predict(composing.start + text.length)
            resetComposingState()
            ic.finishComposingText()
        } else {
            clearVoiceComposingText()
            commitText(text)
        }
    }

    /**
     * Finish composing text and leave cursor position as-is.
     * Also updates internal composing state of [FcitxInputMethodService].
     */
    fun finishComposing() {
        jsAppInputConnection?.let { it.finishComposingText(); return }
        val ic = currentInputConnection ?: return
        if (composing.isEmpty()) return
        val committed = composingText.toString()
        resetComposingState()
        ic.finishComposingText()
        afterCommitUpdateCalculatorSuggestion(committed)
    }

    @SuppressLint("RestrictedApi")
    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        // ignore inline suggestion when disabled by user || using physical keyboard with floating candidates view
        if (!inlineSuggestions || !inputDeviceManager.isVirtualKeyboard) return null
        val theme = ThemeManager.activeTheme
        val chipDrawable =
            if (theme.isDark) R.drawable.bkg_inline_suggestion_dark else R.drawable.bkg_inline_suggestion_light
        val chipBg = Icon.createWithResource(this, chipDrawable).setTint(theme.keyTextColor)
        val style = InlineSuggestionUi.newStyleBuilder()
            .setSingleIconChipStyle(
                ViewStyle.Builder()
                    .setBackgroundColor(Color.TRANSPARENT)
                    .setPadding(0, 0, 0, 0)
                    .build()
            )
            .setChipStyle(
                ViewStyle.Builder()
                    .setBackground(chipBg)
                    .setPadding(dp(10), 0, dp(10), 0)
                    .build()
            )
            .setTitleStyle(
                TextViewStyle.Builder()
                    .setLayoutMargin(dp(4), 0, dp(4), 0)
                    .setTextColor(theme.keyTextColor)
                    .setTextSize(14f)
                    .build()
            )
            .setSubtitleStyle(
                TextViewStyle.Builder()
                    .setTextColor(theme.altKeyTextColor)
                    .setTextSize(12f)
                    .build()
            )
            .setStartIconStyle(
                ImageViewStyle.Builder()
                    .setTintList(ColorStateList.valueOf(theme.altKeyTextColor))
                    .build()
            )
            .setEndIconStyle(
                ImageViewStyle.Builder()
                    .setTintList(ColorStateList.valueOf(theme.altKeyTextColor))
                    .build()
            )
            .build()
        val styleBundle = UiVersions.newStylesBuilder()
            .addStyle(style)
            .build()
        val spec = InlinePresentationSpec
            .Builder(Size(0, 0), Size(Int.MAX_VALUE, Int.MAX_VALUE))
            .setStyle(styleBundle)
            .build()
        return InlineSuggestionsRequest.Builder(listOf(spec))
            .setMaxSuggestionCount(InlineSuggestionsRequest.SUGGESTION_COUNT_UNLIMITED)
            .build()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        if (!inlineSuggestions || !inputDeviceManager.isVirtualKeyboard) return false
        return inputView?.handleInlineSuggestions(response) == true
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        jsAppDismiss?.invoke()
        Timber.d("onFinishInputView: finishingInput=$finishingInput")
        decorLocationUpdated = false
        clearClipboardPreview()
        inputDeviceManager.onFinishInputView()
        currentInputConnection?.apply {
            finishComposingText()
            monitorCursorAnchor(false)
        }
        resetComposingState()
        val inputSessionGeneration = this.inputSessionGeneration
        postFcitxSessionJob(inputSessionGeneration) {
            focusOutIn()
        }
        hideStatusIcon()
        showingDialog?.dismiss()
    }

    override fun onFinishInput() {
        Timber.d("onFinishInput")
        editorSession.end()
        endEditorWork()
        // A new editor can start on the same binding before this job runs. Release the
        // previous composition in queue order, but never unfocus a different binding.
        postFcitxBindingJob(inputBindingGeneration) {
            focus(false)
        }
        capabilityFlags = CapabilityFlags.DefaultFlags
    }

    override fun onUnbindInput() {
        keyboardLayoutState.onUnbindInput()
        editorSession.end()
        endEditorWork()
        cachedKeyEvents.evictAll()
        cachedKeyEventIndex = 0
        cursorUpdateIndex = 0
        resetCandidatePagingModeCache()
        // currentInputBinding can be null on some devices under some special Multi-screen mode
        val uid = currentInputBinding?.uid ?: return
        val bindingGeneration = inputBindingGeneration
        Timber.d("onUnbindInput: uid=$uid")
        postFcitxBindingJob(bindingGeneration) {
            deactivate(uid)
        }
    }

    override fun onDestroy() {
        editorSession.end()
        endEditorWork()
        recreateInputViewPrefs.forEach {
            it.unregisterOnChangeListener(recreateInputViewListener)
        }
        prefs.candidates.unregisterOnChangeListener(recreateCandidatesViewListener)
        prefs.candidates.mode.unregisterOnChangeListener(onFloatingModeChangeListener)
        ThemeManager.removeOnChangedListener(onThemeChangeListener)
        runCatching { unregisterReceiver(voiceInputCommitReceiver) }
            .onFailure { Timber.w(it, "unregister voice receiver") }
        runCatching { unregisterReceiver(appLanguageChangedReceiver) }
            .onFailure { Timber.w(it, "unregister language receiver") }
        super.onDestroy()
        // Fcitx might be used in super.onDestroy()
        FcitxDaemon.disconnect(javaClass.name)
    }

    internal var jsAppInputConnection: InputConnection? = null
    internal var jsAppDismiss: (() -> Unit)? = null
    internal val applicationInputConnection: InputConnection?
        get() = super.getCurrentInputConnection()

    override fun getCurrentInputConnection(): InputConnection? =
        jsAppInputConnection ?: super.getCurrentInputConnection()

    internal fun resetJsAppEditorState() {
        resetComposingState()
        val extracted = applicationInputConnection?.getExtractedText(
            android.view.inputmethod.ExtractedTextRequest(), 0
        )
        if (extracted != null) {
            selection.resetTo(
                extracted.startOffset + extracted.selectionStart,
                extracted.startOffset + extracted.selectionEnd,
            )
        }
        postFcitxSessionJob(inputSessionGeneration) { reset() }
    }

    private var showingDialog: Dialog? = null

    fun showDialog(dialog: Dialog) {
        showingDialog?.dismiss()
        dialog.window?.also {
            it.attributes.apply {
                token = decorView.windowToken
                type = WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG
            }
            it.addFlags(
                WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or WindowManager.LayoutParams.FLAG_DIM_BEHIND
            )
            it.setDimAmount(styledFloat(android.R.attr.backgroundDimAmount))
        }
        dialog.setOnDismissListener {
            showingDialog = null
        }
        dialog.show()
        showingDialog = dialog
    }

    @Suppress("ConstPropertyName")
    companion object {
        /** Characters of context fed to the calculator expression detector after a commit. */
        const val CALCULATOR_CONTEXT_CHARS = 512
        const val DefaultHighlightColor = 0x008577 // material_deep_teal_500
        const val DeleteSurroundingFlag = "org.fxboomk.fcitx5.android.DELETE_SURROUNDING"
    }
}
