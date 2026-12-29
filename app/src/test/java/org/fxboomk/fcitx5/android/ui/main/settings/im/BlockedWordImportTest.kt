/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings.im

import java.io.IOException
import java.io.StringWriter
import org.fxboomk.fcitx5.android.core.BlockedWordReplacement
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
            BlockedWordImport.read(text.byteInputStream()).words)
    }

    @Test
    fun bareCommasKeepTheirOldMeaningUnlessPairsAreRequested() {
        val text = "肏,X\r\n普通,\n"
        val plain = BlockedWordImport.read(text.byteInputStream())
        assertEquals(listOf("肏", "X", "普通"), plain.words)
        assertTrue(plain.replacements.isEmpty())
        val pairs = BlockedWordImport.read(text.byteInputStream(), csvPairs = true)
        assertEquals(listOf("肏", "普通"), pairs.words)
        assertEquals(mapOf("肏" to BlockedWordReplacement("X", false)), pairs.replacements)
        assertEquals(pairs, BlockedWordImport.read(("\uFEFF屏蔽词,替换词\n" + text).byteInputStream()))
    }

    @Test
    fun tabSeparatedRulesAndPlainWordsCanShareAFile() {
        val file = "\uFEFF普通\n 肏 \t X \r\n原词\tA,B\t1\n肏\tX\r空\t\n原词\n"
        val entries = BlockedWordImport.read(file.byteInputStream())
        assertEquals(listOf("普通", "肏", "原词", "空"), entries.words)
        assertEquals(mapOf("肏" to BlockedWordReplacement("X", false),
            "原词" to BlockedWordReplacement("A,B", true)), entries.replacements)
    }

    @Test
    fun exportRoundTripsQuotedTextAndOptionalPhraseFlags() {
        val words = listOf("只有屏蔽", "𠀀,字", "引\"号", "🙂", "词\t语", "换\n行")
        val rules = mapOf("𠀀,字" to BlockedWordReplacement(" X,\"Y\" ", false),
            "引\"号" to BlockedWordReplacement("新词\t🙂", true))
        val out = StringWriter()
        BlockedWordImport.write(out, words, rules)
        val imported = BlockedWordImport.read(out.toString().byteInputStream())
        assertEquals(words, imported.words)
        assertEquals(rules, imported.replacements)
        val simple = StringWriter()
        BlockedWordImport.write(simple, listOf("肏", "普通"), mapOf("肏" to BlockedWordReplacement("X", false)))
        assertEquals("word,replacement\n肏,X\n普通,\n", simple.toString())
    }

    @Test
    fun aBadRowOrConflictingRulesRejectTheWholeBatch() {
        for (line in listOf(",X", "甲,Y", "乙,Y,2", "乙,,1", "乙,Y,1,0", "乙,\"Y", "乙,\"Y\"z")) {
            assertThrows(IllegalArgumentException::class.java) {
                BlockedWordImport.read("word,replacement,in_phrases\n甲,X,0\n$line".byteInputStream())
            }
        }
        val tooMany = (1..50_001).joinToString("\n") { "$it\tX" }
        assertThrows(IllegalArgumentException::class.java) {
            BlockedWordImport.read(tooMany.byteInputStream())
        }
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
        assertEquals(50_000, BlockedWordImport.read("$limit,,1, ".byteInputStream()).words.size)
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
