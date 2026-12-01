/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */

package org.fxboomk.fcitx5.android.input.picker

import java.io.File
import org.junit.Assert
import org.junit.Test

class SymbolCatalogParseTest {

    private val sample = """
        {
          "multiLine": false,
          "groups": [
            {
              "names": { "zh": "英文标点", "zh-Hant": "英文標點", "en": "Western Punctuation" },
              "symbols": ["1", "2", "3"]
            },
            {
              "names": { "zh": "数学符号", "zh-Hant": "數學符號", "en": "Mathematical Symbols" },
              "symbols": ["\u00b1", "\u00d7"]
            }
          ]
        }
    """.trimIndent()

    @Test fun exactScriptAndRegionalLabelsWin() {
        val names = mapOf("zh-Hant" to "繁體", "zh-Hans" to "简体", "zh-TW" to "臺灣")
        Assert.assertEquals("简体", SymbolCatalogs.resolveName(names, "zh-Hans"))
        Assert.assertEquals("臺灣", SymbolCatalogs.resolveName(names, "zh-TW"))
        Assert.assertEquals("繁體", SymbolCatalogs.resolveName(names, "zh-HK"))
    }

    @Test
    fun testParseGroupsAndSymbols() {
        val catalog = SymbolCatalogs.parse(sample, "zh-Hans-CN")
        Assert.assertEquals(2, catalog.groups.size)
        Assert.assertEquals("英文标点", catalog.groups[0].name)
        Assert.assertEquals(listOf("1", "2", "3"), catalog.groups[0].symbols)
        Assert.assertEquals("数学符号", catalog.groups[1].name)
        Assert.assertFalse(catalog.multiLine)
    }

    @Test
    fun testMultiLineFlagIsRead() {
        val text = """{ "multiLine": true, "groups": [
            { "names": { "zh": "生气" }, "symbols": ["(=A=)"] } ] }"""
        val catalog = SymbolCatalogs.parse(text, "zh-Hans")
        Assert.assertTrue(catalog.multiLine)
        Assert.assertEquals(1, catalog.groups.size)
    }

    @Test
    fun testTraditionalChinesePrefersZhHant() {
        // zh-TW 走 zh-Hant 专线，而不是简体的 zh
        val catalog = SymbolCatalogs.parse(sample, "zh-TW")
        Assert.assertEquals("英文標點", catalog.groups[0].name)
    }

    @Test
    fun testEnglishLocaleFallsBackToEnglish() {
        val catalog = SymbolCatalogs.parse(sample, "en-US")
        Assert.assertEquals("Western Punctuation", catalog.groups[0].name)
    }

    @Test
    fun testUnknownLocaleFallsBackToFirstValue() {
        // 无匹配语言时兜底取字典第一个值，而不是丢组
        val catalog = SymbolCatalogs.parse(sample, "fr-FR")
        Assert.assertEquals(2, catalog.groups.size)
        Assert.assertEquals("英文标点", catalog.groups[0].name)
    }

    @Test
    fun testEmptyGroupIsDropped() {
        val text = """{ "multiLine": false, "groups": [
          { "names": { "zh": "空组" }, "symbols": [] },
          { "names": { "zh": "有内容" }, "symbols": ["a"] } ] }"""
        val catalog = SymbolCatalogs.parse(text, "zh-Hans")
        Assert.assertEquals(1, catalog.groups.size)
        Assert.assertEquals("有内容", catalog.groups[0].name)
    }

    @Test
    fun testUnknownKeysAreIgnored() {
        // 上游格式演进时不应导致整份 catalog 解析失败
        val text = """{ "multiLine": false, "extra": 42, "groups": [
          { "names": { "zh": "组" }, "symbols": ["a"], "future": true } ] }"""
        val catalog = SymbolCatalogs.parse(text, "zh-Hans")
        Assert.assertEquals(1, catalog.groups.size)
    }

