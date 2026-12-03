/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.dialog

import kotlinx.coroutines.runBlocking
import org.fxboomk.fcitx5.android.core.Action
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.core.InputMethodEntry
import org.fxboomk.fcitx5.android.core.RawConfig
import org.fxboomk.fcitx5.android.input.keyboard.LangSwitchLongPressBehavior
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class InputMethodAvailabilityTest {
    private val enabled = arrayOf(
        InputMethodEntry("keyboard-us", "English", "", "", "", "en", "androidkeyboard", false),
        InputMethodEntry("pinyin", "Pinyin", "", "", "", "zh", "pinyin", false)
    )

    @Test
    fun mixedPickerWithoutRimeReturnsBuiltInsWithoutCallingSchemaApi() = runBlocking {
        val fcitx = api { name ->
            when (name) {
                "enabledIme", "availableIme" -> enabled
                else -> error("Unexpected API call: $name")
            }
        }
        val entries = InputMethodData.resolveInternal(fcitx, LangSwitchLongPressBehavior.BuiltInAndRime)
        assertEquals(enabled.map { it.uniqueName }, entries.map { it.uniqueName })
        assertTrue(entries.none { it.ime || it.rimeSchemaActionId != null })
    }

    @Test
    fun rimeOnlyWithoutPluginReturnsEmptyWithoutCallingSchemaApi() = runBlocking {
        val fcitx = api { name ->
            when (name) {
                "enabledIme", "availableIme" -> enabled
                else -> error("Unexpected API call: $name")
            }
        }
        assertTrue(InputMethodData.resolveInternal(fcitx, LangSwitchLongPressBehavior.RimeOnly).isEmpty())
    }

    @Test
    fun modesWithoutSchemasDoNotQueryOptionalPluginAvailability() = runBlocking {
        val fcitx = api { name ->
            check(name == "enabledIme") { "Unexpected API call: $name" }
            enabled
        }
        for (mode in listOf(LangSwitchLongPressBehavior.BuiltInOnly)) {
            assertEquals(enabled.map { it.uniqueName },
                InputMethodData.resolveInternal(fcitx, mode).map { it.uniqueName })
        }
    }

    @Test
    fun installedRimeCanProvideSchemasBeforeItIsAddedToEnabledList() = runBlocking {
        val rime = InputMethodEntry("rime", "Rime", "", "", "", "zh", "rime", false)
        val schema = Action(42, false, false, false, "fcitx-rime-schema-luna_pinyin", "", "朙月拼音", "", null)
        val fcitx = api { name ->
            when (name) {
                "enabledIme" -> enabled
                "availableIme" -> enabled + rime
                "rimeSchemaActions" -> arrayOf(schema)
                else -> error("Unexpected API call: $name")
            }
        }
        val entries = InputMethodData.resolveInternal(fcitx, LangSwitchLongPressBehavior.BuiltInAndRime) {
            listOf("luna_pinyin")
        }
        assertEquals(listOf("keyboard-us", "pinyin", "rime-schemas", "rime-schema:42"), entries.map { it.uniqueName })
        assertTrue(entries[2].isGroupHeader)
        assertEquals("Rime", entries[2].name)
    }

    @Test
    fun installedRimeWithNoEnabledSchemasDoesNotExposePluginDefaults() = runBlocking {
        val rime = InputMethodEntry("rime", "Rime", "", "", "", "zh", "rime", false)
        val enabledWithRime = enabled + rime
        for (mode in listOf(
            LangSwitchLongPressBehavior.Default,
            LangSwitchLongPressBehavior.BuiltInOnly,
            LangSwitchLongPressBehavior.BuiltInAndRime,
            LangSwitchLongPressBehavior.RimeOnly
        )) {
            val fcitx = api { name ->
                when (name) {
                    "enabledIme" -> enabledWithRime
                    "availableIme" -> if (mode.includesRimeSchemas) enabledWithRime
                        else error("Non-expanding mode must not query plugin availability")
                    else -> error("No schema menu should be queried without an explicit selection: $name")
                }
            }
            val entries = InputMethodData.resolveInternal(fcitx, mode) { emptyList() }
            val expected = if (mode == LangSwitchLongPressBehavior.RimeOnly) emptyList()
                else enabled.map { it.uniqueName }
            assertEquals(expected, entries.map { it.uniqueName })
        }
    }

    @Test
    fun defaultExpandsEnabledRimeSchemaWhileBuiltInOnlyKeepsEngineRow() = runBlocking {
        val rime = InputMethodEntry("rime", "Rime", "", "", "", "zh", "rime", false)
        val schema = Action(42, false, false, false, "fcitx-rime-schema-luna_pinyin", "", "朙月拼音", "", null)
        val enabledWithRime = enabled + rime
        val fcitx = api { name ->
            when (name) {
                "enabledIme", "availableIme" -> enabledWithRime
                "rimeSchemaActions" -> arrayOf(schema)
                else -> error("Unexpected API call: $name")
            }
        }

        val defaultEntries = InputMethodData.resolveInternal(fcitx, LangSwitchLongPressBehavior.Default) {
            listOf("luna_pinyin")
        }
        assertEquals(
            listOf("keyboard-us", "pinyin", "rime-schemas", "rime-schema:42"),
            defaultEntries.map { it.uniqueName }
        )
        assertTrue(defaultEntries.single { it.uniqueName == "rime-schemas" }.isGroupHeader)
        assertEquals("朙月拼音", defaultEntries.single { it.rimeSchemaActionId == 42 }.name)

        val builtInOnlyFcitx = api { name ->
            check(name == "enabledIme") { "BuiltInOnly must not query the Rime schema menu" }
            enabledWithRime
        }
        val builtInOnlyEntries = InputMethodData.resolveInternal(
            builtInOnlyFcitx,
            LangSwitchLongPressBehavior.BuiltInOnly
        ) { listOf("luna_pinyin") }
        assertEquals(enabled.map { it.uniqueName } + "rime", builtInOnlyEntries.map { it.uniqueName })
        assertFalse(builtInOnlyEntries.single { it.uniqueName == "rime" }.showRadioIndicator)
    }

    @Test
    fun defaultReadsEnabledSchemasFromRimeSelectorConfig() = runBlocking {
        val rime = InputMethodEntry("rime", "Rime", "", "", "", "zh", "rime", false)
        val schema = Action(42, false, false, false, "fcitx-rime-schema-luna_pinyin_simp", "", "朙月拼音・简化字", "", null)
        val selectorConfig = RawConfig(
            "cfg",
            arrayOf(RawConfig("Items", "1\tluna_pinyin_simp\t朙月拼音・简化字\n0\tluna_pinyin\t朙月拼音"))
        )
        val fcitx = api { name ->
            when (name) {
                "enabledIme", "availableIme" -> enabled + rime
                "getAddonSubConfig" -> selectorConfig
                "rimeSchemaActions" -> arrayOf(schema)
                else -> error("Unexpected API call: $name")
            }
        }

        val entries = InputMethodData.resolveInternal(fcitx, LangSwitchLongPressBehavior.Default)

        assertEquals(listOf(42), entries.mapNotNull { it.rimeSchemaActionId })
        assertEquals("朙月拼音・简化字", entries.single { it.rimeSchemaActionId == 42 }.name)
    }

    @Test
    fun onlyExplicitlyEnabledSchemaIdsAreShownEvenWhenLabelsMatch() = runBlocking {
        val rime = InputMethodEntry("rime", "Rime", "", "", "", "zh", "rime", false)
        val actions = arrayOf(
            Action(10, false, false, false, "fcitx-rime-schema-disabled", "", "同名方案", "", null),
            Action(20, false, false, false, "fcitx-rime-schema-selected", "", "同名方案", "", null),
            Action(30, false, false, false, "anonymous-action", "", "selected", "", null)
        )
        val fcitx = api { name ->
            when (name) {
                "enabledIme", "availableIme" -> enabled + rime
                "rimeSchemaActions" -> actions
                else -> error("Unexpected API call: $name")
            }
        }
        for (mode in listOf(
            LangSwitchLongPressBehavior.Default,
            LangSwitchLongPressBehavior.BuiltInAndRime,
            LangSwitchLongPressBehavior.RimeOnly
        )) {
            val entries = InputMethodData.resolveInternal(fcitx, mode) { listOf("selected") }
            assertEquals(listOf(20), entries.mapNotNull { it.rimeSchemaActionId })
            assertEquals(listOf("同名方案"), entries.filter { it.isGroupChild }.map { it.name })
            assertTrue(entries.single { it.uniqueName == "rime-schemas" }.isGroupHeader)
            assertTrue(entries.none { it.uniqueName == "rime" })
        }
    }

    @Test
    fun enabledButUnavailableSchemasDoNotCreateARimeHeading() = runBlocking {
        val rime = InputMethodEntry("rime", "Rime", "", "", "", "zh", "rime", false)
        val fcitx = api { name ->
            when (name) {
                "enabledIme", "availableIme" -> enabled + rime
                "rimeSchemaActions" -> emptyArray<Action>()
                else -> error("Unexpected API call: $name")
            }
        }
        val entries = InputMethodData.resolveInternal(fcitx, LangSwitchLongPressBehavior.BuiltInAndRime) {
            listOf("unavailable")
        }
        assertEquals(enabled.map { it.uniqueName }, entries.map { it.uniqueName })
    }

    private fun api(call: (String) -> Any): FcitxAPI = Proxy.newProxyInstance(
        FcitxAPI::class.java.classLoader,
        arrayOf(FcitxAPI::class.java)
    ) { _, method, _ -> call(method.name) } as FcitxAPI
}
