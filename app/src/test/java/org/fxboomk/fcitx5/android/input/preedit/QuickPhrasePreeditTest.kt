/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.preedit

import org.fxboomk.fcitx5.android.core.FcitxEvent
import org.fxboomk.fcitx5.android.core.FormattedText
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class QuickPhrasePreeditTest {
    @Test
    fun localizesOnlyTheNativeModeLabelAndPreservesTheHintAndFormatting() {
        val aux = FormattedText(arrayOf("快速输入: ", "提示: 保留🙂"), intArrayOf(0, 16), -1)
        val panel = FcitxEvent.InputPanelEvent.Data().copy(auxUp = aux, quickPhraseActive = true)
        val localized = panel.localizedQuickPhraseAuxUp("快捷短语: ")
        assertEquals("快捷短语: 提示: 保留🙂", localized.toString())
        assertArrayEquals(aux.flags, localized.flags)
        assertEquals(-1, localized.cursor)
        assertEquals("快速输入: 提示: 保留🙂", aux.toString())
    }

    @Test
    fun keepsOrdinaryAndEmptyAuxiliaryTextUntouched() {
        val ordinary = FcitxEvent.InputPanelEvent.Data().copy(
            auxUp = FormattedText(arrayOf("快速输入: 用户自己的文字"), intArrayOf(0), -1))
        assertSame(ordinary.auxUp, ordinary.localizedQuickPhraseAuxUp("快捷短语: "))
        val empty = FcitxEvent.InputPanelEvent.Data().copy(quickPhraseActive = true)
        assertSame(empty.auxUp, empty.localizedQuickPhraseAuxUp("快捷短语: "))
    }

    @Test
    fun preservesTheAuxiliaryCursorWhenTheLocalizedPrefixChangesLength() {
        val panel = FcitxEvent.InputPanelEvent.Data().copy(
            auxUp = FormattedText(arrayOf("Quick Phrase: ", "hint"), intArrayOf(0, 0), 16),
            quickPhraseActive = true)
        val localized = panel.localizedQuickPhraseAuxUp("快捷短语: ")
        assertEquals("快捷短语: ".length + 2, localized.cursor)
    }
}
