/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.data.pinyin.customphrase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.io.StringWriter
import java.nio.charset.CharacterCodingException

class CustomPhraseFileTest {
    private fun read(text: String) = CustomPhraseFile.read(text.byteInputStream())

    @Test
    fun readsEditedNativeLinesWithBomCommentsAndWindowsLineEndings() {
        val text = "\uFEFF# comment\r\n; comment\r\n\r\nHtTp,1=协议, A=B\r\nabc,-2=禁用\r\n"
        assertEquals(listOf(
            PinyinCustomPhrase("HtTp", 1, "协议, A=B"),
            PinyinCustomPhrase("abc", -2, "禁用"),
        ), read(text))
    }

    @Test
    fun roundTripRetainsOrderDisabledStateWhitespaceAndEscapes() {
        val items = listOf(
            PinyinCustomPhrase("b", -3, "禁用"),
            PinyinCustomPhrase("a", 1, " 一\t二\r\n三\"\\😀 "),
            PinyinCustomPhrase("a", 1, "#\$year"),
            PinyinCustomPhrase("A", Int.MAX_VALUE, "\u2028"),
        )
        val output = StringWriter()
        CustomPhraseFile.write(output, items)
        assertEquals("b,-3=禁用", output.toString().lineSequence().first())
        assertEquals(items, read(output.toString()))
    }

    @Test
    fun automaticOrderRoundTripsIndependentlyOfNumericPositions() {
        val text = "http,auto=超文本传输协议\nhttp,-auto=备用\nhttp,2147483647=固定\n"
        val items = read(text)
        assertEquals(PinyinCustomPhrase("http", 1, "超文本传输协议", autoFollow = true), items[0])
        assertEquals(items[0].copy(value = "备用").copyEnabled(false), items[1])
        assertEquals(true, items[1].copyEnabled(true).autoFollow)
        assertEquals(false, items[2].autoFollow)
        val output = StringWriter()
        CustomPhraseFile.write(output, items)
        assertEquals(text, output.toString())
        assertEquals(items, read(output.toString()))
        for (bad in listOf("AUTO", "auto1", "-auto-", "+auto", " auto")) {
            assertThrows(CustomPhraseFile.InvalidLine::class.java) { read("http,$bad=词条") }
        }
    }

    @Test
    fun mergeKeepsExistingDuplicatesAndFirstNewValueWithoutRenumbering() {
        val existing = read("abc,-3=旧\nabc,4=旧\nz,1=末尾")
        val incoming = read("abc,1=旧\nabc,2=新\nabc,-3=新\nABC,1=旧\nabc,2=又一条")
        val added = CustomPhraseFile.additions(existing, incoming)
        assertEquals(read("abc,2=新\nABC,1=旧\nabc,2=又一条"), added)
        assertEquals(emptyList<PinyinCustomPhrase>(), CustomPhraseFile.additions(existing + added, incoming))
        assertEquals(read("abc,-3=旧\nabc,4=旧\nz,1=末尾"), existing)
    }

    @Test
    fun rejectsEntireFileOnMalformedLineEvenAfterValidEntry() {
        for (bad in listOf(
            "abc 词条", "a1,1=词条", ",1=词条", "a,0=零", "a,-0=零", "a,+1=一", "a,１=一",
            "a,2147483648=溢出", "a,-2147483648=溢出", "a,1=", "a,1=\"\"", "a,1=\u0000",
            "a,1=\"未闭合", "a,1=\"错误\\x\"", "a,1=\"错误\\\"", "a,1=\"错误\"尾巴",
        )) {
            val error = assertThrows(bad, CustomPhraseFile.InvalidLine::class.java) {
                read("# comment\r\n\r\nabc,1=正常\r\n$bad")
            }
            assertEquals(4, error.number)
        }
        assertThrows(IllegalArgumentException::class.java) { read(" \n# comment\n") }
    }

    @Test
    fun rejectsInvalidUtf8AndOverLimitStreams() {
        assertThrows(CharacterCodingException::class.java) {
            CustomPhraseFile.read(("a,1=正常\nb,2=".toByteArray() + 0xff.toByte()).inputStream())
        }
        assertThrows(IOException::class.java) { read("a,1=" + "x".repeat(4 * 1024 * 1024)) }
        assertThrows(IllegalArgumentException::class.java) { read("a,1=x\n".repeat(50_001)) }
    }
}
