/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.action

import org.fxboomk.fcitx5.android.input.assistant.AiAssistant
import android.content.Intent
import android.content.Context
import android.app.SearchManager
import android.net.Uri
import android.view.KeyEvent
import android.view.View
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.CapabilityFlag
import org.fxboomk.fcitx5.android.core.CapabilityFlags
import org.fxboomk.fcitx5.android.core.SubtypeManager
import org.fxboomk.fcitx5.android.daemon.FcitxConnection
import org.fxboomk.fcitx5.android.daemon.launchOnReady
import org.fxboomk.fcitx5.android.data.clipboard.ClipboardManager
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.data.theme.ThemeManager
import org.fxboomk.fcitx5.android.input.FcitxInputMethodService
import org.fxboomk.fcitx5.android.input.clipboard.ClipboardWindow
import org.fxboomk.fcitx5.android.input.config.ButtonsLayoutConfig
import org.fxboomk.fcitx5.android.input.dialog.AddMoreInputMethodsPrompt
import org.fxboomk.fcitx5.android.input.dialog.InputMethodPickerDialog
import org.fxboomk.fcitx5.android.input.editing.TextEditingWindow
import org.fxboomk.fcitx5.android.input.editing.GestureEditingMode
import org.fxboomk.fcitx5.android.input.editing.GestureEditingWindow
import org.fxboomk.fcitx5.android.input.bar.ui.ToolButton
import org.fxboomk.fcitx5.android.input.keyboard.LangSwitchBehavior
import org.fxboomk.fcitx5.android.input.keyboard.KeyboardWindow
import org.fxboomk.fcitx5.android.input.keyboard.TextKeyboard
import org.fxboomk.fcitx5.android.input.keyboard.switchToEnglishInputMode
import org.fxboomk.fcitx5.android.input.picker.PickerWindow
import org.fxboomk.fcitx5.android.input.status.StatusAreaWindow
import org.fxboomk.fcitx5.android.input.status.KeyboardArrangementWindow
import org.fxboomk.fcitx5.android.input.status.KeyboardLayoutProfileWindow
import org.fxboomk.fcitx5.android.input.voice.VoiceInputProviderManager
import org.fxboomk.fcitx5.android.input.voice.VoiceInputTrigger
import org.fxboomk.fcitx5.android.input.wm.InputWindowManager
import org.fxboomk.fcitx5.android.ui.main.settings.SettingsRoute
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.ButtonsCustomizerActivity
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.FontsetEditorActivity
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.TextKeyboardLayoutEditorActivity
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.TextKeyboardLayoutProfileManagerActivity
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.dialog.TextKeyboardLayoutProfilePickerActivity
import org.fxboomk.fcitx5.android.utils.AppUtil
import org.fxboomk.fcitx5.android.utils.InputMethodUtil
import org.fxboomk.fcitx5.android.utils.buildDocumentsProviderIntent
import org.fxboomk.fcitx5.android.utils.switchToNextIME
import org.fxboomk.fcitx5.android.utils.toast

/**
 * Represents a configurable button action that can be used in Kawaii Bar, Status Area, or keyboard.
 */
sealed class ButtonAction {
    /**
     * Unique identifier for this button action.
     */
    abstract val id: String

    /**
     * Default icon resource for this button.
     */
    @get:DrawableRes
    abstract val defaultIcon: Int

    /**
     * Default label string resource for this button.
     */
    abstract val defaultLabelRes: Int

    /** Picker labels distinguish opening a panel from opening its settings. */
    val macroEditorLabelRes: Int
        get() = when (id) {
            "more" -> R.string.macro_editor_app_action_status_area_menu
            "settings_clipboard" -> R.string.macro_editor_app_action_clipboard_settings
            "settings_advanced" -> R.string.macro_editor_app_action_advanced_settings
            else -> defaultLabelRes
        }

