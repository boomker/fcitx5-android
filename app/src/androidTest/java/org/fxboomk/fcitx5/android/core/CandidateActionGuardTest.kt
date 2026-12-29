/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.core

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction
import org.fxboomk.fcitx5.android.input.keyboard.NumLockState
import org.fxboomk.fcitx5.android.input.keyboard.selectCandidateForDigit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exercises the shipped pinyin engine and checked JNI calls in a sensitive test context. */
class CandidateActionGuardTest {
    @Test
    fun replacementsShowOriginalButOnlyCommitCustomText() = withPinyin {
        // Supply deterministic candidates even on installations without these dictionary entries.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
            .createDeviceProtectedStorageContext()
        val phrases = File(context.getExternalFilesDir(null) ?: context.filesDir, "data/pinyin/customphrase")
        val original = phrases.takeIf { it.isFile }?.readBytes()
        try {
            phrases.parentFile!!.mkdirs()
            phrases.writeText("cao,1=肏\nwocao,1=我肏\ncaocao,1=肏肏\nwocaocao,1=我肏肏\n")
            reloadPinyinCustomPhrase()
            typePinyin("cao")
            assertEquals("肏", getCandidates(0, 1).single().text)
            assertTrue(addBlockedCandidate(PINYIN, false, "肏"))
            assertTrue(nativeCandidates().none { it.text == "肏" })
            suspend fun replace(phrases: Boolean) {
                assertTrue(setBlockedWordReplacement(PINYIN, false, listOf("肏"),
                    BlockedWordReplacement("X", phrases)))
            }
            replace(false)
            assertEquals("X(肏)", getCandidates(0, 1).single().text)
            assertEquals("X(肏)", getCandidateViewportSnapshot(8).candidates.first().text)
            assertNull(getCandidateActionsIfCurrent(0, "肏"))
            assertTrue(requireNotNull(getCandidateActionsIfCurrent(0, "X(肏)"))
                .none { it.icon == "block-candidate" })
            expectCommit("X") { assertTrue(select(0)) }
            typePinyin("wocao")
            assertEquals("我肏", getCandidates(0, 1).single().text)
            expectCommit("我肏") { assertTrue(select(0)) }
            replace(true)
            reloadConfig()
            typePinyin("wocao")
            val phrase = getCandidates(0, 1).single()
            assertEquals("我X(肏)", phrase.text)
            assertEquals("我X", phrase.commitText)
            assertEquals("我X", getCandidateViewportSnapshot(8).candidates.first().commitText)
            expectCommit("我X") { assertTrue(select(0)) }
            typePinyin("caocao")
            assertEquals("X(肏)X(肏)", getCandidates(0, 1).single().text)
            expectCommit("XX") { sendKey("space") }
            // Overlapping rules match longest first, without reprocessing the replacement.
            assertTrue(addBlockedCandidate(PINYIN, false, "肏肏"))
            assertTrue(setBlockedWordReplacement(PINYIN, false, listOf("肏肏"),
                BlockedWordReplacement("肏!", true)))
            typePinyin("wocaocao")
            assertEquals("我肏!(肏肏)", getCandidates(0, 1).single().text)
            expectCommit("我肏!") { assertTrue(select(0)) }
            typePinyin("cao")
            assertTrue(setBlockedWordReplacement(PINYIN, false, listOf("肏"), null))
            assertTrue(nativeCandidates().none { it.text == "肏" || it.text == "X(肏)" })
            assertTrue(addBlockedCandidates(PINYIN, true, false, listOf("肏", "其他"),
                mapOf("肏" to BlockedWordReplacement("导入", true))))
            assertEquals("导入(肏)", getCandidates(0, 1).single().text)
            expectCommit("导入") { assertTrue(select(0)) }
            typePinyin("wocao")
            assertEquals("我导入(肏)", getCandidates(0, 1).single().text)
            expectCommit("我导入") { assertTrue(select(0)) }
            typePinyin("cao")
            assertTrue(unblockCandidate(PINYIN, false, "肏"))
            assertEquals("肏", getCandidates(0, 1).single().text)
        } finally {
            reset()
            if (original != null) phrases.writeBytes(original)
            else if (phrases.exists()) assertTrue(phrases.delete())
            reloadPinyinCustomPhrase()
        }
    }

    @Test
    fun replacementBoundariesFollowSelectionsAndUndoInsteadOfTheCombinedSentence() = withPinyin {
        setImConfig(PINYIN, RawConfig().apply {
            getOrCreate("PreeditMode").value = "Commit preview"
            getOrCreate("SwitchInputMethodBehavior").value = "Commit default selection"
            getOrCreate("BackSpaceToUnselect").value = "True"
        })
        suspend fun choose(display: String) {
            val index = nativeCandidates().indexOfFirst { it.text == display }
            assertTrue("Missing candidate $display", index >= 0)
            assertTrue(select(index))
        }
        suspend fun preview(expected: String) {
            withTimeout(EVENT_TIMEOUT_MS) {
                while (clientPreeditCached.toString() != expected) delay(10)
            }
        }

        assertTrue(addBlockedCandidates(PINYIN, true, false, listOf("好"),
            mapOf("好" to BlockedWordReplacement("X", false))))
        typePinyin("nihao")
        assertEquals("你好", getCandidates(0, 1).single().text)
        choose("你")
        preview("你X")
        expectCommit("你X") { choose("X(好)") }

        val rules = mapOf(
            "你" to BlockedWordReplacement("A", false),
            "好" to BlockedWordReplacement("B", false),
            "你好" to BlockedWordReplacement("换", false),
            "nihao" to BlockedWordReplacement("RAW", false),
            "AB" to BlockedWordReplacement("重复替换", false),
        )
        assertTrue(addBlockedCandidates(PINYIN, true, false, rules.keys.toList(), rules))
        typePinyin("nihao")
        preview("换")
        expectCommit("nihao") { sendKey("Return") }
        typePinyin("nihao")
        expectCommit("换") { choose("换(你好)") }
        typePinyin("nihao")
        choose("A(你)")
        preview("AB")
        expectCommit("AB") { choose("B(好)") }
        for (key in listOf("space", "1")) {
            typePinyin("nihao")
            choose("A(你)")
            assertEquals("B(好)", getCandidates(0, 1).single().text)
            expectCommit("AB") { sendKey(key) }
        }
        typePinyin("nihao")
        choose("A(你)")
        sendKey("BackSpace")
        preview("换")
        expectCommit("换") { sendKey("space") }
        typePinyin("nihao")
        choose("A(你)")
        sendKey("BackSpace")
        choose("A(你)")
        expectCommit("AB") { activateIme("keyboard-us") }
        activateIme(PINYIN)
        typePinyin("nihao")
        expectCommit("换") { activateIme("keyboard-us") }
    }

