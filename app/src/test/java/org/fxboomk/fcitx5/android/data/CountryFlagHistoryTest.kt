/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.data

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.fxboomk.fcitx5.android.utils.FlagEmoji
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CountryFlagHistoryTest {
    @Test
    fun onlyExactCountryFlagsAreRecognized() {
        assertEquals("CN", FlagEmoji.regionFromFlag("🇨🇳"))
        assertEquals("GB", FlagEmoji.regionFromFlag("🇬🇧"))
        for (text in listOf("", "🏳️", "🎌", "🏳️‍🌈", "🏴‍☠️", "🇨🇳🇬🇧", " 🇨🇳", "🇨🇳文字", "🇿🇿")) {
            assertNull(text, FlagEmoji.regionFromFlag(text))
        }
    }

    @Test
    fun latestCountrySelectionIsSharedAndSurvivesHistoryRecreation() {
        val store = PreferenceStore()
        val candidates = CountryFlagHistory(store.preferences)
        val panel = CountryFlagHistory(store.preferences)
        assertEquals("", candidates.recentRegion)
        assertTrue(candidates.remember("🇬🇧"))
        assertEquals("GB", panel.recentRegion)
        assertTrue(panel.remember("🇯🇵"))
        assertEquals("JP", candidates.recentRegion)
        assertEquals("JP", CountryFlagHistory(store.preferences).recentRegion)
        assertEquals(2, store.writes)
        assertTrue(panel.remember("🇯🇵"))
        assertEquals(2, store.writes)
        assertFalse(candidates.remember("🏳️"))
        assertFalse(candidates.remember("旗帜"))
        assertEquals("JP", panel.recentRegion)
    }

    @Test
    fun invalidStoredRegionsAreIgnored() {
        val store = PreferenceStore()
        val history = CountryFlagHistory(store.preferences)
        for (region in listOf("ZZ", "001", "cn", "🇨🇳")) {
            store.values[CountryFlagHistory.PREFERENCE_KEY] = region
            assertEquals("", history.recentRegion)
        }
    }

    private class PreferenceStore {
        val values = mutableMapOf<String, String?>()
        var writes = 0
        private val editor = Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "putString" -> {
                    values[args!![0] as String] = args[1] as String?
                    proxy
                }
                "apply" -> { writes++; null }
                else -> error("Unexpected editor call: ${method.name}")
            }
        } as SharedPreferences.Editor
        val preferences = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getString" -> values[args!![0]] ?: args[1]
                "edit" -> editor
                else -> error("Unexpected preferences call: ${method.name}")
            }
        } as SharedPreferences
    }
}
