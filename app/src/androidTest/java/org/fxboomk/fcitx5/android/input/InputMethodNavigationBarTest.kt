/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.inspector.WindowInspector
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.core.view.allViews
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.input.editing.GestureEditingTestActivity
import org.fxboomk.fcitx5.android.testing.RequireDefaultImeRule
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.ClassRule
import org.junit.Test

/** Exercises the framework's IME navigation button, including its service key-event dispatch. */
@SdkSuppress(minSdkVersion = 33)
class InputMethodNavigationBarTest {
    companion object {
        @ClassRule
        @JvmField
        val defaultIme = RequireDefaultImeRule()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun bottomNavigationBackButtonHidesKeyboard() {
        var activity: Activity? = null
        try {
            val host = instrumentation.startActivitySync(
                Intent(context, GestureEditingTestActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ).also { activity = it }
            onMain {
                val editor = EditText(host).apply {
                    id = View.generateViewId()
                    setSingleLine()
                }
                host.setContentView(editor)
                editor.requestFocus()
                editor.post {
                    host.getSystemService(InputMethodManager::class.java)
                        .showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
                }
            }
            await("Keyboard did not become visible") {
                inputView() != null && imeVisible(host)
            }
            onMain {
                val service = requireNotNull(inputView()).context as FcitxInputMethodService
                @Suppress("DiscouragedApi") // The platform's IME back button has no public ID.
                val backId = service.resources.getIdentifier("input_method_nav_back", "id", "android")
                val back = service.window.window?.decorView?.findViewById<View>(backId)
                assumeTrue("Requires an IME-rendered navigation bar", back?.isShown == true)
                val button = requireNotNull(back)
                val now = SystemClock.uptimeMillis()
                // performClick() bypasses the framework's touch-to-key-event path.
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(
                        now, SystemClock.uptimeMillis(), action,
                        button.width / 2f, button.height / 2f, 0
                    )
                    try {
                        assertTrue("Navigation button did not handle touch", button.dispatchTouchEvent(event))
                    } finally {
                        event.recycle()
                    }
                }
            }
            await("Bottom navigation back button did not hide the keyboard") { !imeVisible(host) }
        } finally {
            onMain { activity?.finish() }
        }
    }

    private fun inputView(): InputView? = WindowInspector.getGlobalWindowViews()
        .asSequence().flatMap { it.allViews }.filterIsInstance<InputView>().firstOrNull { it.isShown }

    private fun imeVisible(host: Activity): Boolean =
        host.window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10000
        while (SystemClock.uptimeMillis() < deadline) {
            var complete = false
            onMain { complete = condition() }
            if (complete) return
            SystemClock.sleep(50)
        }
        throw AssertionError(message)
    }
}
