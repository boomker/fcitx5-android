/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.lua

import java.util.UUID
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.fxboomk.fcitx5.android.FcitxApplication
import org.fxboomk.fcitx5.android.core.CapabilityFlag
import org.fxboomk.fcitx5.android.core.CapabilityFlags
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.core.FcitxEvent
import org.fxboomk.fcitx5.android.core.KeyStates
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction
import org.fxboomk.fcitx5.android.input.keyboard.Shuangpin18Keys
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test

/** Exercise the installed Lua provider through a real, focused Pinyin input context. */
class LuaPluginEngineTest {
    private val context get() = FcitxApplication.getInstance().directBootAwareContext
    private val reload = FcitxDaemon::applyLuaPlugins

    @Test
    fun exportedDateOverrideReplacesBuiltinAndRestoresOriginalCandidates() = withPinyin {
        val store = LuaPluginStore.appStore()
        val dateId = LuaPlugin.Date.id
        val date = store.entries(context.assets::open).single { it.id == dateId }
        assumeFalse("Keep the user's existing date override", date.imported)
        assumeFalse("Keep custom date settings", store.dateTime().dateMask != LuaDateTime().dateMask)
        val original = store.export(dateId, context.assets::open)
        val marker = "override-${UUID.randomUUID()}"
        val edited = original.decodeToString().replace("return pinyin_get_date(\"\")", "return \"$marker\"")
        assertTrue("Date callback was not replaced", marker in edited)
        val dateOverride = LuaSource.read(edited.byteInputStream())
        val isoDate = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
        try {
            store.setEnabled(dateId, true, reload)
            val baseline = dateCandidates()
            assertTrue("No builtin date among $baseline", baseline.any(isoDate::matches))
            store.install(dateOverride, dateId, reload)
            val custom = dateCandidates()
            assertEquals(custom.toString(), 1, custom.count { it == marker })
            if (store.dateTime().dateCode == "orq") {
                typeCode("orq")
                assertEquals(marker, getCandidates(0, 1).single().text)
            }
            assertFalse("Original and override both active: $custom", custom.any(isoDate::matches))

            store.setEnabled(dateId, false, reload)
            val disabled = dateCandidates()
            assertFalse("Disabled date still active: $disabled", marker in disabled || disabled.any(isoDate::matches))
            store.setEnabled(dateId, true, reload)
            assertTrue(marker in dateCandidates())
            store.restoreBuiltin(dateId, reload)
            assertArrayEquals(original, store.export(dateId, context.assets::open))
            val restored = dateCandidates()
            assertTrue("Builtin date missing after restore: $restored", restored.any(isoDate::matches))
            assertFalse(marker in restored)
        } finally {
            try {
                // Only remove the exact override created by this test.
                if (store.export(dateId, context.assets::open).contentEquals(dateOverride.bytes)) {
                    store.restoreBuiltin(dateId, reload)
                }
            } finally {
                store.setEnabled(dateId, date.enabled, reload)
            }
        }
    }

    @Test
    fun sharedTriggerAndQuickPhraseFollowEnableAndUninstall() = withPinyin {
        val store = LuaPluginStore.appStore()
        val prefix = "test.${UUID.randomUUID()}"
        val first = "$prefix.a"
        val second = "$prefix.b"
        val command = "qz"
        val reply = "$first-ok"
        fun plugin(id: String, extra: String = "") = LuaSource.read(
            """
            -- @id $id
            -- @name Engine test
            -- @version 1
            -- @api 1
            function candidate(input) return {"$id", "$prefix"} end
            ime.register_trigger("candidate", "test", {}, {"你好", "日期"})
            $extra
            """.trimIndent().byteInputStream()
        )
        val withCommand = plugin(first, """
            function answer(input) return "$first-" .. input end
            ime.register_command("$command", "answer", "test", "none", "")
        """.trimIndent())
        suspend fun FcitxAPI.checkPlugins(vararg expected: String) {
            val candidates = dateCandidates().filter { it.startsWith(prefix) }
            assertEquals("Lua order and deduplication", expected.toList(), candidates)
            val quick = typeCandidates(command + "ok", quickPhrase = true)
            assertEquals("QuickPhrase candidates: $quick", first in expected, reply in quick)
        }
        check(!store.contains(first) && !store.contains(second))
        try {
            // Install in reverse ID order. Both plugins publish the same extra candidate.
            store.install(plugin(second), null, reload)
            store.install(withCommand, null, reload)
            checkPlugins(first, prefix, second)
            store.setEnabled(first, false, reload)
            checkPlugins(second, prefix)
            store.setEnabled(first, true, reload)
            checkPlugins(first, prefix, second)
            store.uninstall(first, reload)
            checkPlugins(second, prefix)
            store.uninstall(second, reload)
            checkPlugins()
        } finally {
            try {
                if (store.contains(first)) store.uninstall(first, reload)
            } finally {
                if (store.contains(second)) store.uninstall(second, reload)
            }
        }
    }

