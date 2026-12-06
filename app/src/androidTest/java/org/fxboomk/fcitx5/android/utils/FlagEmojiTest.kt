/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FlagEmojiTest {
    @Test
    fun supportedAppLanguagesResolveToTheirDefaultRegions() {
        val expected = mapOf(
            "zh-CN" to "CN", "zh-TW" to "TW", "en" to "US", "de" to "DE",
            "es" to "ES", "ja" to "JP", "ko" to "KR", "ru" to "RU"
        )
        expected.forEach { (tag, region) ->
            assertEquals(tag, region, FlagEmoji.regionForLanguageTag(tag))
        }
    }

    @Test
    fun explicitSystemRegionsAndChineseScriptsArePreserved() {
        val expected = mapOf(
            "en-GB" to "GB", "en-AU" to "AU", "fr-CA" to "CA", "zh-HK" to "HK",
            "zh-Hant" to "TW", "zh-Hans" to "CN"
        )
        expected.forEach { (tag, region) ->
            assertEquals(tag, region, FlagEmoji.regionForLanguageTag(tag))
        }
    }

    @Test
    fun missingOrNonCountryRegionsDoNotProduceARegionalFlag() {
        for (tag in listOf("", "und", "en-001", "en-ZZ")) {
            assertEquals(tag, "", FlagEmoji.regionForLanguageTag(tag))
        }
        for (region in listOf("", "001", "ZZ")) {
            assertNull(FlagEmoji.countryFlag(region))
        }
        assertEquals("🇨🇳", FlagEmoji.countryFlag("CN"))
        assertEquals("🇬🇧", FlagEmoji.countryFlag("GB"))
    }
}
