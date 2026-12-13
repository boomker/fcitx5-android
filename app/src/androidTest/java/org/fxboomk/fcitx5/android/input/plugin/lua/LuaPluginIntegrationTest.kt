/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.lua

import java.io.ByteArrayOutputStream
import java.io.File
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
    fun packagedScriptsMatchInstalledSourcesAndReloadIndependently() = runBlocking {
        val context = FcitxApplication.getInstance().directBootAwareContext
        val config = File(context.getExternalFilesDir(null) ?: context.filesDir, "config")
        val store = LuaPluginStore(config)
        val original = store.enabled()
        val client = "LuaPluginIntegrationTest"
        val connection = FcitxDaemon.connect(client)
        suspend fun ready() = withTimeout(30_000) { connection.runOnReady {} }
        fun apply(plugins: Set<LuaPlugin>) {
            LuaPlugin.entries.forEach { plugin ->
                store.setEnabled(plugin, plugin in plugins, FcitxDaemon::reloadLuaPlugins)
            }
            assertEquals(plugins, LuaPluginStore(config).enabled())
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
            for (mask in listOf(7, 6, 4, 5, 1, 0, 2, 3, 7)) {
                apply(LuaPlugin.entries.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.toSet())
            }
            try {
                assertSerialized(FcitxDaemon::stopFcitx)
                apply(setOf(LuaPlugin.Time))
                assertFalse(FcitxDaemon.isRunning())
            } finally {
                assertSerialized(FcitxDaemon::startFcitx)
            }
            assertSerialized { assertTrue(FcitxDaemon.reloadLuaPlugins("010")) }
            ready()
            assertTrue(FcitxDaemon.reloadLuaPlugins("010"))
        } finally {
            try {
                apply(original)
            } finally {
                FcitxDaemon.disconnect(client)
            }
        }
    }
}
