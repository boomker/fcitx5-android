/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.keyboard

import android.util.Log
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import org.fxboomk.fcitx5.android.core.CapabilityFlag
import org.fxboomk.fcitx5.android.core.CapabilityFlags
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.core.FcitxEvent
import org.fxboomk.fcitx5.android.core.KeyStates
import org.fxboomk.fcitx5.android.core.KeySym
import org.fxboomk.fcitx5.android.core.reloadQuickPhrase
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** Runs the shipped arm64 engine and JNI against an explicitly focused test context. */
class Shuangpin18DeviceTest {
    @Test
    fun xiaoheGroupsCommitWholePhrases() = withIme("shuangpin-xiaohe") {
        grouped("nihc")
        selectWord("你好")
        reset()
        grouped("vsgo")
        selectWord("中国")
    }

    @Test
    fun groupedPairsOfferUniqueCharactersAndCommitThem() = withIme("shuangpin-xiaohe") {
        val scheme = currentIme().uniqueName
        val original = getImConfig(scheme)["cfg"]
        try {
            setImConfig(scheme, getImConfig(scheme)["cfg"].apply {
                getOrCreate("PartialSpLength").value = "2"
                getOrCreate("SymbolsEnabled").value = "True"
                // Predictions would keep the panel open after a full commit.
                getOrCreate("Prediction").value = "False"
            })
            val groups = Shuangpin18Keys.groups
            configure(groups)
            // Each letter taps one group (sd, l, sd + we, l + we, h + io).
            for ((keys, word) in listOf(
                "l" to "了", "s" to "的", "sw" to "的", "lw" to "了", "hi" to "或"
            )) {
                reset()
                customGrouped(keys, groups)
                val words = getCandidates(0, CANDIDATE_LIMIT).map { it.text }
                assertEquals("$keys expected one $word in $words", 1, words.count { it == word })
                if (keys == "hi") {
                    assertTrue("Unexpected letter v in $words", "v" !in words)
                    assertEquals("Expected one ∨ in $words", 1, words.count { it == "∨" })
                    val candidates = getCandidateViewportSnapshot(CANDIDATE_LIMIT).candidates
                    val symbol = candidates.single { it.text == "∨" }
                    assertTrue("∨ should be a symbol candidate", symbol.symbolSourceId >= 0)
                    assertEquals("∨ should be a symbol of 或",
                        candidates.single { it.text == "或" }.nativeIndex, symbol.symbolSourceId)
                }
                selectWord(word)
                assertTrue("$keys left input after committing $word", isEmpty())
            }
            customGrouped("hi", groups)
            selectWord("∨")
            assertTrue("hi left input after committing ∨", isEmpty())
        } finally {
            withContext(NonCancellable) { setImConfig(scheme, original) }
        }
    }

    @Test
    fun microsoftLGroupIncludesSemicolon() = withIme("shuangpin-ms") {
        grouped("y;")
        selectWord("应")
        reset()
        grouped("nihk")
        selectWord("你好")
    }

    @Test
    fun ziranmaGroupsUseTheSelectedScheme() = withIme("shuangpin-ziranma") {
        grouped("nihk")
        selectWord("你好")
    }

    @Test
    fun backspaceReplacesTheLastGroupedKey() = withIme("shuangpin-xiaohe") {
        grouped("nihv")
        press("BackSpace")
        grouped("c")
        selectWord("你好")
    }

    @Test
    fun separatorAllowsPartialWordSelection() = withIme("shuangpin-xiaohe") {
        grouped("ni")
        val separator = requireNotNull(Shuangpin18Keys.layout(false, false)[2].first().composeOverride)
        val action = separator.behaviors.filterIsInstance<KeyDef.Behavior.Press>().single().action
            as KeyAction.SymAction
        sendKey(action.sym, action.states)
        grouped("hc")
        val index = candidateIndex("你")
        assertTrue("Partial selection was rejected", select(index))
        selectWord("好", "你好")
    }

    @Test
    fun rawCommitContainsDecodedOrdinaryKeys() = withIme("shuangpin-xiaohe") {
        grouped("ni")
        expectCommit("ni") { press("Return") }
    }

