/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings.im

import java.io.IOException
import java.io.StringWriter
import org.fxboomk.fcitx5.android.core.BlockedWordLimits
import org.fxboomk.fcitx5.android.core.BlockedWordReplacement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun fullPlainFileStillFitsAfterExportAddsHeadersAndSeparators() {
        val plain = (1..50_000).joinToString("\n") { "词条" + it.toString().padStart(13, '0') }
        assertEquals(999_999, plain.encodeToByteArray().size)
        val entries = BlockedWordImport.read(plain.byteInputStream())
        val out = StringWriter()
        BlockedWordImport.write(out, entries.words, entries.replacements)
        assertEquals(1_050_017, out.toString().encodeToByteArray().size)
        assertEquals(entries, BlockedWordImport.read(out.toString().byteInputStream()))
    }

    @Test
    fun accumulatedExportsPreserveRulesBeyondTheSingleImportCount() {
        val words = (1..60_000).map { "词 $it" } + listOf("含,逗号", "引\"号", "行\n尾", "空规则")
        val rules = mapOf(
            words.first() to BlockedWordReplacement(" X,\"Y\" ", false),
            words[59_999] to BlockedWordReplacement("字\t词\n🙂", true),
        )
        val out = StringWriter()
        BlockedWordImport.write(out, words, rules)
        val restored = BlockedWordImport.read(("\uFEFF" + out).byteInputStream())
        assertEquals(words, restored.words)
        assertEquals(rules, restored.replacements)
    }

    @Test
    fun replacementSizeCountsUtf8AndRejectsAnOversizedBatchBeforeWriting() {
        val limit = BlockedWordReplacement("🙂".repeat(1024), true)
        val tooLong = limit.copy(text = limit.text + "a")
        assertTrue(BlockedWordLimits.valid(listOf("甲"), limit))
        assertFalse(BlockedWordLimits.valid(listOf("甲"), tooLong))
        val entries = "word,replacement,in_phrases\n甲,${limit.text},1\n乙,,0\n"
        assertEquals(mapOf("甲" to limit), BlockedWordImport.read(entries.byteInputStream()).replacements)
        assertThrows(BlockedWordLimits.TooLarge::class.java) {
            BlockedWordImport.read((entries + "丙,${tooLong.text},0").byteInputStream())
        }
        val words = (1..50_000).map(Int::toString)
        assertFalse(BlockedWordLimits.valid(words, limit))
        val out = StringWriter()
        assertThrows(BlockedWordLimits.TooLarge::class.java) {
            BlockedWordImport.write(out, words, words.associateWith { limit })
        }
        assertEquals("", out.toString())
    }

    @Test
    fun batchBudgetIncludesWordsExplicitRulesAndEachDestination() {
        val words = (0 until 1024).map { it.toString().padStart(4, '0') }
        val rule = BlockedWordReplacement("x".repeat(4092), false)
        val atLimit = words.associateWith { rule }
        assertTrue(BlockedWordLimits.valid(words, atLimit, types = 2))
        val changed = atLimit + (words.first() to rule.copy(text = rule.text + "x"))
        assertTrue(BlockedWordLimits.valid(words, changed, types = 1))
        assertFalse(BlockedWordLimits.valid(words, changed, types = 2))
        assertTrue(BlockedWordLimits.valid(words, rule, types = 2))
        assertFalse(BlockedWordLimits.valid(words, rule.copy(text = rule.text + "x"), types = 2))
    }

    @Test
    fun onlyTheExactExportHeaderAllowsLargerFilesAndItStillHasABudget() {
        val long = "x".repeat(1024 * 1024)
        for (header in listOf("word,replacementX\n", "word\treplacement\n", "屏蔽词,替换词\n")) {
            assertThrows(IOException::class.java) {
                BlockedWordImport.read((header + long).byteInputStream())
            }
        }
        val oversized = "word,replacement\n" + long.repeat(8) + "x,\n"
        assertThrows(BlockedWordLimits.TooLarge::class.java) {
            BlockedWordImport.read(oversized.byteInputStream())
        }
    }
}
