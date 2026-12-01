/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.keyboard

import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.transition.Slide
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.CapabilityFlags
import org.fxboomk.fcitx5.android.core.FcitxEvent
import org.fxboomk.fcitx5.android.core.InputMethodEntry
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.input.bar.hasVisibleCandidateContent
import org.fxboomk.fcitx5.android.input.bar.KawaiiBarComponent
import org.fxboomk.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fxboomk.fcitx5.android.input.broadcast.ReturnKeyDrawableComponent
import org.fxboomk.fcitx5.android.input.dependency.fcitx
import org.fxboomk.fcitx5.android.input.dependency.inputMethodService
import org.fxboomk.fcitx5.android.input.dependency.theme
import org.fxboomk.fcitx5.android.input.picker.PickerWindow
import org.fxboomk.fcitx5.android.input.popup.PopupActionListener
import org.fxboomk.fcitx5.android.input.popup.PopupComponent
import org.fxboomk.fcitx5.android.input.wm.EssentialWindow
import org.fxboomk.fcitx5.android.input.wm.InputWindow
import org.fxboomk.fcitx5.android.input.wm.InputWindowManager
import org.mechdancer.dependency.manager.must
import splitties.views.dsl.core.add
import splitties.views.dsl.core.frameLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent

internal fun shouldComposeForKeyboardOverride(
    preeditEmpty: Boolean,
    hasVisibleCandidates: Boolean,
    inputMethod: InputMethodEntry?,
): Boolean {
    if (!preeditEmpty) return true
    return hasVisibleCandidates && inputMethod?.isRimeInputMethod() != true
}

internal fun shouldComposeForTextKeyboardOverride(
    composing: Boolean,
    hasPreedit: Boolean,
    layout: ShuangpinKeyboardLayout,
): Boolean = if (layout == ShuangpinKeyboardLayout.Compact18) hasPreedit else composing

private fun InputMethodEntry.isRimeInputMethod(): Boolean =
    addon == "rime" || icon == "fcitx-rime"

internal fun toggledNumberKeyboardLayout(currentLayout: String): String =
    if (currentLayout == NumberKeyboard.Name) TextKeyboard.Name else NumberKeyboard.Name

internal fun keyboardLayoutOnStartInput(
    inputType: Int,
    currentLayout: String,
    restarting: Boolean,
    manuallySelected: Boolean,
): String {
    if (restarting && manuallySelected) return currentLayout
    return when (inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_NUMBER -> NumberKeyboard.Name
        InputType.TYPE_CLASS_PHONE -> NumberKeyboard.Name
        else -> TextKeyboard.Name
    }
}

