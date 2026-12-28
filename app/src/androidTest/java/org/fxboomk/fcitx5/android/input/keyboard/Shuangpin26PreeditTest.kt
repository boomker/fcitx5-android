/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.keyboard

import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.text.Normalizer
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.fxboomk.fcitx5.android.core.CapabilityFlag
import org.fxboomk.fcitx5.android.core.CapabilityFlags
import org.fxboomk.fcitx5.android.core.CandidateWord
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.core.FcitxEvent
import org.fxboomk.fcitx5.android.core.KeyStates
import org.fxboomk.fcitx5.android.core.KeySym
import org.fxboomk.fcitx5.android.core.RawConfig
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.data.pinyin.CustomShuangpinSchemeStore
import org.fxboomk.fcitx5.android.data.pinyin.dict.TextDictionary
import org.fxboomk.fcitx5.android.input.plugin.lua.LuaDateTime
import org.fxboomk.fcitx5.android.input.plugin.lua.LuaPlugin
import org.fxboomk.fcitx5.android.input.plugin.lua.LuaPluginStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test

/** Verify ordinary 26-key input uses the same ordered confirmations as 18-key. */
class Shuangpin26PreeditTest {
    @Test
    fun polyphonicWordsRespectBothShuangpinLayouts() = withIme {
        setImConfig(XIAOHE, getImConfig(XIAOHE)["cfg"].deepCopy().apply {
            getOrCreate("PartialSpLength").value = "2"
        })
        for (compact in listOf(false, true)) {
            reset()
            setCompact(compact)
            suspend fun candidates(code: String): List<String> {
                reset()
                if (compact) {
                    for (letter in code) {
                        val group = Shuangpin18Keys.groups.indexOfFirst { letter in it }
                        assertTrue(group >= 0)
                        val key = KeySym(0x0200E000 + group)
                        sendKey(key, KeyStates.Virtual)
                        sendKey(key, KeyStates.Virtual, up = true)
                    }
                } else {
                    typeCode(code)
                }
                return allCandidates().map { it.text }
            }
            for ((code, expected, wrong) in listOf(
                Triple("buhu", "不糊", "不许"),
                Triple("vhda", "长大", "长城"),
                Triple("ihig", "长城", "长大"),
                Triple("vhd", "长大", "长度"),
                Triple("ihd", "长度", "长大"),
                Triple("ii", "长城", "长大"),
            )) {
                val words = candidates(code)
                assertTrue("$code compact=$compact missing $expected", expected in words)
                assertFalse("$code compact=$compact leaked $wrong", wrong in words)
                val homepage = getCandidates(0, 5).map { it.text }
                assertFalse("$code compact=$compact leaked $wrong on homepage", wrong in homepage)
            }
            assertFalse("长大" in candidates("ihda"))
            assertFalse("长城" in candidates("vhig"))
            assertFalse("vhdmyk compact=$compact", "长电影" in candidates("vhdmyk"))
            assertFalse(
                "vhdmyk compact=$compact leaked 长电影 on homepage",
                "长电影" in getCandidates(0, 5).map { it.text },
            )
            assertTrue("ihdmyk compact=$compact", "长电影" in candidates("ihdmyk"))
            assertFalse("ihjlvh compact=$compact", "长江长" in candidates("ihjlvh"))
            assertTrue("ihjlih compact=$compact", "长江长" in candidates("ihjlih"))
            assertTrue("不许" in candidates("buxu"))
        }
    }

    @Test
    fun fullPinyinFiltersConflictingReadingsAndKeepsValidAlternates() = withIme("pinyin") {
        setImConfig("pinyin", getImConfig("pinyin")["cfg"].deepCopy().apply {
            getOrCreate("PartialSpLength").value = "2"
        })
        for ((code, word, expected) in listOf(
            Triple("buhu", "不许", false),
            Triple("bu'hu", "不许", false),
            Triple("buxu", "不许", true),
            Triple("tezhang", "特长", false),
            Triple("techang", "特长", true),
            Triple("zhangd", "长大", true),
            Triple("changd", "长大", false),
            Triple("chch", "长城", true),
            Triple("zhch", "长城", false),
            Triple("zhangdianying", "长电影", false),
            Triple("zhang'dian'ying", "长电影", false),
            Triple("changdianying", "长电影", true),
            Triple("changjiangzhang", "长江长", false),
            Triple("changjiangchang", "长江长", true),
            Triple("changdayi", "长大衣", true),
            Triple("chaoyang", "朝阳", true),
            Triple("zhaoyang", "朝阳", true),
        )) {
            reset()
            typeCode(code)
            val words = allCandidates()
            assertTrue("No candidates for $code", words.isNotEmpty())
            assertEquals("$code / $word", expected, words.any { it.text == word })
            if (!expected) {
                val homepage = getCandidates(0, 5).map { it.text }
                assertFalse("$code leaked $word on homepage", word in homepage)
            }
        }
    }

    @Test
    fun higherScoringReadingsPrecedeRareCharactersRegardlessOfAnnotationMode() = withIme("pinyin") {
        for (mode in listOf("Only rare characters", "Always show", "Do not show")) {
            reset()
            setImConfig("pinyin", getImConfig("pinyin")["cfg"].deepCopy().apply {
                getOrCreate("PinyinAnnotation").value = mode
            })
            typeCode("cen")
            val all = allCandidates()
            val words = all.filterNot { it.isDeferredFallback }
            assertEquals(mode, listOf("岑", "涔", "梣", "参"), words.take(4).map { it.text })
            val next = words.indexOfFirst { it.text == "㞤" }
            assertTrue("Missing lower-scoring 㞤 in $mode", next > 3)
            if (mode == "Only rare characters") {
                assertTrue(words[3].comment.isEmpty())
                assertTrue(words[next].comment.isNotEmpty())
            }
            val selected = words[3]
            assertTrue("参 is missing its native index in $mode: $selected", selected.nativeIndex >= 0)
            assertEquals(all[selected.nativeIndex].text, selected.text)
            selectAndAssertCommit(selected.nativeIndex, "参")
        }
    }

    @Test
    fun rareReadingsStayOffTheFirstRowAndCommitFromExpansion() = withIme("pinyin") {
        for ((code, word) in listOf(
            "bo" to "般", "ang" to "仰", "chong" to "种", "ga" to "夹",
            "kuo" to "适", "zuan" to "赚", "ze" to "侧", "zhai" to "择",
        )) {
            reset()
            typeCode(code)
            val expanded = getExpandedCandidates(0, CANDIDATE_LIMIT, 0)
            val rare = expanded.first { it.text == word }
            assertTrue("$code / $word is eligible for the first row", rare.isDeferredFallback)
            assertTrue("$code lost its normal candidates", expanded.any { !it.isDeferredFallback })
            selectAndAssertCommit(rare.nativeIndex, word)
        }
    }

    @Test
    fun exactShortcutOverridesRareReadingInPreviewAndDefaultCommit() = withIme("pinyin", syllableBar = true) {
        val store = LuaPluginStore.appStore()
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        assumeFalse("Preserve an imported date plugin", store.entries(assets::open).any {
            it.builtin == LuaPlugin.Date && it.imported
        })
        val original = store.dateTime()
        val enabled = LuaPlugin.Date in store.enabled()
        val reload = FcitxDaemon::applyLuaPlugins
        try {
            store.setDateTime(LuaDateTime(dateCode = "cen"), reload)
            store.setEnabled(LuaPlugin.Date, true, reload)
            setImConfig("pinyin", getImConfig("pinyin")["cfg"].deepCopy().apply {
                getOrCreate("SwitchInputMethodBehavior").value = "Commit default selection"
            })
            typeCode("cen")
            val first = getCandidates(0, 1).single()
            assertTrue("Expected a date shortcut for cen: $first", first.isLuaCandidate)
            assertTrue(first.text.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")))
            awaitCode(first.text)
            coroutineScope {
                val commit = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(EVENT_TIMEOUT_MS) {
                        eventFlow.filterIsInstance<FcitxEvent.CommitStringEvent>().first().data.text
                    }
                }
                activateIme("keyboard-us")
                assertEquals(first.text, commit.await())
            }
        } finally {
            try {
                store.setDateTime(original, reload)
            } finally {
                store.setEnabled(LuaPlugin.Date, enabled, reload)
            }
        }
    }

