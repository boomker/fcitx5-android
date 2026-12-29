/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings.im

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockedWordImportTest {
    @Test
    fun commasSeparateWordsWithoutSplittingPhrasesOrChinesePunctuation() {
        assertEquals(listOf("词", "New York", "中文，逗号", "𠀀"),
            BlockedWordImport.parse(" 词,,New York , 词 ,中文，逗号, 𠀀 , "))
        assertTrue(BlockedWordImport.parse(", \t, \n,").isEmpty())
    }

    @Test
    fun fileAcceptsBomAndMixedLineEndings() {
        val text = "\uFEFF早上好, 你好\r\n你好\r𠀀\n\n  好  \n"
        assertEquals(listOf("早上好", "你好", "𠀀", "好"),
            BlockedWordImport.read(text.byteInputStream()))
    }

    @Test
    fun malformedOrEmptyFilesDoNotYieldPartialResults() {
        assertThrows(IOException::class.java) {
            BlockedWordImport.read(byteArrayOf(65, 44, -1).inputStream())
        }
        for (text in listOf("\uFEFF, ,\n", "正常,坏\u0000词", "a,\u0001b")) {
            assertThrows(IllegalArgumentException::class.java) {
                BlockedWordImport.read(text.byteInputStream())
            }
        }
    }

    @Test
    fun wordLimitCountsOnlyDistinctNonEmptyEntries() {
        val limit = (1..50_000).joinToString(",")
        assertEquals(50_000, BlockedWordImport.read("$limit,,1, ".byteInputStream()).size)
        assertThrows(IllegalArgumentException::class.java) {
            BlockedWordImport.read("$limit,50001".byteInputStream())
        }
    }

    @Test
    fun oversizedFilesAreRejectedInsteadOfTruncated() {
        assertThrows(IOException::class.java) {
            BlockedWordImport.read(ByteArray(1024 * 1024 + 1) { 65 }.inputStream())
        }
    }
}
