/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.dialog

import android.content.Intent
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.input.FcitxInputMethodService
import org.fxboomk.fcitx5.android.input.editing.GestureEditingTestActivity
import org.fxboomk.fcitx5.android.input.keyboard.LangSwitchLongPressBehavior
import org.fxboomk.fcitx5.android.ui.main.settings.behavior.manager.RimeSchemaResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class LanguageInputMethodPickerTest {
    @Test
    fun defaultPickerShowsSchemasCheckedByTheLiveRimeSelector() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val name = "LanguageInputMethodPickerTest-live-selector"
        val connection = FcitxDaemon.connect(name)
        var activity: GestureEditingTestActivity? = null
        try {
            val host = instrumentation.startActivitySync(
                Intent(context, GestureEditingTestActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ) as GestureEditingTestActivity
            activity = host
            lateinit var editor: EditText
            instrumentation.runOnMainSync {
                editor = EditText(host).apply {
                    id = View.generateViewId()
                    inputType = InputType.TYPE_CLASS_TEXT
                    imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                }
                host.setContentView(editor)
                editor.requestFocus()
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                host.getSystemService(InputMethodManager::class.java)
                    ?.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
            }
            withTimeout(15_000) {
                while (true) {
                    instrumentation.waitForIdleSync()
                    val service = runningInputMethodService()
                    if (service?.isInputViewShown == true &&
                        service.currentInputEditorInfo?.fieldId == editor.id
                    ) break
                    delay(50)
                }
            }
            connection.runOnReady {
                val rime = availableIme().firstOrNull { it.addon == "rime" }
                assumeTrue("Requires the Rime plugin", rime != null)
                val raw = getAddonSubConfig("rime", "schema-selector")
                val config = raw.findByName("cfg") ?: raw
                val enabledIds = RimeSchemaResolver.parseSelectorItems(
                    config.findByName("Items")?.value.orEmpty()
                )
                assertTrue("Expected at least one schema checked in the phone's Rime selector", enabledIds.isNotEmpty())

                val actions = rimeSchemaActions()
                assertTrue("Expected live Rime schema actions for the focused editor", actions.isNotEmpty())
                val expectedActionIds = actions
                    .filter { it.name in enabledIds.map { id -> "fcitx-rime-schema-$id" }.toSet() }
                    .map { it.id }
                val expectedNames = actions
                    .filter { it.name in enabledIds.map { id -> "fcitx-rime-schema-$id" }.toSet() }
                    .map { it.shortText }
                val entries = InputMethodData.resolveInternal(this, LangSwitchLongPressBehavior.Default)
                assertEquals(
                    "Selector IDs=$enabledIds, actions=${actions.map { it.name to it.shortText }}",
                    expectedActionIds,
                    entries.mapNotNull { it.rimeSchemaActionId }
                )
                assertTrue("Enabled schemas must render under a Rime heading: $entries", entries.any { it.uniqueName == "rime-schemas" })
                assertEquals(expectedNames, entries.filter { it.rimeSchemaActionId != null }.map { it.name })
            }
        } finally {
            instrumentation.runOnMainSync { activity?.finish() }
            FcitxDaemon.disconnect(name)
        }
    }

    @Test
    fun daemonConnectionForwardsBothRimeMethods() = runBlocking {
        val name = "LanguageInputMethodPickerTest-forwarding"
        val connection = FcitxDaemon.connect(name)
        try {
            connection.runOnReady {
                rimeSchemaActions()
                assertFalse(activateRimeSchemaAction(-1))
            }
        } finally {
            FcitxDaemon.disconnect(name)
        }
    }

    @Test
    fun missingPluginKeepsMixedPickerUsable() = runBlocking {
        val name = "LanguageInputMethodPickerTest-missing-plugin"
        val connection = FcitxDaemon.connect(name)
        try {
            connection.runOnReady {
                assumeTrue("Requires an app installation without the Rime plugin",
                    availableIme().none { it.addon == "rime" })
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                val entries = InputMethodData.resolve(this, context, LangSwitchLongPressBehavior.BuiltInAndRime)
                val selectable = entries.filterNot { it.isGroupHeader }
                assertEquals(enabledIme().map { it.uniqueName }.toSet(), selectable.map { it.uniqueName }.toSet())
                assertEquals(enabledIme().size, selectable.size)
                assertTrue(entries.isNotEmpty())
                assertTrue(entries.none { it.ime || it.rimeSchemaActionId != null })
                assertTrue(InputMethodData.resolve(this, context, LangSwitchLongPressBehavior.RimeOnly).isEmpty())
            }
        } finally {
            FcitxDaemon.disconnect(name)
        }
    }

    private fun runningInputMethodService(): FcitxInputMethodService? {
        val type = Class.forName("android.app.ActivityThread")
        val thread = type.getDeclaredMethod("currentActivityThread").invoke(null)
        val services = type.getDeclaredField("mServices").apply { isAccessible = true }
            .get(thread) as Map<*, *>
        return services.values.filterIsInstance<FcitxInputMethodService>().firstOrNull()
    }
}