    @Test
    fun pinyinExactShortcutsReloadAndCommit() = checkShortcuts("pinyin")

    @Test
    fun xiaoheExactShortcutsReloadAndCommit() = checkShortcuts("shuangpin-xiaohe")

    @Test
    fun compactExactShortcutsRespectFormatOrderAndRejectAmbiguousTaps() = withPinyin("shuangpin-xiaohe") {
        val store = LuaPluginStore.appStore()
        val original = store.dateTime()
        val enabled = store.enabled()
        val plugins = listOf(LuaPlugin.Date, LuaPlugin.Time, LuaPlugin.Timestamp)
        assumeFalse(store.entries(context.assets::open).any { it.imported && it.builtin in plugins })
        suspend fun send(action: KeyAction.SymAction) {
            sendKey(action.sym, action.states)
            sendKey(action.sym, action.states, up = true)
        }
        suspend fun swipe(letters: String) {
            for (letter in letters) send(requireNotNull(Shuangpin18Keys.exactAction(letter.toString())))
        }
        suspend fun lua() = getCandidates(0, 32).filter { it.isLuaCandidate }.map { it.text }
        try {
            store.setDateTime(LuaDateTime(
                dateMask = "100010000000", dateOrder = "4012356789ab",
                timeMask = "100001000", timeOrder = "501234678",
            ), reload)
            plugins.forEach { store.setEnabled(it, true, reload) }
            Shuangpin18Keys.configurationActions(Shuangpin18Keys.groups).forEach { send(it) }
            send(Shuangpin18Keys.modeAction(true))
            swipe("o")
            send(Shuangpin18Keys.action("rt"))
            send(Shuangpin18Keys.action("q"))
            assertTrue(lua().isEmpty())
            reset()
            swipe("or")
            assertTrue(lua().isEmpty())
            send(Shuangpin18Keys.action("q"))
            val dates = lua()
            assertEquals(2, dates.size)
            assertTrue(dates.first().matches(Regex("[0-9]{4}/[0-9]{2}/[0-9]{2}")))
            assertEquals(dates.first().replace("/", "-"), dates.last())
            swipe("x")
            assertTrue(lua().isEmpty())
            press("BackSpace")
            assertEquals(dates, lua())
            selectAndCheckCommit(0, dates.first())
            swipe("osj")
            val times = lua()
            assertEquals(2, times.size)
            assertTrue(times.first().matches(Regex("[0-9]{2}:[0-9]{2}:[0-9]{2}")))
            assertEquals(times.first().take(5), times.last())
            selectAndCheckCommit(1, times.last())
            swipe("ots")
            val stamp = lua().single()
            assertTrue(kotlin.math.abs(stamp.toLong() - System.currentTimeMillis() / 1000) < 5)
            selectAndCheckCommit(0, stamp)
        } finally {
            try {
                reset()
                send(Shuangpin18Keys.modeAction(false))
            } finally {
                store.setDateTime(original, reload)
                plugins.forEach { store.setEnabled(it, it in enabled, reload) }
            }
        }
    }

