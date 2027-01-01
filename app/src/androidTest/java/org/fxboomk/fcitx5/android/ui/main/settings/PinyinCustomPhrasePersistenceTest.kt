/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.allViews
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.CapabilityFlags
import org.fxboomk.fcitx5.android.core.CapabilityFlag
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.core.KeyStates
import org.fxboomk.fcitx5.android.core.reloadPinyinCustomPhrase
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.data.pinyin.CustomPhraseManager
import org.fxboomk.fcitx5.android.data.pinyin.customphrase.PinyinCustomPhrase
import org.fxboomk.fcitx5.android.ui.common.BaseDynamicListUi
import org.fxboomk.fcitx5.android.ui.common.DynamicListAdapter
import org.fxboomk.fcitx5.android.ui.common.OnItemChangedListener
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Uses the real list adapter, Fragment transactions, JNI storage and live engine. */
class PinyinCustomPhrasePersistenceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val phrase = PinyinCustomPhrase("HTTP", 1, "超文本传输协议")
    private val retained = PinyinCustomPhrase("zzyy", -1, "保留的禁用自造词")
    private val prefixControl = PinyinCustomPhrase("HTTZ", 1, "保留同前缀词组")

    @Test
    fun deleteWhilePageStaysOpenPersistsAndReloadsUppercasePrefix() = withStorage { activity ->
        runBlocking { assertTrue(CustomPhraseManager.save(arrayOf(phrase, prefixControl, retained)).await()) }
        val connection = FcitxDaemon.connect(CLIENT)
        val probe = CustomPhraseEngineProbe(instrumentation, connection)
        probe.run(activity) {
            for (code in listOf("H", "HtT", "HTT", "HtTp", "HTTPs", "http")) {
                val initial = awaitCandidates(code)
                assertTrue("Unexpected partial or case-insensitive match for $code",
                    initial.none { it.text == phrase.value || it.text == prefixControl.value })
            }
            assertEquals(phrase.value, awaitCandidates("HTTP").first().text)
            assertEquals(prefixControl.value, awaitCandidates("HTTZ").first().text)
            reset()
        }
        val fragment = attach(activity)
        instrumentation.runOnMainSync {
            val list = list(fragment)
            list.removeItem(list.entries.indexOf(phrase))
            assertTrue(fragment.isResumed)
            assertEquals(setOf(prefixControl, retained), CustomPhraseManager.load()!!.toSet())
        }
        runBlocking { CustomPhraseManager.awaitPendingSave() }
        assertFalse("Deletion was not persisted and reloaded", CustomPhraseManager.hasPendingChanges())
        probe.run(activity) {
            // No manual reload here: exercise the Fragment's reload.
            for (code in listOf("H", "HtT", "HTTP", "h", "HTTZ")) {
                val words = awaitCandidates(code)
                assertTrue("No candidates for $code", words.isNotEmpty())
                assertTrue(words.none { it.text == phrase.value })
                assertEquals("Incorrect match for the retained phrase at $code", code == "HTTZ",
                    words.any { it.text == prefixControl.value })
            }
        }
    }

    @Test
    fun customPhraseCodesPreserveCaseAcrossEveryKey() = withStorage { activity ->
        val mixed = PinyinCustomPhrase("HtTp", 1, "混合大小写协议")
        val lower = PinyinCustomPhrase("http", 1, "小写协议")
        val entries = listOf(phrase, mixed, lower)
        runBlocking { assertTrue(CustomPhraseManager.save(entries.toTypedArray()).await()) }
        CustomPhraseEngineProbe(instrumentation, FcitxDaemon.connect(CLIENT)).run(activity) {
            for (code in listOf("HTTP", "HtTp", "http", "Http", "HtTP", "htt", "HtTps")) {
                val words = awaitCandidates(code).map { it.text }
                assertEquals("Wrong custom phrases for $code",
                    entries.filter { it.key == code }.map { it.value },
                    words.filter { word -> entries.any { it.value == word } })
            }
        }
    }

    @Test
    fun rapidEditsAndImmediateDestroyKeepTheFinalSnapshot() = withStorage { activity ->
        runBlocking { assertTrue(CustomPhraseManager.save(arrayOf(retained)).await()) }
        val fragment = attach(activity)
        instrumentation.runOnMainSync {
            val list = list(fragment)
            list.addItem(item = phrase)
            assertTrue(CustomPhraseManager.load()!!.contains(phrase))
            val edited = phrase.copy(value = "修改后的协议")
            list.updateItem(list.entries.indexOf(phrase), edited)
            assertTrue(CustomPhraseManager.load()!!.contains(edited))
            list.removeItem(list.entries.indexOf(edited))
            list.addItem(item = edited)
            list.removeItem(list.entries.indexOf(edited))
            // onStop and onDestroy run in this main-thread turn, before a launch could resume.
            activity.supportFragmentManager.beginTransaction().remove(fragment).commitNow()
            assertEquals(listOf(retained), CustomPhraseManager.load()!!.toList())
        }
    }

    @Test
    fun undoAndBatchDeletionSaveWithoutLeavingThePage() = withStorage { activity ->
        runBlocking { assertTrue(CustomPhraseManager.save(arrayOf(phrase, retained)).await()) }
        val fragment = attach(activity)
        lateinit var removedMessage: String
        var restoredSingles = 0
        var restoredBatches = 0
        instrumentation.runOnMainSync {
            val adapter = list(fragment)
            adapter.addOnItemChangedListener(object : OnItemChangedListener<PinyinCustomPhrase> {
                override fun onItemAdded(idx: Int, item: PinyinCustomPhrase) {
                    restoredSingles++
                }

                override fun onItemAddedBatch(indexed: List<Pair<Int, PinyinCustomPhrase>>) {
                    restoredBatches++
                }
            })
            removedMessage = activity.getString(R.string.removed_x, adapter.showEntry(phrase))
            adapter.removeItem(adapter.entries.indexOf(phrase))
            assertEquals(listOf(retained), list(fragment).entries)
        }
        assertPersisted(listOf(retained))
        clickUndo(activity, removedMessage)
        assertEquals("Single undo must keep its own callback", 1, restoredSingles)
        instrumentation.runOnMainSync { assertEquals(listOf(phrase, retained), list(fragment).entries) }
        assertPersisted(listOf(phrase, retained))
        instrumentation.runOnMainSync { list(fragment).enterMultiSelect(activity.onBackPressedDispatcher) }
        awaitUi("Multiselect rows were not ready after undo") {
            val adapter = list(fragment)
            val recycler = fragment.requireView().allViews.filterIsInstance<RecyclerView>().single()
            !recycler.isComputingLayout && !recycler.hasPendingAdapterUpdates() &&
                recycler.itemAnimator?.isRunning != true &&
                adapter.entries.indices.all { i ->
                    @Suppress("UNCHECKED_CAST")
                    val holder = recycler.findViewHolderForAdapterPosition(i)
                        as? DynamicListAdapter<PinyinCustomPhrase>.ViewHolder
                    holder != null && holder.bindingAdapter === adapter && holder.bindingAdapterPosition == i &&
                        holder.itemView.isAttachedToWindow && holder.itemView.isShown &&
                        holder.nameText.text.toString() == adapter.showEntry(adapter.entries[i]) &&
                        holder.multiselectCheckBox.visibility == View.VISIBLE &&
                        holder.multiselectCheckBox.isEnabled
                }
        }
        instrumentation.runOnMainSync {
            val recycler = fragment.requireView().allViews.filterIsInstance<RecyclerView>().single()
            for (i in list(fragment).entries.indices) {
                @Suppress("UNCHECKED_CAST")
                val holder = recycler.findViewHolderForAdapterPosition(i)
                    as DynamicListAdapter<PinyinCustomPhrase>.ViewHolder
                assertSame(list(fragment), holder.bindingAdapter)
                assertEquals(list(fragment).showEntry(list(fragment).entries[i]), holder.nameText.text.toString())
                assertTrue("Row $i checkbox was disabled", holder.multiselectCheckBox.isEnabled)
                assertFalse("Row $i unexpectedly preselected", holder.multiselectCheckBox.isChecked)
                holder.multiselectCheckBox.performClick()
                check(holder.multiselectCheckBox.isChecked) { "Row $i was not selected" }
            }
            assertEquals(listOf(phrase, retained), list(fragment).entries)
            list(fragment).deleteSelected()
            list(fragment).exitMultiSelect()
            check(list(fragment).entries.isEmpty()) { "Batch delete left list entries" }
            check(CustomPhraseManager.load()!!.isEmpty()) { "Batch delete snapshot was not empty" }
            check(fragment.isResumed) { "Fragment stopped during batch delete" }
        }
        assertPersisted(emptyList())
        clickUndo(activity, activity.getString(R.string.removed_n_items, 2))
        assertEquals("Undo should restore the selection through one batch callback", 1, restoredBatches)
        assertEquals("Batch undo must not send more single callbacks", 1, restoredSingles)
        instrumentation.runOnMainSync { assertEquals(listOf(phrase, retained), list(fragment).entries) }
        assertEquals(setOf(phrase, retained), CustomPhraseManager.load()!!.toSet())
        assertPersisted(listOf(phrase, retained))
    }

    @Test
    fun batchRestoreThenEditAndLeavePersistsOnlyTheLatestState() = withStorage { activity ->
        runBlocking { assertTrue(CustomPhraseManager.save(arrayOf(retained)).await()) }
        val fragment = attach(activity)
        val edited = phrase.copy(value = "撤销后立即编辑")
        instrumentation.runOnMainSync {
            val adapter = list(fragment)
            adapter.addItemsBatch(listOf(1 to prefixControl, 0 to phrase))
            assertEquals(listOf(phrase, prefixControl, retained), adapter.entries)
            adapter.updateItem(0, edited)
            activity.supportFragmentManager.beginTransaction().remove(fragment).commitNow()
        }
        assertPersisted(listOf(edited, prefixControl, retained))
        CustomPhraseEngineProbe(instrumentation, FcitxDaemon.connect(CLIENT)).run(activity) {
            assertEquals(edited.value, awaitCandidates("HTTP").first().text)
            assertEquals(prefixControl.value, awaitCandidates("HTTZ").first().text)
        }
    }

    @Test
    fun restoringManyInterleavedRowsQueuesOneSaveAndKeepsOrder() = withStorage { activity ->
        val all = List(1024) { phrase.copy(order = it + 1, value = "词组$it") }
        val kept = all.filterIndexed { index, _ -> index % 2 != 0 }
        val removed = all.indices.reversed().filter { it % 2 == 0 }.map { it to all[it] }
        runBlocking { assertTrue(CustomPhraseManager.save(kept.toTypedArray()).await()) }
        val fragment = attach(activity)
        instrumentation.runOnMainSync {
            val revision = fragment.javaClass.getDeclaredField("saveRevision").apply { isAccessible = true }
            val before = revision.getLong(fragment)
            val adapter = list(fragment)
            assertEquals(kept, adapter.entries)
            adapter.addItemsBatch(removed)
            assertEquals(before + 1, revision.getLong(fragment))
            assertEquals(all, adapter.entries)
            assertEquals(all, CustomPhraseManager.load()!!.toList())
        }
        assertPersisted(all)
    }

    private fun clickUndo(activity: MainActivity, expectedMessage: String) {
        var clickedAction: View? = null
        awaitUi("Undo action was not ready for $expectedMessage") {
            val action = activity.findViewById<View>(com.google.android.material.R.id.snackbar_action)
            val message = activity.findViewById<TextView>(com.google.android.material.R.id.snackbar_text)
            if (message?.text?.toString() == expectedMessage && action?.isShown == true &&
                action.isAttachedToWindow && action.isEnabled && action.isClickable) {
                action.performClick()
                clickedAction = action
                true
            } else false
        }
        awaitUi("Undo snackbar did not finish dismissing") { clickedAction?.isAttachedToWindow == false }
    }

    private fun awaitUi(message: String, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        var ready = false
        while (!ready && System.nanoTime() < deadline) {
            instrumentation.runOnMainSync { ready = predicate() }
            if (!ready) Thread.sleep(10)
        }
        assertTrue(message, ready)
    }

    private fun assertPersisted(expected: List<PinyinCustomPhrase>) {
        runBlocking { CustomPhraseManager.awaitPendingSave() }
        assertFalse("Snapshot did not reach disk and engine", CustomPhraseManager.hasPendingChanges())
        assertEquals(expected, CustomPhraseManager.load()!!.toList())
        val context = instrumentation.targetContext.createDeviceProtectedStorageContext()
        val file = File(context.getExternalFilesDir(null) ?: context.filesDir, "data/pinyin/customphrase")
        assertEquals(expected.map { "${it.key},${it.order}=${it.value}" }.toSet(), file.readLines().toSet())
    }

    @Test
    fun recreatedViewLoadsTheLastSavedListInsteadOfTheConstructorSnapshot() = withStorage { activity ->
        runBlocking { assertTrue(CustomPhraseManager.save(arrayOf(retained)).await()) }
        val fragment = attach(activity)
        instrumentation.runOnMainSync {
            list(fragment).addItem(item = phrase)
            activity.supportFragmentManager.beginTransaction().detach(fragment).commitNow()
            activity.supportFragmentManager.beginTransaction().attach(fragment).commitNow()
        }
        awaitList(fragment)
        instrumentation.runOnMainSync {
            assertTrue(list(fragment).entries.contains(phrase))
            list(fragment).removeItem(list(fragment).entries.indexOf(phrase))
            activity.supportFragmentManager.beginTransaction().detach(fragment).commitNow()
            activity.supportFragmentManager.beginTransaction().attach(fragment).commitNow()
        }
        awaitList(fragment)
        instrumentation.runOnMainSync {
            assertEquals(listOf(retained), list(fragment).entries)
            activity.supportFragmentManager.beginTransaction().remove(fragment).commitNow()
            assertEquals(listOf(retained), CustomPhraseManager.load()!!.toList())
        }
    }

    @Test
    fun autoFollowHintStaysAboveTheEmptyAndImportedList() = withStorage { activity ->
        runBlocking { assertTrue(CustomPhraseManager.save(emptyArray()).await()) }
        val fragment = attach(activity)

        fun checkHint(expected: List<PinyinCustomPhrase>) {
            awaitUi("Auto-follow hint and list were not laid out for $expected") {
                val root = fragment.requireView()
                val hint = root.allViews.filterIsInstance<TextView>().singleOrNull {
                    it.text.toString() == fragment.getString(R.string.custom_phrase_auto_follow_hint)
                } ?: return@awaitUi false
                val recycler = root.allViews.filterIsInstance<RecyclerView>().single()
                if (!hint.isShown || hint.lineCount == 0 || !recycler.isShown || recycler.height == 0 ||
                    (expected.isNotEmpty() && recycler.findViewHolderForAdapterPosition(0) == null)) {
                    return@awaitUi false
                }
                assertEquals(expected, list(fragment).entries)
                assertEquals(2, hint.maxLines)
                assertTrue(hint.lineCount in 1..2)
                val position = IntArray(2)
                hint.getLocationInWindow(position)
                val hintBottom = position[1] + hint.height
                recycler.getLocationInWindow(position)
                assertTrue("Hint overlaps the list", hintBottom <= position[1])
                true
            }
        }
        checkHint(emptyList())
        val file = File.createTempFile("customphrase", ".txt", activity.cacheDir)
        try {
            file.writeText("HTTP,auto=跟随原码")
            lateinit var job: Job
            instrumentation.runOnMainSync { job = fragment.importFile(Uri.fromFile(file)) }
            runBlocking { job.join() }
            assertFalse(job.isCancelled)
            checkHint(listOf(PinyinCustomPhrase("HTTP", 1, "跟随原码", autoFollow = true)))
        } finally {
            file.delete()
        }
    }

    @Test
    fun fileImportIsAtomicPreservesDisabledEntriesAndReloadsEngine() = withStorage { activity ->
        runBlocking { assertTrue(CustomPhraseManager.save(arrayOf(retained)).await()) }
        val fragment = attach(activity)
        val file = File.createTempFile("customphrase", ".txt", activity.cacheDir)
        val uri = Uri.fromFile(file)
        fun runAndWait(action: (Uri) -> Job) {
            lateinit var job: Job
            instrumentation.runOnMainSync { job = action(uri) }
            runBlocking { job.join() }
            assertFalse(job.isCancelled)
            instrumentation.waitForIdleSync()
        }
        try {
            file.writeText("HTTP,1=超文本传输协议\nbroken line")
            runAndWait(fragment::importFile)
            assertPersisted(listOf(retained))
            instrumentation.runOnMainSync { assertEquals(listOf(retained), list(fragment).entries) }

            file.writeText("zzyy,1=保留的禁用自造词\nHTTP,1=超文本传输协议\n" +
                "HTTP,2=超文本传输协议\nHTTZ,1=保留同前缀词组")
            runAndWait(fragment::importFile)
            val merged = listOf(retained, phrase, prefixControl)
            runAndWait(fragment::exportFile)
            assertEquals(merged.map { "${it.key},${it.order}=${it.value}" }, file.readLines())
            runAndWait(fragment::importFile)
            instrumentation.runOnMainSync { assertEquals(merged, list(fragment).entries) }
            assertPersisted(listOf(phrase, prefixControl, retained))
            CustomPhraseEngineProbe(instrumentation, FcitxDaemon.connect(CLIENT)).run(activity) {
                assertEquals(phrase.value, awaitCandidates("HTTP").first().text)
                assertEquals(prefixControl.value, awaitCandidates("HTTZ").first().text)
                assertTrue(awaitCandidates("zzyy").none { it.text == retained.value })
            }

            val automatic = PinyinCustomPhrase("HTTP", 1, "跟随原码", autoFollow = true)
            val disabled = automatic.copy(value = "停用跟随").copyEnabled(false)
            val extra = listOf("HTTP,auto=跟随原码", "HTTP,-auto=停用跟随")
            file.writeText(extra.joinToString("\n"))
            runAndWait(fragment::importFile)
            runAndWait(fragment::exportFile)
            assertEquals(extra, file.readLines().takeLast(2))
            runAndWait(fragment::importFile)
            instrumentation.runOnMainSync {
                assertEquals(merged + automatic + disabled, list(fragment).entries)
                assertTrue(list(fragment).showEntry(automatic).contains(activity.getString(R.string.custom_phrase_auto_follow)))
            }
            assertEquals(listOf(phrase, automatic, disabled, prefixControl, retained),
                CustomPhraseManager.load()!!.toList())
            CustomPhraseEngineProbe(instrumentation, FcitxDaemon.connect(CLIENT)).run(activity) {
                val words = awaitCandidates("HTTP").map { it.text }
                assertEquals(listOf(phrase.value, "HTTP", automatic.value), words.take(3))
                assertFalse(disabled.value in words)
            }
        } finally {
            file.delete()
        }
    }

    private fun attach(activity: MainActivity): PinyinCustomPhraseFragment {
        val fragment = PinyinCustomPhraseFragment()
        instrumentation.runOnMainSync {
            val container = FrameLayout(activity).apply { id = View.generateViewId() }
            activity.addContentView(container, FrameLayout.LayoutParams(-1, -1))
            activity.supportFragmentManager.beginTransaction().add(container.id, fragment).commitNow()
        }
        awaitList(fragment)
        return fragment
    }

    private fun awaitList(fragment: PinyinCustomPhraseFragment) = awaitUi("Phrase list did not load") {
        fragment.requireView().allViews.filterIsInstance<RecyclerView>().any { it.adapter != null }
    }

    private suspend fun FcitxAPI.typeCode(code: String) {
        activate(CONTEXT_UID, CLIENT)
        setCapFlags(CapabilityFlags(CapabilityFlag.Preedit, CapabilityFlag.Sensitive))
        focus(true)
        activateIme("pinyin")
        assertEquals("pinyin", currentIme().uniqueName)
        reset()
        for (letter in code) {
            sendKey(letter, states = KeyStates.Virtual.states)
            sendKey(letter, states = KeyStates.Virtual.states, up = true)
        }
    }

    private suspend fun FcitxAPI.awaitCandidates(code: String): Array<org.fxboomk.fcitx5.android.core.CandidateWord> {
        typeCode(code)
        val deadline = SystemClock.uptimeMillis() + 5_000
        var words = getCandidates(0, 256)
        while (words.isEmpty() && SystemClock.uptimeMillis() < deadline) {
            delay(10)
            words = getCandidates(0, 256)
        }
        assertEquals("Candidate observation switched input methods for $code", "pinyin", currentIme().uniqueName)
        assertTrue("No candidates after one input of $code; clientPreedit=[$clientPreeditCached], " +
            "panelPreedit=[${inputPanelCached.preedit}]", words.isNotEmpty())
        return words
    }

    @Suppress("UNCHECKED_CAST")
    private fun list(fragment: PinyinCustomPhraseFragment) = fragment.requireView().allViews
        .filterIsInstance<RecyclerView>().single().adapter as BaseDynamicListUi<PinyinCustomPhrase>

    private fun withStorage(block: (MainActivity) -> Unit) {
        val connection = FcitxDaemon.connect(CLIENT)
        runBlocking {
            connection.runOnReady { Unit }
            CustomPhraseManager.awaitPendingSave()
        }
        val context = instrumentation.targetContext.createDeviceProtectedStorageContext()
        val storageRoot = context.getExternalFilesDir(null) ?: context.filesDir
        val root = File(storageRoot, "data/pinyin")
        val file = File(root, "customphrase")
        val original = file.takeIf { it.isFile }?.readBytes()
        val originalItems: List<PinyinCustomPhrase> = CustomPhraseManager.load()?.toList().orEmpty()
        val configSnapshots = listOf("config/profile", "config/conf/pinyin.conf",
            "config/conf/pinyin/pinyin.conf").associate { path ->
            val configFile = File(storageRoot, path)
            configFile to configFile.takeIf { it.isFile }?.readBytes()
        }
        val (enabled, active) = runBlocking {
            connection.runOnReady {
                val original = enabledIme().map { it.uniqueName }
                val current = currentIme().uniqueName
                setEnabledIme((original + listOf("keyboard-us", "pinyin")).distinct().toTypedArray())
                original to current
            }
        }
        val pins = listOf("candidate-pins", "compact-pins").associateWith { name ->
            File(root, name).takeIf { it.isFile }?.readBytes()
        }
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            instrumentation.waitForIdleSync()
            block(activity)
            runBlocking { CustomPhraseManager.awaitPendingSave() }
            assertFalse("Latest snapshot did not reach disk and engine", CustomPhraseManager.hasPendingChanges())
            val savedFile = file.readText()
            CustomPhraseManager.load().orEmpty().forEach { item ->
                assertTrue("Missing saved key ${item.key}", savedFile.contains("${item.key},"))
            }
            pins.forEach { (name, bytes) ->
                assertArrayEquals(name, bytes, File(root, name).takeIf { it.isFile }?.readBytes())
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
            runBlocking { CustomPhraseManager.awaitPendingSave() }
            try {
                // Restore the manager's pending view before restoring the original serialization.
                runBlocking { assertTrue(CustomPhraseManager.save(originalItems.toTypedArray()).await()) }
            } finally {
                try {
                    connection.runImmediately {
                        activate(CONTEXT_UID, CLIENT)
                        reset()
                        setEnabledIme(enabled.toTypedArray())
                        if (active in enabled) activateIme(active)
                        focus(false)
                        deactivate(CONTEXT_UID)
                        saveNonRimeState()
                    }
                } finally {
                    try {
                        if (original == null) {
                            if (file.exists()) assertTrue(file.delete())
                        } else file.writeBytes(original)
                        configSnapshots.forEach { (configFile, bytes) ->
                            if (bytes == null) {
                                if (configFile.exists()) assertTrue(configFile.delete())
                            } else configFile.writeBytes(bytes)
                        }
                        connection.runImmediately {
                            reloadConfig()
                            reloadPinyinCustomPhrase()
                        }
                    } finally {
                        FcitxDaemon.disconnect(CLIENT)
                    }
                }
            }
        }
    }

    private companion object {
        const val CLIENT = "PinyinCustomPhrasePersistenceTest"
        const val CONTEXT_UID = -310202
    }
}
