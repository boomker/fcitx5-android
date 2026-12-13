/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.lua

import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.fxboomk.fcitx5.android.FcitxApplication
import org.fxboomk.fcitx5.android.core.CapabilityFlag
import org.fxboomk.fcitx5.android.core.CapabilityFlags
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.core.KeyStates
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

    private fun withPinyin(body: suspend FcitxAPI.() -> Unit) = runBlocking {
        val client = "LuaPluginEngineTest-${UUID.randomUUID()}"
        val connection = FcitxDaemon.connect(client)
        try {
            withTimeout(60_000) {
                connection.runOnReady {
                    val enabled = enabledIme().map { it.uniqueName }
                    val originalIme = currentIme().uniqueName
                    val profile = (context.getExternalFilesDir(null) ?: context.filesDir).resolve("config/profile")
                    val savedProfile = profile.takeIf { it.isFile }?.readBytes()
                    val names = (listOf("keyboard-us") + enabled + "pinyin").distinct()
                    assertTrue(availableIme().any { it.uniqueName == "pinyin" })
                    try {
                        if (names != enabled) setEnabledIme(names.toTypedArray())
                        activate(TEST_CONTEXT_UID, "lua-plugin-engine-test")
                        setCapFlags(CapabilityFlags(CapabilityFlag.Preedit, CapabilityFlag.Sensitive))
                        focus()
                        activateIme("pinyin")
                        assertEquals("pinyin", currentIme().uniqueName)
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