    @Test
    fun modeNotificationKeepsCompositionAndRestoresOrdinaryShuangpin() = withIme("shuangpin-xiaohe") {
        grouped("nihc")
        val before = getCandidates(0, CANDIDATE_LIMIT).map { it.text }
        mode(true)
        assertEquals("Repeated mode notification changed candidates", before,
            getCandidates(0, CANDIDATE_LIMIT).map { it.text })
        val defaultWord = before.first()
        expectCommit(defaultWord) { mode(false) }
        press("n")
        press("i")
        expectCommit("ni") { press("Return") }
    }

    @Test
    fun quickPhraseTypesActualGroupLettersAndKeepsProtocolPrivate() = withIme("shuangpin-xiaohe") {
        triggerQuickPhrase()
        press("x")
        grouped("n") // The first letter of BN is b.
        expectCommit("xb") { press("Return") }
        grouped("nihc")
        selectWord("你好")
    }

    @Test
    fun quickPhraseCandidatesCommitWithTapsSwipesAndPopupLetters() = withIme("shuangpin-xiaohe") {
        withQuickPhraseFixture {
            for (compact in listOf(false, true)) {
                mode(compact)
                triggerQuickPhrase()
                if (compact) {
                    customGrouped("r", GROUPS)
                    grouped("w")
                    press("BackSpace")
                    sendAction(requireNotNull(Shuangpin18Keys.exactAction("e")))
                    sendAction(requireNotNull(Shuangpin18Keys.literalAction("c")))
                } else {
                    press("r")
                    press("e")
                    press("c")
                }
                selectWord("快输回归")
                assertTrue("QuickPhrase must close after selecting a phrase", isEmpty())
            }
            mode(true)
            triggerQuickPhrase()
            // Layout/config messages must preserve the temporary composition.
            sendAction(Shuangpin18Keys.action("rt"))
            configure(GROUPS)
            sendAction(requireNotNull(Shuangpin18Keys.exactAction("e")))
            sendAction(requireNotNull(Shuangpin18Keys.literalAction("c")))
            selectWord("快输回归")

            triggerQuickPhrase()
            sendAction(requireNotNull(Shuangpin18Keys.literalAction("E")))
            expectCommit("E") { press("Return") }
            triggerQuickPhrase()
            sendAction(Shuangpin18Keys.action("rt"))
            press("Escape")
            grouped("nihc")
            selectWord("你好")
        }
    }

    @Test
    fun quickPhraseBackspaceAndRegroupedKeysRespectActualLetters() = withIme("shuangpin-xiaohe") {
        withQuickPhraseFixture {
            val groups = GROUPS.map { when (it) { "q" -> "e"; "we" -> "wq"; else -> it } }
            configure(groups)
            triggerQuickPhrase()
            customGrouped("re", groups) // e is now an independent group.
            sendAction(requireNotNull(Shuangpin18Keys.exactAction("c")))
            selectWord("快输回归")
            triggerQuickPhrase()
            sendAction(Shuangpin18Keys.action("rt"))
            press("BackSpace") // Removing the only letter closes QuickPhrase.
            customGrouped("nihc", groups)
            selectWord("你好")
        }
    }

    @Test
    fun quickPhraseOrdersGroupedBranchesAndCommitsRightOnlyMatches() = withIme("shuangpin-xiaohe") {
        withQuickPhraseFixture {
            configure(GROUPS)
            triggerQuickPhrase()
            customGrouped("qw", GROUPS)
            checkQuickPreedit("qw")
            assertTrue(candidateIndex("快输左词") < candidateIndex("快输右词"))
            assertEquals(1, getCandidates(0, CANDIDATE_LIMIT).count { it.text == "快输共用" })
            sendAction(Shuangpin18Keys.action("rt"))
            checkQuickPreedit("qwr")
            assertTrue(typeQuickPhraseText("!"))
            checkQuickPreedit("qwr!")
            selectWord("快输符号")
            assertTrue(isEmpty())
            triggerQuickPhrase()
            grouped("qwr")
            press("BackSpace")
            checkQuickPreedit("qw")
            selectWord("快输右词")

            val reversed = GROUPS.map { if (it == "we") "ew" else it }
            configure(reversed)
            triggerQuickPhrase()
            customGrouped("qe", reversed)
            checkQuickPreedit("qe")
            assertTrue(candidateIndex("快输右词") < candidateIndex("快输左词"))
            selectWord("快输左词")
        }
    }

