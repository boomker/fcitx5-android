/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.keyboard

import org.fxboomk.fcitx5.android.input.EditorSessionTracker
import org.fxboomk.fcitx5.android.input.picker.PickerGroupSelection
import org.fxboomk.fcitx5.android.input.picker.PickerWindow

/** The selected panel outlives input views, but remains scoped to the current editor. */
internal class KeyboardLayoutState {
    var currentLayout = TextKeyboard.Name
    var manuallySelected = false
    var currentPicker: PickerWindow.Key? = null
    val pickerGroupSelections = mutableMapOf<PickerWindow.Key, PickerGroupSelection>()

    private var configurationEditor: EditorSessionTracker.Editor? = null
    private var configurationRestartPending = false
    private var continuingConfiguration = false
    private var windowGeneration = 0

    fun bindWindow(): Int = ++windowGeneration

    fun isCurrentWindow(generation: Int): Boolean = generation == windowGeneration

    fun onConfigurationChanged(editor: EditorSessionTracker.Editor?) {
        configurationEditor = editor
        configurationRestartPending = editor != null
        continuingConfiguration = editor != null
    }

    fun onStartInput(editor: EditorSessionTracker.Editor, restarting: Boolean) {
        // The framework restarts first; a recreated activity can then reconnect with false.
        continuingConfiguration = editor == configurationEditor &&
            (restarting || configurationRestartPending)
        if (!restarting) configurationRestartPending = false
        if (!continuingConfiguration) {
            configurationEditor = null
            configurationRestartPending = false
            if (!restarting) currentPicker = null
        }
    }

    fun onUnbindInput() {
        configurationEditor = null
        configurationRestartPending = false
        continuingConfiguration = false
        currentPicker = null
    }

    fun pickerOnStartInput(restarting: Boolean, resetOnFocusChange: Boolean): PickerWindow.Key? {
        if (!continuingConfiguration && (resetOnFocusChange || !restarting)) {
            currentPicker = null
        }
        return currentPicker
    }

    fun layoutOnStartInput(inputType: Int, restarting: Boolean): String {
        val keepSelection = restarting || continuingConfiguration
        val target = keyboardLayoutOnStartInput(
            inputType, currentLayout, keepSelection, manuallySelected
        )
        if (!keepSelection) manuallySelected = false
        return target
    }
}
