/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.dialog

import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.Action
import org.fxboomk.fcitx5.android.core.InputMethodEntry
import org.fxboomk.fcitx5.android.data.pinyin.ShuangpinLayoutKeys
import org.fxboomk.fcitx5.android.input.keyboard.LangSwitchLongPressBehavior
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InputMethodDataTest {
    private val enabled = arrayOf(
        InputMethodEntry("keyboard-us", "English", "", "", "", "en", "androidkeyboard", false),
        InputMethodEntry("rime", "Rime", "", "", "", "zh", "rime", false),
        InputMethodEntry("pinyin", "Pinyin", "", "", "", "zh", "pinyin", false)
    )
    private val schemas = arrayOf(schema(10, "朙月拼音"), schema(20, "小鹤双拼"))

    @Test
    fun defaultExpandsEnabledRimeSchemasInEnginePosition() {
        val entries = entries(LangSwitchLongPressBehavior.Default)
        assertEquals(
            listOf("keyboard-us", "rime-schemas", "rime-schema:10", "rime-schema:20", "pinyin"),
            entries.map { it.uniqueName }
        )
        assertTrue(entries[1].isGroupHeader)
        assertEquals(listOf("朙月拼音", "小鹤双拼"), entries.filter { it.isGroupChild }.map { it.name })
        assertTrue(LangSwitchLongPressBehavior.Default.includesRimeSchemas)
    }

    @Test
    fun builtInOnlyRetainsFcitxManagedRimeEngineWithoutItsSchemas() {
        val entries = entries(LangSwitchLongPressBehavior.BuiltInOnly)
        assertEquals(listOf("keyboard-us", "rime", "pinyin"), entries.map { it.uniqueName })
        assertTrue(entries.all { !it.ime && it.rimeSchemaActionId == null })
        assertFalse(entries.single { it.uniqueName == "rime" }.showRadioIndicator)
        assertFalse(LangSwitchLongPressBehavior.BuiltInOnly.includesRimeSchemas)
    }

    @Test
    fun rimeEngineHidesItsRadioWhenSchemasAreNotExpanded() {
        listOf(LangSwitchLongPressBehavior.BuiltInOnly).forEach { behavior ->
            val entries = entries(behavior)
            assertFalse(entries.single { it.uniqueName == "rime" }.showRadioIndicator)
            assertTrue(entries.filterNot { it.uniqueName == "rime" }.all { it.showRadioIndicator })
        }
    }

    @Test
    fun rimeEngineIsOmittedWhenNoSchemaIsEnabled() {
        for (behavior in listOf(
            LangSwitchLongPressBehavior.Default,
            LangSwitchLongPressBehavior.BuiltInOnly,
            LangSwitchLongPressBehavior.BuiltInAndRime,
            LangSwitchLongPressBehavior.RimeOnly
        )) {
            val entries = InputMethodData.internalEntries(
                enabled,
                schemas,
                behavior,
                hasEnabledRimeSchemas = false
            )
            val expected = if (behavior == LangSwitchLongPressBehavior.RimeOnly) {
                emptyList()
            } else listOf("keyboard-us", "pinyin")
            assertEquals(expected, entries.map { it.uniqueName })
        }
    }

    @Test
    fun builtInAndRimeAppendsSelectableSchemasToEnabledEngines() {
        val entries = entries(LangSwitchLongPressBehavior.BuiltInAndRime)
        assertEquals(listOf("keyboard-us", "rime-schemas", "rime-schema:10", "rime-schema:20", "pinyin"),
            entries.map { it.uniqueName })
        assertEquals(listOf("朙月拼音", "小鹤双拼"), entries.subList(2, 4).map { it.name })
        assertEquals(listOf(10, 20), entries.subList(2, 4).map { it.rimeSchemaActionId })
        assertTrue(entries[1].isGroupHeader)
        assertFalse(entries[1].isGroupChild)
        assertEquals(null, entries[1].rimeSchemaActionId)
        assertTrue(entries.none { it.ime })
    }

    @Test
    fun rimeOnlyExcludesEveryFcitxEngine() {
        val entries = entries(LangSwitchLongPressBehavior.RimeOnly)
        assertEquals("Rime", entries.first().name)
        assertTrue(entries.first().isGroupHeader)
        assertEquals(listOf(10, 20), entries.drop(1).map { it.rimeSchemaActionId })
        assertTrue(entries.drop(1).none { it.isGroupHeader })
        assertTrue(entries.none { it.ime })
    }

    @Test
    fun missingPluginOrUnavailableSchemasNeverFallsBackToOtherEnginesInRimeOnly() {
        assertTrue(InputMethodData.internalEntries(enabled, emptyArray(), LangSwitchLongPressBehavior.RimeOnly).isEmpty())
        assertEquals(enabled.size - 1,
            InputMethodData.internalEntries(enabled, emptyArray(), LangSwitchLongPressBehavior.BuiltInAndRime).size)
    }

    @Test
    fun schemasWithIdenticalLabelsKeepDistinctActions() {
        val entries = InputMethodData.internalEntries(enabled,
            arrayOf(schema(10, "拼音"), schema(20, "拼音")), LangSwitchLongPressBehavior.RimeOnly)
        assertEquals(2, entries.drop(1).map { it.uniqueName }.distinct().size)
        assertEquals(listOf(10, 20), entries.drop(1).map { it.rimeSchemaActionId })
    }

    @Test
    fun unavailableSchemasDoNotCreateEmptyGroups() {
        val entries = InputMethodData.internalEntries(enabled, emptyArray(), LangSwitchLongPressBehavior.BuiltInAndRime)
        assertEquals(listOf("keyboard-us", "pinyin"), entries.map { it.uniqueName })
        assertTrue(entries.none { it.isGroupHeader })
    }

    @Test
    fun allBuiltInCustomAndLegacyShuangpinEntriesShareOneGroup() {
        val builtIns = ShuangpinLayoutKeys.BUILTIN_SCHEME_SUFFIXES.map {
            shuangpin(ShuangpinLayoutKeys.uniqueNameForSuffix(it), it)
        }
        val custom = shuangpin("shuangpin-my-layout", "我常用的方案")
        val legacy = shuangpin("shuangpin", "双拼")
        val customWithHeaderLikeId = shuangpin("shuangpin-schemes", "另一个自定义方案")
        val mixed = arrayOf(enabled[0], builtIns.first(), enabled[1], custom, enabled[2]) +
            builtIns.drop(1) + legacy + customWithHeaderLikeId
        val schemes = listOf(builtIns.first(), custom) + builtIns.drop(1) + legacy + customWithHeaderLikeId

        for (behavior in listOf(LangSwitchLongPressBehavior.Default,
            LangSwitchLongPressBehavior.BuiltInOnly, LangSwitchLongPressBehavior.BuiltInAndRime)) {
            val entries = InputMethodData.internalEntries(mixed, schemas, behavior)
            val header = entries.single { it.uniqueName == "group:shuangpin" }
            assertEquals("group:shuangpin", header.uniqueName)
            assertEquals(R.string.text_keyboard_layout_manage_shuangpin, header.nameRes)
            assertFalse(header.isGroupChild)
            assertEquals(1, entries.indexOf(header))
            val grouped = entries.drop(2).take(schemes.size)
            assertEquals(schemes.map { it.uniqueName }, grouped.map { it.uniqueName })
            assertEquals(schemes.map { it.displayName }, grouped.map { it.name })
            assertTrue(grouped.all { it.isGroupChild && !it.isGroupHeader && !it.ime })
            assertEquals(mixed.size - if (behavior.includesRimeSchemas) 1 else 0,
                entries.count { !it.isGroupHeader && it.rimeSchemaActionId == null })
            val standalone = if (behavior.includesRimeSchemas) listOf("keyboard-us", "pinyin")
                else listOf("keyboard-us", "rime", "pinyin")
            assertEquals(standalone,
                entries.filter { !it.isGroupChild && !it.isGroupHeader }.map { it.uniqueName })
        }
    }

    @Test
    fun aSingleCustomSchemeStillGetsAGroupWithoutAddingDisabledSchemes() {
        val custom = shuangpin("shuangpin-renamed", "重命名方案")
        val entries = InputMethodData.internalEntries(arrayOf(custom), emptyArray(), LangSwitchLongPressBehavior.Default)
        assertEquals(listOf("group:shuangpin", custom.uniqueName), entries.map { it.uniqueName })
        assertTrue(entries.first().isGroupHeader)
        assertTrue(entries.last().isGroupChild)
    }

    @Test
    fun rimeOnlyNeverAddsTheShuangpinGroup() {
        val entries = InputMethodData.internalEntries(enabled + shuangpin("shuangpin-custom", "自定义双拼"),
            schemas, LangSwitchLongPressBehavior.RimeOnly)
        assertEquals(listOf("rime-schemas", "rime-schema:10", "rime-schema:20"), entries.map { it.uniqueName })
        assertTrue(entries.drop(1).all { it.isGroupChild })
    }

    private fun shuangpin(id: String, name: String) =
        InputMethodEntry(id, name, "", "", "", "zh", "pinyin", false)

    private fun entries(behavior: LangSwitchLongPressBehavior) =
        InputMethodData.internalEntries(enabled, schemas, behavior)

    private fun schema(id: Int, label: String) =
        Action(id, false, false, false, "", "", label, "", null)
}
