/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.core

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockedCandidatePersistenceTest {
    @Test
    fun reloadDetectsSameSizeFileReplacementAndDeletionAndKeepsOldIniReadable() = withBlockFile { file ->
        file.parentFile!!.mkdirs()
        val contents = "[Candidate:pinyin]\n0=甲\n[Prediction:pinyin]\n0=乙\n"
        file.writeText(contents)
        reloadConfig()
        assertEquals(listOf("甲"), getBlockedCandidates("pinyin", false))
        assertEquals(listOf("乙"), getBlockedCandidates("pinyin", true))
        val replacement = File.createTempFile("blocked-", ".conf", file.parentFile)
        try {
            replacement.writeText(contents.replace("甲", "丙").replace("乙", "丁"))
            assertEquals(file.length(), replacement.length())
            assertTrue(replacement.setLastModified(file.lastModified()))
            assertTrue(replacement.renameTo(file))
        } finally {
            if (replacement.exists()) assertTrue(replacement.delete())
        }
        reloadConfig()
        assertEquals(listOf("丙"), getBlockedCandidates("pinyin", false))
        assertEquals(listOf("丁"), getBlockedCandidates("pinyin", true))
        assertTrue(file.delete())
        reloadConfig()
        for (prediction in listOf(false, true)) {
            assertTrue(getBlockedCandidates("pinyin", prediction).isEmpty())
            assertTrue(getBlockedWordReplacements("pinyin", prediction).isEmpty())
        }
    }

    @Test
    fun largeTableSurvivesSingleEditsAndReloadFromAnIndependentBackup() = withBlockFile { file ->
        val words = List(50_000) { "b$it" }
        val rule = BlockedWordReplacement("X", true)
        val rules = words.associateWith { rule }
        assertTrue(addBlockedCandidates("pinyin", true, false, words, rules))
        val original = file.readBytes()
        repeat(2) { reloadConfig() }
        assertTrue(addBlockedCandidate("pinyin", false, "新词"))
        assertTrue(unblockCandidate("pinyin", false, "b100"))
        val changed = BlockedWordReplacement("Y", false)
        assertTrue(setBlockedWordReplacement("pinyin", false, listOf("b49999"), changed))
        val edited = file.readBytes()
        assertTrue(file.delete())
        reloadConfig()
        assertTrue(getBlockedCandidates("pinyin", false).isEmpty())
        file.writeBytes(edited)
        reloadConfig()
        assertEquals((words - "b100" + "新词").sorted(), getBlockedCandidates("pinyin", false))
        assertEquals(rules - "b100" + ("b49999" to changed), getBlockedWordReplacements("pinyin", false))
        file.writeBytes(original)
        reloadConfig()
        assertEquals(words.sorted(), getBlockedCandidates("pinyin", false))
        assertEquals(rules, getBlockedWordReplacements("pinyin", false))
    }

    @Test
    fun oversizedReplacementsRejectTheWholeBatchAndKeepExistingRules() = withBlockFile { file ->
        val words = List(2048) { "测试$it" }
        val max = BlockedWordReplacement("🙂".repeat(1024), true)
        assertTrue(addBlockedCandidates("pinyin", true, false, words, mapOf(words.first() to max)))
        val saved = file.readBytes()
        val over = max.copy(text = max.text + "x")
        assertFalse(setBlockedWordReplacement("pinyin", false, listOf(words.last()), over))
        assertFalse(setBlockedWordReplacement("pinyin", false, words, max))
        assertFalse(addBlockedCandidates("pinyin", true, true, listOf("新词", "超限"), mapOf("超限" to over)))
        val dual = words.take(1024)
        assertFalse(addBlockedCandidates("pinyin", true, true, dual, dual.associateWith { max }))
        assertTrue(saved.contentEquals(file.readBytes()))
        reloadConfig()
        assertEquals(words.sorted(), getBlockedCandidates("pinyin", false))
        assertEquals(mapOf(words.first() to max), getBlockedWordReplacements("pinyin", false))
        assertTrue(getBlockedCandidates("pinyin", true).isEmpty())
        assertTrue(getBlockedWordReplacements("pinyin", true).isEmpty())
    }

    @Test
    fun managementSnapshotKeepsWordsAndRulesAtOneVersionDuringEdits() = withBlockFile {
        val words = List(2000) { "词$it" }
        val rules = words.associateWith { BlockedWordReplacement("替换$it", true) }
        assertTrue(addBlockedCandidates("pinyin", true, false, words, rules))
        val held = getBlockedWordSnapshot("pinyin", false)
        coroutineScope {
            val writer = async {
                repeat(3) {
                    assertTrue(unblockCandidates("pinyin", false, words))
                    assertTrue(addBlockedCandidates("pinyin", true, false, words, rules))
                }
            }
            repeat(8) {
                val snapshot = getBlockedWordSnapshot("pinyin", false)
                assertTrue(snapshot.words.isEmpty() || snapshot.words.size == words.size)
                assertEquals(snapshot.words.toSet(), snapshot.replacements.keys)
            }
            writer.await()
        }
        assertTrue(unblockCandidates("pinyin", false, words))
        assertEquals(words.sorted(), held.words)
        assertEquals(rules, held.replacements)
        assertTrue(getBlockedWordSnapshot("pinyin", false).words.isEmpty())
    }

    @Test
    fun concurrentEditsAndReloadKeepBothLists() = withBlockFile { file ->
        val words = List(12) { "测试$it" }
        coroutineScope {
            words.mapIndexed { index, word ->
                async {
                    assertTrue(addBlockedCandidate("pinyin", index % 2 == 0, word))
                    if (index % 3 == 0) reloadConfig()
                    if (index % 4 == 0) assertTrue(unblockCandidate("pinyin", true, word))
                }
            }.awaitAll()
        }
        assertTrue(file.isFile)
        reloadConfig()
        assertEquals(words.filterIndexed { i, _ -> i % 2 == 1 }.sorted(),
            getBlockedCandidates("pinyin", false))
        assertEquals(words.filterIndexed { i, _ -> i % 4 == 2 }.sorted(),
            getBlockedCandidates("pinyin", true))
    }

    @Test
    fun batchAdditionMergesOnlyTheTargetListAndSurvivesReload() = withBlockFile { file ->
        val words = List(1000) { "屏蔽$it" } + listOf("𠀀", "🙂", "有 空格", "a=b")
        assertTrue(addBlockedCandidate("pinyin", false, "保留"))
        assertTrue(addBlockedCandidates("pinyin", regular = false, prediction = true, words = listOf("预测", "屏蔽0")))
        assertTrue(addBlockedCandidates("shuangpin-xiaohe", regular = true, prediction = false, words = listOf("小鹤", "屏蔽0")))
        assertTrue(addBlockedCandidates("pinyin", regular = true, prediction = false, words = emptyList()))
        assertTrue(addBlockedCandidates("pinyin", regular = true, prediction = false, words = words + listOf("保留", "屏蔽0", "𠀀")))
        val expected = (words + "保留").sorted()
        assertEquals(expected, getBlockedCandidates("pinyin", false))
        val saved = file.readBytes()
        assertTrue(addBlockedCandidates("pinyin", regular = true, prediction = false, words = words))
        assertTrue(saved.contentEquals(file.readBytes()))
        reloadConfig()
        assertEquals(expected, getBlockedCandidates("pinyin", false))
        assertEquals(listOf("屏蔽0", "预测"), getBlockedCandidates("pinyin", true))
        assertEquals(listOf("小鹤", "屏蔽0"), getBlockedCandidates("shuangpin-xiaohe", false))
        assertTrue(getBlockedCandidates("shuangpin-xiaohe", true).isEmpty())
    }

    @Test
    fun dualAdditionKeepsSeparateListsAndCanBeRemovedIndependently() = withBlockFile { file ->
        assertTrue(addBlockedCandidate("pinyin", false, "普通"))
        assertTrue(addBlockedCandidate("pinyin", true, "预测"))
        assertTrue(addBlockedCandidate("pinyin", false, "已有"))
        val words = listOf("已有", "同时", "同时")
        assertFalse(addBlockedCandidates("pinyin", regular = false, prediction = false, words = words))
        assertTrue(addBlockedCandidates("pinyin", regular = true, prediction = true, words = words))
        val saved = file.readBytes()
        assertTrue(addBlockedCandidates("pinyin", regular = true, prediction = true, words = words))
        assertTrue(saved.contentEquals(file.readBytes()))
        reloadConfig()
        assertEquals(listOf("同时", "已有", "普通"), getBlockedCandidates("pinyin", false))
        assertEquals(listOf("同时", "已有", "预测"), getBlockedCandidates("pinyin", true))
        assertTrue(unblockCandidate("pinyin", false, "同时"))
        reloadConfig()
        assertEquals(listOf("已有", "普通"), getBlockedCandidates("pinyin", false))
        assertEquals(listOf("同时", "已有", "预测"), getBlockedCandidates("pinyin", true))
        assertTrue(getBlockedCandidates("shuangpin-xiaohe", true).isEmpty())
        assertTrue(getBlockedCandidates("shuangpin-xiaohe", false).isEmpty())
    }

    @Test
    fun replacementsAreScopedBatchUpdatedAndCleared() = withBlockFile { file ->
        val words = listOf("肏", "我肏")
        assertTrue(addBlockedCandidates("pinyin", regular = true, prediction = false, words = words))
        assertTrue(setBlockedWordReplacement("pinyin", false, words,
            BlockedWordReplacement("X", inPhrases = true)))
        assertEquals(mapOf(
            "肏" to BlockedWordReplacement("X", true),
            "我肏" to BlockedWordReplacement("X", true),
        ), getBlockedWordReplacements("pinyin", false))
        val saved = file.readBytes()
        assertTrue(setBlockedWordReplacement("pinyin", false, words,
            BlockedWordReplacement("X", inPhrases = true)))
        assertTrue(saved.contentEquals(file.readBytes()))
        reloadConfig()
        assertEquals(mapOf(
            "肏" to BlockedWordReplacement("X", true),
            "我肏" to BlockedWordReplacement("X", true),
        ), getBlockedWordReplacements("pinyin", false))
        assertTrue(setBlockedWordReplacement("pinyin", false, listOf("肏"), null))
        assertEquals(mapOf("我肏" to BlockedWordReplacement("X", true)),
            getBlockedWordReplacements("pinyin", false))
        reloadConfig()
        assertEquals(mapOf("我肏" to BlockedWordReplacement("X", true)),
            getBlockedWordReplacements("pinyin", false))
        assertTrue(getBlockedWordReplacements("pinyin", true).isEmpty())
        assertTrue(setBlockedWordReplacement("pinyin", false, listOf("我肏"), null))
        assertTrue(getBlockedWordReplacements("pinyin", false).isEmpty())
    }

    @Test
    fun removingAReplacedWordClearsItsRuleWithoutAffectingOtherScopes() = withBlockFile {
        val word = "𠀀/=字"
        val rule = BlockedWordReplacement("🙂=X(Y)", true)
        assertTrue(addBlockedCandidates("pinyin", regular = true, prediction = true, words = listOf(word)))
        for (prediction in listOf(false, true)) {
            assertTrue(setBlockedWordReplacement("pinyin", prediction, listOf(word), rule))
        }
        assertTrue(addBlockedCandidate("pinyin", false, word))
        reloadConfig()
        assertEquals(mapOf(word to rule), getBlockedWordReplacements("pinyin", false))
        assertTrue(unblockCandidate("pinyin", false, word))
        reloadConfig()
        assertTrue(getBlockedCandidates("pinyin", false).isEmpty())
        assertTrue(getBlockedWordReplacements("pinyin", false).isEmpty())
        assertEquals(mapOf(word to rule), getBlockedWordReplacements("pinyin", true))
        assertTrue(addBlockedCandidate("pinyin", false, word))
        assertTrue(getBlockedWordReplacements("pinyin", false).isEmpty())
    }

    @Test
    fun singleEditRejectsConflictsAndFailedWritesWithoutLosingTheOriginal() = withBlockFile { file ->
        val original = BlockedWordReplacement("旧值", true)
        val changed = BlockedWordReplacement("新值", false)
        assertTrue(addBlockedCandidates("pinyin", true, true, listOf("原词", "已有"), mapOf("原词" to original)))
        assertTrue(addBlockedCandidate("shuangpin-xiaohe", false, "原词"))
        val saved = file.readBytes()
        val revision = getBlockedWordRevision()
        assertFalse(editBlockedWord("pinyin", false, "原词", listOf("已有"), changed))
        assertFalse(editBlockedWord("pinyin", false, "已有", listOf("原词"), null))
        assertFalse(editBlockedWord("pinyin", false, "不存在", listOf("新词"), changed))
        assertFalse(editBlockedWord("pinyin", false, "原词", listOf(""), changed))
        assertFalse(editBlockedWord("pinyin", false, "原词", listOf("新词"), BlockedWordReplacement("X".repeat(4097), true)))
        assertTrue(saved.contentEquals(file.readBytes()))
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        try {
            assertFalse(editBlockedWord("pinyin", false, "原词", listOf("新词"), changed))
            assertEquals(revision, getBlockedWordRevision())
            assertEquals(mapOf("原词" to original), getBlockedWordReplacements("pinyin", false))
            assertEquals(listOf("原词", "已有"), getBlockedCandidates("pinyin", false))
        } finally {
            assertTrue(file.delete())
            file.writeBytes(saved)
        }
        assertTrue(editBlockedWord("pinyin", false, "原词", listOf("新词"), changed))
        assertEquals(revision + 1, getBlockedWordRevision())
        reloadConfig()
        assertEquals(listOf("已有", "新词"), getBlockedCandidates("pinyin", false))
        assertEquals(mapOf("新词" to changed), getBlockedWordReplacements("pinyin", false))
        assertEquals(mapOf("原词" to original), getBlockedWordReplacements("pinyin", true))
        assertEquals(listOf("原词"), getBlockedCandidates("shuangpin-xiaohe", false))
        assertTrue(editBlockedWord("pinyin", false, "新词", listOf("恢复"), null))
        reloadConfig()
        assertEquals(listOf("已有", "恢复"), getBlockedCandidates("pinyin", false))
        assertTrue(getBlockedWordReplacements("pinyin", false).isEmpty())
    }

    @Test
    fun splittingOneRuleIsAtomicAndCanRetainTheOriginal() = withBlockFile { file ->
        val initial = BlockedWordReplacement("原值", false)
        val shared = BlockedWordReplacement(" X,🙂 ", true)
        assertTrue(addBlockedCandidates("pinyin", true, true, listOf("原词", "已有"), mapOf("原词" to initial)))
        val saved = file.readBytes()
        val revision = getBlockedWordRevision()
        assertFalse(editBlockedWord("pinyin", false, "原词", emptyList(), null))
        assertFalse(editBlockedWord("pinyin", false, "原词", listOf("新词", "已有"), shared))
        assertFalse(editBlockedWord("pinyin", false, "已有", listOf("新词", "原词"), null))
        assertFalse(editBlockedWord("pinyin", false, "原词", (1..2048).map(Int::toString),
            BlockedWordReplacement("X".repeat(4096), true)))
        assertEquals(revision, getBlockedWordRevision())
        assertTrue(saved.contentEquals(file.readBytes()))
        val targets = listOf("原词", "emoji", "测🙂", "中文，逗号")
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        try {
            assertFalse(editBlockedWord("pinyin", false, "原词", targets, shared))
            assertEquals(revision, getBlockedWordRevision())
            assertEquals(mapOf("原词" to initial), getBlockedWordReplacements("pinyin", false))
        } finally {
            assertTrue(file.delete())
            file.writeBytes(saved)
        }
        assertTrue(editBlockedWord("pinyin", false, "原词", targets, shared))
        assertEquals(revision + 1, getBlockedWordRevision())
        reloadConfig()
        assertEquals((targets + "已有").sorted(), getBlockedCandidates("pinyin", false))
        assertEquals(targets.associateWith { shared }, getBlockedWordReplacements("pinyin", false))
        assertTrue(editBlockedWord("pinyin", false, "原词", listOf("原词", "甲"), null))
        assertTrue(editBlockedWord("pinyin", false, "甲", listOf("乙", "丙"), null))
        reloadConfig()
        assertEquals((targets + listOf("已有", "乙", "丙")).sorted(), getBlockedCandidates("pinyin", false))
        assertEquals(targets.drop(1).associateWith { shared }, getBlockedWordReplacements("pinyin", false))
        assertEquals(mapOf("原词" to initial), getBlockedWordReplacements("pinyin", true))
    }

    @Test
    fun replacementValidationAndFailedSaveKeepRules() = withBlockFile { file ->
        assertTrue(addBlockedCandidate("pinyin", false, "肏"))
        val original = BlockedWordReplacement("X", false)
        assertTrue(setBlockedWordReplacement("pinyin", false, listOf("肏"), original))
        val saved = file.readBytes()
        assertFalse(setBlockedWordReplacement("pinyin", false, listOf("肏", ""), original))
        assertFalse(setBlockedWordReplacement("pinyin", false, listOf("肏", "未屏蔽"), null))
        assertFalse(setBlockedWordReplacement("pinyin", false, listOf("肏"), BlockedWordReplacement("", false)))
        assertTrue(saved.contentEquals(file.readBytes()))
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        try {
            assertFalse(setBlockedWordReplacement("pinyin", false, listOf("肏"), BlockedWordReplacement("Y", true)))
            assertEquals(mapOf("肏" to original), getBlockedWordReplacements("pinyin", false))
        } finally {
            assertTrue(file.delete())
            file.writeBytes(saved)
        }
        assertTrue(setBlockedWordReplacement("pinyin", false, listOf("肏"), null))
        assertTrue(getBlockedWordReplacements("pinyin", false).isEmpty())
    }

    @Test
    fun mixedImportUpdatesOnlyExplicitRulesAndPublishesBothListsTogether() = withBlockFile { file ->
        val previous = BlockedWordReplacement("原值", true)
        assertTrue(addBlockedCandidates("pinyin", true, false, listOf("保留", "改为替换", "更新")))
        assertTrue(setBlockedWordReplacement("pinyin", false, listOf("保留", "更新"), previous))
        val saved = file.readBytes()
        val words = listOf("保留", "改为替换", "更新", "普通", "新词")
        val rules = mapOf(
            "改为替换" to BlockedWordReplacement("X", true),
            "更新" to BlockedWordReplacement("Y", false),
            "新词" to BlockedWordReplacement("𠀀,🙂", false),
        )
        for (bad in listOf("", "坏\u0000词")) {
            assertFalse(addBlockedCandidates("pinyin", true, true, words,
                rules + ("新词" to BlockedWordReplacement(bad, false))))
        }
        assertTrue(saved.contentEquals(file.readBytes()))
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        try {
            assertFalse(addBlockedCandidates("pinyin", true, true, words, rules))
            assertTrue(getBlockedCandidates("pinyin", true).isEmpty())
            assertEquals(mapOf("保留" to previous, "更新" to previous), getBlockedWordReplacements("pinyin", false))
        } finally {
            assertTrue(file.delete())
            file.writeBytes(saved)
        }
        assertTrue(addBlockedCandidates("pinyin", true, true, words, rules))
        val imported = file.readBytes()
        assertTrue(addBlockedCandidates("pinyin", true, true, words, rules))
        assertTrue(imported.contentEquals(file.readBytes()))
        reloadConfig()
        assertEquals(words.sorted(), getBlockedCandidates("pinyin", false))
        assertEquals(words.sorted(), getBlockedCandidates("pinyin", true))
        assertEquals(rules + ("保留" to previous), getBlockedWordReplacements("pinyin", false))
        assertEquals(rules, getBlockedWordReplacements("pinyin", true))
        assertTrue(getBlockedCandidates("shuangpin-xiaohe", false).isEmpty())
    }

    @Test
    fun failedBatchAdditionDoesNotPublishAnyWordAndCanBeRetried() = withBlockFile { file ->
        val words = listOf("一", "二", "三")
        assertTrue(addBlockedCandidate("pinyin", false, "保留"))
        val saved = file.readBytes()
        assertFalse(addBlockedCandidates("pinyin", regular = true, prediction = false, words = words + ""))
        assertFalse(addBlockedCandidates("pinyin", regular = true, prediction = false, words = words + "含\u0000空字符"))
        assertFalse(addBlockedCandidates("invalid/scheme", regular = true, prediction = false, words = words))
        assertTrue(saved.contentEquals(file.readBytes()))
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        try {
            assertFalse(addBlockedCandidates("pinyin", regular = true, prediction = false, words = words))
            assertFalse(addBlockedCandidates("pinyin", regular = true, prediction = true, words = words))
            assertEquals(listOf("保留"), getBlockedCandidates("pinyin", false))
            assertTrue(getBlockedCandidates("pinyin", true).isEmpty())
        } finally {
            assertTrue(file.delete())
            file.writeBytes(saved)
        }
        assertTrue(addBlockedCandidates("pinyin", regular = true, prediction = true, words = words))
        reloadConfig()
        assertEquals((words + "保留").sorted(), getBlockedCandidates("pinyin", false))
        assertEquals(words.sorted(), getBlockedCandidates("pinyin", true))
    }

    @Test
    fun batchRemovalIsScopedAndSurvivesReload() = withBlockFile { file ->
        val words = List(1000) { "屏蔽$it" } + "𠀀"
        file.parentFile!!.mkdirs()
        file.writeText("[Candidate:pinyin]\n" +
            words.mapIndexed { i, word -> "$i=$word" }.joinToString("\n") +
            "\n[Prediction:pinyin]\n0=屏蔽0\n[Candidate:shuangpin-xiaohe]\n0=屏蔽0\n")
        reloadConfig()
        assertTrue(unblockCandidates("pinyin", false, emptyList()))
        assertTrue(unblockCandidates("pinyin", false, words.dropLast(2) + listOf("𠀀", "屏蔽0", "缺失")))
        assertEquals(listOf("屏蔽999"), getBlockedCandidates("pinyin", false))
        reloadConfig()
        assertEquals(listOf("屏蔽999"), getBlockedCandidates("pinyin", false))
        assertEquals(listOf("屏蔽0"), getBlockedCandidates("shuangpin-xiaohe", false))
        assertEquals(listOf("屏蔽0"), getBlockedCandidates("pinyin", true))
        assertTrue(unblockCandidates("pinyin", true, listOf("屏蔽0")))
        reloadConfig()
        assertTrue(getBlockedCandidates("pinyin", true).isEmpty())
        assertEquals(listOf("屏蔽999"), getBlockedCandidates("pinyin", false))
    }

    @Test
    fun failedBatchRemovalKeepsEveryWordAndCanBeRetried() = withBlockFile { file ->
        val words = listOf("一", "三", "二")
        words.forEach { assertTrue(addBlockedCandidate("pinyin", false, it)) }
        val saved = file.readBytes()
        assertTrue(file.delete())
        assertTrue(file.mkdir())
        try {
            assertFalse(unblockCandidates("pinyin", false, words))
            assertEquals(words, getBlockedCandidates("pinyin", false))
        } finally {
            assertTrue(file.delete())
            file.writeBytes(saved)
        }
        assertFalse(unblockCandidates("pinyin", false, listOf("一", "")))
        reloadConfig()
        assertEquals(words, getBlockedCandidates("pinyin", false))
        assertTrue(unblockCandidates("pinyin", false, words))
        reloadConfig()
        assertTrue(getBlockedCandidates("pinyin", false).isEmpty())
    }

    @Test
    fun failedAtomicSaveDoesNotPublishAnEdit() = withBlockFile { file ->
        assertTrue(addBlockedCandidate("pinyin", false, "保留"))
        val saved = file.readBytes()
        assertTrue(file.delete())
        assertTrue(file.mkdir()) // Prevent atomic rename onto the target.
        try {
            assertFalse(addBlockedCandidate("pinyin", false, "失败"))
            assertFalse(unblockCandidate("pinyin", false, "保留"))
            assertEquals(listOf("保留"), getBlockedCandidates("pinyin", false))
        } finally {
            assertTrue(file.delete())
            file.writeBytes(saved)
        }
        assertTrue(addBlockedCandidate("pinyin", false, "恢复"))
        reloadConfig()
        assertEquals(listOf("保留", "恢复"), getBlockedCandidates("pinyin", false))
    }

    private fun withBlockFile(test: suspend FcitxAPI.(File) -> Unit) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
            .createDeviceProtectedStorageContext()
        val file = File(context.getExternalFilesDir(null) ?: context.filesDir,
            "config/conf/blocked-candidates.conf")
        val connection = FcitxDaemon.connect(javaClass.name)
        try {
            withTimeout(30_000) {
                connection.runOnReady {
                    val original = file.takeIf { it.exists() }?.readBytes()
                    try {
                        if (file.exists()) assertTrue(file.delete())
                        reloadConfig()
                        test(file)
                    } finally {
                        withContext(NonCancellable) {
                            if (original != null) file.writeBytes(original)
                            else if (file.exists()) assertTrue(file.delete())
                            reloadConfig()
                        }
                    }
                }
            }
        } finally {
            FcitxDaemon.disconnect(javaClass.name)
        }
    }
}
