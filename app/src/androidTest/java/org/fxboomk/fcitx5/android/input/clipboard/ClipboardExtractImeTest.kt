/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.clipboard

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.TextView
import androidx.core.view.allViews
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.data.DataManager
import org.fxboomk.fcitx5.android.data.clipboard.ClipboardManager
import org.fxboomk.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fxboomk.fcitx5.android.input.FcitxInputMethodService
import org.fxboomk.fcitx5.android.input.InputView
import org.fxboomk.fcitx5.android.input.editing.GestureEditingTestActivity
import org.fxboomk.fcitx5.android.input.wm.InputWindowManager
import org.fxboomk.fcitx5.android.testing.RequireDefaultImeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Exercises the real clipboard window and Android input connection without replacing the clipboard. */
class ClipboardExtractImeTest {
    @get:Rule val ime = RequireDefaultImeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun eachUrlInOneExtractedGroupCommitsOnlyItsOwnValueToTheEditor() {
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, GestureEditingTestActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as GestureEditingTestActivity
        val automation = instrumentation.uiAutomation
        val accessibility = requireNotNull(automation.serviceInfo)
        val originalFlags = accessibility.flags
        var sample: ClipboardEntry? = null
        lateinit var editor: EditText
        try {
            accessibility.flags = originalFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = accessibility
            onMain {
                editor = EditText(activity).apply {
                    id = View.generateViewId()
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                }
                activity.setContentView(editor)
                editor.requestFocus()
            }
            var nextShow = 0L
            await("The real IME must bind to the test editor", timeoutMs = 25_000) {
                val service = runningService()
                val ready = service?.currentInputEditorInfo?.fieldId == editor.id &&
                    service.inputView?.isShown == true
                if (!ready && editor.hasWindowFocus() && SystemClock.uptimeMillis() >= nextShow) {
                    activity.getSystemService(InputMethodManager::class.java)
                        .showSoftInput(editor, 0)
                    nextShow = SystemClock.uptimeMillis() + 500
                }
                ready
            }

            val urls = listOf("https://example.com/first", "https://example.org/second")
            val source = "extract-ime-${UUID.randomUUID()}：" +
                (urls + listOf("+86 138-1234-5678", "42", "foo@example.com", "192.0.2.8")).joinToString("、")
            val entry = runBlocking(Dispatchers.IO) {
                requireNotNull(ClipboardManager.addFavoriteText(source))
            }.also { sample = it }
            lateinit var service: FcitxInputMethodService
            onMain { service = requireNotNull(runningService()) }

            // Select the second value first, so accidentally committing the first row cannot pass.
            var expectedText = ""
            for (url in urls.reversed()) {
                onMain {
                    if (windowManager(service).currentWindowOrNull() !is ClipboardWindow) {
                        requireNotNull(service.inputView).executeButtonAction("clipboard")
                    }
                }
                lateinit var window: ClipboardWindow
                await("Clipboard window must open") {
                    window = windowManager(service).currentWindowOrNull() as? ClipboardWindow
                        ?: return@await false
                    val phrases = window.onCreateLeadingBarExtension().allViews.filterIsInstance<TextView>()
                        .single { it.text.toString() == activity.getString(R.string.clipboard_phrases) }
                    phrases.isShown && phrases.performClick()
                }
                await("The isolated favorite must appear") {
                    favoriteHolder(window, entry.id)?.itemView?.isShown == true
                }
                val remoteCategory = window.onCreateView().allViews.filterIsInstance<TextView>().single {
                    it.text == activity.getString(R.string.clipboard_category_remote)
                }
                assertEquals(
                    "The remote-device category must follow clipboard-sync availability",
                    if (clipboardSyncPluginAvailable()) View.VISIBLE else View.GONE,
                    remoteCategory.visibility
                )
                onMain {
                    assertTrue(requireNotNull(favoriteHolder(window, entry.id)).itemView.performLongClick())
                    assertMenuOrder(window, activity::getString)
                }
                clickMenuAction(activity.getString(R.string.clipboard_extract))
                lateinit var popup: ClipboardExtractPopup
                await("Extract must open an attached popup") {
                    val current = extractedPopup(window)
                    if (current?.isShowing == true) {
                        popup = current
                        true
                    } else false
                }
                val tap = IntArray(2)
                onMain {
                    val row = popup.contentView.allViews.filterIsInstance<TextView>()
                        .single { it.text.toString() == url }
                    assertTrue("Each extracted value must be independently clickable", row.isClickable)
                    val visible = Rect()
                    assertTrue("The extracted URL row must be visible", row.getLocalVisibleRect(visible))
                    row.getLocationOnScreen(tap)
                    tap[0] += visible.centerX()
                    tap[1] += visible.centerY()
                }
                val downTime = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(
                        downTime, SystemClock.uptimeMillis(), action, tap[0].toFloat(), tap[1].toFloat(), 0
                    ).apply { this.source = InputDevice.SOURCE_TOUCHSCREEN }
                    try {
                        assertTrue(automation.injectInputEvent(event, true))
                    } finally {
                        event.recycle()
                    }
                }
                expectedText += url
                await("Selecting $url must append exactly that value") { editor.text.toString() == expectedText }
                instrumentation.waitForIdleSync()
                onMain {
                    assertEquals("No headings, source text, or sibling values may be committed", expectedText, editor.text.toString())
                    assertFalse("Selecting a value must dismiss the popup", popup.isShowing)
                }
            }
        } finally {
            try {
                onMain {
                    activity.getSystemService(InputMethodManager::class.java)
                        .hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
                    activity.finish()
                }
            } finally {
                try {
                    // Delete only the uniquely created sample; never bulk-delete device history.
                    sample?.let { runBlocking(Dispatchers.IO) { ClipboardManager.delete(it.id) } }
                } finally {
                    accessibility.flags = originalFlags
                    automation.serviceInfo = accessibility
                }
            }
        }
    }

    private fun favoriteHolder(window: ClipboardWindow, id: Int): RecyclerView.ViewHolder? {
        val recycler = window.onCreateView().allViews.filterIsInstance<RecyclerView>().single()
        recycler.findViewHolderForItemId(id.toLong())?.let { return it }
        val adapter = recycler.adapter ?: return null
        (0 until adapter.itemCount).firstOrNull { adapter.getItemId(it) == id.toLong() }
            ?.let(recycler::scrollToPosition)
        return null
    }

    private fun clipboardAdapter(window: ClipboardWindow): ClipboardAdapter? {
        val recycler = window.onCreateView().allViews.filterIsInstance<RecyclerView>().single()
        val favorites = recycler.adapter as? ClipboardAdapter.FavoritesAdapter ?: return null
        // The outer adapter owns both the favorites adapter and its active extraction popup.
        return favorites.javaClass.declaredFields.single { it.type == ClipboardAdapter::class.java }
            .apply { isAccessible = true }.get(favorites) as ClipboardAdapter
    }

    private fun extractedPopup(window: ClipboardWindow): ClipboardExtractPopup? =
        clipboardAdapter(window)?.let { adapter ->
            ClipboardAdapter::class.java.getDeclaredField("extractedKeywordsPopup")
                .apply { isAccessible = true }.get(adapter) as? ClipboardExtractPopup
        }

    private fun assertMenuOrder(window: ClipboardWindow, label: (Int) -> String) {
        val adapter = requireNotNull(clipboardAdapter(window))
        val popup = ClipboardAdapter::class.java.getDeclaredField("popupMenu")
            .apply { isAccessible = true }.get(adapter) as PopupMenu
        val titles = (0 until popup.menu.size()).map { popup.menu.getItem(it).title.toString() }
        val uploadAvailable = DataManager.getLoadedPlugins().any { it.hasService && it.name == "clipboard-sync" }
        val expected = listOf(
            R.string.remove_from_favorites, R.string.split_words, R.string.share,
            R.string.upload, R.string.clipboard_extract, R.string.search,
            R.string.delete, R.string.edit, R.string.copy
        ).filter { it != R.string.upload || uploadAvailable }.map(label)
        assertEquals("Applicable menu actions must retain the requested order", expected, titles)
    }

    private fun clickMenuAction(label: String) {
        val automation = instrumentation.uiAutomation
        val deadline = SystemClock.uptimeMillis() + 5_000
        do {
            val node = sequenceOf(automation.rootInActiveWindow)
                .plus(automation.windows.asSequence().map { it.root })
                .filterNotNull()
                .flatMap { it.findAccessibilityNodeInfosByText(label).asSequence() }
                .firstOrNull { it.isVisibleToUser && it.text?.toString() == label }
            if (generateSequence(node) { it.parent }.firstOrNull { it.isClickable }
                    ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("Could not click the $label menu action")
    }

    private fun windowManager(service: FcitxInputMethodService): InputWindowManager =
        InputView::class.java.getDeclaredField("windowManager").apply { isAccessible = true }
            .get(requireNotNull(service.inputView)) as InputWindowManager

    private fun runningService(): FcitxInputMethodService? {
        val type = Class.forName("android.app.ActivityThread")
        val thread = type.getDeclaredMethod("currentActivityThread").invoke(null)
        val services = type.getDeclaredField("mServices").apply { isAccessible = true }.get(thread) as Map<*, *>
        return services.values.filterIsInstance<FcitxInputMethodService>().firstOrNull()
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun await(message: String, timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        do {
            var ready = false
            onMain { ready = predicate() }
            if (ready) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError(message)
    }
}
