/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Point
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.core.view.allViews
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.input.editing.GestureEditingTestActivity
import org.fxboomk.fcitx5.android.input.keyboard.KeyboardWindow
import org.fxboomk.fcitx5.android.input.keyboard.NumberKeyboard
import org.fxboomk.fcitx5.android.input.keyboard.TextKeyboard
import org.fxboomk.fcitx5.android.testing.RequireDefaultImeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.ClassRule
import org.junit.Test
import java.io.File

/** A language-wrapped IME must use the current display size after every rotation. */
class KeyboardHeightConfigurationTest {
    companion object {
        @ClassRule
        @JvmField
        val defaultIme = RequireDefaultImeRule()

        private const val TAG = "KeyboardHeightConfigTest"
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun replacedWindowCannotApplyQueuedLayoutChanges() {
        val service = onMain { requireNotNull(runningService()) }
        val field = InputView::class.java.getDeclaredField("keyboardWindow").apply { isAccessible = true }
        onMain {
            service.onCreateInputView()
            (field.get(requireNotNull(service.inputView)) as KeyboardWindow)
                .switchLayout(TextKeyboard.Name)
        }
        instrumentation.waitForIdleSync()
        onMain {
            val oldInput = requireNotNull(service.inputView)
            (field.get(oldInput) as KeyboardWindow).switchLayout(NumberKeyboard.Name)
            service.onCreateInputView()
            assertNotSame(oldInput, service.inputView)
        }
        instrumentation.waitForIdleSync()
        onMain {
            val input = requireNotNull(service.inputView)
            assertTrue(input.allViews.filterIsInstance<TextKeyboard>().any())
            assertEquals("A replaced window must not overwrite the current panel",
                TextKeyboard.Name, service.keyboardLayoutState.currentLayout)
            (field.get(input) as KeyboardWindow).switchLayout(NumberKeyboard.Name)
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertTrue(requireNotNull(service.inputView).allViews.filterIsInstance<NumberKeyboard>().any())
        }
    }

    @Test
    fun configurationCallbacksBeforeWindowCreationRefreshResources() = onMain {
        val service = FcitxInputMethodService()
        // Supply the base context without registering another IME window with Android.
        FcitxInputMethodService::class.java.getDeclaredField("originalBaseContext").apply {
            isAccessible = true
            set(service, context)
        }
        for (fontScale in listOf(1.25f, 1.5f)) {
            val supplied = Configuration(context.resources.configuration).apply {
                this.fontScale = fontScale
            }
            service.onConfigurationChanged(supplied)
            assertEquals(fontScale, service.resources.configuration.fontScale, 0f)
        }
    }

    @Test
    fun configurationCallbacksKeepAnIndependentSnapshot() = onMain {
        val service = requireNotNull(runningService())
        val supplied = Configuration(service.resources.configuration)
        service.onConfigurationChanged(supplied)

        val snapshot = FcitxInputMethodService::class.java
            .getDeclaredField("lastKnownConfig").apply { isAccessible = true }.get(service)
        assertEquals(supplied, snapshot)
        assertNotSame("Later framework changes must not mutate the saved configuration", supplied, snapshot)
        assertNotSame(service.resources.configuration, snapshot)
    }

    @Test
    fun dockedHeightFollowsTheDisplayAcrossRotationsWithoutRestartingTheIme() {
        var activity: GestureEditingTestActivity? = null
        var firstService: FcitxInputMethodService? = null
        try {
            activity = instrumentation.startActivitySync(
                Intent(context, GestureEditingTestActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ) as GestureEditingTestActivity
            listOf(
                Configuration.ORIENTATION_PORTRAIT,
                Configuration.ORIENTATION_LANDSCAPE,
                Configuration.ORIENTATION_PORTRAIT
            ).forEachIndexed { index, orientation ->
                val previousHost = requireNotNull(activity)
                val monitor = instrumentation.addMonitor(
                    GestureEditingTestActivity::class.java.name, null, false
                )
                try {
                    val recreatesHost = onMain {
                        val changed = previousHost.resources.configuration.orientation != orientation
                        previousHost.requestedOrientation = if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
                            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        }
                        changed
                    }
                    if (recreatesHost) {
                        activity = instrumentation.waitForMonitorWithTimeout(monitor, 10_000)
                            as? GestureEditingTestActivity
                            ?: error("The editor activity was not recreated for orientation=$orientation")
                    }
                } finally {
                    instrumentation.removeMonitor(monitor)
                }
                val host = requireNotNull(activity)
                await("editor orientation=$orientation") {
                    !host.isDestroyed && host.resources.configuration.orientation == orientation
                }
                val editor = onMain {
                    EditText(host).apply {
                        id = android.R.id.edit
                        inputType = InputType.TYPE_CLASS_TEXT
                        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                        hint = "Keyboard height rotation validation"
                        host.setContentView(this)
                        requestFocus()
                    }
                }
                await("editor focus") { editor.isShown && editor.hasWindowFocus() }
                var nextShow = 0L
                await("IME for the rotated editor", timeoutMs = 25_000) {
                    val service = runningService()
                    val ready = service?.inputView?.isShown == true &&
                        service.currentInputEditorInfo?.fieldId == editor.id
                    if (!ready && SystemClock.uptimeMillis() >= nextShow) {
                        host.getSystemService(InputMethodManager::class.java)
                            .showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
                        nextShow = SystemClock.uptimeMillis() + 500
                    }
                    ready
                }
                val service = onMain { requireNotNull(runningService()) }
                if (firstService == null) firstService = service
                assertSame("Rotating must not require recreating the input method service", firstService, service)
                val input = onMain { requireNotNull(service.inputView) }
                onMain {
                    assumeFalse("This regression exercises the docked keyboard", input.isFloating || input.isOneHanded)
                    if (index == 0) {
                        val field = InputView::class.java.getDeclaredField("keyboardWindow").apply { isAccessible = true }
                        (field.get(input) as KeyboardWindow).switchLayout(NumberKeyboard.Name)
                    }
                }
                await("number keyboard layout must survive rotation to orientation=$orientation") {
                    input.allViews.filterIsInstance<NumberKeyboard>().any {
                        it.isShown && it.height > 0 && !it.isLayoutRequested && !input.keyboardView.isLayoutRequested
                    }
                }
                instrumentation.waitForIdleSync()
                // The compositor can still be rotating after the main thread becomes idle.
                SystemClock.sleep(750)
                val screen = requireNotNull(instrumentation.uiAutomation.takeScreenshot()).let { bitmap ->
                    try {
                        File(requireNotNull(context.getExternalFilesDir(null)),
                            "keyboard-height-$orientation.png").outputStream().use {
                            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                        }
                        Point(bitmap.width, bitmap.height)
                    } finally { bitmap.recycle() }
                }
                onMain {
                    val keyboard = input.allViews.filterIsInstance<NumberKeyboard>().single { it.isShown }
                    val displaySize = Point().also {
                        @Suppress("DEPRECATION")
                        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            service.display
                        } else {
                            service.getSystemService(WindowManager::class.java).defaultDisplay
                        }
                        @Suppress("DEPRECATION")
                        display.getRealSize(it)
                    }
                    val percent = InputView::class.java
                        .getDeclaredMethod("resolveKeyboardHeightPercent", Boolean::class.javaPrimitiveType)
                        .apply { isAccessible = true }
                        .invoke(input, orientation == Configuration.ORIENTATION_LANDSCAPE) as Int
                    val expectedHeight = screen.y * percent / 100
                    val geometry = "orientation=$orientation screen=$screen display=$displaySize " +
                        "height=${keyboard.height} expected=$expectedHeight percent=$percent " +
                        "baseOrientation=${service.baseContext.resources.configuration.orientation} " +
                        "service=${System.identityHashCode(service)}"
                    Log.i(TAG, geometry)
                    instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\n$geometry\n") })
                    assertEquals("The IME Display must follow the physical screen", screen, displaySize)
                    assertEquals("The retained base context must follow rotation",
                        orientation, service.baseContext.resources.configuration.orientation)
                    assertEquals("The rendered keyboard height must use the current screen height",
                        expectedHeight, keyboard.height)
                }
            }
        } finally {
            onMain { activity?.takeUnless { it.isDestroyed }?.finish() }
        }
    }

    private fun runningService(): FcitxInputMethodService? {
        val type = Class.forName("android.app.ActivityThread")
        val thread = type.getDeclaredMethod("currentActivityThread").invoke(null)
        val services = type.getDeclaredField("mServices").apply { isAccessible = true }
            .get(thread) as Map<*, *>
        return services.values.filterIsInstance<FcitxInputMethodService>().firstOrNull()
    }

    private fun await(label: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(condition)) return
            SystemClock.sleep(50)
        }
        onMain { assertTrue("Timed out waiting for $label", condition()) }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }
}
