/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fxboomk.fcitx5.android.data.prefs

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ClipboardHistoryMigrationTest {
    @Test
    fun freshPreferencesRemainUntouched() {
        val storage = TestStorage()
        migrateClipboardHistory(storage.preferences)
        assertEquals(emptyMap<String, Any>(), storage.values)
    }

    @Test
    fun legacyLimitsMapToNewBucketsAndPreserveExplicitDisabledState() {
        val storage = TestStorage(
            mapOf(
                "clipboard_enable" to false,
                "clipboard_limit_local" to 100,
                "clipboard_limit_remote" to 100,
                "clipboard_limit_media" to 100
            )
        )
        migrateClipboardHistory(storage.preferences)
        assertEquals(false, storage.values["clipboard_enable"])
        assertEquals(300, storage.values["clipboard_limit_text"])
        assertEquals(100, storage.values["clipboard_limit_file"])
        assertEquals(500, storage.values["clipboard_limit_total"])
        assertFalse(storage.values.keys.any { it.endsWith("_local") || it.endsWith("_remote") || it.endsWith("_media") })
    }

    @Test
    fun highLegacyCapacityUsesLargestTotalTier() {
        val storage = TestStorage(
            mapOf(
                "clipboard_limit_local" to 500,
                "clipboard_limit_remote" to 500,
                "clipboard_limit_media" to 500
            )
        )
        migrateClipboardHistory(storage.preferences)
        assertEquals(true, storage.values["clipboard_enable"])
        assertEquals(1000, storage.values["clipboard_limit_text"])
        assertEquals(500, storage.values["clipboard_limit_file"])
        assertEquals(2000, storage.values["clipboard_limit_total"])
    }

    private class TestStorage(initial: Map<String, Any> = emptyMap()) {
        val values = initial.toMutableMap()
        val preferences = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getAll" -> values.toMap()
                "contains" -> values.containsKey(args[0] as String)
                "edit" -> editor()
                else -> error("Unexpected preference operation: ${method.name}")
            }
        } as SharedPreferences

        private fun editor(): SharedPreferences.Editor {
            val pending = mutableMapOf<String, Any?>()
            return Proxy.newProxyInstance(
                SharedPreferences.Editor::class.java.classLoader,
                arrayOf(SharedPreferences.Editor::class.java)
            ) { editor, method, args ->
                when (method.name) {
                    "putInt", "putBoolean" -> {
                        pending[args[0] as String] = args[1]
                        editor
                    }
                    "remove" -> {
                        pending[args[0] as String] = null
                        editor
                    }
                    "apply", "commit" -> {
                        pending.forEach { (key, value) ->
                            if (value == null) values.remove(key) else values[key] = value
                        }
                        if (method.name == "commit") true else null
                    }
                    else -> error("Unexpected editor operation: ${method.name}")
                }
            } as SharedPreferences.Editor
        }
    }
}