    @Test
    fun quickPhraseOrdersSpellingAndPhrasesAcrossTwoGroups() = withIme("shuangpin-xiaohe") {
        withQuickPhraseFixture {
            val original = getAddonConfig("quickphrase")["cfg"]
            try {
                setAddonConfig("quickphrase", getAddonConfig("quickphrase")["cfg"].apply {
                    getOrCreate("Spell").value = "True"
                    getOrCreate("FallbackSpellLanguage").value = "en"
                })
                configure(GROUPS)
                // Derive the expected spelling list from the installed dictionary.
                triggerQuickPhrase()
                press("w")
                press("o")
                val wo = getCandidates(0, CANDIDATE_LIMIT).map { it.text }.filter { it.startsWith("wo") }
                assertTrue("Missing English wo completions", wo.isNotEmpty())
                press("Escape")

                triggerQuickPhrase()
                customGrouped("wi", GROUPS) // we, io
                checkQuickPreedit("wi")
                val words = getCandidates(0, CANDIDATE_LIMIT).map { it.text }
                val ei = words.indexOf("快输右左")
                assertTrue("Expected wo completions before ei in $words",
                    ei >= 0 && wo.all { words.indexOf(it) in 0 until ei })
                selectWord("快输右左")
                assertTrue(isEmpty())
            } finally {
                withContext(NonCancellable) { setAddonConfig("quickphrase", original) }
            }
        }
    }

    @Test
    fun quickPhraseKeepsExactBranchBeforeAlternativesAndClearsOnReentry() = withIme("shuangpin-ms") {
        withQuickPhraseFixture {
            configure(GROUPS)
            triggerQuickPhrase()
            grouped("a")
            sendAction(requireNotNull(Shuangpin18Keys.exactAction("r")))
            val exact = getCandidates(0, CANDIDATE_LIMIT).map { it.text }.distinct()
            assertTrue("Unexpected alternative in $exact", "快输英文对照" !in exact)
            press("BackSpace")
            grouped("r")
            val groupedWords = getCandidates(0, CANDIDATE_LIMIT).map { it.text }
            assertEquals(exact, groupedWords.take(exact.size))
            selectWord("快输英文对照")

            for (compact in listOf(true, false)) {
                mode(compact)
                triggerQuickPhrase()
                if (compact) grouped("qw") else { press("q"); press("w") }
                checkQuickPreedit("qw")
                press("exclam")
                assertTrue(typeQuickPhraseText("。🙂"))
                checkQuickPreedit("qw!。🙂")
                press("BackSpace")
                expectCommit("qw!。") { press("Return") }
                assertTrue(isEmpty())
                triggerQuickPhrase()
                press("q")
                triggerQuickPhrase()
                checkQuickPreedit("")
                press("Escape")
                assertTrue(isEmpty())
                withTimeout(EVENT_TIMEOUT_MS) {
                    while (inputPanelCached.quickPhraseActive) delay(10)
                }
                assertTrue(!typeQuickPhraseText("!"))
            }
        }
    }

    private suspend fun FcitxAPI.checkQuickPreedit(expected: String) {
        withTimeout(EVENT_TIMEOUT_MS) {
            while (inputPanelCached.auxUp.isEmpty() || inputPanelCached.preedit.toString() != expected) {
                delay(10)
            }
        }
        assertEquals(expected, inputPanelCached.preedit.toString())
        assertTrue(inputPanelCached.quickPhraseActive)
        assertTrue("QuickPhrase leaked client preedit", clientPreeditCached.isEmpty())
    }

    private suspend fun FcitxAPI.withQuickPhraseFixture(body: suspend FcitxAPI.() -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = requireNotNull(context.getExternalFilesDir(null))
        val file = File(root, "data/data/quickphrase.d/test-18key-${UUID.randomUUID()}.mb")
        file.parentFile!!.mkdirs()
        try {
            file.writeText(
                "rec 快输回归\nqw 快输左词\nqe 快输右词\nqw 快输共用\nqe 快输共用\n" +
                    "qet! 快输符号\nat 快输英文对照\nei 快输右左\n"
            )
            reloadQuickPhrase()
            body()
        } finally {
            withContext(NonCancellable) {
                reset()
                if (file.exists()) assertTrue("Failed to remove QuickPhrase test fixture", file.delete())
                reloadQuickPhrase()
            }
        }
    }

