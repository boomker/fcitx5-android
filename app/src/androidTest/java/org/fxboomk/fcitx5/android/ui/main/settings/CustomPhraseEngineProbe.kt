/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings

import android.app.Activity
import android.app.Instrumentation
import android.os.SystemClock
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.daemon.FcitxConnection
import org.fxboomk.fcitx5.android.input.FcitxInputMethodService
import org.junit.Assert.assertTrue

/** Keep old Android editor lifecycle jobs outside a single native input probe. */
internal class CustomPhraseEngineProbe(
    private val instrumentation: Instrumentation,
    private val connection: FcitxConnection,
) {
    fun <T> run(activity: Activity, block: suspend FcitxAPI.() -> T): T {
        instrumentation.runOnMainSync {
            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            // Keep the management page open, while releasing a dismissed dialog's editor.
            content.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
            content.isFocusableInTouchMode = true
            assertTrue("The management page could not take non-editor focus", content.requestFocus())
            activity.getSystemService(InputMethodManager::class.java)
                .hideSoftInputFromWindow(content.windowToken, 0)
        }
        val deadline = SystemClock.uptimeMillis() + 5_000
        var ready = false
        while (!ready && SystemClock.uptimeMillis() < deadline) {
            instrumentation.runOnMainSync {
                ready = activity.hasWindowFocus() &&
                    activity.currentFocus?.onCheckIsTextEditor() != true &&
                    runningService()?.isInputViewShown != true
            }
            if (!ready) SystemClock.sleep(10)
        }
        assertTrue("The management page still owns a text editor or a visible IME", ready)
        instrumentation.waitForIdleSync()
        val result = CompletableDeferred<T>()
        var serviceFound = false
        instrumentation.runOnMainSync {
            runningService()?.let { service ->
                serviceFound = true
                // Lifecycle callbacks use this same queue. A direct daemon block can interleave
                // with their focus/reset work at every suspended sendKey call.
                service.postFcitxJob {
                    try {
                        result.complete(block())
                    } catch (error: Throwable) {
                        result.completeExceptionally(error)
                    }
                }
            }
        }
        if (!serviceFound) return connection.runImmediately(block)
        return runBlocking { withTimeout(10_000) { result.await() } }
    }

    private fun runningService(): FcitxInputMethodService? {
        val threadClass = Class.forName("android.app.ActivityThread")
        val thread = threadClass.getDeclaredMethod("currentActivityThread").invoke(null)
        val services = threadClass.getDeclaredField("mServices").apply { isAccessible = true }
            .get(thread) as Map<*, *>
        return services.values.filterIsInstance<FcitxInputMethodService>().firstOrNull()
    }
}