    /**
     * Execute the action.
     * @param context Android context
     * @param service Input method service
     * @param fcitx Fcitx connection
     * @param windowManager Window manager for attaching/detaching windows
     * @param view The view that triggered this action (for popup menus, etc.)
     * @param onActionComplete Callback to be invoked after action is completed
     */
    abstract fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View? = null,
        onActionComplete: (() -> Unit)? = null
    )

    /**
     * Check if this button should be active (highlighted).
     * @param service Input method service
     * @return true if the button should be shown as active
     */
    open fun isActive(service: FcitxInputMethodService): Boolean = false

    /**
     * Long press action for this button, if different from short press.
     * @param context Android context
     * @param service Input method service
     * @param fcitx Fcitx connection
     * @param windowManager Window manager
     * @param view The view that triggered this action
     */
    open fun onLongPress(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View
    ) {
        // Default: no long press action
    }

    companion object {
        /**
         * Get a ButtonAction by its ID.
         * @param id The button ID
         * @return The corresponding ButtonAction, or null if not found
         */
        fun fromId(id: String): ButtonAction? = allActions.find { it.id == id }

        /**
         * All available button actions.
         */
        val allActions: List<ButtonAction> by lazy {
            listOf(
                UndoAction,
                RedoAction,
                CursorMoveAction,
                TextSelectionAction,
                CursorMovementAction,
                FloatingToggleAction,
                AiCandidatesAction,
                AiAssistantAction,
                ClipboardAction,
                ThemeToggleAction,
                NumberKeyboardAction,
                SymbolKeyboardAction,
                VoiceInputAction,
                LanguageSwitchAction,
                ThemeAction,
                ToolbarCustomizeAction,
                MoreAction,
                InputMethodOptionsAction,
                ReloadConfigAction,
                VirtualKeyboardAction,
                KeyboardLayoutAction,
                KeyboardArrangementAction,
                OneHandedKeyboardAction,
                AdjustKeyboardHeightAction,
                SearchAction,
                BrowseUserDataDirAction,
                SettingsGlobalOptionsAction,
                SettingsInputMethodsAction,
                SettingsCandidatesWindowAction,
                SettingsClipboardSettingsAction,
                SettingsSymbolSettingsAction,
                SettingsPluginSettingsAction,
                SettingsLlmAction,
                SettingsAdvancedAction,
                SettingsDeveloperAction,
                SettingsAboutAction,
                SettingsLicenseAction,
                EditTextKeyboardLayoutAction,
                TextKeyboardLayoutFileSelectAction,
                TextKeyboardLayoutManageAction,
                EditFontsetAction,
                HideKeyboardAction,
                ClipboardSearchAction,
                InputMethodPickerAction,
            )
        }

        /**
         * Actions exposed by macro editor as "app actions".
         */
        val macroEditorActions: List<ButtonAction> get() = allActions

        fun sortedMacroEditorActions(context: Context): List<ButtonAction> = macroEditorActions.sortedBy {
            val label = context.getString(it.macroEditorLabelRes)
            label.codePointCount(0, label.length)
        }

        /**
         * Button actions available for Kawaii Bar.
         */
        val kawaiiBarActions: List<ButtonAction> by lazy {
            listOf(
                UndoAction,
                RedoAction,
                CursorMoveAction,
                FloatingToggleAction,
                AiCandidatesAction,
                ClipboardAction,
                ThemeToggleAction,
                NumberKeyboardAction,
                SymbolKeyboardAction,
                VoiceInputAction,
                AiAssistantAction,
                SearchAction
            )
        }

        /**
         * Button actions available for Status Area.
         */
        val statusAreaActions: List<ButtonAction> by lazy {
            listOf(
                TextSelectionAction,
                CursorMovementAction,
                LanguageSwitchAction,
                ThemeAction,
                ToolbarCustomizeAction,
                InputMethodOptionsAction,
                ReloadConfigAction,
                VirtualKeyboardAction,
                KeyboardLayoutAction,
                KeyboardArrangementAction,
                OneHandedKeyboardAction,
                AdjustKeyboardHeightAction,
                MoreAction,
                SearchAction
            )
        }

        /**
         * All actions that can be added to either section.
         */
        val allConfigurableActions: List<ButtonAction> by lazy {
            kawaiiBarActions + statusAreaActions
        }
    }
}

data object SearchAction : ButtonAction() {
    override val id = "search"
    override val defaultIcon = R.drawable.ic_baseline_search_24
    override val defaultLabelRes = R.string.search

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        val webSearch = Intent(Intent.ACTION_WEB_SEARCH).apply {
            putExtra(SearchManager.QUERY, "")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (webSearch.resolveActivity(context.packageManager) != null) {
            context.startActivity(webSearch)
        } else {
            val browser = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.google.com/search?q=")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(browser)
        }
    }
}