    @Test
    fun regroupedLettersDecodeAndCommitTheirOrdinaryKeys() = withIme("shuangpin-xiaohe") {
        val groups = GROUPS.map { when (it) { "q" -> "e"; "we" -> "wq"; else -> it } }
        configure(groups)
        customGrouped("wo", groups)
        selectWord("我")
        reset()
        customGrouped("wo", groups)
        expectCommit("wo") { press("Return") }
    }

    @Test
    fun splitAndMergedGroupsDecodeWholePhrases() = withIme("shuangpin-xiaohe") {
        val split = "abcdefghijklmnopqrstuvwxyz;".map(Char::toString)
        configure(split)
        customGrouped("nihc", split)
        selectWord("你好")
        reset()
        customGrouped("ni", split)
        expectCommit("ni") { press("Return") }

        val merged = GROUPS.filter { it != "m" }.map { if (it == "bn") "bnm" else it }
        configure(merged)
        customGrouped("nihc", merged)
        selectWord("你好")
        reset()
        customGrouped("ni", merged)
        expectCommit("ni") { press("Return") }
    }

    @Test
    fun customMicrosoftSemicolonAndCapsModeRestore() = withIme("shuangpin-ms") {
        val groups = GROUPS.map { when (it) { "l;" -> "l"; "y" -> "y;"; else -> it } }
        configure(groups)
        customGrouped("y;", groups)
        selectWord("应")
        reset()
        mode(false)
        press("n")
        press("i")
        expectCommit("ni") { press("Return") }
        mode(true)
        customGrouped("y;", groups)
        selectWord("应")
    }

    @Test
    fun reorderingGroupsKeepsCompositionAndChangingGroupsFinishesIt() = withIme("shuangpin-xiaohe") {
        val groups = GROUPS.map { when (it) { "q" -> "e"; "we" -> "wq"; else -> it } }
        configure(groups)
        customGrouped("nihc", groups)
        val before = getCandidates(0, CANDIDATE_LIMIT).map { it.text }
        configure(groups.reversed())
        assertEquals(before, getCandidates(0, CANDIDATE_LIMIT).map { it.text })
        expectCommit(before.first()) { configure(GROUPS) }
        customGrouped("nihc", GROUPS)
        selectWord("你好")
    }

    @Test
    fun configurationDuringQuickPhraseAppliesAfterItCloses() = withIme("shuangpin-xiaohe") {
        val groups = GROUPS.map { when (it) { "q" -> "e"; "we" -> "wq"; else -> it } }
        configure(groups)
        mode(false)
        triggerQuickPhrase()
        press("x")
        configure(GROUPS)
        expectCommit("x") { press("Return") }
        customGrouped("wo", GROUPS)
        expectCommit("wo") { press("Return") }
    }

    private suspend fun FcitxAPI.configure(groups: List<String>) {
        Shuangpin18Keys.configurationActions(groups).forEach { sendAction(it) }
        mode(true)
    }

    private suspend fun FcitxAPI.customGrouped(input: String, groups: List<String>) {
        input.forEach { chr -> sendAction(Shuangpin18Keys.action(groups.single { chr in it })) }
    }

    private suspend fun FcitxAPI.sendAction(action: KeyAction.SymAction) {
        sendKey(action.sym, action.states)
        sendKey(action.sym, action.states, up = true)
    }