    private fun checkShortcuts(ime: String) = withPinyin(ime) {
        val store = LuaPluginStore.appStore()
        val plugins = listOf(LuaPlugin.Date, LuaPlugin.Time, LuaPlugin.Timestamp)
        assumeFalse("Keep existing overrides", store.entries(context.assets::open).any {
            it.imported && it.builtin in plugins
        })
        val enabled = store.enabled()
        val original = store.dateTime()
        val date = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
        val time = Regex("[0-9]{2}:[0-9]{2}")
        val timestamp = Regex("[0-9]{10}")
        suspend fun noShortcut(keys: String) {
            val words = getCandidates(0, 128)
            assertFalse("$ime matched $keys: ${words.take(8)}", words.any { it.isLuaCandidate })
        }
        suspend fun checkRun(code: String, count: Int, first: Regex): List<String> {
            val words = getCandidates(0, 128)
            val lua = words.filter { it.isLuaCandidate }.map { it.text }
            val label = "$ime $code: ${words.take(8)}"
            assertEquals(label, count, lua.size)
            assertEquals(label, lua, words.take(count).map { it.text })
            assertTrue(label, words.take(count).all { it.isLuaCandidate })
            assertTrue(label, first.matches(lua.first()))
            for (text in lua) assertEquals(label, 1, words.count { it.text == text })
            return lua
        }
        try {
            // Use deterministic defaults during the test, then restore even a custom user mask.
            store.setDateTime(LuaDateTime(), reload)
            plugins.forEach { store.setEnabled(it, true, reload) }
            if (ime != "pinyin") {
                val mode = Shuangpin18Keys.modeAction(false)
                sendKey(mode.sym, mode.states)
                sendKey(mode.sym, mode.states, up = true)
            }
            for ((plugin, pattern) in plugins.zip(listOf(date, time, timestamp))) {
                val code = requireNotNull(LuaDateTime().shortcut(plugin))
                val count = if (plugin == LuaPlugin.Timestamp) 1 else 3
                for (invalid in listOf(code.dropLast(1), "a$code", code.replaceFirstChar { it.uppercaseChar() })) {
                    typeCode(invalid)
                    noShortcut(invalid)
                }
                typeCode(code)
                val initial = checkRun(code, count, pattern)
                if (plugin == LuaPlugin.Timestamp) {
                    assertTrue(kotlin.math.abs(initial.single().toLong() - System.currentTimeMillis() / 1000) < 5)
                }
                press("x")
                noShortcut(code + "x")
                press("BackSpace")
                val restored = checkRun(code, count, pattern)
                selectAndCheckCommit(restored.lastIndex, restored.last())
                store.setEnabled(plugin, false, reload)
                typeCode(code)
                noShortcut(code)
                val ordinary = getCandidates(0, 128).firstOrNull()?.text
                reset()
                store.setEnabled(plugin, true, reload)
                typeCode(code)
                checkRun(code, count, pattern)
                if (ordinary != null) assertTrue("Lost $ordinary for $code", getCandidates(0, 128).any {
                    !it.isLuaCandidate && it.text == ordinary
                })
                reset()
            }
            val custom = LuaDateTime(dateCode = "odt", timeCode = "otm", timestampCode = "oux",
                dateMask = "000010000000", timeMask = "000101000", timePrefix = true)
            store.setDateTime(custom, reload)
            for (code in listOf("orq", "osj", "ots")) {
                typeCode(code)
                noShortcut(code)
            }
            typeCode("odt")
            checkRun("odt", 1, Regex("[0-9]{4}/[0-9]{2}/[0-9]{2}"))
            typeCode("otm")
            val times = checkRun("otm", 2, Regex("[0-9]{1,2}:[0-9]{2} (AM|PM)"))
            assertTrue(times.toString(), Regex("(午夜|凌晨|早上|上午|中午|下午|夜晚) ([1-9]|1[0-2]):[0-9]{2}:[0-9]{2}")
                .matches(times.last()))
            typeCode("oux")
            checkRun("oux", 1, timestamp)
            reset()
            store.setDateTime(LuaDateTime(dateCode = "", timeCode = "", timestampCode = ""), reload)
            for (code in listOf("orq", "osj", "ots", "odt", "otm", "oux")) {
                typeCode(code)
                noShortcut(code)
            }
            if (ime == "pinyin") {
                assertTrue(dateCandidates().any(date::matches))
                assertTrue("2024-02-29" in typeCandidates("rq2024-02-29", quickPhrase = true))
                assertTrue("09:05" in typeCandidates("sj09:05", quickPhrase = true))
            }
        } finally {
            try {
                store.setDateTime(original, reload)
            } finally {
                plugins.forEach { store.setEnabled(it, it in enabled, reload) }
            }
        }
    }

