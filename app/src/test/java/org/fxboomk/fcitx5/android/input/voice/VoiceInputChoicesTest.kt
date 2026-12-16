/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

import org.fxboomk.fcitx5.android.input.plugin.js.JsPluginField
import org.fxboomk.fcitx5.android.input.plugin.js.JsPluginFieldOption
import org.fxboomk.fcitx5.android.input.plugin.js.JsPluginFields
import org.fxboomk.fcitx5.android.input.plugin.js.JsPluginCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceInputChoicesTest {

    @Test
    fun shuoDianLabelsDistinguishImeForegroundFromAidlBackground() {
        assertTrue(VoiceInputChoices.isShuoDian("说点啥"))
        assertTrue(VoiceInputChoices.isShuoDian("说点啥联动"))
        assertEquals("说点啥(前台)", VoiceInputChoices.shuoDianLabel(background = false))
        assertEquals("说点啥(后台)", VoiceInputChoices.shuoDianLabel(background = true))
    }

    @Test
    fun unrelatedLabelsAreNotRewritten() {
        assertFalse(VoiceInputChoices.isShuoDian("Fcitx Voice"))
        assertFalse(VoiceInputChoices.isShuoDian("BiBi Keyboard Link"))
    }

    @Test
    fun preferredPickerPutsShuoDianBackgroundAndDoubaoAfterShuoDianForeground() {
        fun entry(id: String, label: String) = VoiceInputChoices.Entry(id, label, "test")

        val unrelatedBefore = entry("js:qwen-asr", "通义千问语音 (JS)")
        val unrelatedAfter = entry("plugin:example", "Tencent ASR")
        val input = listOf(
            unrelatedBefore,
            entry(JsPluginCatalog.DOUBAO_ASR_ID, "豆包语音 (JS)"),
            entry("plugin:shuodian", VoiceInputChoices.shuoDianLabel(background = true)),
            unrelatedAfter,
            entry("ime:shuodian", VoiceInputChoices.shuoDianLabel(background = false)),
            entry("", "系统默认"),
        )

        assertEquals(
            listOf(
                "系统默认",
                "说点啥(前台)",
                "说点啥(后台)",
                "豆包语音 (JS)",
                "通义千问语音 (JS)",
                "Tencent ASR",
            ),
            VoiceInputChoices.sortedForDisplay(input).map { it.label },
        )
    }

    @Test
    fun bundledPluginsUseCanonicalApiWithLegacyAlias() {
        val prelude = File("src/main/java/org/fxboomk/fcitx5/android/input/plugin/js/JsPrelude.kt").readText()
        assertEquals(true, prelude.contains("var swan = {"))
        assertEquals(true, prelude.contains("var foxy = swan;"))

        val scripts = File("src/main/assets/bundled/js-voice").listFiles()
            ?.filter { it.extension == "js" }
            .orEmpty()
        assertEquals(3, scripts.size)
        assertEquals(
            setOf("doubao-asr.js", "qwen-asr.js", "tencent-asr.js"),
            scripts.map { it.name }.toSet(),
        )
        scripts.forEach { script ->
            val source = script.readText()
            assertEquals(false, source.contains("foxy."))
            assertEquals(true, source.contains("swan."))
        }
    }

    @Test
    fun selectSummaryUsesLocalizedOptionLabelInsteadOfStoredValue() {
        val output = JsPluginField(
            kind = JsPluginField.KIND_SELECT,
            key = "output",
            label = "上屏文本",
            description = "选择输入法插入译文还是识别原文。",
            defaultValue = "target",
            options = listOf(
                JsPluginFieldOption("译文", "target"),
                JsPluginFieldOption("原文", "source"),
            ),
        )
        assertEquals("译文", JsPluginFields.displayValue(output, "target"))
        assertEquals("原文", JsPluginFields.displayValue(output, "source"))
        assertEquals("legacy", JsPluginFields.displayValue(output, "legacy"))
    }
}