    private fun withIme(uniqueName: String, body: suspend FcitxAPI.() -> Unit) = runBlocking {
        val clientName = "Shuangpin18DeviceTest-$uniqueName"
        val connection = FcitxDaemon.connect(clientName)
        try {
            withTimeout(READY_TIMEOUT_MS) {
                connection.runOnReady {
                    val originalEnabled = enabledIme().map { it.uniqueName }
                    val originalIme = currentIme().uniqueName
                    val context = InstrumentationRegistry.getInstrumentation().targetContext
                        .createDeviceProtectedStorageContext()
                    val root = context.getExternalFilesDir(null) ?: context.filesDir
                    val originalFiles = listOf(
                        File(root, "config/profile"),
                        File(root, "config/conf/pinyin/$uniqueName.conf"),
                    ).associateWith { it.takeIf(File::exists)?.readBytes() }
                    val names = (listOf("keyboard-us") + originalEnabled + uniqueName).distinct()
                    assertTrue("The installed APK does not expose $uniqueName",
                        availableIme().any { it.uniqueName == uniqueName })
                    try {
                        if (names != originalEnabled) setEnabledIme(names.toTypedArray())
                        activate(TEST_CONTEXT_UID, "shuangpin-18-device-test")
                        setCapFlags(CapabilityFlags(CapabilityFlag.Preedit, CapabilityFlag.Sensitive))
                        focus()
                        activateIme(uniqueName)
                        assertEquals("The test input method was not activated", uniqueName,
                            currentIme().uniqueName)
                        reset()
                        mode(true)
                        body()
                    } finally {
                        withContext(NonCancellable) {
                            try {
                                withTimeout(EVENT_TIMEOUT_MS) {
                                    reset()
                                    if (names != originalEnabled) setEnabledIme(originalEnabled.toTypedArray())
                                    if (originalIme in originalEnabled) activateIme(originalIme)
                                    focus(false)
                                    deactivate(TEST_CONTEXT_UID)
                                }
                            } finally {
                                // Preserve exact group layout/defaults even if native teardown fails.
                                originalFiles.forEach { (file, bytes) ->
                                    if (bytes != null) file.writeBytes(bytes)
                                    else if (file.exists()) assertTrue(file.delete())
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            FcitxDaemon.disconnect(clientName)
        }
    }

    private suspend fun FcitxAPI.grouped(input: String) {
        for (chr in input) {
            if (chr == '\'') {
                press("apostrophe")
            } else {
                val index = GROUPS.indexOfFirst { chr in it }
                require(index >= 0)
                val sym = KeySym(0x0200E000 + index)
                sendKey(sym, KeyStates.Virtual)
                sendKey(sym, KeyStates.Virtual, up = true)
            }
        }
    }

    private suspend fun FcitxAPI.mode(compact: Boolean) {
        val sym = KeySym(if (compact) 0x0200E101 else 0x0200E100)
        sendKey(sym, KeyStates.Virtual)
        sendKey(sym, KeyStates.Virtual, up = true)
    }

    private suspend fun FcitxAPI.press(key: String) {
        sendKey(key, states = KeyStates.Virtual.states)
        sendKey(key, states = KeyStates.Virtual.states, up = true)
    }

    private suspend fun FcitxAPI.candidateIndex(word: String): Int {
        val candidates = getCandidates(0, CANDIDATE_LIMIT)
        val index = candidates.indexOfFirst { it.text == word }
        report("scheme=${currentIme().uniqueName}; expected=$word; " +
            "first10=${candidates.take(10).map { it.text }}; index=$index; sample=${candidates.size}")
        assertTrue("Missing '$word' among ${candidates.map { it.text }}", index >= 0)
        return index
    }

    private suspend fun FcitxAPI.selectWord(word: String, committed: String = word) {
        val index = candidateIndex(word)
        expectCommit(committed) { assertTrue("Candidate selection was rejected", select(index)) }
    }

    private suspend fun FcitxAPI.expectCommit(expected: String, action: suspend FcitxAPI.() -> Unit) {
        coroutineScope {
            val commit = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(EVENT_TIMEOUT_MS) {
                    eventFlow.filterIsInstance<FcitxEvent.CommitStringEvent>().first().data.text
                }
            }
            action()
            assertEquals("Native commit differs", expected, commit.await())
        }
    }

    private fun report(message: String) {
        Log.i("Shuangpin18DeviceTest", message)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply {
            putString("stream", "\n[Shuangpin18DeviceTest] $message\n")
        })
    }

    private companion object {
        const val TEST_CONTEXT_UID = -180011
        const val READY_TIMEOUT_MS = 30_000L
        const val EVENT_TIMEOUT_MS = 10_000L
        const val CANDIDATE_LIMIT = 256
        val GROUPS = listOf("q", "we", "rt", "y", "u", "io", "p", "a", "sd",
            "fg", "h", "jk", "l;", "z", "xc", "v", "bn", "m")
    }
}
