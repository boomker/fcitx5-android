/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings.rime

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.view.descendants
import com.google.android.material.appbar.MaterialToolbar
import androidx.navigation.fragment.NavHostFragment
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.input.config.rimeupdate.RimeSchemeTask
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.ui.main.settings.SettingsRoute
import org.fxboomk.fcitx5.android.ui.main.settings.addon.AddonConfigFragment
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RimeSchemeUpdateTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test fun editorRoundTripsMultipleDestinationsAndExplicitFilename() {
        val activity = instrumentation.startActivitySync(
            Intent(context, RimeSchemeUpdateActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            instrumentation.runOnMainSync {
                val editor = RimeSchemeTaskEditor(activity, RimeSchemeTask()) {}
                editor.measure(
                    View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                )
                assertTrue(editor.measuredHeight > 0)
                editor.name.setText("Test")
                editor.selectedFile("content://test/document/1", "source.txt")
                editor.fileName.setText("output.txt")
                editor.source.setText("https://example.test/data.txt")
                editor.destinations.setText(".\nlua/\nextra/lua")
                editor.unpack.isChecked = false
                assertFalse(editor.strip.isEnabled)
                val task = editor.draft().validated()
                assertEquals("output.txt", task.fileName)
                assertEquals(listOf("", "lua", "extra/lua"), task.destinations)
                assertEquals(task, RimeSchemeTaskEditor(activity, task) {}.draft())
                editor.destinations.setText("/")
                assertThrows(IllegalArgumentException::class.java) { editor.draft().validated() }
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test fun toolbarAndUpdateControlsFollowTheCurrentSelection() {
        val activity = instrumentation.startActivitySync(
            Intent(context, RimeSchemeUpdateActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                val info = activity.packageManager.getActivityInfo(activity.componentName, 0)
                assertEquals(activity.applicationInfo.theme, info.themeResource)
                val toolbar = content.descendants.filterIsInstance<MaterialToolbar>().single()
                assertEquals(activity.getString(R.string.scheme_update_title), toolbar.title)
                assertNotNull(toolbar.menu.findItem(R.id.keyboard_test_entry))
                val reset = toolbar.menu.findItem(R.id.scheme_update_reset_action)
                assertNotNull(reset.icon)
                val resetButton = toolbar.findViewById<View>(R.id.scheme_update_reset_action)
                assertTrue(resetButton.isShown)
                assertEquals(activity.getString(R.string.scheme_update_reset), resetButton.contentDescription)
                val form = content.descendants.filterIsInstance<RimeSchemeUpdateForm>().single()
                form.showTasks(emptyList())
                form.setControls(false, true, false)
                assertFalse(form.execute.isEnabled)
                assertEquals(View.GONE, form.delete.visibility)
                form.showPath(false)
                form.pathToggle.performClick()
                assertEquals(View.VISIBLE, form.target.visibility)
                assertEquals(activity.getString(R.string.scheme_update_hide_path), form.pathToggle.text)
                form.showTasks(listOf(RimeSchemeTask(name = "Demo", fileName = "test.zip")))
                assertTrue(form.execute.isEnabled)
                assertEquals(activity.getString(R.string.scheme_update_run_count, 1), form.execute.text)
                form.setControls(true, true, false)
                assertFalse(form.add.isEnabled)
                assertFalse(form.execute.isEnabled)
                assertFalse(form.cancel.isEnabled)
            }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test fun addTaskOpensAndLaysOutTheDialog() {
        val activity = instrumentation.startActivitySync(
            Intent(context, RimeSchemeUpdateActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        val dialogField = RimeSchemeUpdateActivity::class.java.getDeclaredField("editDialog").apply {
            isAccessible = true
        }
        try {
            awaitOnMain("Add Task did not become available") {
                val content = activity.findViewById<ViewGroup>(android.R.id.content)
                val form = content.descendants.filterIsInstance<RimeSchemeUpdateForm>().single()
                activity.hasWindowFocus() && form.add.isEnabled && form.add.performClick()
            }
            awaitOnMain("Task editor dialog did not gain focus and finish layout") {
                val dialog = dialogField.get(activity) as? AlertDialog ?: return@awaitOnMain false
                val decor = dialog.window?.decorView as? ViewGroup ?: return@awaitOnMain false
                val editor = decor.descendants.filterIsInstance<RimeSchemeTaskEditor>().singleOrNull()
                    ?: return@awaitOnMain false
                dialog.isShowing && decor.isShown && decor.hasWindowFocus() &&
                    editor.isLaidOut && !editor.isLayoutRequested && editor.width > 0 && editor.height > 0 &&
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).isLaidOut &&
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).isLaidOut
            }
            instrumentation.runOnMainSync {
                val dialog = dialogField.get(activity) as AlertDialog
                val decor = dialog.window!!.decorView as ViewGroup
                val editor = decor.descendants.filterIsInstance<RimeSchemeTaskEditor>().single()
                assertFalse(activity.hasWindowFocus())
                assertTrue(editor.name.isShown)
                assertTrue(editor.name.width > 0 && editor.name.height > 0)
                assertTrue(editor.source.width > 0 && editor.source.height > 0)
                assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled)
                assertTrue(dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick())
            }
            awaitOnMain("Cancelling the task editor did not return focus to its Activity") {
                dialogField.get(activity) == null && activity.hasWindowFocus()
            }
        } finally {
            instrumentation.runOnMainSync {
                (dialogField.get(activity) as? AlertDialog)?.dismiss()
                activity.finish()
            }
        }
    }

    private fun awaitOnMain(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        do {
            var ready = false
            instrumentation.runOnMainSync { ready = condition() }
            if (ready) return
            Thread.sleep(20)
        } while (SystemClock.uptimeMillis() < deadline)
        fail(message)
    }

    // Opt in on a disposable emulator with a matching Rime plugin. This triggers real deployment.
    @Test fun addonEntryRunsLocalBatchWithOneDeployment() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("rimeDeployment") == "true")
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        val name = "update-test-${UUID.randomUUID()}"
        val local = File(context.cacheDir, name).apply { mkdir() }
        val target = RimeUpdateTarget.current(context)
        val installed = File(target.path, name)
        val monitor = instrumentation.addMonitor(RimeSchemeUpdateActivity::class.java.name, null, false)
        var page: RimeSchemeUpdateActivity? = null
        try {
            instrumentation.runOnMainSync {
                val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
                host.navController.navigate(SettingsRoute.AddonConfig("Rime", "rime"))
            }
            for (i in 0 until 120) {
                var clicked = false
                instrumentation.runOnMainSync {
                    val host = activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
                    val fragment = host.childFragmentManager.primaryNavigationFragment as? AddonConfigFragment
                    val screen = fragment?.preferenceScreen ?: return@runOnMainSync
                    val entry = (0 until screen.preferenceCount).map(screen::getPreference)
                        .singleOrNull { it.title == context.getString(R.string.scheme_update_title) } ?: return@runOnMainSync
                    entry.performClick()
                    clicked = true
                }
                if (clicked) break
                Thread.sleep(100)
            }
            page = instrumentation.waitForMonitorWithTimeout(monitor, 5000) as? RimeSchemeUpdateActivity
            assertNotNull("Rime add-on did not open Schema Updates", page)
            val zip = File(local, "source.zip")
            ZipOutputStream(zip.outputStream()).use { out ->
                for (path in listOf("base.yaml", "user.yaml", "default.custom.yaml")) {
                    out.putNextEntry(ZipEntry("project/$path"))
                    out.write("test: true".toByteArray())
                    out.closeEntry()
                }
            }
            val raw = File(local, "raw.txt").apply { writeText("raw") }
            val tasks = listOf(
                RimeSchemeTask(name = "ZIP", source = zip.path, fileName = zip.name, destinations = listOf(name)),
                RimeSchemeTask(name = "Raw", source = raw.path, fileName = "copied.txt",
                    destinations = listOf(name), unpack = false)
            )
            runBlocking {
                val connection = FcitxDaemon.connect(name)
                try {
                    suspend fun state() = connection.runOnReady {
                        getAddonSubConfig("rime", "deploy-status").findByName("cfg")?.findByName("State")?.value
                    }
                    assertNotNull("Matching Rime plugin required", state())
                    RimeSchemeUpdates.enqueue(context, RimeSchemeRequest(target, tasks))
                    val info = withTimeout(90_000L) {
                        RimeSchemeUpdates.observe(context).first { list -> list.any { it.state.isFinished } }
                            .single { it.state.isFinished }
                    }
                    assertEquals(info.outputData.toString(), WorkInfo.State.SUCCEEDED, info.state)
                    assertEquals(2, info.outputData.getInt(RimeSchemeUpdateWorker.FILES, -1))
                    assertEquals("success", state())
                } finally {
                    FcitxDaemon.disconnect(name)
                }
            }
            assertEquals("test: true", File(installed, "base.yaml").readText())
            assertEquals("raw", File(installed, "copied.txt").readText())
            assertFalse(File(installed, "user.yaml").exists())
            assertFalse(File(installed, "default.custom.yaml").exists())
        } finally {
            instrumentation.removeMonitor(monitor)
            instrumentation.runOnMainSync { page?.finish(); activity.finish() }
            installed.deleteRecursively()
            local.deleteRecursively()
        }
    }
}
