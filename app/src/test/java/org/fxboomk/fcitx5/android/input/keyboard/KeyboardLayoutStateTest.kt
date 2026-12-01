/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.keyboard

import android.text.InputType
import org.fxboomk.fcitx5.android.input.EditorSessionTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
