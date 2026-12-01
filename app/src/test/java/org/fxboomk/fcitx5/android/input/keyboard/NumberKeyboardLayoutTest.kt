/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.keyboard

import org.fxboomk.fcitx5.android.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NumberKeyboardLayoutTest {

    @Test
    fun topRightKeyCommitsPercentSign() {
        val key = NumberKeyboard.Layout.first().last()

        assertEquals("%", (key.appearance as KeyDef.Appearance.Text).displayText)
        assertEquals(KeyAction.CommitAction("%"), key.pressAction())
    }

    @Test
    fun holdingThePercentKeyOffersPerMille() {
        val key = NumberKeyboard.Layout.first().last()
        val popup = key.popup.orEmpty().filterIsInstance<KeyDef.Popup.Keyboard.Explicit>().single()

        assertEquals(R.id.button_number_percent, key.appearance.viewId)
        assertEquals(listOf("‰"), popup.items.toList())
    }

    @Test
    fun symbolColumnOffersComparisonFactorialPowerAndRoot() {
        val committed = NumberKeyboard.SymbolColumnItems.associate { item ->
            item.label to (item.action as? KeyAction.CommitAction)?.text
        }

        listOf(">", "<", "≥", "≤", "!", "^", "√").forEach { symbol ->
            assertEquals(symbol, committed[symbol])
        }
    }

    @Test
    fun digitRowsReserveTheirLeftCellForTheSymbolColumn() {
        val rows = NumberKeyboard.Layout

        rows.take(3).forEach { row ->
            assertEquals(R.id.button_number_symbol_column, row.first().appearance.viewId)
        }
        assertNotEquals(R.id.button_number_symbol_column, rows.last().first().appearance.viewId)
    }

    @Test
    fun symbolColumnStartsWithKeypadOperatorsAndScrollsToMore() {
        val items = NumberKeyboard.SymbolColumnItems

        assertEquals(listOf("+", "-", "*", "/"), items.take(4).map { it.label })
        assertEquals(
            listOf(0xffab, 0xffad, 0xffaa, 0xffaf),
            items.take(4).map { (it.action as KeyAction.SymAction).sym.sym }
        )
        assertTrue(items.size > NumberSymbolColumnView.VisibleItemCount)
    }

    private fun KeyDef.pressAction(): KeyAction =
        behaviors.filterIsInstance<KeyDef.Behavior.Press>().single().action
}