// Kawaii Bar Actions

data object UndoAction : ButtonAction() {
    override val id = "undo"
    override val defaultIcon = R.drawable.ic_baseline_undo_24
    override val defaultLabelRes = R.string.undo

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        if (!service.undoLastAiCommit()) {
            service.sendCombinationKeyEvents(KeyEvent.KEYCODE_Z, ctrl = true)
        }
    }
}

data object RedoAction : ButtonAction() {
    override val id = "redo"
    override val defaultIcon = R.drawable.ic_baseline_redo_24
    override val defaultLabelRes = R.string.redo

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        service.sendCombinationKeyEvents(KeyEvent.KEYCODE_Z, ctrl = true, shift = true)
    }
}

data object CursorMoveAction : ButtonAction() {
    override val id = "cursor_move"
    override val defaultIcon = R.drawable.ic_cursor_move
    override val defaultLabelRes = R.string.text_editing

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        windowManager.attachWindow(TextEditingWindow())
    }
}

data object TextSelectionAction : ButtonAction() {
    override val id = "text_selection"
    override val defaultIcon = R.drawable.ic_gesture_select_24
    override val defaultLabelRes = R.string.text_selection

    override fun execute(context: Context, service: FcitxInputMethodService, fcitx: FcitxConnection,
        windowManager: InputWindowManager, view: View?, onActionComplete: (() -> Unit)?) {
        windowManager.attachWindow(GestureEditingWindow(GestureEditingMode.Selection))
        onActionComplete?.invoke()
    }
}

data object CursorMovementAction : ButtonAction() {
    override val id = "cursor_movement"
    override val defaultIcon = R.drawable.ic_cursor_move_character_24
    override val defaultLabelRes = R.string.cursor_movement

    override fun execute(context: Context, service: FcitxInputMethodService, fcitx: FcitxConnection,
        windowManager: InputWindowManager, view: View?, onActionComplete: (() -> Unit)?) {
        windowManager.attachWindow(GestureEditingWindow(GestureEditingMode.Cursor))
        onActionComplete?.invoke()
    }
}

data object HideKeyboardAction : ButtonAction() {
    override val id = "hide_keyboard"
    override val defaultIcon = R.drawable.ic_keyboard_hide_24
    override val defaultLabelRes = R.string.hide_keyboard

    override fun execute(context: Context, service: FcitxInputMethodService, fcitx: FcitxConnection,
        windowManager: InputWindowManager, view: View?, onActionComplete: (() -> Unit)?) {
        service.requestHideSelf(0)
        onActionComplete?.invoke()
    }
}

data object FloatingToggleAction : ButtonAction() {
    override val id = "floating_toggle"
    override val defaultIcon = R.drawable.ic_floating_toggle_24
    override val defaultLabelRes = R.string.floating_keyboard

    override fun isActive(service: FcitxInputMethodService): Boolean {
        return service.inputView?.isFloating == true
    }

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        val inputView = service.inputView ?: return
        if (inputView.isAdjustingMode) {
            inputView.exitAdjustingMode()
        } else {
            inputView.toggleFloatingMode()
        }
        onActionComplete?.invoke()
    }

    override fun onLongPress(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View
    ) {
        service.inputView?.enterAdjustingMode()
    }

}

data object ClipboardAction : ButtonAction() {
    override val id = "clipboard"
    override val defaultIcon = R.drawable.ic_clipboard
    override val defaultLabelRes = R.string.clipboard

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        service.inputView?.let { inputView ->
            if (inputView.clipboardSearchActive) {
                inputView.closeClipboardSearch()
                return
            }
        }
        val returnWindow = windowManager.currentWindowOrNull() as? GestureEditingWindow
        windowManager.attachWindow(ClipboardWindow(returnWindow))
    }

    override fun onLongPress(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View
    ) {
        service.inputView?.openClipboardSearch()
    }
}

data object ClipboardSearchAction : ButtonAction() {
    override val id = "clipboard_search"
    override val defaultIcon = R.drawable.ic_baseline_search_24
    override val defaultLabelRes = R.string.clipboard_search_title

