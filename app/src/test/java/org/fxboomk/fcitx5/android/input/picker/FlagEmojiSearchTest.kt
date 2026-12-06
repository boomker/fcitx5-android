/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.picker

import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class FlagEmojiSearchTest {
    private val catalog = SymbolCatalogs.parse(
        File("src/main/assets/bundled/symbols/emoji.json").readText(), "zh-CN"
    )
    private val annotations = Json.decodeFromString<Map<String, List<String>>>(
        File("src/main/assets/bundled/symbols/emoji-search.json").readText()
    )

    private fun search(query: String, region: String) = searchEmojiCatalog(
        catalog.groups, query, catalog.keywords, annotations, flagRegion = region
    )

    @Test
    fun genericFlagsStartWithNeutralThenTheSelectedRegionWithoutDuplicates() {
        for ((region, flag) in mapOf("CN" to "🇨🇳", "TW" to "🇹🇼", "US" to "🇺🇸", "GB" to "🇬🇧")) {
            for (query in listOf("旗帜", "旗幟", "旗子", "FLAG", "flags")) {
                val results = search(query, region)
                assertEquals("$query / $region", listOf("🏳️", flag), results.take(2))
                assertEquals(results.size, results.distinct().size)
            }
        }
    }

    @Test
    fun countryAndSpecificFlagSearchesKeepTheirOriginalMatches() {
        for (query in listOf("日本", "Japan", "白旗", "彩虹旗", "white flag", "🏳️‍🌈", "🇯🇵")) {
            val original = searchEmojiCatalog(catalog.groups, query, catalog.keywords, annotations)
            assertEquals(query, original, search(query, "CN"))
        }
        assertFalse("🇨🇳" in search("Japan", "CN"))
    }

    @Test
    fun unavailableRegionFallsBackToNeutralWithoutInventingAFlag() {
        assertEquals("🏳️", search("旗帜", "").first())
        assertEquals(search("旗帜", ""), search("旗帜", "ZZ"))
    }

    @Test
    fun preferredFlagsRespectTheAvailableCatalogAndGlyphFiltering() {
        val groups = listOf(SymbolGroup("旗子", listOf("🎌", "🏳️", "🚩")))
        val results = searchEmojiCatalog(groups, "旗子", emptyMap(), flagRegion = "CN")
        assertEquals(listOf("🏳️", "🎌", "🚩"), results)
        assertFalse("🇨🇳" in results)
        assertEquals(
            listOf("🎌"),
            searchEmojiCatalog(listOf(SymbolGroup("旗子", listOf("🎌"))), "旗子", emptyMap(), flagRegion = "CN")
        )
    }

    @Test
    fun catalogsWithoutFlagPrioritizationKeepTheirOrder() {
        val groups = listOf(SymbolGroup("旗子", listOf("🎌", "🏳️", "🇨🇳")))
        assertEquals(groups.single().symbols, searchEmojiCatalog(groups, "旗子", emptyMap()))
    }

    @Test
    fun recentlySelectedCountryFlagComesBeforeNeutralAndLocaleFlags() {
        for (region in listOf("GB", "TW", "CN")) {
            val results = searchEmojiCatalog(
                catalog.groups, "旗帜", catalog.keywords, annotations,
                flagRegion = "CN", recentFlagRegion = region
            )
            val flag = org.fxboomk.fcitx5.android.utils.FlagEmoji.countryFlag(region)
            val expected = listOf(flag, "🏳️", "🇨🇳").distinct()
            assertEquals(expected, results.take(expected.size))
            assertEquals(results.size, results.distinct().size)
        }
    }

    @Test
    fun historyDoesNotChangeSpecificSearchesOrBypassCatalogFiltering() {
        for (query in listOf("Japan", "白旗", "彩虹旗", "🇯🇵")) {
            assertEquals(
                search(query, "CN"),
                searchEmojiCatalog(
                    catalog.groups, query, catalog.keywords, annotations,
                    flagRegion = "CN", recentFlagRegion = "GB"
                )
            )
        }
        val groups = listOf(SymbolGroup("旗子", listOf("🎌", "🏳️", "🇨🇳")))
        assertEquals(
            listOf("🏳️", "🇨🇳", "🎌"),
            searchEmojiCatalog(groups, "旗子", emptyMap(), flagRegion = "CN", recentFlagRegion = "GB")
        )
    }
}
