package org.fxboomk.fcitx5.android.input.clipboard

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.inputmethod.ExtractedTextRequest
import android.widget.EditText
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.data.clipboard.ClipboardManager
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.input.FcitxInputMethodService
import org.fxboomk.fcitx5.android.input.InputView
import org.fxboomk.fcitx5.android.input.bar.KawaiiBarComponent
import org.fxboomk.fcitx5.android.input.bar.ui.IdleUi
import org.fxboomk.fcitx5.android.input.editing.GestureEditingTestActivity
import org.fxboomk.fcitx5.android.testing.RequireDefaultImeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Opt-in external-app regression: -e clipboardBrowserPackage mark.via */
class BrowserClipboardUrlTest {
    @get:Rule val ime = RequireDefaultImeRule()

    @Test
    fun copyThenSwitchToBrowserOffersExtractedUrlAndTapCommits() {
        val browser = InstrumentationRegistry.getArguments().getString("clipboardBrowserPackage")
        assumeTrue("Pass clipboardBrowserPackage to test an installed browser", !browser.isNullOrBlank())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val timeout = AppPrefs.getInstance().clipboard.clipboardItemTimeout
        val originalTimeout = timeout.sharedPreferences.all[timeout.key]
        val activity = instrumentation.startActivitySync(
            Intent(context, GestureEditingTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as GestureEditingTestActivity
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val url = "https://example.com/browser-clipboard-check"
        val source = "Open this link: $url thanks"
        var originalClip: android.content.ClipData? = null

        fun service(): FcitxInputMethodService? {
            val type = Class.forName("android.app.ActivityThread")
            val thread = type.getDeclaredMethod("currentActivityThread").invoke(null)
            val services = type.getDeclaredField("mServices").apply { isAccessible = true }.get(thread) as Map<*, *>
            return services.values.filterIsInstance<FcitxInputMethodService>().firstOrNull()
        }
        fun ui(): IdleUi {
            val bar = InputView::class.java.getDeclaredField("kawaiiBar").apply { isAccessible = true }
                .get(service()!!.inputView) as KawaiiBarComponent
            return KawaiiBarComponent::class.java.getDeclaredField("_idleUi").apply { isAccessible = true }
                .get(bar) as IdleUi
        }
        fun await(predicate: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + 10_000
            while (SystemClock.uptimeMillis() < deadline) {
                var done = false
                instrumentation.runOnMainSync { done = predicate() }
                if (done) return
                SystemClock.sleep(50)
            }
            throw AssertionError("Browser clipboard flow timed out")
        }
        try {
            instrumentation.runOnMainSync {
                timeout.setValue(3)
                originalClip = clipboard.primaryClip
                val editor = EditText(activity).apply {
                    id = View.generateViewId()
                    setText(source)
                }
                activity.setContentView(editor)
                editor.requestFocus()
                editor.selectAll()
                assertTrue(editor.onTextContextMenuItem(android.R.id.copy))
            }
            await { ClipboardManager.lastEntry?.text == source }
            // The normal clipboard preview has expired, but the 15s URL window hasn't.
            SystemClock.sleep(3_500)
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
                .setPackage(browser).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            val browserDeadline = SystemClock.uptimeMillis() + 5_000
            while (instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() != browser &&
                SystemClock.uptimeMillis() < browserDeadline) {
                SystemClock.sleep(50)
            }
            SystemClock.sleep(500)
            // Via's address bar on the connected 1240px-wide test phone.
            instrumentation.uiAutomation.executeShellCommand("input tap 500 220").use {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(it).readBytes()
            }
            await { service()?.currentInputEditorInfo?.packageName == browser && service()?.inputView?.isShown == true }
            await { ui().clipboardUi.suggestionView.isShown && ui().clipboardUi.text.text.toString() == url.take(42) }
            instrumentation.runOnMainSync { assertTrue(ui().clipboardUi.suggestionView.performClick()) }
            await { service()?.currentInputConnection?.getExtractedText(ExtractedTextRequest(), 0)?.text?.toString() == url }
            instrumentation.runOnMainSync {
                assertEquals(url, service()!!.currentInputConnection?.getExtractedText(ExtractedTextRequest(), 0)?.text?.toString())
            }
        } finally {
            instrumentation.runOnMainSync {
                timeout.sharedPreferences.edit().apply {
                    if (originalTimeout == null) remove(timeout.key) else putInt(timeout.key, originalTimeout as Int)
                }.commit()
                activity.finish()
                if (originalClip != null) clipboard.setPrimaryClip(originalClip!!) else clipboard.clearPrimaryClip()
            }
        }
    }
}