    @Test
    fun zhaiKeepsTheRareReadingSelectableAndZaoReplacesZaiUntilUndo() =
        withIme("pinyin", syllableBar = true) {
            typeCode("zhai")
            awaitPanelCode("zhai")
            val candidates = allCandidates()
            val index = candidates.indexOfFirst { it.text == "侧" }
            assertTrue("Expected 侧 after the first candidate: $candidates", index > 0)
            assertTrue("侧 must stay off the zhai homepage", candidates[index].isDeferredFallback)
            selectAndAssertCommit(candidates[index].nativeIndex.takeIf { it >= 0 } ?: index, "侧")
            reset()
            typeCode("zai")
            awaitPanelCode("zai")
            val zao = requireNotNull(inputPanelCached.syllables).single { it.text == "zao" }
            nextPanel { triggerCandidateListTabAction(zao.id) }
            awaitPanelCode("zao")
            assertTrue(allCandidates().any { it.text == "早" })
            nextPanel { press("BackSpace") }
            awaitPanelCode("zai")
        }

    @Test
    fun fullPinyinPreservesWholeSyllableCorrectionsAndTheirActions() =
        withIme("pinyin", syllableBar = true) {
            typeCode("ke")
            awaitPanelCode("ke")
            val expanded = inputPanelCached.tabs.filter { it.id >= 0 }.map { it.text }
            assertTrue("Missing correction in expanded panel: $expanded", expanded.containsAll(listOf("ke", "le")))
            val choices = requireNotNull(inputPanelCached.syllables)
            assertEquals(expanded, choices.map { it.text })
            val le = choices.single { it.text == "le" }
            assertFalse(le.isCheckable)
            nextPanel { triggerCandidateListTabAction(le.id) }
            awaitPanel("le confirmed without consuming the typed code") {
                it.preedit.toString() == "le" && it.syllables?.isEmpty() == true &&
                    it.tabs.filter { tab -> tab.id >= 0 }.map { tab -> tab.text } == listOf("le")
            }
            nextPanel { press("BackSpace") }
            awaitPanel("both readings restored after undo") {
                it.preedit.toString() == "ke" && it.syllables?.map { action -> action.text } == expanded
            }

            reset()
            setImConfig("pinyin", getImConfig("pinyin")["cfg"].deepCopy().apply {
                getOrCreate("Fuzzy").getOrCreate("Correction").value = "None"
            })
            typeCode("ke")
            awaitPanel("ke without correction") {
                it.preedit.toString() == "ke" && it.syllables?.map { action -> action.text } == listOf("ke")
            }
        }

    @Test
    fun fullPinyinDoesNotExposeInnerOrBareTrailingSyllables() = withIme("pinyin", syllableBar = true) {
        typeCode("buh")
        awaitPanel("a bare trailing initial has no syllable action") { panel ->
            panel.preedit.toString() == "bu h" && panel.syllables?.any { it.text == "bu" } == true &&
                panel.syllables.none { it.isSeparator || it.text == "h" }
        }
        reset()
        typeCode("chua")
        awaitPanel("a complete chua syllable has one whole-range action") { panel ->
            panel.preedit.toString() == "chua" && panel.syllables?.any { it.text == "chua" } == true &&
                panel.syllables.none { it.isSeparator || it.text == "a" || it.text == "an" }
        }
    }

    @Test
    fun compactInitialsRejectUnrequestedRetroflexWhileKeepingCommonWords() = withIme {
        setImConfig(XIAOHE, getImConfig(XIAOHE)["cfg"].deepCopy().apply {
            getOrCreate("PartialSpLength").value = "3"
        })
        setCompact(true)
        for ((code, expected, present) in listOf(
            Triple("nuvid", "南十字船队", false),
            Triple("wum", "为什么", true),
        )) {
            reset()
            for (chr in code) {
                val index = Shuangpin18Keys.groups.indexOfFirst { chr in it }
                assertTrue(index >= 0)
                val key = KeySym(0x0200E000 + index)
                sendKey(key, KeyStates.Virtual)
                sendKey(key, KeyStates.Virtual, up = true)
            }
            awaitPanel("the grouped composition") { clientPreeditCached.isNotEmpty() }
            assertEquals("Unexpected compact abbreviation for $code", present,
                getCandidates(0, CANDIDATE_LIMIT).any { it.text == expected })
        }
    }

    @Test
    fun invalidPairOffersAbbreviationsAndOnlyMatchingSingleCharacters() = withIme(isolateCorrection = true) {
        setImConfig(XIAOHE, getImConfig(XIAOHE)["cfg"].deepCopy().apply {
            getOrCreate("PartialSpLength").value = "2"
            getOrCreate("PinyinAnnotation").value = "Always show"
            getOrCreate("SymbolsEnabled").value = "False"
        })
        typeCode("qo")
        awaitCode("qo")
        awaitPanel("all qo correction readings") {
            it.tabs.filter { action -> action.id >= 0 }.map { action -> action.text }
                .containsAll(listOf("qi", "qie", "wo"))
        }
        val candidates = allCandidates()
        val best = candidates.single { it.isBestAbbreviation }
        assertTrue("The best qo abbreviation lost its classification", best.isAbbreviation)
        assertTrue("qo did not offer a vowel-initial abbreviation",
            candidates.any { it.isAbbreviation && it.text in listOf("求偶", "奇偶", "群殴", "千欧") })
        val singles = candidates.filter { Character.codePointCount(it.text, 0, it.text.length) == 1 }
        assertTrue("Matched correction singles were still limited to the recovery pool", singles.size > 3)
        assertEquals("A qo single character had a reading outside its pending syllables",
            setOf("(qi)", "(qie)", "(wo)"), singles.map { it.annotationWithoutTone() }.toSet())
        assertFalse("qo still offered unrelated q-prefix characters",
            singles.any { it.text in listOf("全", "去", "前", "钱", "却") })
        selectAndAssertCommit(best.nativeIndex.takeIf { it >= 0 } ?: candidates.indexOf(best), best.text)
    }

    @Test
    fun invalidPairAfterAConfirmedSelectedPrefixKeepsItsReadingsAndAbbreviation() = withIme(isolateCorrection = true) {
        setImConfig(XIAOHE, getImConfig(XIAOHE)["cfg"].deepCopy().apply {
            getOrCreate("PartialSpLength").value = "2"
            getOrCreate("PinyinAnnotation").value = "Always show"
            getOrCreate("SymbolsEnabled").value = "False"
        })
        typeCode("niqo")
        awaitCode("niqo")
        pickSyllable("ni")
        val before = allCandidates()
        val prefix = before.first { it.text == "你" }
        assertTrue("The confirmed prefix could not be selected",
            select(prefix.nativeIndex.takeIf { it >= 0 } ?: before.indexOf(prefix)))
        awaitCode("你qo")
        val remaining = allCandidates()
        assertEquals("The consumed ni confirmation hid the remaining best abbreviation", 1,
            remaining.count { it.isBestAbbreviation })
        val singles = remaining.filter { Character.codePointCount(it.text, 0, it.text.length) == 1 }
        assertEquals("The consumed ni confirmation restored unrelated q-prefix readings",
            setOf("(qi)", "(qie)", "(wo)"), singles.map { it.annotationWithoutTone() }.toSet())
        pickSyllable("qi")
        awaitCode("你qi")
        val confirmed = allCandidates()
        val matching = confirmed.filter { Character.codePointCount(it.text, 0, it.text.length) == 1 }
        assertTrue("Confirming qi lost its single-character candidates", matching.isNotEmpty())
        assertTrue("Confirming qi retained a different reading", matching.all { it.annotationWithoutTone() == "(qi)" })
        val single = matching.first()
        selectAndAssertCommit(single.nativeIndex.takeIf { it >= 0 } ?: confirmed.indexOf(single), "你${single.text}")
    }

