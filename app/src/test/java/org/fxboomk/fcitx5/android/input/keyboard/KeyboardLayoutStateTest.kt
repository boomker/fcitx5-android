/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.keyboard

import android.text.InputType
import org.fxboomk.fcitx5.android.input.EditorSessionTracker
import org.fxboomk.fcitx5.android.input.picker.PickerWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class KeyboardLayoutStateTest {
    private val textEditor = EditorSessionTracker.Editor(
        "test.editor", 1, InputType.TYPE_CLASS_TEXT, 0
    )

    private fun selectedNumberState() = KeyboardLayoutState().apply {
        onStartInput(textEditor, restarting = false)
        currentLayout = NumberKeyboard.Name
        manuallySelected = true
    }

    @Test
    fun rotationKeepsNumberPanelThroughFrameworkAndActivityRestarts() {
        val state = selectedNumberState()
        repeat(2) {
            state.onConfigurationChanged(textEditor)
            state.onStartInput(textEditor, restarting = true)
            assertEquals(NumberKeyboard.Name, state.layoutOnStartInput(textEditor.inputType, false))
            state.onStartInput(textEditor, restarting = false)
            repeat(2) {
                assertEquals(NumberKeyboard.Name, state.layoutOnStartInput(textEditor.inputType, false))
            }
        }
    }

    @Test
    fun rotationAlsoKeepsTextPanelManuallySelectedInNumberEditor() {
        val editor = textEditor.copy(inputType = InputType.TYPE_CLASS_NUMBER)
        val state = KeyboardLayoutState().apply {
            onStartInput(editor, restarting = false)
            currentLayout = TextKeyboard.Name
            manuallySelected = true
            onConfigurationChanged(editor)
            onStartInput(editor, restarting = true)
            onStartInput(editor, restarting = false)
        }
        assertEquals(TextKeyboard.Name, state.layoutOnStartInput(editor.inputType, false))
    }

    @Test
    fun nextFreshInputResetsSelectionEvenWithTheSameEditorId() {
        val state = selectedNumberState().apply {
            onConfigurationChanged(textEditor)
            onStartInput(textEditor, restarting = true)
            onStartInput(textEditor, restarting = false)
        }
        assertEquals(NumberKeyboard.Name, state.layoutOnStartInput(textEditor.inputType, false))
        state.onStartInput(textEditor, restarting = false)
        assertEquals(TextKeyboard.Name, state.layoutOnStartInput(textEditor.inputType, false))
        assertFalse(state.manuallySelected)
    }

    @Test
    fun aDifferentEditorCannotInheritTheRotationSelection() {
        listOf(
            textEditor.copy(packageName = "another.editor"),
            textEditor.copy(fieldId = 2),
            textEditor.copy(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
            textEditor.copy(imeOptions = 6),
        ).forEach { editor ->
            val state = selectedNumberState().apply {
                onConfigurationChanged(textEditor)
                onStartInput(editor, restarting = false)
            }
            assertEquals(TextKeyboard.Name, state.layoutOnStartInput(editor.inputType, false))
            assertFalse(state.manuallySelected)
        }
    }

    @Test
    fun userCanChangePanelAfterRotatingWithoutAnOldSelectionBeingReapplied() {
        val state = selectedNumberState().apply {
            onConfigurationChanged(textEditor)
            onStartInput(textEditor, restarting = false)
            currentLayout = TextKeyboard.Name
        }
        assertEquals(TextKeyboard.Name, state.layoutOnStartInput(textEditor.inputType, false))
    }

    @Test
    fun disconnectClearsAnUnconsumedRotationRestart() {
        val state = selectedNumberState().apply {
            onConfigurationChanged(textEditor)
            onStartInput(textEditor, restarting = true)
        }
        assertEquals(NumberKeyboard.Name, state.layoutOnStartInput(textEditor.inputType, true))
        state.onUnbindInput()
        state.onStartInput(textEditor, restarting = false)
        assertEquals(TextKeyboard.Name, state.layoutOnStartInput(textEditor.inputType, false))
        assertFalse(state.manuallySelected)
    }

    @Test
    fun ordinaryRestartAndFreshNumberInputsKeepTheirExistingBehavior() {
        val state = selectedNumberState()
        state.onStartInput(textEditor, restarting = true)
        assertEquals(NumberKeyboard.Name, state.layoutOnStartInput(textEditor.inputType, true))
        val editor = textEditor.copy(fieldId = 2, inputType = InputType.TYPE_CLASS_NUMBER)
        state.currentLayout = TextKeyboard.Name
        state.onStartInput(editor, restarting = false)
        assertEquals(NumberKeyboard.Name, state.layoutOnStartInput(editor.inputType, false))
        assertFalse(state.manuallySelected)
    }

    @Test
    fun rotationKeepsEachPickerThroughFrameworkAndActivityRestarts() {
        PickerWindow.Key.entries.forEach { picker ->
            val state = selectedNumberState().apply { currentPicker = picker }
            repeat(2) {
                state.onConfigurationChanged(textEditor)
                state.onStartInput(textEditor, restarting = true)
                assertEquals(picker, state.pickerOnStartInput(true, resetOnFocusChange = true))
                state.onStartInput(textEditor, restarting = false)
                repeat(2) {
                    assertEquals(picker, state.pickerOnStartInput(false, resetOnFocusChange = true))
                }
            }
        }
    }

    @Test
    fun nextFreshInputResetsPickerEvenWithTheSameEditorId() {
        val state = selectedNumberState().apply {
            currentPicker = PickerWindow.Key.Symbol
            onConfigurationChanged(textEditor)
            onStartInput(textEditor, restarting = true)
            onStartInput(textEditor, restarting = false)
        }
        assertEquals(PickerWindow.Key.Symbol, state.pickerOnStartInput(false, true))
        state.onStartInput(textEditor, restarting = false)
        assertNull(state.pickerOnStartInput(false, resetOnFocusChange = false))
        assertNull(state.currentPicker)
    }

    @Test
    fun aDifferentEditorCannotInheritTheRotationPicker() {
        listOf(
            textEditor.copy(packageName = "another.editor"),
            textEditor.copy(fieldId = 2),
            textEditor.copy(inputType = InputType.TYPE_CLASS_NUMBER),
            textEditor.copy(imeOptions = 6),
        ).forEach { editor ->
            val state = selectedNumberState().apply {
                currentPicker = PickerWindow.Key.Emoji
                onConfigurationChanged(textEditor)
                onStartInput(editor, restarting = false)
            }
            assertNull(state.pickerOnStartInput(false, resetOnFocusChange = false))
            assertNull(state.currentPicker)
        }
    }

    @Test
    fun ordinaryPickerRestartsStillHonorFocusResetPreference() {
        val state = selectedNumberState().apply { currentPicker = PickerWindow.Key.Emoji }
        state.onStartInput(textEditor, restarting = true)
        assertEquals(PickerWindow.Key.Emoji, state.pickerOnStartInput(true, resetOnFocusChange = false))
        assertNull(state.pickerOnStartInput(true, resetOnFocusChange = true))
        assertNull(state.currentPicker)
    }

    @Test
    fun userCanChangeOrLeavePickerAfterRotating() {
        val state = selectedNumberState().apply {
            currentPicker = PickerWindow.Key.Symbol
            onConfigurationChanged(textEditor)
            onStartInput(textEditor, restarting = false)
            currentPicker = PickerWindow.Key.Emoji
        }
        assertEquals(PickerWindow.Key.Emoji, state.pickerOnStartInput(false, true))
        state.currentPicker = null
        assertNull(state.pickerOnStartInput(false, true))
    }

    @Test
    fun disconnectClearsPickerAndPendingConfiguration() {
        val state = selectedNumberState().apply {
            currentPicker = PickerWindow.Key.Kaomoji
            onConfigurationChanged(textEditor)
            onStartInput(textEditor, restarting = true)
            onUnbindInput()
        }
        assertNull(state.currentPicker)
        state.onStartInput(textEditor, restarting = false)
        assertNull(state.pickerOnStartInput(false, resetOnFocusChange = false))
    }
}
