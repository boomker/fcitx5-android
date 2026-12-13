/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.lua

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LuaPluginTest {
    @get:Rule val folder = TemporaryFolder()

    private fun newStore(config: File = folder.root) =
        LuaPluginStore(config, folder.root.resolve("private")) { _, _ -> error("Unexpected validation") }

    @Test
    fun everyCombinationSurvivesReopeningAndOnlyChangesReload() {
        val plugins = LuaPlugin.entries
        val states = mutableListOf<String>()
        assertEquals(plugins.toSet(), newStore().enabled())
        for (mask in listOf(14, 12, 13, 9, 8, 10, 11, 3, 2, 0, 1, 5, 4, 6, 7, 15, 15)) {
            val expected = plugins.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet()
            for (plugin in plugins) {
                newStore().setEnabled(plugin, plugin in expected) { states.add(it) }
            }
            assertEquals(expected, newStore().enabled())
        }
        assertEquals(listOf(
            "0111", "0011", "1011", "1001", "0001", "0101", "1101", "1100",
            "0100", "0000", "1000", "1010", "0010", "0110", "1110", "1111",
        ), states)
    }

    @Test
    fun rejectedAndThrowingReloadRestoreBothDiskAndEngine() {
        val store = newStore()
        val states = mutableListOf<String>()
        store.setEnabled(LuaPlugin.Symbol, false) { states.add(it) }
        assertThrows(IllegalStateException::class.java) {
            store.setEnabled(LuaPlugin.Time, false) { states.add(it); it == "1101" }
        }
        assertThrows(IOException::class.java) {
            store.setEnabled(LuaPlugin.Symbol, true) {
                states.add(it)
                if (it == "1111") throw IOException()
                true
            }
        }
        assertEquals(listOf("1101", "1001", "1101", "1111", "1101"), states)
        assertEquals(setOf(LuaPlugin.Date, LuaPlugin.Time, LuaPlugin.Timestamp), newStore().enabled())
    }

    @Test
    fun unwritableConfigDoesNotReload() {
        val store = newStore(folder.newFile())
        assertThrows(IOException::class.java) {
            store.setEnabled(LuaPlugin.Date, false) { error("Unexpected reload") }
        }
    }

    @Test
    fun exportsExactStandaloneScriptsWithLicenseEvenWhenDisabled() {
        val root = File("../lib/fcitx5-chinese-addons/src/main/cpp/fcitx5-chinese-addons/im/pinyin")
        val store = newStore()
        assertEquals(listOf("pinyin.date", "pinyin.time", "pinyin.symbol", "pinyin.timestamp"), LuaPlugin.entries.map { it.id })
        for (plugin in LuaPlugin.entries) {
            store.setEnabled(plugin, false) { true }
            val bytes = root.resolve(plugin.fileName).readBytes()
            val output = ByteArrayOutputStream()
            plugin.export(output) { path ->
                assertEquals("usr/share/fcitx5/lua/imeapi/extensions/${plugin.id}.lua", path)
                bytes.inputStream()
            }
            assertArrayEquals(bytes, output.toByteArray())
            val source = output.toString("UTF-8")
            assertTrue(source.contains("SPDX-License-Identifier: GPL-2.0-or-later"))
            if (plugin == LuaPlugin.Timestamp) {
                assertEquals(null, plugin.command)
                assertTrue("ime.register_command(" !in source)
                assertTrue("ime.register_trigger(" in source)
            } else assertTrue(source.contains("ime.register_command(\"${plugin.command}\""))
            assertTrue(source.contains("${plugin.id}.disabled"))
            plugin.trigger?.let { assertTrue(source.contains(it)) }
        }
    }
}