    @Test
    fun invalidPairOffersOneDefaultCorrectionWithoutChangingItsCode() = withIme(isolateCorrection = true) {
        setImConfig(XIAOHE, getImConfig(XIAOHE)["cfg"].deepCopy().apply {
            getOrCreate("Fuzzy").getOrCreate("Correction").value = "None"
        })
        assertEquals("None", getImConfig(XIAOHE)["cfg"]["Fuzzy"]["Correction"].value)
        reset()
        typeCode("fm")
        awaitCode("fm")
        val candidates = getCandidates(0, CANDIDATE_LIMIT)
        val fallbacks = candidates.withIndex().filter { it.value.isFallback }
        assertEquals("An invalid pair must have exactly one marked correction", 1, fallbacks.size)
        val fallback = fallbacks.single()
        assertFalse("The default primary correction was marked deferred", fallback.value.isDeferredFallback)
        assertEquals("The primary correction's word and reading were duplicated", 1,
            candidates.count { it.text == fallback.value.text && it.comment == fallback.value.comment })
        assertEquals("The correction must be one character", 1,
            Character.codePointCount(fallback.value.text, 0, fallback.value.text.length))
        awaitCode("fm")
        coroutineScope {
            val commit = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(EVENT_TIMEOUT_MS) {
                    eventFlow.filterIsInstance<FcitxEvent.CommitStringEvent>().first().data.text
                }
            }
            assertTrue("The correction could not be selected", select(fallback.index))
            assertEquals(fallback.value.text, commit.await())
        }
        awaitCode("")
        assertTrue("Selecting the correction left part of the invalid pair", isEmpty())
    }

    @Test
    fun invalidPairInAWordOffersACompleteCandidateWithoutConfirmation() = withIme(isolateCorrection = true) {
        setImConfig(XIAOHE, getImConfig(XIAOHE)["cfg"].deepCopy().apply {
            getOrCreate("PinyinAnnotation").value = "Always show"
        })
        typeCode("fqyi")
        awaitCode("fqyi")
        awaitPanel("the unconfirmed fei reading") {
            it.tabs.any { action -> action.id >= 0 && action.text == "fei" }
        }
        val candidates = getCandidates(0, CANDIDATE_LIMIT)
        val fallback = candidates.withIndex().single { it.value.isFallback }
        assertFalse("The complete primary correction was marked deferred", fallback.value.isDeferredFallback)
        assertEquals("非遗", fallback.value.text)
        assertEquals("Only single characters are annotated in this mode", "", fallback.value.comment)
        assertEquals("The same complete reading was listed twice", 1,
            candidates.count { it.text == fallback.value.text && it.comment == fallback.value.comment })
        assertTrue("Recovery changed the current unconfirmed syllable",
            inputPanelCached.tabs.any { it.id >= 0 && it.text == "fei" })
        selectAndAssertCommit(fallback.value.nativeIndex.takeIf { it >= 0 } ?: fallback.index, "非遗")
    }

    @Test
    fun twoInvalidPairsProduceOneBoundedSelectableCompleteCorrection() = withIme(isolateCorrection = true) {
        setImConfig(XIAOHE, getImConfig(XIAOHE)["cfg"].deepCopy().apply {
            // Folded symbols also use isDeferredFallback for first-page placement.
            getOrCreate("FoldSymbolCandidates").value = "False"
            getOrCreate("PinyinAnnotation").value = "Always show"
        })
        typeCode("fqfq")
        awaitCode("fqfq")
        val candidates = getCandidates(0, CANDIDATE_LIMIT)
        val main = candidates.withIndex().single { it.value.isFallback }
        assertFalse("The complete primary correction was marked deferred", main.value.isDeferredFallback)
        assertEquals("The recovery must consume both syllables", 2,
            Character.codePointCount(main.value.text, 0, main.value.text.length))
        val group = candidates.filter { it.isFallback || it.isDeferredCorrection }
        assertTrue("The recovery alternatives exceeded their limit", group.size in 1..3)
        assertEquals("Recovery alternatives duplicated a word and reading", group.size,
            group.map { it.text to it.comment }.distinct().size)
        selectAndAssertCommit(main.value.nativeIndex.takeIf { it >= 0 } ?: main.index, main.value.text)
    }

    @Test
    fun recoveryKeepsConfirmationUndoDeletionAndCursorSemantics() = withIme(isolateCorrection = true) {
        typeCode("fqyi")
        awaitCode("fqyi")
        assertEquals(1, getCandidates(0, CANDIDATE_LIMIT).count { it.isFallback })
        // Merely displaying a recovery must not add a hidden confirmation to undo.
        nextPanel { press("BackSpace") }
        awaitCode("fqy")
        assertFalse(getCandidates(0, CANDIDATE_LIMIT).any { it.isFallback })
        typeCode("i")
        awaitCode("fqyi")
        pickSyllable("fei")
        awaitCode("fwyi")
        awaitPanel("yi after the explicit fei confirmation") {
            it.tabs.any { action -> action.id >= 0 && action.text == "yi" } &&
                it.tabs.none { action -> action.id >= 0 && action.text == "fei" }
        }
        nextPanel { press("BackSpace") }
        awaitCode("fqyi")
        awaitPanel("fei after undoing the explicit confirmation") {
            it.tabs.any { action -> action.id >= 0 && action.text == "fei" }
        }
        assertEquals(1, getCandidates(0, CANDIDATE_LIMIT).count { it.isFallback })
        nextPanel { press("Left") }
        assertFalse("A recovery escaped the composition-end cursor restriction",
            getCandidates(0, CANDIDATE_LIMIT).any { it.isFallback })
        nextPanel { press("Right") }
        awaitCode("fqyi")
        assertEquals(1, getCandidates(0, CANDIDATE_LIMIT).count { it.isFallback })
        nextPanel { press("BackSpace") }
        awaitCode("fqy")
    }

    @Test
    fun wordRecoveryRequiresEnabledCorrectionAndCompleteInvalidPairs() = withIme(isolateCorrection = true) {
        for (code in listOf("fqy", "fwyi")) {
            reset()
            typeCode(code)
            awaitCode(code)
            assertFalse("Recovery was offered for an incomplete or fully legal input: $code",
                getCandidates(0, CANDIDATE_LIMIT).any { it.isFallback })
        }
        setImConfig(XIAOHE, getImConfig(XIAOHE)["cfg"].deepCopy().apply {
            getOrCreate("Fuzzy").getOrCreate("Correction").value = "None"
        })
        reset()
        typeCode("fqyi")
        awaitCode("fqyi")
        assertFalse("Disabled correction still generated a complete recovery",
            getCandidates(0, CANDIDATE_LIMIT).any { it.isFallback || it.isDeferredCorrection })
        assertFalse("Disabled correction still offered fei for fq",
            inputPanelCached.tabs.any { it.id >= 0 && it.text == "fei" })
    }

    @Test
    fun validPairsDoNotCreateFallbackCorrections() = withIme {
        for (code in listOf("ni", "ma")) {
            reset()
            typeCode(code)
            awaitCode(code)
            val candidates = getCandidates(0, CANDIDATE_LIMIT)
            assertTrue("A valid pair lost all candidates", candidates.isNotEmpty())
            assertFalse("A valid pair was marked as a correction", candidates.any { it.isFallback })
        }
    }

    @Test
    fun compactGroupedInputDoesNotCreateThe26KeyFallback() = withIme {
        for (code in listOf("ni", "fm")) {
            reset()
            setCompact(true)
            for (chr in code) {
                val index = Shuangpin18Keys.groups.indexOfFirst { chr in it }
                assertTrue(index >= 0)
                val key = KeySym(0x0200E000 + index)
                sendKey(key, KeyStates.Virtual)
                sendKey(key, KeyStates.Virtual, up = true)
            }
            awaitPanel("the grouped client preedit") { clientPreeditCached.isNotEmpty() }
            val candidates = getCandidates(0, CANDIDATE_LIMIT)
            if (code == "ni") assertTrue("The valid grouped pair lost all candidates", candidates.isNotEmpty())
            assertFalse("The 26-key fallback leaked into the compact layout", candidates.any { it.isFallback })
        }
    }

    @Test
    fun syllablesAdvanceInOrderWithoutChangingTheTypedCode() = withIme {
        typeCode("nihc")
        awaitCode("nihc")
        awaitPanel("only the ordinary ni syllable") {
            it.tabs.filter { action -> action.id >= 0 }.map { action -> action.text } == listOf("ni")
        }
        pickSyllable("ni")
        awaitCode("nihc")
        awaitPanel("the next hao syllable") {
            it.tabs.any { action -> action.text == "hao" } &&
                it.tabs.none { action -> action.text == "ni" }
        }
        pickSyllable("hao")
        awaitCode("nihc")
        awaitPanel("both pairs confirmed") { it.tabs.none { action -> action.id >= 0 } }
        assertEquals("你好", getCandidates(0, CANDIDATE_LIMIT).first().text)
    }

    @Test
    fun unmappedConfirmationStaysOutOfFinishedEditorText() {
        val name = CustomShuangpinSchemeStore.currentUniqueName()
        withIme(name) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val app = instrumentation.targetContext.createDeviceProtectedStorageContext()
            val file = File(app.getExternalFilesDir(null) ?: app.filesDir, "config/pinyin/sp.dat")
            val original = file.takeIf(File::isFile)?.readBytes()
            try {
                file.parentFile!!.mkdirs()
                file.writeText("=*\nai=d\n")
                for (panel in listOf(true, false)) {
                    reset()
                    setImConfig(name, getImConfig(name)["cfg"].deepCopy().apply {
                        getOrCreate("PreeditMode").value = if (panel) "Commit preview" else "Composing pinyin"
                        getOrCreate("Fuzzy").getOrCreate("Z_ZH").value = "True"
                    })
                    typeCode("zd")
                    pickSyllable("zhai")
                    if (panel) {
                        awaitPanelCode("zd✓")
                    } else {
                        awaitCode("zd")
                        val code = clientPreeditCached.toString()
                        instrumentation.runOnMainSync {
                            val editor = EditText(instrumentation.targetContext)
                            editor.setText("abc")
                            editor.setSelection(3)
                            val connection = requireNotNull(editor.onCreateInputConnection(EditorInfo()))
                            assertTrue(connection.setComposingText(code, 1))
                            editor.setSelection(0)
                            assertTrue(connection.finishComposingText())
                            assertEquals("abczd", editor.text.toString())
                        }
                    }
                    nextPanel { press("BackSpace") }
                    awaitPanel("zhai available again") { it.tabs.any { action -> action.text == "zhai" } }
                }
            } finally {
                if (original != null) file.writeBytes(original)
                else if (file.exists()) assertTrue(file.delete())
            }
        }
    }

    @Test
    fun confirmedAndPendingPairsUseTheSameDisplayMode() = withIme(syllableBar = true) {
        for (full in listOf(false, true)) {
            for (partialLength in listOf(0, 2)) {
                reset()
                setImConfig(XIAOHE, getImConfig(XIAOHE)["cfg"].deepCopy().apply {
                    getOrCreate("PinyinInPreedit").value = if (full) "True" else "False"
                    getOrCreate("PartialSpLength").value = partialLength.toString()
                    getOrCreate("Fuzzy").getOrCreate("Z_ZH").value = "True"
                    getOrCreate("Fuzzy").getOrCreate("PartialFinal").value = "True"
                })
                typeCode("zdhc")
                val before = if (full) "zai hao" else "zd hc"
                val after = if (full) "zhai hao" else "vd hc"
                awaitPanel("both pairs pending as $before") { it.preedit.toString() == before }
                val zhai = inputPanelCached.syllables!!.single { it.text == "zhai" }
                nextPanel { triggerCandidateListTabAction(zhai.id) }
                awaitPanel("only the first pair confirmed as $after") {
                    it.preedit.toString() == after && it.syllables?.any { s -> s.text == "hao" } == true
                }
                nextPanel { press("BackSpace") }
                awaitPanel("original pairs restored as $before") { it.preedit.toString() == before }
            }
            reset()
            typeCode("a")
            awaitPanelCode("a")
            val ang = inputPanelCached.syllables!!.single { it.text == "ang" }
            nextPanel { triggerCandidateListTabAction(ang.id) }
            awaitPanelCode(if (full) "ang" else "ah")
            nextPanel { press("BackSpace") }
            awaitPanelCode("a")
        }
    }

    @Test
    fun fullPinyinHighlightChangesSegmentationWithoutEditingInput() = withIme("pinyin") {
        setImConfig("pinyin", getImConfig("pinyin")["cfg"].deepCopy().apply {
            getOrCreate("Fuzzy").apply {
                getOrCreate("Inner").value = "True"
                getOrCreate("Correction").value = "None"
            }
        })
        reset()
        typeCode("xian")
        val words = getCandidates(0, CANDIDATE_LIMIT).map { it.text }
        for ((word, code) in listOf("西安" to "xi an", "先" to "xian", "西" to "xi an", "先" to "xian")) {
            val index = words.indexOf(word)
            assertTrue("Missing $word in ${words.take(12)}", index >= 0)
            assertTrue(setCandidateCursor(index))
            val matched = withTimeoutOrNull(EVENT_TIMEOUT_MS) {
                while (clientPreeditCached.toString() != code || clientPreeditCached.cursor != code.length) {
                    delay(10)
                }
                true
            }
            assertTrue("$word expected '$code', got '$clientPreeditCached' at ${clientPreeditCached.cursor}",
                matched == true)
        }
        assertEquals(words, getCandidates(0, CANDIDATE_LIMIT).map { it.text })
        assertTrue(setCandidateCursor(words.indexOf("西安")))
        moveCursor(4) // xi a|n
        press("BackSpace")
        awaitCode("xin")
    }

    @Test
    fun shuangpinHighlightSwitchesBetweenFullPairAndInitials() =
        withIme(boundaryDictionary = true, syllableBar = true) {
            for (full in listOf(false, true)) {
                setImConfig(XIAOHE, getImConfig(XIAOHE)["cfg"].deepCopy().apply {
                    getOrCreate("PartialSpLength").value = "2"
                    getOrCreate("PinyinInPreedit").value = if (full) "True" else "False"
                    getOrCreate("Fuzzy").getOrCreate("Correction").value = "None"
                })
                reset()
                typeCode("bd")
                val words = getCandidates(0, CANDIDATE_LIMIT).map { it.text }
                val pair = if (full) "bai" else "bd"
                for ((word, code) in listOf("白" to pair, "不对" to "b d", "白" to pair)) {
                    val index = words.indexOf(word)
                    assertTrue("Missing $word in ${words.take(12)}", index >= 0)
                    assertTrue(setCandidateCursor(index))
                    awaitPanel("$word with code '$code'") {
                        it.preedit.toString() == code && it.preedit.cursor == code.length
                    }
                }
                assertEquals(words, getCandidates(0, CANDIDATE_LIMIT).map { it.text })
            }
        }

    @Test
    fun separateAbbreviatedInitialsKeepTheCompleteShuangpinAlternative() =
        withIme(boundaryDictionary = true, syllableBar = true) {
            for (completePinyin in listOf(false, true)) {
                for (prefix in listOf("", "ni")) {
                    setImConfig(XIAOHE, getImConfig(XIAOHE)["cfg"].deepCopy().apply {
                        getOrCreate("PartialSpLength").value = "2"
                        getOrCreate("PinyinInPreedit").value = if (completePinyin) "True" else "False"
                        getOrCreate("Fuzzy").getOrCreate("Correction").value = "None"
                    })
                    reset()
                    typeCode(prefix + "bd")
                    val before = if (prefix.isEmpty()) "b d" else "ni b d"
                    awaitPanel("the distinct b and d syllables at the endpoint") {
                        it.preedit.toString() == before && it.syllables != null
                    }
                    val bai = inputPanelCached.syllables!!.singleOrNull { it.text == "bai" }
                    assertTrue("Separate b d syllables must keep bai as an alternative", bai != null)
                    assertFalse(bai!!.isCheckable)
                    nextPanel { triggerCandidateListTabAction(bai.id) }
                    val confirmed = (if (prefix.isEmpty()) "" else "ni ") +
                        (if (completePinyin) "bai" else "bd")
                    awaitPanel("only the endpoint confirmed as bai") { panel ->
                        panel.preedit.toString() == confirmed &&
                            if (prefix.isEmpty()) panel.syllables?.isEmpty() == true
                            else panel.syllables?.any { it.text == "ni" } == true &&
                                panel.syllables.none { it.text == "bai" }
                    }
                    if (prefix.isNotEmpty()) {
                        val head = inputPanelCached.syllables!!.single { it.text == "ni" }
                        nextPanel { triggerCandidateListTabAction(head.id) }
                        awaitPanel("the already displayed prefix explicitly confirmed") {
                            it.preedit.toString() == confirmed && it.syllables?.isEmpty() == true
                        }
                        nextPanel { press("BackSpace") }
                        awaitPanel("only the explicit prefix confirmation undone") { panel ->
                            panel.preedit.toString() == confirmed &&
                                panel.syllables?.any { it.text == "ni" } == true &&
                                panel.syllables.none { it.text == "bai" }
                        }
                    }
                    nextPanel { press("BackSpace") }
                    awaitPanel("the distinct b d segmentation restored after undo") {
                        it.preedit.toString() == before &&
                            it.syllables?.any { action -> action.text == "bai" } == true
                    }
                }
            }
        }

    @Test
    fun repeatedBaiAlternativesKeepSeparateEndpointsForLongPreedit() =
        withIme(boundaryDictionary = true, syllableBar = true) {
        for (completePinyin in listOf(false, true)) {
            setImConfig(XIAOHE, getImConfig(XIAOHE)["cfg"].deepCopy().apply {
                getOrCreate("PartialSpLength").value = "2"
                getOrCreate("PinyinInPreedit").value = if (completePinyin) "True" else "False"
                getOrCreate("Fuzzy").getOrCreate("Correction").value = "None"
            })
            val confirmed = if (completePinyin) "bai" else "bd"
            for (tailFirst in listOf(false, true)) {
                reset()
                typeCode("bdbd")
                awaitPanel("four displayed initials with separate bai endpoints") {
                    it.preedit.toString() == "b d b d" &&
                        it.syllables?.count { action -> action.text == "bai" } == 2
                }
                val actions = inputPanelCached.syllables!!
                val choices = actions.filter { it.text == "bai" }
                assertNotEquals(choices.first().id, choices.last().id)
                assertEquals(1, actions.count { it.isSeparator })
                val divider = actions.indexOfFirst { it.isSeparator }
                assertTrue(actions.indexOf(choices.first()) < divider)
                assertTrue(actions.indexOf(choices.last()) > divider)
                val first = if (tailFirst) choices.last() else choices.first()
                nextPanel { triggerCandidateListTabAction(first.id) }
                val partial = if (tailFirst) "b d $confirmed" else "$confirmed b d"
                // The first row can promote two complete pairs ahead of the
                // decoder's mixed reading. Both must leave one choice pending.
                suspend fun highlightMixedReading() {
                    val words = allCandidates().map { it.text }
                    val mixed = if (tailFirst) "不对白" else "白不对"
                    val index = words.indexOf(mixed)
                    assertTrue("Missing $mixed in ${words.take(20)}", index >= 0)
                    if (!tailFirst) {
                        val whole = words.indexOf("白白")
                        assertTrue("Missing 白白 in ${words.take(20)}", whole >= 0)
                        assertTrue(setCandidateCursor(whole))
                        awaitPanel("two complete pairs with one pending bai") {
                            it.preedit.toString() == "$confirmed $confirmed" &&
                                it.syllables?.count { action -> action.text == "bai" } == 1
                        }
                    }
                    assertTrue(setCandidateCursor(index))
                }
                highlightMixedReading()
                awaitPanel("only the clicked endpoint confirmed") {
                    it.preedit.toString() == partial &&
                        it.syllables?.count { action -> action.text == "bai" } == 1
                }
                assertFalse(inputPanelCached.syllables!!.any { it.isSeparator })
                val remaining = inputPanelCached.syllables!!.single { it.text == "bai" }
                nextPanel { triggerCandidateListTabAction(remaining.id) }
                awaitPanel("both bai endpoints confirmed independently") {
                    it.preedit.toString() == "$confirmed $confirmed" &&
                        it.syllables?.isEmpty() == true
                }
                nextPanel { press("BackSpace") }
                highlightMixedReading()
                awaitPanel("the most recent bai confirmation undone") {
                    it.preedit.toString() == partial &&
                        it.syllables?.count { action -> action.text == "bai" } == 1
                }
                nextPanel { press("BackSpace") }
                awaitPanel("both independent bai choices restored") {
                    it.preedit.toString() == "b d b d" &&
                        it.syllables?.count { action -> action.text == "bai" } == 2 &&
                        it.syllables.count { action -> action.isSeparator } == 1
                }
            }
        }
    }

    @Test
    fun xiaoheVtPreeditChoicesMatchTheExpandedSyllableActions() =
        withIme(XIAOHE, syllableBar = true) {
        for (partialLength in listOf(0, 2)) {
            for (completePinyin in listOf(false, true)) {
                for (compact in listOf(false, true)) {
                    setImConfig(XIAOHE, getImConfig(XIAOHE)["cfg"].deepCopy().apply {
                        getOrCreate("PartialSpLength").value = partialLength.toString()
                        getOrCreate("PinyinInPreedit").value = if (completePinyin) "True" else "False"
                    })
                    reset()
                    setCompact(compact)
                    if (compact) {
                        for (letter in "vt") {
                            val index = Shuangpin18Keys.groups.indexOfFirst { letter in it }
                            assertTrue(index >= 0)
                            val action = Shuangpin18Keys.action(index)
                            sendKey(action.sym, action.states)
                            sendKey(action.sym, action.states, up = true)
                        }
                    } else {
                        typeCode("vt")
                    }
                    val scenario = "compact=$compact; partialLength=$partialLength; completePinyin=$completePinyin"
                    awaitPanel("the vt composition with $scenario") {
                        it.preedit.isNotEmpty() && it.tabs.any { action -> action.id >= 0 }
                    }
                    println("vt $scenario; input=vt; preedit=${inputPanelCached.preedit}; " +
                        "tabs=${inputPanelCached.tabs.toList()}; syllables=${inputPanelCached.syllables?.toList()}")
                    val originalPreedit = inputPanelCached.preedit.toString()
                    awaitPanel("the vt preedit choices match the expanded actions with $scenario") { panel ->
                        val expanded = panel.tabs.filter { it.id >= 0 }.map { it.text }
                        val projected = panel.syllables?.filterNot { it.isSeparator }?.map { it.text }
                        projected != null && projected.size == expanded.size &&
                            projected.toSet() == expanded.toSet()
                    }
                    val choice = inputPanelCached.syllables!!.first { !it.isSeparator }
                    assertFalse("A preedit syllable choice must confirm its range", choice.isCheckable)
                    nextPanel { triggerCandidateListTabAction(choice.id) }
                    awaitPanel("the vt pair confirmed with $scenario") { it.syllables?.isEmpty() == true }
                    nextPanel { press("BackSpace") }
                    awaitPanel("the vt choices restored after undo with $scenario") { panel ->
                        panel.preedit.toString() == originalPreedit &&
                            panel.syllables?.any { it.text == choice.text } == true
                    }
                }
            }
        }
    }

    @Test
    fun ordinaryShuangpinEquivalentBaiRemainsAvailableUntilConfirmed() =
        withIme(XIAOHE, syllableBar = true) {
        for (completePinyin in listOf(false, true)) {
            setImConfig(XIAOHE, getImConfig(XIAOHE)["cfg"].deepCopy().apply {
                getOrCreate("PinyinInPreedit").value = if (completePinyin) "True" else "False"
                getOrCreate("Fuzzy").getOrCreate("Correction").value = "None"
            })
            reset()
            typeCode("bd")
            awaitPanelCode(if (completePinyin) "bai" else "bd")
            awaitPanel("the equivalent bai reading remains available for confirmation") { panel ->
                panel.syllables?.count { it.text == "bai" } == 1
            }
            val choice = inputPanelCached.syllables!!.single { it.text == "bai" }
            nextPanel { triggerCandidateListTabAction(choice.id) }
            awaitPanelCode(if (completePinyin) "bai" else "bd")
            awaitPanel("bai removed only after its explicit confirmation") {
                it.syllables?.isEmpty() == true
            }
            nextPanel { press("BackSpace") }
            awaitPanelCode(if (completePinyin) "bai" else "bd")
            awaitPanel("the equivalent bai reading restored after undo") { panel ->
                panel.syllables?.count { it.text == "bai" } == 1
            }
        }
    }

    @Test
    fun fullPinyinKeepsDisplayedEndpointChoicesUntilExplicitlyConfirmed() =
        withIme("pinyin", syllableBar = true) {
        setImConfig("pinyin", getImConfig("pinyin")["cfg"].deepCopy().apply {
            getOrCreate("Fuzzy").getOrCreate("Correction").value = "None"
        })
        reset()
        typeCode("nihao")
        awaitPanelCode("nihao")
        awaitPanel("displayed ni and hao remain available for confirmation") { panel ->
            panel.syllables?.map { it.text }?.containsAll(listOf("ni", "hao")) == true
        }
        val tail = inputPanelCached.syllables!!.single { it.text == "hao" }
        assertFalse(tail.isCheckable)
        nextPanel { triggerCandidateListTabAction(tail.id) }
        awaitPanelCode("nihao")
        awaitPanel("only the explicitly confirmed displayed tail is removed") { panel ->
            panel.syllables?.any { it.text == "ni" } == true &&
                panel.syllables.none { it.text == "hao" }
        }
        val head = inputPanelCached.syllables!!.single { it.text == "ni" }
        nextPanel { triggerCandidateListTabAction(head.id) }
        awaitPanelCode("nihao")
        awaitPanel("both displayed endpoint readings explicitly confirmed") { it.syllables?.isEmpty() == true }
        nextPanel { press("BackSpace") }
        awaitPanelCode("nihao")
        awaitPanel("the last displayed head confirmation undone first") { panel ->
            panel.syllables?.any { it.text == "ni" } == true &&
                panel.syllables.none { it.text == "hao" }
        }
        nextPanel { press("BackSpace") }
        awaitPanelCode("nihao")
        awaitPanel("both displayed endpoint readings restored after undo") { panel ->
            panel.syllables?.map { it.text }?.containsAll(listOf("ni", "hao")) == true
        }
    }

    @Test
    fun fullPinyinOffersBothFuzzyEndpointsAndUndoFollowsClickOrder() =
        withIme("pinyin", syllableBar = true) {
        setImConfig("pinyin", getImConfig("pinyin")["cfg"].deepCopy().apply {
            getOrCreate("Fuzzy").apply {
                getOrCreate("Correction").value = "None"
                getOrCreate("L_N").value = "True"
                getOrCreate("F_H").value = "True"
            }
        })
        reset()
        typeCode("nianhu")
        awaitPanelCode("nianhu")
        awaitPanel("lian and fu alternatives for both full-pinyin endpoints") { panel ->
            panel.syllables?.map { it.text }?.containsAll(listOf("nian", "lian", "hu", "fu")) == true
        }
        val choices = inputPanelCached.syllables!!
        assertTrue("The displayed first full-pinyin syllable still needs confirmation", choices.any { it.text == "nian" })
        assertTrue("The displayed last full-pinyin syllable still needs confirmation", choices.any { it.text == "hu" })
        assertEquals(choices.size, choices.map { it.id }.distinct().size)
        val tail = choices.single { it.text == "fu" }
        assertFalse(tail.isCheckable)
        nextPanel { triggerCandidateListTabAction(tail.id) }
        awaitPanelCode("nianfu")
        awaitPanel("the full-pinyin head remains pending after confirming the tail") { panel ->
            panel.syllables?.any { it.text == "lian" } == true &&
                panel.syllables.any { it.text == "nian" } &&
                panel.syllables.none { it.text == "fu" || it.text == "hu" }
        }
        val head = inputPanelCached.syllables!!.single { it.text == "lian" }
        nextPanel { triggerCandidateListTabAction(head.id) }
        awaitPanelCode("lianfu")
        awaitPanel("both full-pinyin endpoints confirmed") { it.syllables?.isEmpty() == true }

        nextPanel { press("BackSpace") }
        awaitPanelCode("nianfu")
        awaitPanel("the last full-pinyin head click undone while the tail stays confirmed") { panel ->
            panel.syllables?.any { it.text == "lian" } == true &&
                panel.syllables.any { it.text == "nian" } &&
                panel.syllables.none { it.text == "fu" || it.text == "hu" }
        }
        nextPanel { press("BackSpace") }
        awaitPanelCode("nianhu")
        awaitPanel("both full-pinyin endpoint alternatives restored") { panel ->
            panel.syllables?.map { it.text }?.containsAll(listOf("nian", "lian", "hu", "fu")) == true
        }
        nextPanel { press("BackSpace") }
        awaitPanelCode("nianh")
    }

    @Test
    fun fullPinyinDeduplicatesEndpointChoicesIncludingTheDisplayedSyllable() =
        withIme("pinyin", syllableBar = true) {
        setImConfig("pinyin", getImConfig("pinyin")["cfg"].deepCopy().apply {
            getOrCreate("Fuzzy").apply {
                getOrCreate("Correction").value = "None"
                getOrCreate("F_H").value = "True"
            }
        })
        reset()
        typeCode("huhu")
        awaitPanelCode("huhu")
        awaitPanel("one fu choice shared by both endpoints") { it.syllables != null }
        assertEquals(1, inputPanelCached.syllables!!.count { it.text == "fu" })
        assertEquals(1, inputPanelCached.syllables!!.count { it.text == "hu" })
        assertFalse(inputPanelCached.syllables!!.any { it.isSeparator })
        repeat(2) { index ->
            val choice = inputPanelCached.syllables!!.single { it.text == "fu" }
            nextPanel { triggerCandidateListTabAction(choice.id) }
            awaitPanelCode(if (index == 0) "fuhu" else "fufu")
            awaitPanel("fu confirmed at position $index") { panel ->
                panel.syllables?.count { it.text == "fu" } == 1 - index &&
                    panel.syllables.count { it.text == "hu" } == 1 - index
            }
        }
        repeat(2) { index ->
            nextPanel { press("BackSpace") }
            awaitPanelCode(if (index == 0) "fuhu" else "huhu")
            awaitPanel("one fu choice restored after undo") {
                it.syllables?.count { action -> action.text == "fu" } == 1 &&
                    it.syllables.count { action -> action.text == "hu" } == 1
            }
        }
        reset()
        typeCode("fuhu")
        awaitPanelCode("fuhu")
        awaitPanel("displayed and alternate readings remain available at both endpoints") {
            it.syllables?.filterNot { action -> action.isSeparator }
                ?.map { action -> action.text }?.toSet() == setOf("fu", "hu")
        }
    }

    @Test
    fun fullPinyinKeepsSameEndpointChoicesSeparateAtThreeSyllables() =
        withIme("pinyin", syllableBar = true) {
        setImConfig("pinyin", getImConfig("pinyin")["cfg"].deepCopy().apply {
            getOrCreate("Fuzzy").apply {
                getOrCreate("Correction").value = "None"
                getOrCreate("F_H").value = "True"
            }
        })
        reset()
        typeCode("hu'hu'hu")
        awaitPanel("three displayed hu syllables with separate fu alternatives") {
            it.preedit.toString().split(' ', '\'').filter { it.isNotEmpty() } == listOf("hu", "hu", "hu") &&
                it.syllables?.count { action -> action.text == "fu" } == 2
        }
        val choices = inputPanelCached.syllables!!
        assertEquals(1, choices.count { it.isSeparator })
        val head = choices.first { it.text == "fu" }
        val tail = choices.last { it.text == "fu" }
        assertNotEquals(head.id, tail.id)
        nextPanel { triggerCandidateListTabAction(head.id) }
        awaitPanel("two pending hu syllables share fu after a head click") {
            it.preedit.toString().startsWith("fu") &&
                it.syllables?.count { action -> action.text == "fu" } == 1
        }
        nextPanel { press("BackSpace") }
        awaitPanel("undo restores two independent fu endpoints") {
            it.syllables?.count { action -> action.text == "fu" } == 2
        }
        val restoredTail = inputPanelCached.syllables!!.last { it.text == "fu" }
        nextPanel { triggerCandidateListTabAction(restoredTail.id) }
        awaitPanel("the right fu action confirms only the tail") {
            it.syllables?.count { action -> action.text == "fu" } == 1
        }
        val pendingHead = inputPanelCached.syllables!!.single { it.text == "fu" }
        nextPanel { triggerCandidateListTabAction(pendingHead.id) }
        awaitPanel("confirming the first hu exposes the middle syllable") {
            it.syllables?.count { action -> action.text == "fu" } == 1
        }
        val middle = inputPanelCached.syllables!!.single { it.text == "fu" }
        nextPanel { triggerCandidateListTabAction(middle.id) }
        awaitPanel("all three hu readings explicitly confirmed") {
            it.syllables?.isEmpty() == true
        }
        nextPanel { press("BackSpace") }
        awaitPanel("the middle hu confirmation undone first") {
            it.syllables?.count { action -> action.text == "fu" } == 1
        }
        nextPanel { press("BackSpace") }
        awaitPanel("the first hu confirmation undone next") {
            it.syllables?.count { action -> action.text == "fu" } == 1
        }
        nextPanel { press("BackSpace") }
        awaitPanel("both endpoint hu actions restored after undo") {
            it.preedit.toString().split(' ', '\'').filter { it.isNotEmpty() } == listOf("hu", "hu", "hu") &&
                it.syllables?.count { action -> action.text == "fu" } == 2
        }
    }

    @Test
    fun fullPinyinInnerSegmentationChoicesKeepTheirOwnRanges() =
        withIme("pinyin", syllableBar = true) {
        setImConfig("pinyin", getImConfig("pinyin")["cfg"].deepCopy().apply {
            getOrCreate("Fuzzy").apply {
                getOrCreate("Correction").value = "None"
                getOrCreate("Inner").value = "True"
            }
        })
        reset()
        typeCode("xian")
        awaitPanelCode("xian")
        awaitPanel("an alternative full-pinyin segmentation") { panel ->
            val labels = panel.syllables?.map { it.text }?.toSet().orEmpty()
            labels.contains("xian") || labels.containsAll(listOf("xi", "an"))
        }
        val choices = inputPanelCached.syllables!!
        val whole = choices.singleOrNull { it.text == "xian" }
        if (whole != null) {
            nextPanel { triggerCandidateListTabAction(whole.id) }
            awaitPanelCode("xian")
            awaitPanel("the four-letter xian syllable confirmed") { it.syllables?.isEmpty() == true }
            nextPanel { press("BackSpace") }
            awaitPanelCode("xian")
            awaitPanel("the whole-syllable alternative restored") { panel ->
                panel.syllables?.any { it.text == "xian" } == true
            }
        } else {
            val tail = choices.single { it.text == "an" }
            nextPanel { triggerCandidateListTabAction(tail.id) }
            awaitPanelCode("xian")
            assertEquals("The confirmed suffix did not preserve the alternate xi/an boundary",
                "xi an", inputPanelCached.preedit.toString())
            awaitPanel("displayed xi remains available after confirming the alternate an suffix") { panel ->
                panel.syllables?.any { it.text == "xi" } == true &&
                    panel.syllables.none { it.text == "an" }
            }
            val xi = inputPanelCached.syllables!!.single { it.text == "xi" }
            nextPanel { triggerCandidateListTabAction(xi.id) }
            awaitPanel("both explicitly selected xi and an readings are confirmed") {
                it.syllables?.isEmpty() == true
            }
            nextPanel { press("BackSpace") }
            awaitPanel("the xi confirmation is undone while an stays confirmed") { panel ->
                panel.syllables?.any { it.text == "xi" } == true &&
                    panel.syllables.none { it.text == "an" }
            }
            nextPanel { press("BackSpace") }
            awaitPanelCode("xian")
            awaitPanel("the alternate xi and an ranges restored") { panel ->
                panel.syllables?.map { it.text }?.containsAll(listOf("xi", "an")) == true
            }
        }
    }

    @Test
    fun backspaceUndoesEachConfirmationBeforeDeletingKeys() = withIme {
        typeCode("nihc")
        pickSyllable("ni")
        pickSyllable("hao")

        nextPanel { press("BackSpace") }
        awaitCode("nihc")
        awaitPanel("the last confirmation undone") { it.tabs.any { action -> action.text == "hao" } }
        nextPanel { press("BackSpace") }
        awaitCode("nihc")
        awaitPanel("the first confirmation undone") { it.tabs.any { action -> action.text == "ni" } }
        nextPanel { press("BackSpace") }
        awaitCode("nih")
    }

    @Test
    fun explicitApostrophesSurviveConfirmationAndUndo() = withIme {
        typeCode("ni'hc")
        pickSyllable("ni")
        awaitCode("ni'hc")
        pickSyllable("hao")
        awaitCode("ni'hc")
        awaitPanel("both separated syllables confirmed") { it.tabs.none { action -> action.id >= 0 } }
        nextPanel { press("BackSpace") }
        awaitCode("ni'hc")
        awaitPanel("the pair after the apostrophe offered again") {
            it.tabs.any { action -> action.text == "hao" } &&
                it.tabs.none { action -> action.text == "ni" }
        }
    }

    @Test
    fun newlyTypedKeysAreDeletedBeforeUndoingEarlierConfirmations() = withIme {
        typeCode("nihc")
        pickSyllable("ni")
        pickSyllable("hao")
        typeCode("ni")
        awaitCode("nihcni")
        nextPanel { press("BackSpace") }
        awaitCode("nihcn")
        nextPanel { press("BackSpace") }
        awaitCode("nihc")
        awaitPanel("the earlier confirmations kept") { it.tabs.none { action -> action.id >= 0 } }
        nextPanel { press("BackSpace") }
        awaitCode("nihc")
        awaitPanel("hao offered again after deleting the new keys") {
            it.tabs.any { action -> action.text == "hao" }
        }
    }

    @Test
    fun fullPinyinKeepsItsCheckableSyllableFilter() = withIme("pinyin") {
        typeCode("nihao")
        awaitPanel("the legacy ni filter") {
            it.tabs.any { action -> action.id >= 0 && action.text == "ni" && action.isCheckable }
        }
        val action = inputPanelCached.tabs.single { it.id >= 0 && it.text == "ni" }
        assertFalse(action.isChecked)
        nextPanel { triggerCandidateListTabAction(action.id) }
        awaitPanel("the checked ni filter") {
            it.tabs.any { current -> current.id == action.id && current.isChecked }
        }
        nextPanel { triggerCandidateListTabAction(action.id) }
        awaitPanel("the unchecked ni filter") {
            it.tabs.any { current -> current.id == action.id && !current.isChecked }
        }
    }

    private fun withIme(
        uniqueName: String = XIAOHE,
        isolateCorrection: Boolean = false,
        boundaryDictionary: Boolean = false,
        syllableBar: Boolean = false,
        body: suspend FcitxAPI.() -> Unit,
    ) = runBlocking {
        val clientName = "Shuangpin26PreeditTest-$uniqueName"
        val connection = FcitxDaemon.connect(clientName)
        val app = InstrumentationRegistry.getInstrumentation().targetContext
            .createDeviceProtectedStorageContext()
        val root = app.getExternalFilesDir(null) ?: app.filesDir
        var originalDataFiles: Map<File, ByteArray?>? = null
        try {
            if (isolateCorrection || boundaryDictionary) {
                withTimeout(READY_TIMEOUT_MS) { connection.runOnReady { assertTrue(isReady) } }
                FcitxDaemon.stopFcitx()
                try {
                    val dictionary = File(root, "data/pinyin/dictionaries/preedit-boundaries-test.dict")
                    val files = (if (isolateCorrection) listOf(
                        File(root, "data/pinyin/shuangpin.history"),
                        File(root, "data/pinyin/shuangpin-placement.conf"),
                    ) else emptyList()) + if (boundaryDictionary) listOf(dictionary) else emptyList()
                    originalDataFiles = files.associateWith { it.takeIf(File::isFile)?.readBytes() }
                    files.forEach { file ->
                        if (file.exists()) assertTrue("Could not isolate ${file.name}", file.delete())
                    }
                    if (boundaryDictionary) {
                        val source = File.createTempFile("preedit-boundaries", ".txt", app.cacheDir)
                        try {
                            source.writeText("""
                                不对 bu'dui 100
                                你不对 ni'bu'dui 100
                            """.trimIndent())
                            dictionary.parentFile!!.mkdirs()
                            TextDictionary(source).toLibIMEDictionary(dictionary)
                        } finally {
                            assertTrue("Could not remove the dictionary source", source.delete())
                        }
                    }
                } finally {
                    FcitxDaemon.startFcitx()
                }
            }
            withTimeout(READY_TIMEOUT_MS) {
                connection.runOnReady {
                    val originalEnabled = enabledIme().map { it.uniqueName }
                    val originalIme = currentIme().uniqueName
                    val originalFiles = listOf(
                        File(root, "config/profile"),
                        File(root, "config/conf/pinyin/$uniqueName.conf"),
                    ).associateWith { it.takeIf(File::exists)?.readBytes() }
                    val originalConfig = getImConfig(uniqueName)["cfg"].deepCopy()
                    val names = (listOf("keyboard-us") + originalEnabled + uniqueName).distinct()
                    assertTrue("The installed APK does not expose $uniqueName",
                        availableIme().any { it.uniqueName == uniqueName })
                    try {
                        if (names != originalEnabled) setEnabledIme(names.toTypedArray())
                        activate(TEST_CONTEXT_UID, "shuangpin26-preedit-device-test")
                        setCapFlags(CapabilityFlags(CapabilityFlag.Preedit, CapabilityFlag.Sensitive))
                        focus()
                        activateIme(uniqueName)
                        assertEquals(uniqueName, currentIme().uniqueName)
                        setImConfig(uniqueName, originalConfig.deepCopy().apply {
                            getOrCreate("PinyinInPreedit").value = "False"
                            getOrCreate("PreeditMode").value =
                                if (syllableBar) "Commit preview" else "Composing pinyin"
                            getOrCreate("PreeditCursorPositionAtBeginning").value = "False"
                            getOrCreate("PageSize").value = "5"
                            // isEmpty() includes prediction candidates as well as the composition.
                            getOrCreate("Prediction").value = "False"
                            getOrCreate("PartialSpLength").value = "0"
                            getOrCreate("Fuzzy").apply {
                                subItems?.forEach { option ->
                                    if (option.value == "True" || option.value == "False") {
                                        option.value = "False"
                                    }
                                }
                                getOrCreate("Correction").value = "QWERTY"
                            }
                        })
                        reset()
                        if (uniqueName != "pinyin") {
                            setCompact(false)
                        }
                        awaitPanel("an empty panel has no preedit projection") {
                            it.preedit.isEmpty() && it.syllables == null
                        }
                        body()
                    } finally {
                        withContext(NonCancellable) {
                            try {
                                withTimeout(EVENT_TIMEOUT_MS) {
                                    reset()
                                    setImConfig(uniqueName, originalConfig)
                                    if (names != originalEnabled) setEnabledIme(originalEnabled.toTypedArray())
                                    if (originalIme in originalEnabled) activateIme(originalIme)
                                    focus(false)
                                    deactivate(TEST_CONTEXT_UID)
                                }
                            } finally {
                                originalFiles.forEach { (file, bytes) ->
                                    if (bytes != null) file.writeBytes(bytes)
                                    else if (file.exists()) assertTrue("Could not remove ${file.name}", file.delete())
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            withContext(NonCancellable) {
                try {
                    originalDataFiles?.let { files ->
                        FcitxDaemon.stopFcitx()
                        try {
                            files.forEach { (file, bytes) ->
                                if (bytes != null) file.writeBytes(bytes)
                                else if (file.exists()) assertTrue("Could not remove ${file.name}", file.delete())
                            }
                        } finally {
                            FcitxDaemon.startFcitx()
                        }
                        withTimeout(READY_TIMEOUT_MS) { connection.runOnReady { assertTrue(isReady) } }
                    }
                } finally {
                    FcitxDaemon.disconnect(clientName)
                }
            }
        }
    }

    private suspend fun FcitxAPI.allCandidates(): List<CandidateWord> {
        val result = mutableListOf<CandidateWord>()
        do {
            val page = getCandidates(result.size, CANDIDATE_LIMIT)
            result.addAll(page)
        } while (page.size == CANDIDATE_LIMIT)
        return result
    }

    private suspend fun FcitxAPI.selectAndAssertCommit(index: Int, expected: String) = coroutineScope {
        val commit = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) {
                eventFlow.filterIsInstance<FcitxEvent.CommitStringEvent>().first().data.text
            }
        }
        assertTrue("The complete correction could not be selected", select(index))
        assertEquals(expected, commit.await())
        awaitCode("")
        assertTrue("Selecting the complete correction left unconsumed input", isEmpty())
    }

    private suspend fun FcitxAPI.typeCode(input: String) {
        for (chr in input) press(if (chr == '\'') "apostrophe" else chr.toString())
    }

    private suspend fun FcitxAPI.press(key: String) {
        sendKey(key, states = KeyStates.Virtual.states)
        sendKey(key, states = KeyStates.Virtual.states, up = true)
    }

    private suspend fun FcitxAPI.setCompact(compact: Boolean) {
        val mode = KeySym(if (compact) 0x0200E101 else 0x0200E100)
        sendKey(mode, KeyStates.Virtual)
        sendKey(mode, KeyStates.Virtual, up = true)
    }

    private suspend fun FcitxAPI.pickSyllable(text: String) {
        awaitPanel("the pending $text syllable") { it.tabs.any { action -> action.id >= 0 && action.text == text } }
        val action = inputPanelCached.tabs.single { it.id >= 0 && it.text == text }
        assertFalse("A confirmation must not toggle a filter", action.isCheckable)
        assertFalse(action.isChecked)
        nextPanel { triggerCandidateListTabAction(action.id) }
    }

    private suspend fun FcitxAPI.nextPanel(action: suspend FcitxAPI.() -> Unit) = coroutineScope {
        val before = inputPanelCached
        val updated = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(EVENT_TIMEOUT_MS) {
                eventFlow.filterIsInstance<FcitxEvent.InputPanelEvent>().first { it.data !== before }
            }
        }
        action()
        updated.await()
    }

    private suspend fun FcitxAPI.awaitCode(expected: String) {
        val matched = withTimeoutOrNull(EVENT_TIMEOUT_MS) {
            while (clientPreeditCached.toString().replace(" ", "") != expected) delay(10)
            true
        }
        assertTrue("Expected code '$expected', observed '${clientPreeditCached}'", matched == true)
    }

    private suspend fun FcitxAPI.awaitPanelCode(expected: String) =
        awaitPanel("panel code '$expected'") { it.preedit.toString().replace(" ", "") == expected }

    private suspend fun FcitxAPI.awaitPanel(
        description: String,
        predicate: (FcitxEvent.InputPanelEvent.Data) -> Boolean,
    ) {
        val matched = withTimeoutOrNull(EVENT_TIMEOUT_MS) {
            while (!predicate(inputPanelCached)) delay(10)
            true
        }
        assertTrue("Expected $description, observed panel '${inputPanelCached.preedit}', client '$clientPreeditCached', " +
            "tabs ${inputPanelCached.tabs.toList()}, syllables ${inputPanelCached.syllables?.toList()}",
            matched == true)
    }

    private fun CandidateWord.annotationWithoutTone(): String {
        val decomposed = Normalizer.normalize(comment, Normalizer.Form.NFD)
        return Normalizer.normalize(TONE_MARKS.replace(decomposed, ""), Normalizer.Form.NFC)
    }

    private fun RawConfig.deepCopy(): RawConfig =
        copy(subItems = subItems?.map { it.deepCopy() }?.toTypedArray())

    private companion object {
        val TONE_MARKS = Regex("[\u0300\u0301\u0304\u030c]")
        const val XIAOHE = "shuangpin-xiaohe"
        const val TEST_CONTEXT_UID = -260021
        const val READY_TIMEOUT_MS = 30_000L
        const val EVENT_TIMEOUT_MS = 10_000L
        const val CANDIDATE_LIMIT = 256
    }
}