    override fun execute(context: Context, service: FcitxInputMethodService, fcitx: FcitxConnection,
        windowManager: InputWindowManager, view: View?, onActionComplete: (() -> Unit)?) {
        service.inputView?.openClipboardSearch()
        onActionComplete?.invoke()
    }
}

data object AiCandidatesAction : ButtonAction() {
    override val id = "ai_candidates"
    override val defaultIcon = R.drawable.ic_baseline_auto_awesome_24
    override val defaultLabelRes = R.string.ai_clip_title

    override fun isActive(service: FcitxInputMethodService): Boolean {
        return service.inputView?.isAiSuggestionPanelVisible() == true
    }

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        (view as? ToolButton)?.iconAnimate()
            ?.rotationBy(180f)
            ?.setDuration(160L)
            ?.withEndAction { view.iconRotation = 0f }
            ?.start()
        service.inputView?.openAiSuggestionPanel()
        onActionComplete?.invoke()
    }

    override fun onLongPress(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View
    ) {
        service.inputView?.showAiCandidateActionMenu(view)
    }
}

data object ThemeToggleAction : ButtonAction() {
    override val id = "theme_toggle"
    override val defaultIcon = R.drawable.ic_theme_light_dark_24
    override val defaultLabelRes = R.string.toggle_day_night_theme

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        ThemeManager.toggleConfiguredDayNightTheme()
        onActionComplete?.invoke()
    }

    override fun onLongPress(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View
    ) {
        AppUtil.launchMainToThemeList(context)
    }
}

data object NumberKeyboardAction : ButtonAction() {
    override val id = "number_keyboard"
    override val defaultIcon = R.drawable.ic_number_pad
    override val defaultLabelRes = R.string.number_keyboard

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        (windowManager.getEssentialWindow(KeyboardWindow) as KeyboardWindow).toggleNumberKeyboard()
        ContextCompat.getMainExecutor(service).execute {
            windowManager.attachWindow(KeyboardWindow)
            onActionComplete?.invoke()
        }
    }
}

data object SymbolKeyboardAction : ButtonAction() {
    override val id = "symbol_keyboard"
    override val defaultIcon = R.drawable.ic_baseline_emoji_symbols_24
    override val defaultLabelRes = R.string.symbol_keyboard

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        if ((windowManager.currentWindowOrNull() as? PickerWindow)?.key == PickerWindow.Key.Symbol) {
            (windowManager.getEssentialWindow(KeyboardWindow) as KeyboardWindow)
                .switchLayout(TextKeyboard.Name)
            ContextCompat.getMainExecutor(service).execute {
                windowManager.attachWindow(KeyboardWindow)
                onActionComplete?.invoke()
            }
        } else {
            windowManager.attachWindow(PickerWindow.Key.Symbol)
            onActionComplete?.invoke()
        }
    }
}

data object VoiceInputAction : ButtonAction() {
    override val id = "voice_input"
    override val defaultIcon = R.drawable.ic_baseline_keyboard_voice_24
    override val defaultLabelRes = R.string.voice_input

    private fun resolveProviderId(service: FcitxInputMethodService): String? {
        val preferred = AppPrefs.getInstance().keyboard.preferredVoiceInput.getValue()
        return preferred.takeIf {
            VoiceInputProviderManager.isProviderId(it) && VoiceInputProviderManager.hasProvider(it, service)
        }
    }

    override fun isActive(service: FcitxInputMethodService): Boolean =
        resolveProviderId(service) != null && VoiceInputProviderManager.isActive()

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        // Respect password fields the same way the space-key long press does.
        val capFlags = service.currentInputEditorInfo?.let { CapabilityFlags.fromEditorInfo(it) }
        if (capFlags?.has(CapabilityFlag.Password) == true) return
        // In-app provider: a second tap is an explicit stop/cancel request.
        resolveProviderId(service)?.let { providerId ->
            if (VoiceInputProviderManager.shouldStopOnTap(VoiceInputProviderManager.isActive())) {
                VoiceInputProviderManager.stop(service)
            } else {
                VoiceInputProviderManager.toggle(service, providerId, VoiceInputTrigger.ToolbarTap)
            }
            onActionComplete?.invoke()
            return
        }
        // Otherwise hand off to the preferred system voice input IME.
        val (id, subtype) = InputMethodUtil
            .findVoiceSubtype(AppPrefs.getInstance().keyboard.preferredVoiceInput.getValue())
            ?: run {
                context.toast(R.string.voice_error_not_available)
                return
            }
        InputMethodUtil.switchInputMethod(service, id, subtype)
        onActionComplete?.invoke()
    }
}

