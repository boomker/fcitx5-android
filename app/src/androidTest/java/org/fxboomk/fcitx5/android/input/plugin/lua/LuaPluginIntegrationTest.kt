/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.lua

import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.fxboomk.fcitx5.android.FcitxApplication
import org.fxboomk.fcitx5.android.core.data.DataManager
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LuaPluginIntegrationTest {
    // Hold the same lock as an in-flight reload. Check actual contention instead of
    // relying on a sleep to hit the short window before the dispatcher drains.
    private fun assertSerialized(action: () -> Unit) {
        val lock = FcitxDaemon::class.java.getDeclaredField("lock").apply {
            isAccessible = true
        }.get(FcitxDaemon) as ReentrantLock
        val task = FutureTask { action() }
        val thread = Thread(task)
        val queued = lock.withLock {
            thread.start()
            val deadline = android.os.SystemClock.uptimeMillis() + 5_000
            while (!task.isDone && !lock.hasQueuedThread(thread) && android.os.SystemClock.uptimeMillis() < deadline) {
                android.os.SystemClock.sleep(5)
            }
            lock.hasQueuedThread(thread)
        }
        task.get(30, TimeUnit.SECONDS)
        assertTrue("Operation bypassed the Lua reload lock", queued)
    }

    @Test
    fun restrictedValidationAndLiveCommandConflictRestorePreviousManifest() = runBlocking {
        val prefix = "test.${UUID.randomUUID()}"
        val client = "LuaPluginImportTest"
        val store = LuaPluginStore.appStore()
        val connection = FcitxDaemon.connect(client)
        val reload = FcitxDaemon::applyLuaPlugins
        val assets = FcitxApplication.getInstance().directBootAwareContext.assets
        fun script(id: String, version: String) = LuaSource.read(
            """
            -- @id $id
            -- @name Test
            -- @api 1
            -- @version $version
            function greet(input) return "hello" end
            ime.register_command("zq", "greet", "test", "none", "test")
            """.trimIndent().byteInputStream()
        )
        val first = script(prefix, "1")
        val collision = script("$prefix.b", "1")
        try {
            withTimeout(30_000) { connection.runOnReady {} }
            assertTrue(FcitxDaemon.validateLuaPlugin(prefix, "return".toByteArray()).isNotEmpty())
            assertEquals("", FcitxDaemon.validateLuaPlugin(collision.id, collision.bytes))
            store.install(first, null, reload)
            store.setEnabled(prefix, false, reload)
            val upgrade = script(prefix, "2")
            store.install(upgrade, prefix, reload)
            assertFalse(store.entries(assets::open).single { it.id == prefix }.enabled)
            store.setEnabled(prefix, true, reload)
            val manifest = DataManager.dataDir.resolve("lua-plugins/active.tsv")
            val previous = manifest.readBytes()
            val failure = runCatching { store.install(collision, null, reload) }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertArrayEquals(previous, manifest.readBytes())
            assertArrayEquals(upgrade.bytes, store.export(prefix, assets::open))
            assertFalse(store.entries(assets::open).any { it.id == collision.id })
        } finally {
            try {
                store.entries(assets::open).filter { it.id == prefix || it.id == collision.id }.forEach {
                    store.uninstall(it.id, reload)
                }
            } finally {
                FcitxDaemon.disconnect(client)
            }
        }
    }

    @Test
    fun packagedScriptsMatchInstalledSourcesAndReloadIndependently() = runBlocking {
        val context = FcitxApplication.getInstance().directBootAwareContext
        val store = LuaPluginStore.appStore()
        val original = store.enabled()
        val client = "LuaPluginIntegrationTest"
        val connection = FcitxDaemon.connect(client)
        suspend fun ready() = withTimeout(30_000) { connection.runOnReady {} }
        fun apply(plugins: Set<LuaPlugin>) {
            LuaPlugin.entries.forEach { plugin ->
                store.setEnabled(plugin, plugin in plugins, FcitxDaemon::reloadLuaPlugins)
            }
            assertEquals(plugins, LuaPluginStore.appStore().enabled())
        }
        try {
            ready()
            val installed = DataManager.dataDir.resolve("usr/share/fcitx5/lua/imeapi/extensions")
            assertFalse(installed.resolve("pinyin.lua").exists())
            for (plugin in LuaPlugin.entries) {
                val output = ByteArrayOutputStream()
                plugin.export(output, context.assets::open)
                assertArrayEquals(installed.resolve(plugin.fileName).readBytes(), output.toByteArray())
            }
            for (mask in listOf(15, 14, 12, 13, 9, 8, 10, 11, 3, 2, 0, 1, 5, 4, 6, 7, 15)) {
                apply(LuaPlugin.entries.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet())
            }
            try {
                assertSerialized(FcitxDaemon::stopFcitx)
                apply(setOf(LuaPlugin.Time))
                assertFalse(FcitxDaemon.isRunning())
            } finally {
                assertSerialized(FcitxDaemon::startFcitx)
            }
            val manifest = DataManager.dataDir.resolve("lua-plugins/active.tsv")
            val expected = if (manifest.isFile) "0100:" + manifest.readLines().first() else "0100"
            assertSerialized { assertTrue(FcitxDaemon.reloadLuaPlugins(expected)) }
            ready()
            assertTrue(FcitxDaemon.reloadLuaPlugins(expected))
        } finally {
            try {
                apply(original)
            } finally {
                FcitxDaemon.disconnect(client)
            }
        }
    }
}
