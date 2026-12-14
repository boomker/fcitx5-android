/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

import android.content.Intent
import android.os.SystemClock
import android.view.inspector.WindowInspector
import androidx.core.view.allViews
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.input.InputView
import org.fxboomk.fcitx5.android.testing.RequireDefaultImeRule
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.ui.main.keyboardtest.KeyboardTestDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.ClassRule
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Opt-in test for a device with RECORD_AUDIO denied. Dismiss the system prompt during the run. */
@SdkSuppress(minSdkVersion = 29)
class VoicePermissionImeTest {
    companion object {
        @ClassRule @JvmField val defaultIme = RequireDefaultImeRule()
    }

    @Test
    fun rejectedHoldReportsPermissionErrorWithoutStarting() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("testVoiceDenial") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val manager = VoiceInputProviderManager
        assertFalse(manager.hasAudioPermission(context))
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        var dialog: KeyboardTestDialog? = null
        val errors = mutableListOf<String>()
        val denied = CountDownLatch(1)
        try {
            instrumentation.runOnMainSync { dialog = KeyboardTestDialog(activity).also { it.show() } }
            var input: InputView? = null
            val deadline = SystemClock.uptimeMillis() + 6000
            while (input == null && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(50)
                instrumentation.runOnMainSync {
                    input = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
                        .filterIsInstance<InputView>().firstOrNull { it.isShown }
                }
            }
            instrumentation.runOnMainSync {
                assertFalse(manager.toggle(requireNotNull(input).service, "test:denied", VoiceInputTrigger.SpaceHold,
                    onError = { errors.add(it); denied.countDown() }))
            }
            assertTrue("No denial callback", denied.await(25, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            assertEquals(listOf(context.getString(R.string.voice_error_no_permission)), errors)
            assertFalse(manager.isActive())
        } finally {
            instrumentation.runOnMainSync {
                dialog?.dismiss()
                activity.finish()
            }
        }
    }
}
