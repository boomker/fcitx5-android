/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.bar.ui

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceWaveTimingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)

    @Test
    fun attachedWaveSlowsAndStopsWhenQuietOrHidden() {
        val context = instrumentation.targetContext
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        lateinit var view: VoiceWaveView
        lateinit var model: VoiceWaveform
        val lastFrame = VoiceWaveform::class.java.getDeclaredField("lastFrameAt").apply { isAccessible = true }
        fun draws(level: Int?): Int {
            var count = 0
            var last = 0L
            val start = SystemClock.uptimeMillis()
            var nextSample = start
            onMain { last = lastFrame.getLong(model) }
            while (SystemClock.uptimeMillis() - start < 1000) {
                onMain {
                    if (level != null && SystemClock.uptimeMillis() >= nextSample) {
                        view.updateLevel(level)
                        nextSample += 100
                    }
                    val time = lastFrame.getLong(model)
                    if (time != last) count++
                    last = time
                }
                SystemClock.sleep(8)
            }
            return count
        }
        try {
            onMain {
                view = VoiceWaveView(activity)
                activity.setContentView(FrameLayout(activity).apply { addView(view, 900, 140) })
                model = VoiceWaveView::class.java.getDeclaredField("wave").apply { isAccessible = true }
                    .get(view) as VoiceWaveform
            }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(400)
            val speech = draws(2000)
            val quiet = draws(1)
            SystemClock.sleep(1600)
            val stale = draws(null)
            onMain {
                view.updateLevel(3000)
                view.visibility = View.GONE
            }
            instrumentation.waitForIdleSync()
            val hidden = draws(2000)
            Log.i("VoiceWaveTiming", "one-second windows speech=$speech quiet=$quiet stale=$stale hidden=$hidden")
            assertTrue("speech=$speech", speech in 2..31)
            assertTrue("quiet=$quiet", quiet in 1..8 && quiet < speech)
            assertTrue("stale=$stale hidden=$hidden", stale == 0 && hidden == 0)
        } finally {
            onMain { activity.finish() }
        }
    }
}