class KeyboardWindow internal constructor(
    private val layoutState: KeyboardLayoutState = KeyboardLayoutState(),
) : InputWindow.SimpleInputWindow<KeyboardWindow>(), EssentialWindow,
    InputBroadcastReceiver {

    private val service by manager.inputMethodService()
    private val fcitx by manager.fcitx()
    private val theme by manager.theme()
    private val commonKeyActionListener: CommonKeyActionListener by manager.must()
    private val windowManager: InputWindowManager by manager.must()
    private val popup: PopupComponent by manager.must()
    private val bar: KawaiiBarComponent by manager.must()
    private val returnKeyDrawable: ReturnKeyDrawableComponent by manager.must()

    companion object : EssentialWindow.Key

    override val key: EssentialWindow.Key
        get() = KeyboardWindow

    override fun enterAnimation(lastWindow: InputWindow) = Slide().apply {
        slideEdge = Gravity.BOTTOM
    }.takeIf {
        // disable animation switching between picker
        lastWindow !is PickerWindow
    }

    override fun exitAnimation(nextWindow: InputWindow) =
        super.exitAnimation(nextWindow).takeIf {
            // disable animation switching between picker
            nextWindow !is PickerWindow
        }

    private lateinit var keyboardView: FrameLayout
    private var currentTextScale = 1.0f

    private val keyboards = hashMapOf<String, BaseKeyboard>()
    private val layoutGeneration = layoutState.bindWindow()
    private var currentKeyboardName = ""
    private var lastSymbolType: String by AppPrefs.getInstance().internal.lastSymbolLayout
    private var preeditEmpty = true
    private var hasVisibleCandidates = false
    private var currentInputMethod: InputMethodEntry? = null
    private var composingState = false
    private var composingHasPreedit = false
    private var floatingGboardSideKeyStyle = false
    private var currentHorizontalGapScale = 1f
    private var punctuationMapping: Map<String, String> = emptyMap()

    private val currentKeyboard: BaseKeyboard? get() = keyboards[currentKeyboardName]

    private fun updateCurrentInputMethod(ime: InputMethodEntry) {
        currentInputMethod = ime
        TextKeyboard.ime = ime
    }

    private fun getOrCreateKeyboard(name: String): BaseKeyboard? {
        keyboards[name]?.let { return it }
        val keyboard = when (name) {
            TextKeyboard.Name -> TextKeyboard(context, theme, currentInputMethod)
            NumberKeyboard.Name -> NumberKeyboard(context, theme)
            else -> return null
        }
        keyboards[name] = keyboard
        return keyboard
    }

    private fun updateCompositionState(force: Boolean = false) {
        val composing = shouldComposeForKeyboardOverride(
            preeditEmpty = preeditEmpty,
            hasVisibleCandidates = hasVisibleCandidates,
            inputMethod = currentInputMethod,
        )
        val hasPreedit = !preeditEmpty
        if (!force && composingState == composing && composingHasPreedit == hasPreedit) return
        composingState = composing
        composingHasPreedit = hasPreedit
        currentKeyboard?.onCompositionStateChanged(composing, hasPreedit)
        service.inputView?.requestBlurRefresh(retryFrames = 2, hierarchyChanged = true)
    }

    /**
     * Refresh all keyboard layouts.
     * Call this when split keyboard settings (gap, threshold, enabled) change.
     */
    fun refreshAllKeyboards() {
        keyboards.values.forEach { it.refreshStyle() }
    }

    /**
     * Refresh only the currently visible keyboard layout.
     * Used after toggling floating mode to force alt-text layout recalculation.
     */
    fun refreshCurrentKeyboard() {
        currentKeyboard?.refreshStyle()
    }

    /**
     * Check and apply font refresh if needed.
     * Call this when keyboard is about to show.
     */
    fun checkAndApplyFontRefresh() {
        if (org.fxboomk.fcitx5.android.input.font.FontProviders.checkAndClearRefreshFlag()) {
            refreshAllKeyboards()
        }
    }

    /**
     * Refresh all AltTextKeyView layouts with current final heights.
     * Call this after keyboard size is fully applied and stable.
     */
    fun refreshAltTextLayouts() {
        currentKeyboard?.refreshAltTextLayouts()
    }

    private val keyActionListener = KeyActionListener { it, source ->
        if (service.inputView?.handleClipboardSearchKeyAction(it) == true) {
            return@KeyActionListener
        }
        if (it is KeyAction.LayoutSwitchAction) {
            switchLayout(it.act)
        } else {
            commonKeyActionListener.listener.onKeyAction(it, source)
        }
    }

    private val popupActionListener: PopupActionListener by lazy {
        popup.listener
    }

    // This will be called EXACTLY ONCE
    override fun onCreateView(): View {
        updateCurrentInputMethod(fcitx.runImmediately { inputMethodEntryCached })
        keyboardView = context.frameLayout(R.id.keyboard_view)
        attachLayout(layoutState.currentLayout)
        return keyboardView
    }

    private fun detachCurrentLayout() {
        currentKeyboard?.also {
            it.onDetach()
            keyboardView.removeView(it)
            it.keyActionListener = null
            it.popupActionListener = null
        }
    }

    private fun attachLayout(target: String) {
        currentKeyboardName = target
        layoutState.currentLayout = target
        getOrCreateKeyboard(target)?.let {
            it.keyActionListener = keyActionListener
            it.popupActionListener = popupActionListener
            it.setFloatingGboardSideKeyStyle(floatingGboardSideKeyStyle)
            keyboardView.apply { add(it, lParams(matchParent, matchParent)) }
            it.setTextScale(currentTextScale)
            it.onAttach()
            it.onReturnDrawableUpdate(returnKeyDrawable.resourceId)
            val inputMethod = fcitx.runImmediately { inputMethodEntryCached }
            updateCurrentInputMethod(inputMethod)
            it.onInputMethodUpdate(inputMethod)
            // The cached entry may be stale (e.g. after renaming the custom
            // shuangpin scheme in settings). Refresh asynchronously; the
            // emitted IMChangeEvent corrects the space label when done.
            fcitx.runIfReady { refreshImEntry() }
            // A keyboard hidden during an encoding change still has its previous compose state.
            updateCompositionState(force = true)
        }
    }

    fun switchLayout(to: String, remember: Boolean = true) {
        val target = to.ifEmpty { lastSymbolType }
        ContextCompat.getMainExecutor(service).execute {
            if (!layoutState.isCurrentWindow(layoutGeneration)) return@execute
            if (remember) {
                layoutState.manuallySelected = true
            }
            if (target == TextKeyboard.Name || target == NumberKeyboard.Name) {
                if (remember && target != TextKeyboard.Name) {
                    lastSymbolType = target
                }
                if (target == currentKeyboardName) return@execute
                detachCurrentLayout()
                attachLayout(target)
                if (windowManager.isAttached(this)) {
                    notifyBarLayoutChanged()
                }
            } else {
                val pickerKey = PickerWindow.Key.ofName(target) ?: PickerWindow.Key.Symbol
                if (remember) {
                    lastSymbolType = pickerKey.name
                }
                windowManager.attachWindow(pickerKey)
            }
        }
    }

    fun toggleNumberKeyboard() {
        switchLayout(toggledNumberKeyboardLayout(currentKeyboardName))
    }

    override fun onStartInput(info: EditorInfo, capFlags: CapabilityFlags, restarting: Boolean) {
        preeditEmpty = true
        hasVisibleCandidates = false
        updateCurrentInputMethod(fcitx.runImmediately { inputMethodEntryCached })
        // Cached entry may be stale after per-IM appearance settings changed
        // in settings pages; refresh asynchronously and let the emitted
        // IMChangeEvent correct the keyboard state (e.g. space label).
        fcitx.runIfReady { refreshImEntry() }
        // Reset composition visuals even when the target layout is unchanged,
        // because switchLayout skips re-attach for the same layout and
        // updateCompositionState would early-return on equal state.
        if (composingState) {
            composingState = false
            composingHasPreedit = false
            currentKeyboard?.onCompositionStateChanged(false)
            service.inputView?.requestBlurRefresh(retryFrames = 2, hierarchyChanged = true)
        }
        val targetLayout = layoutState.layoutOnStartInput(
            inputType = info.inputType,
            restarting = restarting,
        )
        switchLayout(targetLayout, remember = false)
        updateCompositionState()
    }

    override fun onImeUpdate(ime: InputMethodEntry) {
        updateCurrentInputMethod(ime)
        currentKeyboard?.onInputMethodUpdate(ime)
        updateCompositionState()
    }

    override fun onPunctuationUpdate(mapping: Map<String, String>) {
        punctuationMapping = mapping
        currentKeyboard?.onPunctuationUpdate(mapping)
    }

    override fun onReturnKeyDrawableUpdate(resourceId: Int) {
        currentKeyboard?.onReturnDrawableUpdate(resourceId)
    }

    override fun onPreeditEmptyStateUpdate(empty: Boolean) {
        preeditEmpty = empty
        updateCompositionState()
    }

    override fun onCandidateUpdate(data: FcitxEvent.CandidateListEvent.Data) {
        hasVisibleCandidates = hasVisibleCandidateContent(data.candidates)
        updateCompositionState()
    }

    override fun onAttached() {
        currentKeyboard?.let {
            it.keyActionListener = keyActionListener
            it.popupActionListener = popupActionListener
            it.onAttach()
        }
        notifyBarLayoutChanged()
        service.inputView?.requestBlurRefresh(retryFrames = 8)
    }

    override fun onDetached() {
        currentKeyboard?.let {
            it.onDetach()
            it.keyActionListener = null
            it.popupActionListener = null
        }
        popup.dismissAll()
    }

    // Call this when
    // 1) the keyboard window was newly attached
    // 2) currently keyboard window is attached and switchLayout was used
    private fun notifyBarLayoutChanged() {
        bar.onKeyboardLayoutSwitched(currentKeyboardName == NumberKeyboard.Name)
    }

    fun updateBounds() {
        currentKeyboard?.updateBounds()
    }

    fun currentKeyBoundsInKeyboard(): List<android.graphics.Rect> {
        return currentKeyboard?.keyBoundsInKeyboard() ?: emptyList()
    }

    fun setTextScale(scale: Float) {
        currentTextScale = scale
        keyboards.values.forEach { it.setTextScale(scale) }
    }

    fun configureAuxiliaryKeyboard(keyboard: BaseKeyboard) {
        keyboard.setTextScale(currentTextScale)
        keyboard.setHorizontalGapScale(currentHorizontalGapScale)
        keyboard.setFloatingGboardSideKeyStyle(floatingGboardSideKeyStyle)
        keyboard.onReturnDrawableUpdate(returnKeyDrawable.resourceId)
        currentInputMethod?.let(keyboard::onInputMethodUpdate)
        keyboard.onPunctuationUpdate(punctuationMapping)
        keyboard.onCompositionStateChanged(composingState, composingHasPreedit)
    }

    fun setHorizontalGapScale(scale: Float) {
        val target = scale.coerceIn(0.5f, 1f)
        currentHorizontalGapScale = target
        currentKeyboard?.setHorizontalGapScale(target)
    }

    fun setFloatingGboardSideKeyStyle(enabled: Boolean) {
        if (floatingGboardSideKeyStyle == enabled) return
        floatingGboardSideKeyStyle = enabled
        keyboards.values.forEach { it.setFloatingGboardSideKeyStyle(enabled) }
    }
}