data object MoreAction : ButtonAction() {
    override val id = "more"
    override val defaultIcon = R.drawable.ic_baseline_more_horiz_24
    override val defaultLabelRes = R.string.status_area

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        windowManager.attachWindow(StatusAreaWindow())
        onActionComplete?.invoke()
    }
}

// Status Area Actions

data object ToolbarCustomizeAction : ButtonAction() {
    override val id = ButtonsLayoutConfig.TOOLBAR_CUSTOMIZE_ID
    override val defaultIcon = R.drawable.ic_baseline_tune_24
    override val defaultLabelRes = R.string.toolbar_customize

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        context.startActivity(Intent(context, ButtonsCustomizerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}

data object LanguageSwitchAction : ButtonAction() {
    override val id = "language_switch"
    override val defaultIcon = R.drawable.ic_baseline_language_24
    override val defaultLabelRes = R.string.language_switch

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        val behavior = AppPrefs.getInstance().keyboard.langSwitchKeyBehavior.getValue()
        when (behavior) {
            LangSwitchBehavior.Enumerate -> {
                fcitx.launchOnReady { f ->
                    if (f.enabledIme().size < 2) {
                        service.lifecycleScope.launch {
                            service.showDialog(AddMoreInputMethodsPrompt.build(context))
                        }
                    } else {
                        f.enumerateIme()
                    }
                }
            }
            LangSwitchBehavior.ToggleActivate -> {
                fcitx.launchOnReady { it.toggleIme() }
            }
            LangSwitchBehavior.NextInputMethodApp -> {
                service.switchToNextIME()
            }
            LangSwitchBehavior.SwitchToEnglish -> {
                fcitx.launchOnReady { it.switchToEnglishInputMode() }
            }
        }
    }

    override fun onLongPress(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View
    ) {
        fcitx.launchOnReady {
            service.lifecycleScope.launch {
                service.showDialog(InputMethodPickerDialog.build(
                    it, service, context,
                    AppPrefs.getInstance().keyboard.langSwitchKeyLongPressBehavior.getValue()
                ))
            }
        }
    }
}

data object InputMethodPickerAction : ButtonAction() {
    override val id = "input_method_picker"
    override val defaultIcon = R.drawable.ic_baseline_language_24
    override val defaultLabelRes = R.string.choose_input_method

    override fun execute(context: Context, service: FcitxInputMethodService, fcitx: FcitxConnection,
        windowManager: InputWindowManager, view: View?, onActionComplete: (() -> Unit)?) {
        fcitx.launchOnReady {
            service.lifecycleScope.launch {
                service.showDialog(InputMethodPickerDialog.build(
                    it, service, context,
                    AppPrefs.getInstance().keyboard.langSwitchKeyLongPressBehavior.getValue()
                ))
                onActionComplete?.invoke()
            }
        }
    }
}


data object ThemeAction : ButtonAction() {
    override val id = "theme"
    override val defaultIcon = R.drawable.ic_baseline_palette_24
    override val defaultLabelRes = R.string.theme

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        AppUtil.launchMainToThemeList(context)
    }
}

data object InputMethodOptionsAction : ButtonAction() {
    override val id = "input_method_options"
    override val defaultIcon = R.drawable.ic_baseline_language_24
    override val defaultLabelRes = R.string.input_method_options

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        fcitx.runImmediately { inputMethodEntryCached }.let {
            AppUtil.launchMainToInputMethodConfig(context, it.uniqueName, it.displayName)
        }
    }
}

data object ReloadConfigAction : ButtonAction() {
    override val id = "reload_config"
    override val defaultIcon = R.drawable.ic_baseline_sync_24
    override val defaultLabelRes = R.string.reload_config

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        fcitx.launchOnReady { f ->
            f.reloadConfig()
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                SubtypeManager.syncWith(f.enabledIme())
            }
            service.lifecycleScope.launch {
                android.widget.Toast.makeText(service, R.string.done, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }
}

data object VirtualKeyboardAction : ButtonAction() {
    override val id = "virtual_keyboard"
    override val defaultIcon = R.drawable.ic_baseline_keyboard_24
    override val defaultLabelRes = R.string.virtual_keyboard

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        AppUtil.launchMainToKeyboard(context)
    }
}

