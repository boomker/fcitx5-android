/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.bar.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class VoiceWaveformTest {
    @Test
    fun traceTapersToBothEdgesAndMovesLeft() {
        val cycles = 6.25
        val phase = PI / 2 - PI * cycles
        assertEquals(0f, VoiceWaveform.sample(0f, cycles, phase), 0f)
        assertEquals(0f, VoiceWaveform.sample(1f, cycles, phase), 0f)
        assertEquals(1f, VoiceWaveform.sample(0.5f, cycles, phase), 0.001f)
        val later = phase + PI / 2
        assertEquals(0f, VoiceWaveform.sample(0.5f, cycles, later), 0.001f)
        assertTrue(VoiceWaveform.sample(0.46f, cycles, later) > 0.98f)
    }

    @Test
    fun responseIsSmoothAndIndependentOfRefreshRate() {
        fun response(frameMs: Long): Float {
            val wave = VoiceWaveform()
            wave.levelAt(1000L)
            wave.updateLevel(Int.MAX_VALUE, 1000L)
            for (t in 1000L + frameMs..1099L step frameMs) wave.levelAt(t)
            return wave.levelAt(1100L)
        }
        val level = response(16L)
        assertTrue(level > 0.5f && level < 1f)
        assertEquals(level, response(8L), 0.0001f)
    }

    @Test
    fun staleLevelsDecayAndNewSessionsStartQuiet() {
        val wave = VoiceWaveform()
        wave.updateLevel(3500, 1000L)
        val peak = wave.levelAt(1400L)
        val fading = wave.levelAt(1500L)
        assertTrue(fading > 0f && fading < peak)
        assertTrue(wave.levelAt(2200L) < 0.01f)
        wave.updateLevel(3500, 2300L)
        wave.reset()
        assertEquals(0f, wave.levelAt(2310L), 0f)
        wave.updateLevel(-1, 2320L)
        assertEquals(0f, wave.levelAt(2330L), 0f)
    }
}
