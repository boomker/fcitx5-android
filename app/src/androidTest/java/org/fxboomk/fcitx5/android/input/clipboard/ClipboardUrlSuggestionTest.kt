package org.fxboomk.fcitx5.android.input.clipboard

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fxboomk.fcitx5.android.data.clipboard.ClipboardManager
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.input.FcitxInputMethodService
import org.fxboomk.fcitx5.android.input.InputView
import org.fxboomk.fcitx5.android.input.bar.KawaiiBarComponent
import org.fxboomk.fcitx5.android.input.bar.ui.IdleUi
import org.fxboomk.fcitx5.android.input.editing.GestureEditingTestActivity
import org.fxboomk.fcitx5.android.testing.RequireDefaultImeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ClipboardUrlSuggestionTest {
    @get:Rule val ime = RequireDefaultImeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun uriEditorOffersOnlyRecentUrlAndCommitsItOnTap() {
        val timeout = AppPrefs.getInstance().clipboard.clipboardItemTimeout
        val originalTimeout = timeout.sharedPreferences.all[timeout.key]
        val lastEntry = ClipboardManager::class.java.getDeclaredField("lastEntry").apply {
            isAccessible = true
        }
        val originalEntry = lastEntry.get(ClipboardManager)
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, GestureEditingTestActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as GestureEditingTestActivity
        val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        lateinit var editor: EditText
        try {
            instrumentation.runOnMainSync {
                timeout.setValue(30)
                editor = EditText(activity).apply {
                    id = View.generateViewId()
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                }
                activity.setContentView(editor)
                editor.requestFocus()
            }
            await {
                imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
                runningService()?.let {
                    it.currentInputEditorInfo?.fieldId == editor.id && it.inputView?.isShown == true
                } == true
            }
            val url = "https://example.com/clipboard-check"
            instrumentation.runOnMainSync {
                lastEntry.set(ClipboardManager, ClipboardEntry(
                    text = "Open this link: $url thanks", timestamp = System.currentTimeMillis()
                ))
                imm.restartInput(editor)
            }
            await { idleUi().clipboardUi.text.text.toString() == url && idleUi().clipboardUi.suggestionView.isShown }
            instrumentation.runOnMainSync { assertTrue(idleUi().clipboardUi.suggestionView.performClick()) }
            await { editor.text.toString() == url }
            instrumentation.runOnMainSync {
                editor.setText("")
                lastEntry.set(ClipboardManager, ClipboardEntry(
                    text = "Expired: https://example.com/expired", timestamp = System.currentTimeMillis() - 15_001
                ))
                imm.restartInput(editor)
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                val bar = bar()
                assertNull(KawaiiBarComponent::class.java.getDeclaredField("suggestedUrl").apply {
                    isAccessible = true
                }.get(bar))
                assertEquals("", editor.text.toString())
            }
        } finally {
            instrumentation.runOnMainSync {
                lastEntry.set(ClipboardManager, originalEntry)
                timeout.sharedPreferences.edit().apply {
                    if (originalTimeout == null) remove(timeout.key)
                    else putInt(timeout.key, originalTimeout as Int)
                }.commit()
                imm.hideSoftInputFromWindow(editor.windowToken, 0)
                activity.finish()
            }
        }
    }

    private fun runningService(): FcitxInputMethodService? {
        val type = Class.forName("android.app.ActivityThread")
        val thread = type.getDeclaredMethod("currentActivityThread").invoke(null)
        val services = type.getDeclaredField("mServices").apply { isAccessible = true }.get(thread) as Map<*, *>
        return services.values.filterIsInstance<FcitxInputMethodService>().firstOrNull()
    }

    private fun bar(): KawaiiBarComponent = InputView::class.java.getDeclaredField("kawaiiBar").apply {
        isAccessible = true
    }.get(runningService()!!.inputView) as KawaiiBarComponent

    private fun idleUi(): IdleUi = KawaiiBarComponent::class.java.getDeclaredField("_idleUi").apply {
        isAccessible = true
    }.get(bar()) as IdleUi

    private fun await(predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            var done = false
            instrumentation.runOnMainSync { done = predicate() }
            if (done) return
            SystemClock.sleep(50)
        }
        throw AssertionError("Timed out waiting for clipboard URL suggestion / editor commit")
    }
}