data object KeyboardLayoutAction : ButtonAction() {
    override val id = ButtonsLayoutConfig.KEYBOARD_LAYOUT_ID
    override val defaultIcon = R.drawable.ic_baseline_library_books_24
    override val defaultLabelRes = R.string.status_area_keyboard_layout

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        windowManager.attachWindow(KeyboardLayoutProfileWindow(onActionComplete))
    }
}

data object KeyboardArrangementAction : ButtonAction() {
    override val id = ButtonsLayoutConfig.KEYBOARD_ARRANGEMENT_ID
    override val defaultIcon = R.drawable.ic_baseline_keyboard_24
    override val defaultLabelRes = R.string.status_area_keyboard_arrangement

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        val ime = fcitx.runImmediately { inputMethodEntryCached }
        if (!KeyboardArrangementWindow.supports(ime)) {
            context.toast(R.string.keyboard_arrangement_unavailable)
            return
        }
        windowManager.attachWindow(KeyboardArrangementWindow(ime, onActionComplete))
    }
}

data object OneHandedKeyboardAction : ButtonAction() {
    override val id = "one_handed_keyboard"
    override val defaultIcon = R.drawable.ic_baseline_keyboard_tab_24
    override val defaultLabelRes = R.string.one_handed_keyboard

    override fun isActive(service: FcitxInputMethodService): Boolean {
        return service.isOneHandKeyboardEnabled()
    }

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        service.toggleOneHandKeyboard()
    }
}

data object AdjustKeyboardHeightAction : ButtonAction() {
    override val id = ButtonsLayoutConfig.KEYBOARD_HEIGHT_ADJUST_ID
    override val defaultIcon = R.drawable.ic_keyboard_height_adjust_24
    override val defaultLabelRes = R.string.adjust_keyboard_height

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        service.inputView?.let { inputView ->
            inputView.enterAdjustingMode()
            windowManager.attachWindow(KeyboardWindow)
            android.widget.Toast.makeText(
                context,
                R.string.keyboard_height_adjustment_hint,
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }
}

data object BrowseUserDataDirAction : ButtonAction() {
    override val id = "browse_user_data_dir"
    override val defaultIcon = R.drawable.ic_baseline_more_horiz_24
    override val defaultLabelRes = R.string.browse_user_data_dir

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        runCatching {
            context.startActivity(buildDocumentsProviderIntent())
        }.onFailure {
            context.toast(it)
        }
    }
}

data object SettingsGlobalOptionsAction : ButtonAction() {
    override val id = "settings_global_options"
    override val defaultIcon = R.drawable.ic_baseline_tune_24
    override val defaultLabelRes = R.string.global_options

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        AppUtil.launchMainToRoute(context, SettingsRoute.GlobalConfig)
    }
}

data object SettingsInputMethodsAction : ButtonAction() {
    override val id = "settings_input_methods"
    override val defaultIcon = R.drawable.ic_baseline_language_24
    override val defaultLabelRes = R.string.input_methods

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        AppUtil.launchMainToRoute(context, SettingsRoute.InputMethodList)
    }
}

data object SettingsCandidatesWindowAction : ButtonAction() {
    override val id = "settings_candidates_window"
    override val defaultIcon = R.drawable.ic_baseline_list_alt_24
    override val defaultLabelRes = R.string.keyboard_settings_candidates

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        AppUtil.launchMainToRoute(context, SettingsRoute.ThemeCandidateStyle)
    }
}

data object SettingsClipboardSettingsAction : ButtonAction() {
    override val id = "settings_clipboard"
    override val defaultIcon = R.drawable.ic_clipboard
    override val defaultLabelRes = R.string.clipboard

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        AppUtil.launchMainToRoute(context, SettingsRoute.Clipboard)
    }
}

data object SettingsSymbolSettingsAction : ButtonAction() {
    override val id = "settings_symbol"
    override val defaultIcon = R.drawable.ic_baseline_emoji_symbols_24
    override val defaultLabelRes = R.string.emoji_and_symbols

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        AppUtil.launchMainToRoute(context, SettingsRoute.Symbol)
    }
}