    @Test
    fun punctuationAndGeneratedSymbolsAreNotRewrittenAsCandidates() = withPinyin {
        val rules = mapOf(
            "你好" to BlockedWordReplacement("换", false),
            "！" to BlockedWordReplacement("标点", false),
            "👋" to BlockedWordReplacement("符号", false),
        )
        assertTrue(addBlockedCandidates(PINYIN, true, false, rules.keys.toList(), rules))
        typePinyin("nihao")
        val symbol = nativeCandidates().indexOfFirst { it.text == "👋" }
        assertTrue(symbol >= 0)
        expectCommit("👋") { assertTrue(select(symbol)) }
        typePinyin("nihao")
        coroutineScope {
            val commits = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(EVENT_TIMEOUT_MS) {
                    eventFlow.filterIsInstance<FcitxEvent.CommitStringEvent>()
                        .take(2).toList().map { it.data.text }
                }
            }
            sendKey("exclam")
            assertEquals(listOf("换", "！"), commits.await())
        }
    }

    @Test
    fun phraseExpansionOverTheDisplayLimitKeepsTheWholeOriginalForSelection() = withPinyin {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
            .createDeviceProtectedStorageContext()
        val phrases = File(context.getExternalFilesDir(null) ?: context.filesDir, "data/pinyin/customphrase")
        val original = phrases.takeIf { it.isFile }?.readBytes()
        try {
            phrases.parentFile!!.mkdirs()
            phrases.writeText("ha,1=哈哈哈哈\n")
            reloadPinyinCustomPhrase()
            val rule = BlockedWordReplacement("X".repeat(4096), true)
            assertTrue(addBlockedCandidates(PINYIN, true, false, listOf("哈"), mapOf("哈" to rule)))
            typePinyin("ha")
            val candidate = getCandidates(0, 1).single()
            assertEquals("哈哈哈哈", candidate.text)
            assertNull(candidate.replacementText)
            expectCommit("哈哈哈哈") { assertTrue(select(0)) }
        } finally {
            reset()
            if (original != null) phrases.writeBytes(original)
            else if (phrases.exists()) assertTrue(phrases.delete())
            reloadPinyinCustomPhrase()
        }
    }

    @Test
    fun expandedReplacementsPreservePageBoundariesAndNativeSelection() = withPinyin {
        typePinyin("shi")
        val firstHidden = 10
        val before = expandedCandidates(firstHidden)
        val position = before.indices.first { i ->
            val word = before[i]
            i >= 32 && word.selectionActionId < 0 && word.text.length == 1 &&
                getCandidateActionsIfCurrent(word.nativeIndex, word.text)
                    ?.any { it.icon == "block-candidate" } == true
        }
        val original = before[position]
        val rules = (1..15).associate { "測".repeat(it) to BlockedWordReplacement("错", true) } +
            (original.text to BlockedWordReplacement("选", false))
        assertTrue(addBlockedCandidates(PINYIN, true, false, rules.keys.toList(), rules))
        val after = expandedCandidates(firstHidden, batchSize = 32)
        assertEquals(before.map { it.nativeIndex }, after.map { it.nativeIndex })
        assertEquals(before.map { it.selectionActionId }, after.map { it.selectionActionId })
        val target = getExpandedCandidates(firstHidden + position, 1, firstHidden).single()
        assertEquals(after[position], target)
        assertEquals("选(${original.text})", target.text)
        assertEquals("选", target.commitText)
        assertEquals(original.nativeIndex, target.nativeIndex)
        expectCommit("选") { selectExpandedCandidate(target) }
    }

    @Test
    fun convertedCandidatesKeepReplacementVerbatimInPreviewAndCommit() = withPinyin {
        setImConfig(PINYIN, RawConfig().apply {
            getOrCreate("PreeditMode").value = "Commit preview"
            getOrCreate("SwitchInputMethodBehavior").value = "Commit default selection"
        })
        suspend fun preview(text: String) {
            withTimeout(EVENT_TIMEOUT_MS) {
                while (clientPreeditCached.toString() != text) delay(10)
            }
        }
        val toggle = statusArea().first { it.name == "chttrans" }
        typePinyin("zhongguo")
        activateAction(toggle.id)
        try {
            assertEquals("中國", getCandidates(0, 1).single().text)
            val rule = BlockedWordReplacement("中国", false)
            assertTrue(addBlockedCandidates(PINYIN, true, false, listOf("中國"), mapOf("中國" to rule)))
            typePinyin("zhongguo")
            val first = getCandidates(0, 1).single()
            assertEquals("中国(中國)", first.text)
            assertEquals("中国", first.commitText)
            preview("中国")
            expectCommit("中国") { assertTrue(select(0)) }

            assertTrue(unblockCandidate(PINYIN, false, "中國"))
            assertTrue(addBlockedCandidates(PINYIN, true, false, listOf("中"),
                mapOf("中" to BlockedWordReplacement("汉", true))))
            typePinyin("zhongguo")
            assertEquals("汉(中)國", getCandidates(0, 1).single().text)
            preview("汉國")
            expectCommit("汉國") { sendKey("space") }
            typePinyin("zhongguo")
            val prefix = nativeCandidates().indexOfFirst { it.text == "汉(中)" }
            assertTrue(prefix >= 0)
            assertTrue(select(prefix))
            // Standalone guo can rank 過 ahead of 國 after the prefix is selected.
            val defaultSuffix = getCandidates(0, 1).single().text
            assertTrue(defaultSuffix.isNotEmpty())
            preview("汉" + defaultSuffix)
            assertTrue(setBlockedWordReplacement(PINYIN, false, listOf("中"),
                BlockedWordReplacement("简体🙂", false)))
            val suffixes = nativeCandidates()
            assertEquals(defaultSuffix, suffixes.first().text)
            preview("简体🙂" + defaultSuffix)
            val country = suffixes.indexOfFirst { it.text == "國" }
            assertTrue("Missing 國 after selecting 中", country >= 0)
            expectCommit("简体🙂國") { assertTrue(select(country)) }
        } finally {
            reset()
            activateAction(toggle.id)
        }
    }

    @Test
    fun convertedShortCodesKeepFilteringAfterCacheFillsAndRulesChange() = withPinyin {
        val toggle = statusArea().first { it.name == "chttrans" }
        typePinyin("guo")
        assertTrue(nativeCandidates().any { it.text == "国" })
        activateAction(toggle.id)
        try {
            assertTrue(addBlockedCandidate(PINYIN, false, "不匹配"))
            val seen = mutableSetOf<String>()
            for (code in listOf("s", "z", "l", "c", "h", "b", "j", "s")) {
                typePinyin(code)
                val words = nativeCandidates().map { it.text }
                seen.addAll(words.filter { it.length == 1 })
                typePinyin(code)
                assertEquals(words, nativeCandidates().map { it.text })
            }
            assertTrue("Exercise more than the old 4096-entry cache", seen.size > 4096)
            typePinyin("guo")
            assertTrue(nativeCandidates().any { it.text == "國" })
            assertTrue(addBlockedCandidate(PINYIN, false, "國"))
            assertTrue(nativeCandidates().none { it.text == "國" })
            typePinyin("guo")
            assertTrue(nativeCandidates().none { it.text == "國" })
            assertTrue(unblockCandidate(PINYIN, false, "國"))
            assertTrue(nativeCandidates().any { it.text == "國" })
            assertTrue(addBlockedCandidate(PINYIN, false, "國"))
        } finally {
            activateAction(toggle.id)
        }
        typePinyin("guo")
        assertTrue(nativeCandidates().any { it.text == "国" })
    }

    @Test
    fun replacementScopesRemainIndependent() = withPinyin(listOf(XIAOHE)) {
        setImConfig(PINYIN, RawConfig().apply {
            getOrCreate("Prediction").value = "True"
            getOrCreate("KeepCurrentContext").value = "False"
        })
        assertTrue(addBlockedCandidates(PINYIN, regular = true, prediction = true, words = listOf("好")))
        assertTrue(setBlockedWordReplacement(PINYIN, false, listOf("好"), BlockedWordReplacement("X", true)))
        assertTrue(setBlockedWordReplacement(PINYIN, true, listOf("好"), BlockedWordReplacement("Y", false)))
        typePinyin("nihao")
        assertEquals("你X(好)", getCandidates(0, 1).single().text)
        expectCommit("你X") { assertTrue(select(0)) }
        typePinyin("hao")
        val regular = nativeCandidates().indexOfFirst { it.text == "X(好)" }
        assertTrue(regular >= 0)
        expectCommit("X") { assertTrue(select(regular)) }
        typePinyin("ni")
        val first = nativeCandidates().indexOfFirst { it.text == "你" }
        expectCommit("你") { assertTrue(select(first)) }
        val prediction = nativeCandidates().indexOfFirst { it.text == "Y(好)" }
        assertTrue(prediction >= 0)
        expectCommit("Y") { assertTrue(select(prediction)) }
        reset()
        activateIme(XIAOHE)
        typePinyin("hc")
        assertTrue(nativeCandidates().any { it.text == "好" })
        assertTrue(nativeCandidates().none { it.text == "X(好)" })
    }

    @Test
    fun blockedDefaultIsExcludedFromPreviewAndSwitchCommit() = withPinyin {
        setImConfig(PINYIN, RawConfig().apply {
            getOrCreate("PreeditMode").value = "Commit preview"
            getOrCreate("SwitchInputMethodBehavior").value = "Commit default selection"
        })
        typePinyin("nihao")
        val original = nativeCandidates().first().text
        assertEquals("你好", original)
        assertTrue(addBlockedCandidate(PINYIN, false, original))
        val replacement = nativeCandidates().first().text
        assertTrue(replacement != original)
        suspend fun awaitPreview(expected: String) {
            withTimeout(EVENT_TIMEOUT_MS) {
                while (clientPreeditCached.toString() != expected) delay(10)
            }
        }
        awaitPreview(replacement)
        assertTrue(unblockCandidate(PINYIN, false, original))
        awaitPreview(original)
        assertTrue(addBlockedCandidate(PINYIN, false, original))
        typePinyin("nihao")
        awaitPreview(replacement)
        expectCommit(replacement) { activateIme("keyboard-us") }
    }

    @Test
    fun blockedWordTracksConversionDuringComposition() = withPinyin {
        val action = statusArea().first { it.name == "chttrans" }
        typePinyin("zhongguo")
        val original = nativeCandidates().first().text
        activateAction(action.id)
        val converted = try {
            val word = nativeCandidates().first().text
            assertTrue(original != word)
            assertTrue(addBlockedCandidate(PINYIN, false, word))
            assertTrue(nativeCandidates().none { it.text == word })
            word
        } finally {
            activateAction(action.id)
        }
        assertEquals(original, nativeCandidates().first().text)
        activateAction(action.id)
        try {
            assertTrue(nativeCandidates().none { it.text == converted })
            typePinyin("zhongguo")
            assertTrue(nativeCandidates().none { it.text == converted })
            assertTrue(unblockCandidate(PINYIN, false, converted))
            assertEquals(converted, nativeCandidates().first().text)
        } finally {
            activateAction(action.id)
        }
    }

    @Test
    fun blockRemovesOnlyThePressedWordAndSurvivesReload() = withPinyin {
        typePinyin("nihao")
        val before = nativeCandidates()
        val word = before.first().text
        val snapshot = getCandidateViewportSnapshot(before.size)
        val symbols = snapshot.candidates.filter { it.symbolSourceId == 0 }.map { it.text }
        assertTrue("Expected an attached emoji", symbols.isNotEmpty())
        val expected = before.map { it.text }.filterNot { it == word || it in symbols } + symbols
        val action = requireNotNull(getCandidateActionsIfCurrent(0, word))
            .single { it.icon == "block-candidate" }

        typePinyin("zhongguo")
        val other = getCandidates(0, 1).single().text
        assertFalse(triggerCandidateActionIfCurrent(0, word, action.id, action.text, action.icon))
        assertEquals(other, getCandidates(0, 1).single().text)

        typePinyin("nihao")
        assertNoCommit {
            assertTrue(triggerCandidateActionIfCurrent(0, word, action.id, action.text, action.icon))
        }
        assertFalse(isEmpty())
        assertEquals(expected, nativeCandidates().map { it.text })
        assertTrue(expandedCandidates(0).none { it.text == word })
        assertEquals(expected.first(), getCandidateViewportSnapshot(16).candidates.first().text)
        expectCommit(expected.first()) { sendKey("space") }

        reset()
        reloadConfig()
        typePinyin("nihao")
        assertTrue(nativeCandidates().none { it.text == word })
        assertEquals(expected.first(), getCandidates(0, 1).single().text)
        typePinyin("zhongguo")
        assertEquals(other, getCandidates(0, 1).single().text)
    }

    @Test
    fun blockPredictionWithoutCommittingOrLosingItsNeighbors() = withPinyin {
        setImConfig(PINYIN, RawConfig().apply {
            getOrCreate("Prediction").value = "True"
            getOrCreate("KeepCurrentContext").value = "False"
        })
        suspend fun predict(): List<CandidateWord> {
            typePinyin("zhongguo")
            val head = getCandidates(0, 1).single()
            expectCommit(head.text) { assertTrue(select(0)) }
            return nativeCandidates()
        }
        val predictions = predict()
        assertTrue("Expected multiple predictions", predictions.size > 2)
        val word = predictions[1].text
        val action = requireNotNull(getCandidateActionsIfCurrent(1, word))
            .single { it.icon == "block-candidate" }
        assertNoCommit {
            assertTrue(triggerCandidateActionIfCurrent(1, word, action.id, action.text, action.icon))
        }
        val remaining = predictions.map { it.text }.filterNot { it == word }
        assertEquals(remaining, nativeCandidates().map { it.text })
        assertTrue(predict().none { it.text == word })
        val next = getCandidates(0, 1).single()
        expectCommit(next.text) { assertTrue(select(0)) }
    }

    @Test
    fun blockIsIsolatedBySchemeAndByPrediction() = withPinyin(listOf(XIAOHE, ZIRANMA)) {
        suspend fun switchTo(name: String) {
            reset()
            activateIme(name)
            assertEquals(name, currentIme().uniqueName)
            setImConfig(name, RawConfig().apply {
                getOrCreate("Prediction").value = "True"
                getOrCreate("KeepCurrentContext").value = "False"
                getOrCreate("PreeditMode").value = "Composing pinyin"
            })
        }
        suspend fun predictions(): List<String> {
            typePinyin("ni")
            val index = nativeCandidates().indexOfFirst { it.text == "你" }
            assertTrue(index >= 0)
            expectCommit("你") { assertTrue(select(index)) }
            return nativeCandidates().map { it.text }
        }
        suspend fun block(index: Int, word: String) {
            val action = requireNotNull(getCandidateActionsIfCurrent(index, word))
                .single { it.icon == "block-candidate" }
            assertTrue(triggerCandidateActionIfCurrent(index, word, action.id, action.text, action.icon))
            assertTrue(nativeCandidates().none { it.text == word })
        }
        switchTo(PINYIN)
        val predicted = predictions()
        assertTrue("Missing 好 after 你: $predicted", "好" in predicted)
        typePinyin("hao")
        val index = nativeCandidates().indexOfFirst { it.text == "好" }
        assertTrue(index >= 0)
        block(index, "好")
        assertTrue("好" in predictions())

        switchTo(XIAOHE)
        val xiaohe = predictions()
        assertTrue("好" in xiaohe)
        val predictionIndex = xiaohe.indexOf("好")
        val stalePrediction = requireNotNull(getCandidateActionsIfCurrent(predictionIndex, "好"))
            .single { it.icon == "block-candidate" }
        block(predictionIndex, "好")
        typePinyin("hc")
        assertTrue(nativeCandidates().any { it.text == "好" })
        assertTrue("好" !in predictions())

        switchTo(ZIRANMA)
        typePinyin("hk")
        assertTrue(nativeCandidates().any { it.text == "好" })
        val ziranma = predictions()
        assertEquals(predictionIndex, ziranma.indexOf("好"))
        assertFalse(triggerCandidateActionIfCurrent(
            predictionIndex, "好", stalePrediction.id, stalePrediction.text, stalePrediction.icon
        ))
        assertTrue("好" in predictions())
        reset()
        reloadConfig()
        switchTo(PINYIN)
        typePinyin("hao")
        assertTrue(nativeCandidates().none { it.text == "好" })
        assertTrue("好" in predictions())
        switchTo(XIAOHE)
        assertTrue("好" !in predictions())

        // Manage an inactive scheme without changing the active one.
        assertEquals(listOf("好"), getBlockedCandidates(PINYIN, prediction = false))
        assertTrue(getBlockedCandidates(PINYIN, prediction = true).isEmpty())
        assertTrue(unblockCandidate(PINYIN, prediction = false, text = "好"))
        assertEquals(XIAOHE, currentIme().uniqueName)
        assertTrue("好" !in predictions())
        assertEquals(listOf("好"), getBlockedCandidates(XIAOHE, prediction = true))
        assertTrue(unblockCandidate(XIAOHE, prediction = true, text = "好"))
        reset()
        reloadConfig()
        switchTo(XIAOHE)
        assertTrue("好" in predictions())
        switchTo(PINYIN)
        typePinyin("hao")
        assertTrue(nativeCandidates().any { it.text == "好" })
    }

    @Test
    fun typingWhileSavingLargeListKeepsTheCurrentComposition() = withPinyin {
        val storage = InstrumentationRegistry.getInstrumentation().targetContext
            .createDeviceProtectedStorageContext()
        val file = File(storage.getExternalFilesDir(null) ?: storage.filesDir,
            "config/conf/blocked-candidates.conf")
        file.parentFile!!.mkdirs()
        val rows = (1..5000).joinToString("\n") { "$it=测试$it" }
        file.writeText("[Candidate:pinyin]\n$rows")
        reloadConfig()
        typePinyin("nihao")
        val head = nativeCandidates().first().text
        coroutineScope {
            val save = async(start = CoroutineStart.UNDISPATCHED) {
                addBlockedCandidate(PINYIN, false, head)
            }
            typePinyin("zhongguo")
            assertEquals("中国", getCandidates(0, 1).single().text)
            assertTrue(save.await())
        }
        assertEquals("中国", getCandidates(0, 1).single().text)
        expectCommit("中国") { sendKey("space") }
        reloadConfig()
        assertEquals(5001, getBlockedCandidates(PINYIN, false).size)
        typePinyin("nihao")
        assertTrue(nativeCandidates().none { it.text == head })
        assertTrue(unblockCandidate(PINYIN, false, head))
        assertEquals(head, getCandidates(0, 1).single().text)
    }

    @Test
    fun manualBlockAndUndoRestoreLiveCandidatesAndPredictions() = withPinyin {
        setImConfig(PINYIN, RawConfig().apply {
            getOrCreate("Prediction").value = "True"
            getOrCreate("KeepCurrentContext").value = "False"
        })
        typePinyin("nihao")
        val original = nativeCandidates().map { it.text }
        val word = original.first()
        assertTrue(addBlockedCandidate(PINYIN, false, word))
        assertTrue(addBlockedCandidate(PINYIN, false, word))
        assertEquals(listOf(word), getBlockedCandidates(PINYIN, false))
        assertTrue(nativeCandidates().none { it.text == word })
        assertTrue(unblockCandidate(PINYIN, false, word))
        assertEquals(original, nativeCandidates().map { it.text })
        expectCommit(word) { assertTrue(select(0)) }

        typePinyin("ni")
        val index = nativeCandidates().indexOfFirst { it.text == "你" }
        expectCommit("你") { assertTrue(select(index)) }
        val predictions = nativeCandidates().map { it.text }
        val head = predictions.first()
        val action = requireNotNull(getCandidateActionsIfCurrent(0, head))
            .single { it.icon == "block-candidate" }
        assertTrue(triggerCandidateActionIfCurrent(0, head, action.id, action.text, action.icon))
        assertTrue(nativeCandidates().none { it.text == head })
        assertTrue(unblockCandidate(PINYIN, true, head))
        assertEquals(predictions, nativeCandidates().map { it.text })
        expectCommit(head) { assertTrue(select(0)) }
    }

    @Test
    fun blockUsesNativeIdentityWhenTheFirstRowWasReordered() = withPinyin {
        typePinyin("shi")
        val snapshot = getCandidateViewportSnapshot(16)
        val words = snapshot.candidates.filter { it.symbolSourceId < 0 }
        val first = words.first()
        val other = words.first { it.text != first.text }
        assertTrue(setCandidateViewportIfCurrent(
            snapshot.revision, 2, intArrayOf(other.nativeIndex, first.nativeIndex), -1
        ))
        val action = requireNotNull(getCandidateActionsIfCurrent(first.nativeIndex, first.text))
            .single { it.icon == "block-candidate" }
        assertTrue(triggerCandidateActionIfCurrent(
            first.nativeIndex, first.text, action.id, action.text, action.icon
        ))
        val after = nativeCandidates().map { it.text }
        assertFalse(first.text in after)
        assertTrue(other.text in after)
    }

    @Test
    fun blockExpandedWordKeepsOtherPagesAndNumberSelection() = withPinyin {
        typePinyin("shi")
        val before = nativeCandidates()
        val target = expandedCandidates(10).first {
            it.nativeIndex > 15 && it.selectionActionId < 0 && it.text.length == 1 &&
                getCandidateActionsIfCurrent(it.nativeIndex, it.text)?.any { a ->
                    a.icon == "block-candidate"
                } == true
        }
        val index = target.nativeIndex
        val action = requireNotNull(getCandidateActionsIfCurrent(index, target.text))
            .single { it.icon == "block-candidate" }
        assertTrue(triggerCandidateActionIfCurrent(index, target.text, action.id, action.text, action.icon))
        assertEquals(before.take(10), nativeCandidates().take(10))
        assertTrue(expandedCandidates(10).none { it.text == target.text })
        typePinyin("shi")
        assertTrue(nativeCandidates().none { it.text == target.text })
        expectCommit(before.first().text) { sendKey("1") }
    }

    @Test
    fun symbolFoldingCanBeSwitchedOffAndPersistsAcrossReloads() = withPinyin {
        val option = getImConfig(PINYIN)["desc"].findRecursively("FoldSymbolCandidates")
        assertNotNull("The symbol-folding switch must be visible", option)
        assertEquals("False", option!!["DefaultValue"].value)
        for (enabled in listOf(false, true, false)) {
            reset()
            val value = if (enabled) "True" else "False"
            setImConfig(PINYIN, RawConfig().apply {
                getOrCreate("FoldSymbolCandidates").value = value
            })
            reloadConfig()
            assertEquals(value, getImConfig(PINYIN)["cfg"]["FoldSymbolCandidates"].value)
            if (enabled) {
                foldedChoice("kaishi", "▶️", "🔛")
            } else {
                typePinyin("kaishi")
                val candidates = getCandidates(0, CANDIDATE_LIMIT)
                val headIndex = candidates.indexOfFirst { it.text == "▶️" }
                val alternativeIndex = candidates.indexOfFirst { it.text == "🔛" }
                assertTrue("The emoji head must remain visible", headIndex >= 0)
                assertTrue("Unfolded emoji must occupy their own visible slots",
                    alternativeIndex == headIndex + 1)
                assertFalse("Unfolded emoji must not display a folding marker",
                    candidates[headIndex].comment == "…")
                assertTrue("Unfolded emoji must not offer hidden alternatives",
                    getCandidateActionsIfCurrent(headIndex, candidates[headIndex].text)
                        .orEmpty().none { it.icon == FOLDED_SYMBOL_ICON })
                expectCommit("🔛") { assertTrue(select(alternativeIndex)) }
                assertTrue("Selecting an unfolded emoji must finish composition", isEmpty())
            }
        }
    }

    @Test
    fun unfoldedSymbolQuotaUsesRealSlotsAndSparseDigitsCommitDisplayedWords() = withPinyin {
        for (limit in listOf(-1, 0, 1, 2)) {
            setImConfig(PINYIN, RawConfig().apply {
                getOrCreate("FoldSymbolCandidates").value = "False"
                getOrCreate("Prediction").value = "False"
                getOrCreate("FirstPageSymbolQuota").value = limit.toString()
            })
            typePinyin("kaishi")
            val snapshot = getCandidateViewportSnapshot(CANDIDATE_LIMIT)
            val words = snapshot.candidates
            val source = words.first { it.text == "开始" }
            val symbols = words.filter { it.symbolSourceId == source.nativeIndex }
            assertEquals(listOf("▶️", "🔛"), symbols.map { it.text })
            assertEquals(listOf(source.nativeIndex + 1, source.nativeIndex + 2),
                symbols.map { it.nativeIndex })
            assertEquals(if (limit < 0) 2 else limit, symbols.count { !it.isDeferredFallback })
            assertTrue(symbols.none { it.comment == "…" })
            val page = words.filterNot { it.isDeferredFallback }.take(5)
            val firstSymbol = page.firstOrNull { it.symbolSourceId >= 0 }?.nativeIndex ?: -1
            assertTrue(setCandidateViewportIfCurrent(snapshot.revision, page.size,
                page.map { it.nativeIndex }.toIntArray(), firstSymbol))
            val next = page.indexOfFirst { it.nativeIndex > symbols.last().nativeIndex }
            assertTrue(next in 1..4)
            val displayed = page[next]
            if (limit in 0..1) assertTrue(displayed.nativeIndex > next)
            expectCommit(displayed.text) { sendKey((next + 1).toString()) }
            assertTrue("limit=$limit, displayed=$displayed, remaining=${getCandidates(0, 3).toList()}", isEmpty())
        }
        setImConfig(PINYIN, RawConfig().apply { getOrCreate("FirstPageSymbolQuota").value = "0" })
        typePinyin("kaishi")
        val deferred = expandedCandidates(1, batchSize = 2).first { it.text == "🔛" }
        expectCommit("🔛") { selectExpandedCandidate(deferred) }
        assertTrue(isEmpty())
    }

    @Test
    fun expandedChaSymbolsFollowTheirSourcesAndCommitByNativeIdentity() = withPinyin {
        setImConfig(PINYIN, RawConfig().apply {
            getOrCreate("Prediction").value = "False"
        })
        for (symbol in listOf("❌", "❎", "🍵")) {
            typePinyin("cha")
            val nativeBefore = nativeCandidates()
            val expanded = expandedCandidates(firstHiddenIndex = 0)
            printCandidateSnapshot("cha native ($symbol)", nativeBefore)
            printCandidateSnapshot("cha expanded ($symbol)", expanded)
            val fork = expanded.indexOfFirst { it.text == "叉" }
            val tea = expanded.indexOfFirst { it.text == "茶" }
            assertTrue("Missing 叉 for cha", fork >= 0)
            assertTrue("Missing 茶 for cha", tea >= 0)
            assertTrue("叉 must retain both following emoji entries", fork + 2 < expanded.size)
            assertTrue("茶 must retain its following emoji entry", tea + 1 < expanded.size)
            assertEquals("The first 叉 symbol must follow its source", "❌", expanded[fork + 1].text)
            assertEquals("The second 叉 symbol must follow its head", "❎", expanded[fork + 2].text)
            assertEquals("Tea must stay next to its own source", "🍵", expanded[tea + 1].text)
            listOf(expanded[fork + 1], expanded[fork + 2], expanded[tea + 1]).forEach { candidate ->
                assertEquals("Attached symbols must use compact display comments", "", candidate.displayComment)
                assertEquals(candidate.text, candidate.textWithComment())
                assertTrue("The presentation must retain a real native index",
                    candidate.nativeIndex in nativeBefore.indices)
                val original = nativeBefore[candidate.nativeIndex]
                assertEquals("Source comments must remain intact for native guards", original.comment, candidate.comment)
                if (candidate.selectionActionId >= 0) {
                    assertEquals(original.text, candidate.actionSourceText)
                } else {
                    assertEquals(original.text, candidate.text)
                }
            }
            assertEquals("Expansion must not reorder or rewrite native candidates", nativeBefore, nativeCandidates())
            val chosen = when (symbol) {
                "❌" -> expanded[fork + 1]
                "❎" -> expanded[fork + 2]
                else -> expanded[tea + 1]
            }
            expectCommit(symbol) { selectExpandedCandidate(chosen) }
            assertTrue("Selecting the complete symbol must finish composition", isEmpty())
        }
    }

    @Test
    fun expandedFoldedAlternativesKeepJniIdentityAndGuardedActions() = withPinyin {
        setImConfig(PINYIN, RawConfig().apply {
            getOrCreate("Prediction").value = "False"
        })
        for ((input, headText, alternativeText) in listOf(
            Triple("kaishi", "▶️", "🔛"),
            Triple("kaixin", "😄", "😆"),
        )) {
            val choice = foldedChoice(input, headText, alternativeText)
            val nativeBefore = nativeCandidates()
            printCandidateSnapshot("$input native", nativeBefore)
            var chosen: CandidateWord? = null
            // In both cases the head is beyond the actual first page. The source
            // may still be on that page, but its expanded group is unfolded.
            for (firstHiddenIndex in listOf(choice.index, 0)) {
                val expanded = expandedCandidates(firstHiddenIndex)
                printCandidateSnapshot("$input expansion after $firstHiddenIndex", expanded)
                val headPosition = expanded.indexOfFirst {
                    it.nativeIndex == choice.index && it.selectionActionId < 0
                }
                assertTrue("Missing expanded head for $input", headPosition >= 0)
                assertTrue("Missing following expanded alternative for $input", headPosition + 1 < expanded.size)
                val head = expanded[headPosition]
                val alternative = expanded[headPosition + 1]
                assertEquals(alternativeText, alternative.text)
                assertEquals("The action item must retain its head's native index", choice.index, alternative.nativeIndex)
                assertEquals(choice.action.id, alternative.selectionActionId)
                assertEquals("The JNI source string must retain the filtered head", choice.head.text, alternative.actionSourceText)
                assertEquals("Native guard metadata must retain the original marker", choice.head.comment, alternative.comment)
                assertEquals("", head.displayComment)
                assertEquals("", alternative.displayComment)
                assertEquals(headText, head.textWithComment())
                assertEquals(alternativeText, alternative.textWithComment())
                assertEquals("Two-item pages must retain the entire unfolded group and native tail",
                    expanded, expandedCandidates(firstHiddenIndex, batchSize = 2))
                chosen = alternative
            }
            assertEquals("Projecting folded choices must preserve the original native list",
                nativeBefore, nativeCandidates())
            assertEquals("The original first-page head keeps its folding marker", "…", choice.head.comment)
            assertNotNull(getCandidateActionsIfCurrent(choice.index, choice.head.text))
            expectCommit(alternativeText) { selectExpandedCandidate(requireNotNull(chosen)) }
            assertTrue("The guarded projected action must finish composition", isEmpty())
        }
    }

    @Test
    fun viewportSnapshotGuardsMaterializeDeferredSymbolsAsRealNativeCandidates() = withPinyin {
        setImConfig(PINYIN, RawConfig().apply {
            getOrCreate("Prediction").value = "False"
        })
        typePinyin("kaishi")
        var failure: Throwable? = null
        try {
            assertNoCommit {
                val before = getCandidateViewportSnapshot(CANDIDATE_LIMIT)
                assertTrue("Symbols and folding must enable the native viewport policy", before.foldingEnabled)
                assertTrue("The JNI snapshot must carry a live revision", before.revision > 0)
                assertTrue("The snapshot must report its complete native size", before.total >= before.candidates.size)
                before.candidates.forEachIndexed { index, candidate -> assertEquals(index, candidate.nativeIndex) }
                val source = before.candidates.first { it.text == "开始" }
                val folded = before.candidates.first { it.text == "▶️" }
                assertEquals(-1, source.symbolSourceId)
                assertEquals(0, source.symbolCount)
                assertEquals(source.nativeIndex, folded.symbolSourceId)
                assertEquals(2, folded.symbolCount)
                assertEquals("…", folded.comment)

                assertFalse("A stale revision must not change the native presentation",
                    setCandidateViewportIfCurrent(before.revision - 1, 1, intArrayOf(source.nativeIndex), -1))
                assertFalse("Duplicate first-page IDs must be rejected",
                    setCandidateViewportIfCurrent(before.revision, 2,
                        intArrayOf(source.nativeIndex, source.nativeIndex), -1))
                for (badIndex in listOf(-1, before.total)) {
                    assertFalse("Out-of-range first-page ID $badIndex must be rejected",
                        setCandidateViewportIfCurrent(before.revision, 1, intArrayOf(badIndex), -1))
                }
                assertFalse("An ordinary source must not be declared the first-page symbol",
                    setCandidateViewportIfCurrent(before.revision, 1,
                        intArrayOf(source.nativeIndex), source.nativeIndex))
                val unchanged = getCandidateViewportSnapshot(CANDIDATE_LIMIT)
                assertEquals(before.revision, unchanged.revision)
                assertEquals(before.candidates.toList(), unchanged.candidates.toList())

                assertTrue("The source-only first page must be accepted",
                    setCandidateViewportIfCurrent(before.revision, 1, intArrayOf(source.nativeIndex), -1))
                var after = getCandidateViewportSnapshot(CANDIDATE_LIMIT)
                withTimeout(EVENT_TIMEOUT_MS) {
                    while (after.revision == before.revision) {
                        delay(10)
                        after = getCandidateViewportSnapshot(CANDIDATE_LIMIT)
                    }
                }
                assertTrue(after.foldingEnabled)
                assertEquals("开始", after.candidates.first().text)
                val choices = listOf("▶️", "🔛").map { text -> after.candidates.first { it.text == text } }
                assertEquals("The unfolded choices must own distinct real native IDs", 2,
                    choices.map { it.nativeIndex }.toSet().size)
                assertEquals("Deferred choices must remain contiguous",
                    choices.first().nativeIndex + 1, choices.last().nativeIndex)
                choices.forEach { candidate ->
                    assertTrue("The symbol must be outside the source-only page", candidate.nativeIndex > 0)
                    assertEquals(after.candidates.first().nativeIndex, candidate.symbolSourceId)
                    assertEquals(2, candidate.symbolCount)
                    assertEquals(-1, candidate.selectionActionId)
                    assertNull(candidate.actionSourceText)
                    assertFalse("A real deferred choice must have no fold marker", candidate.comment.contains("…"))
                    assertEquals(candidate.text, getCandidates(candidate.nativeIndex, 1).single().text)
                    assertTrue("A real deferred choice must have no folded-symbol action",
                        getCandidateActions(candidate.nativeIndex).none { it.icon == FOLDED_SYMBOL_ICON })
                }
                assertFalse("Applying the old snapshot again must be rejected",
                    setCandidateViewportIfCurrent(before.revision, 1, intArrayOf(source.nativeIndex), -1))
                assertEquals(after.revision, getCandidateViewportSnapshot(CANDIDATE_LIMIT).revision)
                assertFalse("Viewport changes must retain the unfinished composition", isEmpty())
            }
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            // The viewport capacity is runtime state of the input context and survives reset() and
            // deactivate(); every test in this class reuses TEST_CONTEXT_UID. Restore the automatic
            // policy (size 0, symbol index -2, as CandidatesView does) so later tests are not left
            // with a one-candidate first page, which defers the emoji group with a "(开始)" comment.
            withContext(NonCancellable) {
                var cleanupFailure: Throwable? = null
                var lastSnapshot: CandidateViewportSnapshot? = null
                try {
                    val restored = withTimeoutOrNull(EVENT_TIMEOUT_MS) {
                        var accepted = false
                        while (!accepted) {
                            activate(TEST_CONTEXT_UID, "candidate-action-guard-test")
                            setCapFlags(CapabilityFlags(CapabilityFlag.Preedit, CapabilityFlag.Sensitive))
                            focus()
                            activateIme(PINYIN)
                            var snapshot = getCandidateViewportSnapshot(CANDIDATE_LIMIT)
                            if (snapshot.candidates.isEmpty() || isEmpty()) {
                                typePinyin("kaishi")
                                snapshot = getCandidateViewportSnapshot(CANDIDATE_LIMIT)
                            }
                            lastSnapshot = snapshot
                            accepted = setCandidateViewportIfCurrent(snapshot.revision, 0, intArrayOf(), -2)
                            if (!accepted) delay(10)
                        }
                        true
                    }
                    assertTrue("Automatic viewport restoration timed out after $EVENT_TIMEOUT_MS ms " +
                        "for context $TEST_CONTEXT_UID: $lastSnapshot", restored == true)
                } catch (error: Throwable) {
                    cleanupFailure = AssertionError(
                        "Failed to restore the automatic candidate viewport for context $TEST_CONTEXT_UID", error)
                } finally {
                    try {
                        reset()
                    } catch (error: Throwable) {
                        val resetFailure = AssertionError(
                            "Failed to reset candidate viewport test context $TEST_CONTEXT_UID", error)
                        cleanupFailure = cleanupFailure?.also { it.addSuppressed(resetFailure) } ?: resetFailure
                    }
                }
                cleanupFailure?.let { error ->
                    failure?.addSuppressed(error) ?: throw error
                }
            }
        }
    }

    @Test
    fun softDigitActionsSelectTheVisibleEmojiHeadRatherThanItsFoldedAlternative() = withPinyin {
        digitActionFactories.forEach { actionFor ->
            val choice = foldedChoice("kaishi", "▶️", "🔛")
            assertTrue("The folded head must have a numeric selection key", choice.index in 0..8)
            val digit = '1' + choice.index
            expectCommit(choice.head.text) {
                assertTrue(selectCandidateForDigit(actionFor(digit)))
            }
            assertTrue("Selecting the visible emoji must finish composition", isEmpty())
        }
    }

    @Test
    fun foldedAlternativesDoNotConsumeTheFollowingVisibleCandidateNumber() = withPinyin {
        digitActionFactories.forEach { actionFor ->
            val choice = foldedChoice("kaishi", "▶️", "🔛")
            val index = choice.index + 1
            assertTrue("The following visible candidate must have a numeric selection key", index in 0..8)
            val following = getCandidates(index, 1).single()
            assertFalse("The folded alternative must not occupy a visible slot", following.text == choice.action.text)
            expectCommit(following.text) {
                assertTrue(selectCandidateForDigit(actionFor('1' + index)))
            }
        }
    }

    @Test
    fun zeroSelectsTheTenthVisibleNativeCandidateForEverySoftDigitRepresentation() = withPinyin {
        digitActionFactories.forEach { actionFor ->
            typePinyin("shi")
            val candidates = getCandidates(0, 10)
            assertEquals("The single-syllable fixture must expose ten candidates", 10, candidates.size)
            expectCommit(candidates[9].text) {
                assertTrue(selectCandidateForDigit(actionFor('0')))
            }
            // Prediction candidates may remain after a complete commit. Only
            // the two preedits describe whether the input syllable is unfinished.
            withTimeout(EVENT_TIMEOUT_MS) {
                while (clientPreeditCached.isNotEmpty() || inputPanelCached.preedit.isNotEmpty()) {
                    delay(10)
                }
            }
            assertTrue("Selecting a complete syllable must finish composition",
                clientPreeditCached.isEmpty() && inputPanelCached.preedit.isEmpty())
        }
    }

    @Test
    fun softDigitsWithoutNativeCandidatesKeepTheirNormalInputPath() = withPinyin {
        reset()
        assertTrue(getCandidates(0, 1).isEmpty())
        assertNoCommit {
            digitActionFactories.forEach { actionFor ->
                assertFalse("No native candidate means the caller must input the digit normally",
                    selectCandidateForDigit(actionFor('3')))
            }
        }
    }

    @Test
    fun modifiedDigitsAndKeyReleasesCannotSelectANativeCandidate() = withPinyin {
        foldedChoice("kaishi", "▶️", "🔛")
        val before = getCandidates(0, 10).toList()
        val modifiers = listOf(KeyState.Shift, KeyState.Ctrl, KeyState.Alt, KeyState.Meta)
        assertNoCommit {
            modifiers.forEach { modifier ->
                val states = KeyStates(KeyState.Virtual, modifier)
                assertFalse(selectCandidateForDigit(KeyAction.FcitxKeyAction("2", states = states)))
                assertFalse(selectCandidateForDigit(KeyAction.SymAction(
                    KeySym(FcitxKeyMapping.FcitxKey_KP_2),
                    KeyStates(KeyState.Virtual, KeyState.NumLock, modifier)
                )))
            }
            assertFalse(selectCandidateForDigit(KeyAction.FcitxKeyAction("2", up = true)))
        }
        assertEquals("Rejected numeric actions must preserve the displayed list", before, getCandidates(0, 10).toList())
        assertFalse("Rejected numeric actions must preserve composition", isEmpty())
    }

    @Test
    fun supplementaryActionTextPassesTheRealNativeGuardAndCommits() = withPinyin {
        val choice = foldedChoice("kaishi", "▶️", "🔛")
        assertTrue(Character.isSupplementaryCodePoint(choice.action.text.codePointAt(0)))
        expectCommit("🔛") {
            assertTrue(triggerCandidateActionIfCurrent(
                choice.index, choice.head.text, choice.action.id,
                choice.action.text, choice.action.icon
            ))
        }
        assertTrue("Selecting the complete emoji should finish composition", isEmpty())
    }

    @Test
    fun supplementaryHeadAndActionBothRoundTripThroughTheGuard() = withPinyin {
        val choice = foldedChoice("kaixin", "😄", "😆")
        assertTrue(Character.isSupplementaryCodePoint(choice.head.text.codePointAt(0)))
        assertTrue(Character.isSupplementaryCodePoint(choice.action.text.codePointAt(0)))
        expectCommit("😆") {
            assertTrue(triggerCandidateActionIfCurrent(
                choice.index, choice.head.text, choice.action.id,
                choice.action.text, choice.action.icon
            ))
        }
    }

    @Test
    fun wrongHeadActionTextIconAndIdCannotCommit() = withPinyin {
        val choice = foldedChoice("kaishi", "▶️", "🔛")
        val displayedWord = getCandidates(0, 1).single().text
        // Use the displayed text, including any currently enabled traditional conversion.
        assertNotNull(getCandidateActionsIfCurrent(0, displayedWord))
        assertNull(getCandidateActionsIfCurrent(choice.index, "👩‍💻"))
        assertNoCommit {
            assertFalse(triggerCandidateActionIfCurrent(
                choice.index, "👩‍💻", choice.action.id,
                choice.action.text, choice.action.icon
            ))
            assertFalse(triggerCandidateActionIfCurrent(
                choice.index, choice.head.text, choice.action.id,
                "🈳", choice.action.icon
            ))
            assertFalse(triggerCandidateActionIfCurrent(
                choice.index, choice.head.text, choice.action.id,
                choice.action.text, "different-symbol-icon"
            ))
            assertFalse(triggerCandidateActionIfCurrent(
                choice.index, choice.head.text, Int.MIN_VALUE,
                choice.action.text, choice.action.icon
            ))
        }
        assertFalse("Refused actions must preserve composition", isEmpty())
        assertNotNull(getCandidateActionsIfCurrent(choice.index, choice.head.text))
    }

    @Test
    fun sparseSecondPageGuardsAndTriggersTheSmallBulkIndex() = withPinyin {
        setImConfig(PINYIN, RawConfig().apply {
            getOrCreate("SymbolsEnabled").value = "False"
            getOrCreate("FirstPageSymbolQuota").value = "0"
        })
        typePinyin("shi")
        val snapshot = getCandidateViewportSnapshot(6, eligibleOnly = true)
        assertTrue(snapshot.foldingEnabled && snapshot.eligibleCount >= 6)
        val page = snapshot.candidates.filterNot { it.nativeIndex == 1 }.take(5)
        val held = getCandidates(1, 1).single()
        assertEquals(0, page.first().nativeIndex)
        assertEquals(5, page.size)
        assertTrue(setCandidateViewportIfCurrent(snapshot.revision, page.size,
            page.map { it.nativeIndex }.toIntArray(), -1))
        offsetCandidatePage(1)
        val action = requireNotNull(getCandidateActionsIfCurrent(1, held.text))
            .single { it.icon == "block-candidate" }
        assertNull(getCandidateActionsIfCurrent(1, "过期" + held.text))
        offsetCandidatePage(1)
        assertFalse(triggerCandidateActionIfCurrent(1, held.text, action.id, action.text, action.icon))
        offsetCandidatePage(-1)
        try {
            assertTrue(triggerCandidateActionIfCurrent(1, held.text, action.id, action.text, action.icon))
            assertTrue(held.text in getBlockedCandidates(PINYIN, false))
        } finally {
            unblockCandidate(PINYIN, false, held.text)
        }
    }

    @Test
    fun pageChangeChecksTheCurrentPageHeadRatherThanTheGlobalBulkIndex() = withPinyin {
        val choice = foldedChoice("kaishi", "▶️", "🔛")
        assertTrue("The fixture must have a second page",
            getCandidates(0, CANDIDATE_LIMIT).size > MAX_PAGE_SIZE)
        assertTrue("The head must be a page-local action index", choice.index < MIN_PAGE_SIZE)
        offsetCandidatePage(1)
        try {
            // The bulk getter still sees the original global entry. The action
            // getter must instead resolve this index on the new current page.
            assertEquals(choice.head.text, getCandidates(choice.index, 1).single().text)
            assertNull(getCandidateActionsIfCurrent(choice.index, choice.head.text))
            assertNoCommit {
                assertFalse(triggerCandidateActionIfCurrent(
                    choice.index, choice.head.text, choice.action.id,
                    choice.action.text, choice.action.icon
                ))
            }
            assertFalse(isEmpty())
        } finally {
            offsetCandidatePage(-1)
        }
        assertNotNull(getCandidateActionsIfCurrent(choice.index, choice.head.text))
        expectCommit("🔛") {
            assertTrue(triggerCandidateActionIfCurrent(
                choice.index, choice.head.text, choice.action.id,
                choice.action.text, choice.action.icon
            ))
        }
    }

    private data class FoldedChoice(
        val index: Int,
        val head: CandidateWord,
        val action: CandidateAction
    )

    private suspend fun FcitxAPI.typePinyin(input: String) {
        reset()
        input.forEach { key ->
            sendKey(key.toString(), states = KeyStates.Virtual.states)
        }
    }

    private suspend fun FcitxAPI.nativeCandidates(): List<CandidateWord> {
        val candidates = mutableListOf<CandidateWord>()
        while (true) {
            val page = getCandidates(candidates.size, CANDIDATE_LIMIT)
            candidates.addAll(page)
            if (page.size < CANDIDATE_LIMIT) return candidates
        }
    }

    private fun printCandidateSnapshot(label: String, candidates: List<CandidateWord>) {
        val targets = setOf("叉", "茶", "❌", "❎", "🍵", "▶️", "🔛", "😄", "😆")
        val selected = candidates.mapIndexedNotNull { position, candidate ->
            if (candidate.text !in targets) return@mapIndexedNotNull null
            "#$position ${candidate.text}: nativeIndex=${candidate.nativeIndex}, " +
                "displayComment=${candidate.displayComment?.let { "[$it]" } ?: "null"}, " +
                "selectionActionId=${candidate.selectionActionId}, actionSourceText=${candidate.actionSourceText}"
        }
        println("CandidateActionGuardTest $label: ${selected.joinToString("; ")}")
    }

    private suspend fun FcitxAPI.expandedCandidates(
        firstHiddenIndex: Int,
        batchSize: Int = CANDIDATE_LIMIT,
    ): List<CandidateWord> {
        val candidates = mutableListOf<CandidateWord>()
        while (true) {
            val page = getExpandedCandidates(firstHiddenIndex + candidates.size, batchSize, firstHiddenIndex)
            candidates.addAll(page)
            if (page.size < batchSize) return candidates
        }
    }

    private suspend fun FcitxAPI.selectExpandedCandidate(candidate: CandidateWord) {
        assertTrue("Expanded selection must retain a native index", candidate.nativeIndex >= 0)
        if (candidate.selectionActionId >= 0) {
            assertTrue(triggerCandidateActionIfCurrent(
                candidate.nativeIndex, requireNotNull(candidate.actionSourceText),
                candidate.selectionActionId, candidate.text, FOLDED_SYMBOL_ICON
            ))
        } else {
            assertTrue(select(candidate.nativeIndex))
        }
    }

    private suspend fun FcitxAPI.foldedChoice(
        input: String,
        headText: String,
        actionText: String
    ): FoldedChoice {
        reset()
        input.forEach { key ->
            sendKey(key.toString(), states = KeyStates.Virtual.states)
        }
        val candidates = getCandidates(0, CANDIDATE_LIMIT)
        val index = candidates.indexOfFirst { it.text == headText }
        assertTrue("Missing $headText for $input: " +
            candidates.take(12).map { it.text }, index >= 0)
        val head = candidates[index]
        assertEquals("The front-page run must be folded", "…", head.comment)
        val actions = requireNotNull(getCandidateActionsIfCurrent(index, head.text))
        val action = actions.firstOrNull { it.text == actionText && it.icon == FOLDED_SYMBOL_ICON }
        assertNotNull("Missing folded alternative $actionText for $input", action)
        return FoldedChoice(index, head, requireNotNull(action))
    }

    private suspend fun FcitxAPI.expectCommit(
        expected: String,
        action: suspend FcitxAPI.() -> Unit
    ) = coroutineScope {
        val commit = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) {
                eventFlow.filterIsInstance<FcitxEvent.CommitStringEvent>().first().data.text
            }
        }
        action()
        assertEquals("The real native commit differs", expected, commit.await())
    }

    private suspend fun FcitxAPI.assertNoCommit(action: suspend FcitxAPI.() -> Unit) = coroutineScope {
        val commits = Channel<String>(Channel.UNLIMITED)
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            eventFlow.filterIsInstance<FcitxEvent.CommitStringEvent>().collect {
                commits.send(it.data.text)
            }
        }
        try {
            action()
            assertNull("A rejected action emitted a commit",
                withTimeoutOrNull(NO_COMMIT_WINDOW_MS) { commits.receive() })
        } finally {
            collector.cancel()
            commits.close()
        }
    }

    private fun withPinyin(
        extraSchemes: List<String> = emptyList(),
        body: suspend FcitxAPI.() -> Unit
    ) = runBlocking {
        val connection = FcitxDaemon.connect(CLIENT_NAME)
        try {
            withTimeout(READY_TIMEOUT_MS) {
                connection.runOnReady {
                    val originalEnabled = enabledIme().map { it.uniqueName }
                    val originalIme = currentIme().uniqueName
                    assertTrue("The installed APK does not expose full pinyin",
                        availableIme().any { it.uniqueName == PINYIN })
                    val storage = InstrumentationRegistry.getInstrumentation().targetContext
                        .createDeviceProtectedStorageContext()
                    val root = storage.getExternalFilesDir(null) ?: storage.filesDir
                    val blockFile = File(root, "config/conf/blocked-candidates.conf")
                    val originalFiles = buildList {
                        add(File(root, "config/profile"))
                        add(blockFile)
                        add(File(root, "config/conf/pinyin.conf"))
                        for (scheme in extraSchemes + PINYIN) {
                            add(File(root, "config/conf/pinyin/$scheme.conf"))
                        }
                    }.associateWith { it.takeIf(File::exists)?.readBytes() }
                    val enabled = (listOf("keyboard-us") + originalEnabled + PINYIN + extraSchemes).distinct()
                    var activated = false
                    try {
                        if (blockFile.exists()) {
                            assertTrue(blockFile.delete())
                            reloadConfig()
                        }
                        if (enabled != originalEnabled) setEnabledIme(enabled.toTypedArray())
                        activate(TEST_CONTEXT_UID, "candidate-action-guard-test")
                        activated = true
                        setCapFlags(CapabilityFlags(CapabilityFlag.Preedit, CapabilityFlag.Sensitive))
                        focus()
                        activateIme(PINYIN)
                        assertEquals(PINYIN, currentIme().uniqueName)
                        reset()
                        setImConfig(PINYIN, RawConfig().apply {
                            getOrCreate("SymbolsEnabled").value = "True"
                            getOrCreate("FoldSymbolCandidates").value = "True"
                        })
                        body()
                    } finally {
                        withContext(NonCancellable) {
                            try {
                                withTimeout(EVENT_TIMEOUT_MS) {
                                    try {
                                        if (activated) reset()
                                    } finally {
                                        try {
                                            if (enabled != originalEnabled) {
                                                setEnabledIme(originalEnabled.toTypedArray())
                                            }
                                            if (originalIme in originalEnabled) activateIme(originalIme)
                                        } finally {
                                            if (activated) {
                                                focus(false)
                                                deactivate(TEST_CONTEXT_UID)
                                            }
                                        }
                                    }
                                }
                            } finally {
                                // Restore exact profile/configuration bytes, including absent files.
                                originalFiles.forEach { (file, bytes) ->
                                    if (bytes != null) file.writeBytes(bytes)
                                    else if (file.exists()) assertTrue(file.delete())
                                }
                                reloadConfig()
                            }
                        }
                    }
                }
            }
        } finally {
            FcitxDaemon.disconnect(CLIENT_NAME)
        }
    }

    private fun RawConfig.findRecursively(key: String): RawConfig? =
        if (name == key) this else subItems.orEmpty().firstNotNullOfOrNull { it.findRecursively(key) }

    private companion object {
        val digitActionFactories: List<(Char) -> KeyAction> = listOf(
            { KeyAction.FcitxKeyAction(it.toString()) },
            { KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_KP_0 + (it - '0')), NumLockState) },
            { KeyAction.CommitAction(it.toString()) },
            { KeyAction.CommitAction("\u0000$it") },
        )

        const val CLIENT_NAME = "CandidateActionGuardTest"
        const val TEST_CONTEXT_UID = -180117
        const val PINYIN = "pinyin"
        const val XIAOHE = "shuangpin-xiaohe"
        const val ZIRANMA = "shuangpin-ziranma"
        const val FOLDED_SYMBOL_ICON = "folded-symbol"
        const val READY_TIMEOUT_MS = 30_000L
        const val EVENT_TIMEOUT_MS = 10_000L
        const val NO_COMMIT_WINDOW_MS = 250L
        const val CANDIDATE_LIMIT = 128
        const val MIN_PAGE_SIZE = 3
        const val MAX_PAGE_SIZE = 10
    }
}