    @Test
    fun importedCatalogSearchFindsKeywordsAndGroupNames() {
        val text = """{
            "groups": [
                {"names": {"zh": "露营", "en": "Camping"}, "symbols": ["🪵", "🔥"]},
                {"names": {"zh": "微笑", "en": "Smile"}, "symbols": ["(^_^)", "🪵"]}
            ],
            "keywords": {"🪵": ["柴火", "firewood"], "(^_^)": ["开心"], "🐶": ["柴火"]}
        }"""
        val catalog = SymbolCatalogs.parse(text, "zh-CN")
        fun search(query: String) = searchEmojiCatalog(catalog.groups, query, catalog.keywords)

        Assert.assertEquals(listOf("🪵"), search("柴火"))
        Assert.assertEquals(listOf("🪵"), search("FIREWOOD"))
        Assert.assertEquals(listOf("🪵", "🔥"), search("Camping"))
        Assert.assertEquals(listOf("(^_^)"), search("开心"))
        Assert.assertEquals(listOf("(^_^)"), search("^_^"))
    }

    @Test
    fun importedCatalogCanBeExportedAndReadAgainWithAllItsNamesAndKeywords() {
        val text = """{
            // Legacy files may include comments.
            "multiLine": true,
            "groups": [{"names": {"zh": "网站", "en": "Links"}, "symbols": ["https://example.com"]}],
            "keywords": {"https://example.com": ["example"]}
        }"""
        val imported = SymbolCatalogs.decodeUsableFile("\uFEFF$text")
        val exported = SymbolCatalogs.encode(imported)

        Assert.assertEquals(imported, SymbolCatalogs.decodeUsableFile(exported))
        Assert.assertEquals("Links", SymbolCatalogs.parse(exported, "en-US").groups.single().name)
        Assert.assertEquals("网站", SymbolCatalogs.parse(exported, "zh-CN").groups.single().name)
        Assert.assertEquals(listOf("https://example.com"), imported.groups.single().symbols)
    }

    @Test(expected = IllegalArgumentException::class)
    fun catalogWithoutUsableGroupsCannotBeImported() {
        SymbolCatalogs.decodeUsableFile("""{"groups": [{"names": {"en": "Empty"}, "symbols": [""]}]}""")
    }

    @Test
    fun testResolveNamePrefersExactTagOverLanguage() {
        // 组名解析按 Foxy 的回退链：完整标签 > 语言主标签
        val names = mapOf("zh" to "简", "zh-Hant" to "繁", "en" to "En")
        Assert.assertEquals("繁", SymbolCatalogs.resolveName(names, "zh-HK"))
        Assert.assertEquals("简", SymbolCatalogs.resolveName(names, "zh-CN"))
        Assert.assertEquals("En", SymbolCatalogs.resolveName(names, "en-US"))
    }

    @Test
    fun testResolveNameReturnsNullForEmptyMap() {
        Assert.assertNull(SymbolCatalogs.resolveName(emptyMap(), "zh-Hans"))
    }

    @Test
    fun bundledWesternPunctuationPutsAsciiDigitsAtTheEnd() {
        val catalog = bundledCatalog()
        val western = catalog.groups.first { it.name == "英文标点" }
        Assert.assertEquals(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"), western.symbols.takeLast(10))
    }

    @Test
    fun bundledEastAsianGroupsFollowExpectedOrder() {
        val names = bundledCatalog().groups.map { it.name }
        val chinese = names.indexOf("中文字符")
        Assert.assertTrue(chinese >= 0)
        Assert.assertEquals(
            listOf("中文字符", "藏文符号", "日文符号", "韩文符号"),
            names.subList(chinese, chinese + 4)
        )
    }

    private fun bundledCatalog(): SymbolCatalog {
        val path = File("src/main/assets/bundled/symbols/symbols.json")
        return SymbolCatalogs.parse(path.readText(), "zh-Hans")
    }
}