    private suspend fun FcitxAPI.press(key: String) {
        sendKey(key, states = KeyStates.Virtual.states)
        sendKey(key, states = KeyStates.Virtual.states, up = true)
    }

    private suspend fun FcitxAPI.typeCode(code: String) {
        reset()
        for (letter in code) press(letter.toString())
    }

    private suspend fun FcitxAPI.selectAndCheckCommit(index: Int, expected: String) = coroutineScope {
        val commit = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(5_000) { eventFlow.filterIsInstance<FcitxEvent.CommitStringEvent>().first().data.text }
        }
        assertTrue(select(index))
        assertEquals(expected, commit.await())
        assertTrue(isEmpty())
    }

    private suspend fun FcitxAPI.dateCandidates() = typeCandidates("riqi", quickPhrase = false)

    private suspend fun FcitxAPI.typeCandidates(keys: String, quickPhrase: Boolean): List<String> {
        reset()
        if (quickPhrase) triggerQuickPhrase()
        try {
            for (key in keys) {
                sendKey(key, states = KeyStates.Virtual.states)
                sendKey(key, states = KeyStates.Virtual.states, up = true)
            }
            val candidates = getCandidates(0, 128)
            if (quickPhrase) return candidates.map { it.text }
            assertTrue("Missing 日期 for $keys: ${candidates.take(12).map { it.text }}",
                candidates.any { it.text == "日期" })
            return candidates.filter { it.isLuaCandidate }.map { it.text }
        } finally {
            if (quickPhrase) {
                sendKey("Escape", states = KeyStates.Virtual.states)
                sendKey("Escape", states = KeyStates.Virtual.states, up = true)
            }
            reset()
        }
    }

    private fun withPinyin(ime: String = "pinyin", body: suspend FcitxAPI.() -> Unit) = runBlocking {
        val client = "LuaPluginEngineTest-${UUID.randomUUID()}"
        val connection = FcitxDaemon.connect(client)
        try {
            withTimeout(60_000) {
                connection.runOnReady {
                    val enabled = enabledIme().map { it.uniqueName }
                    val originalIme = currentIme().uniqueName
                    val profile = (context.getExternalFilesDir(null) ?: context.filesDir).resolve("config/profile")
                    val savedProfile = profile.takeIf { it.isFile }?.readBytes()
                    val names = (listOf("keyboard-us") + enabled + ime).distinct()
                    assertTrue(availableIme().any { it.uniqueName == ime })
                    try {
                        if (names != enabled) setEnabledIme(names.toTypedArray())
                        activate(TEST_CONTEXT_UID, "lua-plugin-engine-test")
                        setCapFlags(CapabilityFlags(CapabilityFlag.Preedit, CapabilityFlag.Sensitive))
                        focus()
                        activateIme(ime)
                        assertEquals(ime, currentIme().uniqueName)
                        body()
                    } finally {
                        withContext(NonCancellable) {
                            try {
                                withTimeout(10_000) {
                                    reset()
                                    if (names != enabled) setEnabledIme(enabled.toTypedArray())
                                    if (originalIme in enabled) activateIme(originalIme)
                                    focus(false)
                                    deactivate(TEST_CONTEXT_UID)
                                }
                            } finally {
                                if (savedProfile != null) profile.writeBytes(savedProfile)
                                else if (profile.exists()) assertTrue(profile.delete())
                            }
                        }
                    }
                }
            }
        } finally {
            FcitxDaemon.disconnect(client)
        }
    }

    private companion object {
        const val TEST_CONTEXT_UID = -186031
    }
}
