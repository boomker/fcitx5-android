/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.bar.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceWaveViewTest {
    @Test
    fun staticPhaseRespondsToRmsAndResetRestoresQuietTrace() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val view = VoiceWaveView(instrumentation.targetContext).apply {
                animateWave = false
                layout(0, 0, 640, 96)
            }
            fun render() = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                .also { view.draw(Canvas(it)) }

            val quiet = render()
            view.updateLevel(3500)
            val loud = render()
            assertFalse(quiet.sameAs(loud))
            assertTrue(loud.sameAs(render()))
            view.reset()
            assertTrue(quiet.sameAs(render()))
        }
    }
}
