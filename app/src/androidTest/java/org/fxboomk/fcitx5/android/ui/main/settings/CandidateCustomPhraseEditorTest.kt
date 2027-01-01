/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings

import android.app.AlertDialog
import android.content.Intent
import android.os.SystemClock
import android.widget.CheckBox
import android.widget.EditText
import androidx.core.view.allViews
import androidx.fragment.app.DialogFragment
import androidx.navigation.fragment.NavHostFragment
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.CapabilityFlag
import org.fxboomk.fcitx5.android.core.CapabilityFlags
import org.fxboomk.fcitx5.android.core.KeyStates
import org.fxboomk.fcitx5.android.core.reloadPinyinCustomPhrase
import org.fxboomk.fcitx5.android.daemon.FcitxConnection
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.data.pinyin.CustomPhraseManager
import org.fxboomk.fcitx5.android.data.pinyin.customphrase.PinyinCustomPhrase
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CandidateCustomPhraseEditorTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun candidateEditorPrefillsRealTextAndCancelKeepsAllSavedPhrases() = withStorage {
        withEditor("真实词组") { _, dialog ->
            val before = CustomPhraseManager.load().orEmpty().toList()
            instrumentation.runOnMainSync {
                val fields = fields(dialog)
                assertEquals("", fields[0].text.toString())
                assertEquals("1", fields[1].text.toString())
                assertEquals("真实词组", fields[2].text.toString())
                assertTrue(fields.all { it.isEnabled && it.onCheckIsTextEditor() })
                fields[0].setText("orca")
                fields[1].setText("3")
                fields[2].setText("编辑后的词组")
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            }
            assertEquals(before, CustomPhraseManager.load().orEmpty().toList())
        }
    }

    @Test
    fun candidateEditorUsesExistingValidationAndSavesAnAdditionalPhrase() = withStorage { connection ->
        val before = CustomPhraseManager.load().orEmpty().toList()
        val retained = PinyinCustomPhrase("orcacandidate", 3, "保留的原有词组")
        assertTrue(runBlocking { CustomPhraseManager.save((before + retained).toTypedArray()).await() })
        withEditor("真实词组") { fragment, dialog ->
            instrumentation.runOnMainSync {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                assertTrue(dialog.isShowing)
                assertNotNull(fields(dialog)[0].error)
                fields(dialog)[0].setText("orcacandidate")
                fields(dialog)[1].setText("0")
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                assertTrue(dialog.isShowing)
                assertNotNull(fields(dialog)[1].error)
                fields(dialog)[1].setText("3")
                fields(dialog)[2].setText("编辑后的词组")
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            }
            runBlocking { CustomPhraseManager.awaitPendingSave() }
            val expected = PinyinCustomPhrase("orcacandidate", 3, "编辑后的词组")
            val saved = CustomPhraseManager.load().orEmpty().toList()
            assertTrue(expected in saved)
            assertTrue(retained in saved)
            assertTrue(saved.containsAll(before))
            instrumentation.runOnMainSync {
                @Suppress("UNCHECKED_CAST")
                val ui = PinyinCustomPhraseFragment::class.java.getDeclaredField("ui")
                    .apply { isAccessible = true }.get(fragment) as org.fxboomk.fcitx5.android.ui.common.BaseDynamicListUi<PinyinCustomPhrase>
                assertTrue(expected in ui.entries)
            }
            // The UI save owns the reload. Do not reload manually before this check.
            CustomPhraseEngineProbe(instrumentation, connection).run(fragment.requireActivity()) {
                activate(CONTEXT_UID, CLIENT)
                setCapFlags(CapabilityFlags(CapabilityFlag.Preedit, CapabilityFlag.Sensitive))
                focus()
                activateIme("pinyin")
                assertEquals("pinyin", currentIme().uniqueName)
                reset()
                for (key in "orcacandidate") {
                    sendKey(key, states = KeyStates.Virtual.states)
                    sendKey(key, states = KeyStates.Virtual.states, up = true)
                }
                var candidates = getCandidates(0, 256).map { it.text }
                val deadline = SystemClock.uptimeMillis() + 5_000
                while (SystemClock.uptimeMillis() < deadline && "编辑后的词组" !in candidates) {
                    delay(10)
                    candidates = getCandidates(0, 256).map { it.text }
                }
                val state = "ime=${currentIme().uniqueName}; clientPreedit=[$clientPreeditCached]; " +
                    "panelPreedit=[${inputPanelCached.preedit}]; candidates=$candidates"
                assertTrue("The saved phrase is unavailable to the live engine: $state",
                    "编辑后的词组" in candidates)
                assertTrue("Saving the additional phrase hid the existing phrase: $state",
                    retained.value in candidates)
            }
        }
    }

    @Test
    fun candidateEditorSavesAutomaticOrderAndPreservesItWhenDisabled() = withStorage {
        val expected = PinyinCustomPhrase("http", 1, "超文本传输协议", autoFollow = true)
        withEditor(expected.value) { _, dialog ->
            instrumentation.runOnMainSync {
                val fields = fields(dialog)
                fields[0].setText(expected.key)
                fields[1].setText("0")
                requireNotNull(dialog.findViewById<CheckBox>(R.id.pinyin_custom_phrase_auto_follow)).performClick()
                assertFalse(fields[1].isEnabled)
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            }
            runBlocking { CustomPhraseManager.awaitPendingSave() }
            assertTrue(expected in CustomPhraseManager.load().orEmpty())
            val disabled = expected.copyEnabled(false)
            runBlocking { assertTrue(CustomPhraseManager.save(arrayOf(disabled)).await()) }
            assertEquals(disabled, CustomPhraseManager.load()!!.single())
            val storage = context.createDeviceProtectedStorageContext()
            val file = File(storage.getExternalFilesDir(null) ?: storage.filesDir, "data/pinyin/customphrase")
            assertEquals("http,-auto=超文本传输协议", file.readLines().single())
        }
    }

    @Test
    fun candidateEditorRestoresUnsavedDraftAfterFragmentRecreation() = withStorage {
        withEditor("真实词组") { fragment, dialog ->
            lateinit var recreated: PinyinCustomPhraseFragment
            instrumentation.runOnMainSync {
                fields(dialog)[0].setText("draft")
                fields(dialog)[1].setText("4")
                fields(dialog)[2].setText("尚未保存的词组")
                val manager = fragment.parentFragmentManager
                val state = manager.saveFragmentInstanceState(fragment)
                val container = fragment.id
                manager.beginTransaction().remove(fragment).commitNow()
                recreated = PinyinCustomPhraseFragment().apply {
                    arguments = fragment.arguments
                    setInitialSavedState(state)
                }
                manager.beginTransaction().add(container, recreated).setPrimaryNavigationFragment(recreated).commitNow()
            }
            var restored: AlertDialog? = null
            await("Draft editor did not restore") {
                instrumentation.runOnMainSync {
                    restored = recreated.childFragmentManager.fragments.filterIsInstance<DialogFragment>()
                        .firstOrNull()?.dialog as? AlertDialog
                }
                restored?.isShowing == true
            }
            instrumentation.runOnMainSync {
                val fields = fields(requireNotNull(restored))
                assertEquals(listOf("draft", "4", "尚未保存的词组"), fields.map { it.text.toString() })
                requireNotNull(restored).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            }
            runBlocking { CustomPhraseManager.awaitPendingSave() }
            assertTrue(PinyinCustomPhrase("draft", 4, "尚未保存的词组") in CustomPhraseManager.load().orEmpty())
        }
    }

    private fun withStorage(block: (FcitxConnection) -> Unit) {
        val connection = FcitxDaemon.connect(CLIENT)
        runBlocking {
            connection.runOnReady { Unit }
            CustomPhraseManager.awaitPendingSave()
        }
        val storage = context.createDeviceProtectedStorageContext()
        val root = storage.getExternalFilesDir(null) ?: storage.filesDir
        val snapshots = listOf("data/pinyin/customphrase", "config/profile",
            "config/conf/pinyin.conf", "config/conf/pinyin/pinyin.conf").associate { path ->
            val file = File(root, path)
            file to file.takeIf { it.isFile }?.readBytes()
        }
        val originalItems = CustomPhraseManager.load().orEmpty().toList()
        val (enabled, active) = connection.runImmediately {
            enabledIme().map { it.uniqueName } to currentIme().uniqueName
        }
        try {
            connection.runImmediately {
                setEnabledIme((listOf("keyboard-us") + enabled + "pinyin").distinct().toTypedArray())
            }
            block(connection)
        } finally {
            try {
                runBlocking { CustomPhraseManager.awaitPendingSave() }
                try {
                    assertTrue(runBlocking { CustomPhraseManager.save(originalItems.toTypedArray()).await() })
                } finally {
                    try {
                        connection.runImmediately {
                            activate(CONTEXT_UID, CLIENT)
                            reset()
                            setEnabledIme(enabled.toTypedArray())
                            if (active in enabled) activateIme(active)
                            focus(false)
                            deactivate(CONTEXT_UID)
                            // Drain settings onStop saves before restoring exact file bytes.
                            saveNonRimeState()
                        }
                    } finally {
                        snapshots.forEach { (file, original) ->
                            if (original == null) {
                                if (file.exists()) assertTrue(file.delete())
                            } else file.writeBytes(original)
                        }
                        connection.runImmediately {
                            reloadConfig()
                            reloadPinyinCustomPhrase()
                        }
                    }
                }
            } finally {
                FcitxDaemon.disconnect(CLIENT)
            }
        }
    }

    private fun withEditor(text: String, block: (PinyinCustomPhraseFragment, AlertDialog) -> Unit) {
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_RUN
            putExtra(MainActivity.EXTRA_SETTINGS_ROUTE, SettingsRoute.AddPinyinCustomPhrase(text))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }) as MainActivity
        try {
            var fragment: PinyinCustomPhraseFragment? = null
            var dialog: AlertDialog? = null
            await("Candidate custom phrase editor did not open") {
                instrumentation.runOnMainSync {
                    val host = activity.supportFragmentManager.fragments.filterIsInstance<NavHostFragment>().first()
                    fragment = host.childFragmentManager.primaryNavigationFragment as? PinyinCustomPhraseFragment
                    dialog = fragment?.childFragmentManager?.fragments?.filterIsInstance<DialogFragment>()
                        ?.firstOrNull()?.dialog as? AlertDialog
                }
                dialog?.isShowing == true
            }
            block(requireNotNull(fragment), requireNotNull(dialog))
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    private fun fields(dialog: AlertDialog) = dialog.window!!.decorView.allViews.filterIsInstance<EditText>().toList()

    private fun await(message: String, condition: () -> Boolean) {
        val until = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < until) {
            if (condition()) return
            instrumentation.waitForIdleSync()
            SystemClock.sleep(20)
        }
        assertTrue(message, condition())
    }

    private companion object {
        const val CLIENT = "candidate-custom-phrase-editor"
        const val CONTEXT_UID = -310201
    }
}
