/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.preedit

import android.content.res.Configuration
import android.view.View
import android.widget.TextView
import androidx.core.view.allViews
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.FcitxEvent
import org.fxboomk.fcitx5.android.core.FormattedText
import org.fxboomk.fcitx5.android.data.theme.ThemePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickPhrasePreeditUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext.createConfigurationContext(
        Configuration(instrumentation.targetContext.resources.configuration)
            .apply { setLocale(Locale.SIMPLIFIED_CHINESE) })

    @Test
    fun modePromptPreservesHintsAndTheCursorInStandaloneAndInlineRendering() = onMain {
        val panel = panel(active = true)
        val expected = context.getString(R.string.quickphrase_mode_prompt) + "提示: 保留🙂a|bc"
        val standalone = PreeditUi(context, ThemePreset.MaterialLight)
        assertTrue(standalone.update(panel))
        assertEquals(expected, visibleTexts(standalone.root).single())
        for (compact in listOf(false, true)) {
            val row = PreeditRowUi(context, ThemePreset.MaterialLight, setupTextView = {})
            row.update(panel, compact)
            assertTrue(visibleTexts(row.root).contains(expected))
        }
    }

    @Test
    fun ordinaryAuxiliaryTextKeepsItsOriginalWording() = onMain {
        val ui = PreeditUi(context, ThemePreset.MaterialLight)
        assertTrue(ui.update(panel(active = false)))
        assertEquals("快速输入: 提示: 保留🙂a|bc", visibleTexts(ui.root).single())
    }

    private fun panel(active: Boolean) = FcitxEvent.InputPanelEvent.Data().copy(
        preedit = FormattedText(arrayOf("abc"), intArrayOf(0), 1),
        auxUp = FormattedText(arrayOf("快速输入: ", "提示: 保留🙂"), intArrayOf(0, 0), -1),
        quickPhraseActive = active)

    private fun visibleTexts(view: View) = view.allViews.filterIsInstance<TextView>()
        .filter { it.visibility == View.VISIBLE }.map { it.text.toString() }.toList()

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)
}
