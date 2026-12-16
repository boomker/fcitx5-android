/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */

package org.fxboomk.fcitx5.android.data.pinyin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShuangpinPresetsTest {

    private val shoudao = ShuangpinPresets.shoudao()

    @Test
    fun shoudaoUsesItsOwnInputMethodId() {
        assertEquals("shoudao", shoudao.id)
        assertEquals("shoudao", shoudao.scheme.id)
        assertEquals("shuangpin-shoudao", ShuangpinLayoutKeys.uniqueNameForSuffix(shoudao.scheme.id))
    }

    @Test
    fun everyPresetIsSaveable() {
        ShuangpinPresets.presets.forEach { preset ->
            assertTrue(
                "invalid id: ${preset.id}",
                ShuangpinLayoutKeys.isValidCustomSuffix(preset.id)
            )
            assertTrue(
                "invalid name: ${preset.name}",
                CustomShuangpinSchemeCodec.isValidName(preset.name)
            )
            val scheme = preset.scheme
            assertTrue(
                "invalid zero initial: ${scheme.zeroInitial}",
                CustomShuangpinSchemeCodec.isValidZeroInitial(scheme.zeroInitial)
            )
            scheme.initials.forEach { (initial, key) ->
                assertTrue("unknown initial: $initial", initial in CustomShuangpinSchemeCodec.INITIALS)
                assertTrue("invalid key for $initial: $key", CustomShuangpinSchemeCodec.isValidKey(key))
            }
            scheme.finals.forEach { (final, key) ->
                assertTrue("unknown final: $final", final in CustomShuangpinSchemeCodec.FINALS)
                assertTrue("invalid key for $final: $key", CustomShuangpinSchemeCodec.isValidKey(key))
            }
            scheme.syllables.forEach { (pinyin, keys) ->
                assertTrue("invalid syllable: $pinyin", CustomShuangpinSchemeCodec.isValidSyllable(pinyin))
                assertTrue("empty keys for $pinyin", keys.isNotEmpty())
                keys.forEach {
                    assertTrue("invalid keys for $pinyin: $it", CustomShuangpinSchemeCodec.isValidSyllableKeys(it))
                }
            }
        }
    }

    @Test
    fun shoudaoMatchesTheOfficialLayout() {
        val scheme = shoudao.scheme
        // 翘舌声母
        assertEquals("v", scheme.initials["zh"])
        assertEquals("i", scheme.initials["ch"])
        assertEquals("e", scheme.initials["sh"])
        // 韵母键位（与官方键位图一致）
        val expectedFinals = mapOf(
            "iu" to "q", "ua" to "w", "ia" to "k", "uan" to "t", "ue" to "l",
            "v" to "v", "ve" to "b", "uai" to "g", "ing" to "g", "uo" to "o",
            "un" to "z", "iong" to "h", "ong" to "h", "uang" to "x", "iang" to "x",
            "en" to "k", "eng" to "f", "ang" to "y", "an" to "j", "ao" to "d",
            "ai" to "l", "ei" to "m", "ie" to "r", "iao" to "p", "ui" to "v",
            "ou" to "s", "in" to "c", "ian" to "n"
        )
        assertEquals(expectedFinals, scheme.finals)
        // 特殊音节（零声母）
        val expectedSyllables = mapOf(
            "a" to listOf("aa"), "ai" to listOf("ai"), "an" to listOf("an"),
            "ang" to listOf("ay"), "ao" to listOf("ao"), "e" to listOf("ue"),
            "ei" to listOf("ui"), "en" to listOf("en"), "eng" to listOf("uf"),
            "er" to listOf("er"), "o" to listOf("oo"), "ou" to listOf("ou")
        )
        assertEquals(expectedSyllables, scheme.syllables)
        // 首道双拼不使用 `*` 零声母规则：它会自动生成 ee / ei / ef，与 sh+e、sh+i、sh+eng 撞码。
        assertEquals("o", scheme.zeroInitial)
    }

    @Test
    fun shoudaoSurvivesSpDatRoundTrip() {
        val scheme = shoudao.scheme
        val parsed = CustomShuangpinSchemeCodec.parseSpDat(
            CustomShuangpinSchemeCodec.toSpDat(scheme)
        )
        assertEquals(scheme.name, parsed.name)
        assertEquals(scheme.zeroInitial, parsed.zeroInitial)
        assertEquals(scheme.initials, parsed.initials)
        assertEquals(scheme.finals, parsed.finals)
        assertEquals(scheme.syllables, parsed.syllables)
    }

    @Test
    fun shoudaoImportsFromHandWrittenIni() {
        val result = CustomShuangpinSchemeCodec.parseSchemeFile(SHOUDAO_INI, CustomShuangpinScheme())
        assertTrue("ini should be recognized", result != null)
        requireNotNull(result)
        assertEquals("首道双拼", result.scheme.name)
        assertEquals(shoudao.scheme.zeroInitial, result.scheme.zeroInitial)
        assertEquals(shoudao.scheme.initials, result.scheme.initials)
        assertEquals(shoudao.scheme.finals, result.scheme.finals)
        assertEquals(shoudao.scheme.syllables, result.scheme.syllables)
        assertEquals(emptyList<String>(), result.skippedLines)
    }

    private companion object {
        /** 与 `samples/user-config/shuangpin/shoudao.ini` 保持一致。 */
        const val SHOUDAO_INI = """
[metadata]
title=首道双拼

[零声母标识]
=o

[声母]
zh=V
ch=I
sh=E

[韵母]
iu=Q
ua=W
ia=K
uan=T
ue=L
v=V
ve=B
uai=G
ing=G
uo=O
un=Z
iong=H
ong=H
uang=X
iang=X
en=K
eng=F
ang=Y
an=J
ao=D
ai=L
ei=M
ie=R
iao=P
ui=V
ou=S
in=C
ian=N

[零声母音节的韵母]
a=AA
ai=AI
an=AN
ang=AY
ao=AO
e=UE
ei=UI
en=EN
eng=UF
er=ER
o=OO
ou=OU
"""
    }
}
