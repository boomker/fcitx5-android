/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.picker

import android.view.View
import android.view.ViewGroup
import androidx.core.view.allViews
import androidx.core.content.edit
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.FcitxKeyMapping
import org.fxboomk.fcitx5.android.core.KeySym
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.data.theme.ThemePreset
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyActionListener
import org.fxboomk.fcitx5.android.input.keyboard.NumberKeyboard
import org.fxboomk.fcitx5.android.input.keyboard.TextKeyboard
import org.fxboomk.fcitx5.android.input.popup.PopupActionListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SymbolPanelBottomBarTest {
    @Test
    fun bottomCornersReturnToKeyboardAndDelete() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val preference = AppPrefs.getInstance().symbols.symbolPanelStyle
            val savedStyle = preference.sharedPreferences.all[preference.key]
            val actions = mutableListOf<Pair<KeyAction, KeyActionListener.Source>>()
            preference.setValue(SymbolPanelStyle.BottomBar)
            try {
                val panel = SymbolPanelUi(
                    ctx = context,
                    theme = ThemePreset.MaterialLight,
                    catalogType = SymbolCatalogType.Symbols,
                    columns = 8,
                    textSize = 18f,
                    policy = DefaultPickerPolicy(),
                    keyActionListener = KeyActionListener { action, source -> actions += action to source },
                    popupActionListener = PopupActionListener { }
                )
                try {
                    val root = panel.root as ViewGroup
                    val numberKeyboard = NumberKeyboard(context, ThemePreset.MaterialLight)
                    val numberBack = numberKeyboard.allViews.first { it.tag == R.id.button_layout_switch }
                    val sizes = listOf(400 to 600, 800 to 400, 401 to 601)
                    for ((width, height) in sizes) {
                        root.measure(
                            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
                        )
                        root.layout(0, 0, width, height)
                        numberKeyboard.measure(
                            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
                        )
                        numberKeyboard.layout(0, 0, width, height)
                        val back = root.allViews.first {
                            it.contentDescription == context.getString(R.string.back_to_keyboard)
                        }
                        val delete = root.allViews.first {
                            it.contentDescription == context.getString(R.string.backspace)
                        }
                        val bar = back.parent as ViewGroup
                        assertEquals(bar, delete.parent)
                        assertEquals(0, back.left)
                        assertEquals(width, delete.right)
                        assertEquals(height, bar.bottom)
                        assertTrue(bar.top > 0)
                        assertEquals(
                            "ABC width must match the number keypad",
                            numberBack.width.toDouble(), back.width.toDouble(), 1.0
                        )
                        assertEquals(
                            "ABC height must match the number keypad",
                            numberBack.height.toDouble(), back.height.toDouble(), 1.0
                        )
                        assertEquals(back.width.toDouble(), delete.width.toDouble(), 1.0)
                        assertEquals(back.height, delete.height)
                        assertTrue(back.performClick())
                        assertTrue(delete.performClick())
                    }
                    val source = KeyActionListener.Source.Keyboard
                    val expected = listOf(
                        KeyAction.LayoutSwitchAction(TextKeyboard.Name) to source,
                        KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_BackSpace)) to source
                    )
                    assertEquals(List(sizes.size) { expected }.flatten(), actions)
                } finally {
                    panel.detach()
                }
            } finally {
                preference.sharedPreferences.edit {
                    if (savedStyle == null) remove(preference.key)
                    else putString(preference.key, savedStyle as String)
                }
            }
        }
    }
}