data object SettingsPluginSettingsAction : ButtonAction() {
    override val id = "settings_plugin"
    override val defaultIcon = R.drawable.ic_baseline_android_24
    override val defaultLabelRes = R.string.plugins

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        AppUtil.launchMainToRoute(context, SettingsRoute.Plugin)
    }
}

data object SettingsLlmAction : ButtonAction() {
    override val id = "settings_llm"
    override val defaultIcon = R.drawable.ic_baseline_auto_awesome_24
    override val defaultLabelRes = R.string.llm_settings_title

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        AppUtil.launchMainToRoute(context, SettingsRoute.Llm)
    }
}

data object SettingsAdvancedAction : ButtonAction() {
    override val id = "settings_advanced"
    override val defaultIcon = R.drawable.ic_baseline_more_horiz_24
    override val defaultLabelRes = R.string.advanced

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        AppUtil.launchMainToRoute(context, SettingsRoute.Advanced)
    }
}

data object SettingsDeveloperAction : ButtonAction() {
    override val id = "settings_developer"
    override val defaultIcon = R.drawable.ic_baseline_more_horiz_24
    override val defaultLabelRes = R.string.developer

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        AppUtil.launchMainToRoute(context, SettingsRoute.Developer)
    }
}

data object SettingsAboutAction : ButtonAction() {
    override val id = "settings_about"
    override val defaultIcon = R.drawable.ic_baseline_more_horiz_24
    override val defaultLabelRes = R.string.about

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        AppUtil.launchMainToRoute(context, SettingsRoute.About)
    }
}

data object SettingsLicenseAction : ButtonAction() {
    override val id = "settings_license"
    override val defaultIcon = R.drawable.ic_baseline_more_horiz_24
    override val defaultLabelRes = R.string.license

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        AppUtil.launchMainToRoute(context, SettingsRoute.License)
    }
}

data object EditTextKeyboardLayoutAction : ButtonAction() {
    override val id = "edit_text_keyboard_layout"
    override val defaultIcon = R.drawable.ic_baseline_keyboard_24
    override val defaultLabelRes = R.string.edit_text_keyboard_layout

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        context.startActivity(Intent(context, TextKeyboardLayoutEditorActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}

data object TextKeyboardLayoutFileSelectAction : ButtonAction() {
    override val id = "text_keyboard_layout_file_select"
    override val defaultIcon = R.drawable.ic_baseline_library_books_24
    override val defaultLabelRes = R.string.text_keyboard_layout_file_select_title

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        context.startActivity(Intent(context, TextKeyboardLayoutProfilePickerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}

data object TextKeyboardLayoutManageAction : ButtonAction() {
    override val id = "text_keyboard_layout_manage"
    override val defaultIcon = R.drawable.ic_baseline_settings_24
    override val defaultLabelRes = R.string.text_keyboard_layout_manage_title

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        context.startActivity(Intent(context, TextKeyboardLayoutProfileManagerActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}

data object EditFontsetAction : ButtonAction() {
    override val id = "edit_fontset"
    override val defaultIcon = R.drawable.ic_baseline_text_format_24
    override val defaultLabelRes = R.string.edit_fontset

    override fun execute(
        context: Context,
        service: FcitxInputMethodService,
        fcitx: FcitxConnection,
        windowManager: InputWindowManager,
        view: View?,
        onActionComplete: (() -> Unit)?
    ) {
        context.startActivity(Intent(context, FontsetEditorActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}

data object AiAssistantAction : ButtonAction() {
    override val id = "ai_assistant"
    override val defaultIcon = R.drawable.ic_flash_auto_24
    override val defaultLabelRes = R.string.ai_assistant
    override fun execute(context: Context, service: FcitxInputMethodService, fcitx: FcitxConnection,
        windowManager: InputWindowManager, view: View?, onActionComplete: (() -> Unit)?) {
        AiAssistant.open(service)
    }

    override fun onLongPress(context: Context, service: FcitxInputMethodService, fcitx: FcitxConnection,
        windowManager: InputWindowManager, view: View) {
        AiAssistant.configure(context)
    }
}
