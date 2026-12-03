/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.picker

import android.view.View
import android.view.ViewGroup
import androidx.core.view.allViews
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.data.theme.ThemePreset
import org.fxboomk.fcitx5.android.input.keyboard.CustomGestureView.Event
import org.fxboomk.fcitx5.android.input.keyboard.CustomGestureView.GestureType
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyActionListener
import org.fxboomk.fcitx5.android.input.keyboard.KeyDef
import org.fxboomk.fcitx5.android.input.keyboard.TextKeyView
import org.fxboomk.fcitx5.android.input.popup.PopupAction
import org.fxboomk.fcitx5.android.input.popup.PopupActionListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SymbolPanelPopupGestureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun slidingSelectsPopupItemAndDismissesPopup() {
        val result = onMain {
            val popupActions = mutableListOf<PopupAction>()
            val keyActions = mutableListOf<Pair<KeyAction, KeyActionListener.Source>>()
            val panel = createPanel(
                KeyActionListener { action, source -> keyActions += action to source },
                PopupActionListener { action ->
                    popupActions += action
                    if (action is PopupAction.TriggerAction) {
                        action.outAction = KeyAction.CommitAction("✓")
                    }
                }
            )
            try {
                val key = symbolKey(panel.root)
                val listener = requireNotNull(key.onGestureListener)
                val centerX = key.width / 2f
                val centerY = key.height / 2f

                listener.onGesture(key, event(GestureType.Down, centerX, centerY))
                assertFalse("The popup long press must allow subsequent move events", key.performLongClick())
                listener.onGesture(key, event(GestureType.Move, centerX + key.swipeThresholdX, centerY))
                listener.onGesture(key, event(GestureType.Up, centerX + key.swipeThresholdX, centerY))

                popupActions to keyActions
            } finally {
                panel.detach()
            }
        }

        assertEquals(
            listOf(
                PopupAction.ShowKeyboardAction::class,
                PopupAction.ChangeFocusAction::class,
                PopupAction.TriggerAction::class,
                PopupAction.DismissAction::class
            ),
            result.first.map { it::class }
        )
        assertEquals(
            listOf(KeyAction.CommitAction("✓") to KeyActionListener.Source.Popup),
            result.second
        )
    }

    @Test
    fun cancelledOrDismissedPopupDoesNotTriggerAnItem() {
        val result = onMain {
            val popupActions = mutableListOf<PopupAction>()
            val keyActions = mutableListOf<KeyAction>()
            val panel = createPanel(
                KeyActionListener { action, _ -> keyActions += action },
                PopupActionListener { action ->
                    popupActions += action
                    if (action is PopupAction.ChangeFocusAction) action.outResult = true
                    if (action is PopupAction.TriggerAction) {
                        action.outAction = KeyAction.CommitAction("must not commit")
                    }
                }
            )
            try {
                val key = symbolKey(panel.root)
                val listener = requireNotNull(key.onGestureListener)
                val centerX = key.width / 2f
                val centerY = key.height / 2f

                listener.onGesture(key, event(GestureType.Down, centerX, centerY))
                key.performLongClick()
                assertTrue(
                    "Leaving the popup must consume the gesture",
                    listener.onGesture(key, event(GestureType.Move, -key.width.toFloat(), centerY))
                )
                listener.onGesture(key, event(GestureType.Up, -key.width.toFloat(), centerY, consumed = true))

                popupActions.map { it::class } to keyActions
            } finally {
                panel.detach()
            }
        }

        assertEquals(
            listOf(
                PopupAction.ShowKeyboardAction::class,
                PopupAction.ChangeFocusAction::class,
                PopupAction.DismissAction::class
            ),
            result.first
        )
        assertTrue(result.second.isEmpty())
    }

    private fun createPanel(
        keyActionListener: KeyActionListener,
        popupActionListener: PopupActionListener
) = SymbolPanelUi(
        ctx = context,
        theme = ThemePreset.MaterialLight,
        catalogType = SymbolCatalogType.Symbols,
        columns = 8,
        textSize = 18f,
        policy = object : PickerPolicy {
            override fun filter(raw: String) = true
            override fun transform(raw: String) = raw
            override fun popup(raw: String) = KeyDef.Popup.Keyboard.Explicit(arrayOf("✓", "✕"))
            override fun invalidateKey() = Unit
        },
        keyActionListener = keyActionListener,
        popupActionListener = popupActionListener
    ).also { panel ->
        val width = 400
        val height = 400
        panel.root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        panel.root.layout(0, 0, width, height)
    }

    private fun symbolKey(root: View): TextKeyView =
        (root as ViewGroup).allViews.filterIsInstance<TextKeyView>()
            .first { it.swipeEnabled && it.onGestureListener != null }

    private fun event(
        type: GestureType,
        x: Float,
        y: Float,
        consumed: Boolean = false
    ) = Event(type, consumed, x, y, 0, 0, 0, 0)

    private fun <T> onMain(block: () -> T): T {
        val result = arrayOfNulls<Any?>(1)
        instrumentation.runOnMainSync { result[0] = block() }
        @Suppress("UNCHECKED_CAST")
        return result[0] as T
    }
}
