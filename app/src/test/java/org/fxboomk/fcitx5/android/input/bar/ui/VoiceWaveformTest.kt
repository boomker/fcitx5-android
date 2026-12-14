/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.bar.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class VoiceWaveformTest {
    @Test
    fun traceTapersToBothEdgesAndMovesLeft() {
        val cycles = 6.25
        val phase = PI / 2 - PI * cycles
        val trace = WaveTrace(cycles, 0.0)
        fun sample(i: Int, angle: Double) = trace.sample(i, sin(angle).toFloat(), cos(angle).toFloat())
        assertEquals(0f, sample(0, phase), 0f)
        assertEquals(0f, sample(160, phase), 0f)
        assertEquals(1f, sample(80, phase), 0.001f)
        val later = phase + PI / 2
        assertEquals(0f, sample(80, later), 0.001f)
        assertTrue(sample(74, later) > 0.98f)
    }

    @Test
    fun cachedCoefficientsMatchOriginalCurves() {
        for ((cycles, offset) in listOf(8.5 to 2.1, 5.0 to 4.2, 6.25 to 0.0)) {
            val trace = WaveTrace(cycles, offset)
            for (phase in listOf(0.0, 1.2, 3.7, 5.9)) {
                for (i in 0..WaveTrace.SEGMENTS) {
                    val x = i.toFloat() / WaveTrace.SEGMENTS
                    val taper = 4f * x * (1f - x)
                    val expected = taper * taper * sin(2 * PI * cycles * x + phase + offset).toFloat()
                    val actual = trace.sample(i, sin(phase).toFloat(), cos(phase).toFloat())
                    assertEquals(expected, actual, 0.000001f)
                }
            }
        }
    }

    @Test
    fun speechIsCappedAndQuietOrStaleInputSlowsThenStops() {
        val wave = VoiceWaveform()
        wave.levelAt(1000L)
        assertEquals(Long.MAX_VALUE, wave.nextDrawAt(true))
        wave.updateLevel(1, 1001L)
        assertEquals(1150L, wave.nextDrawAt(true))
        wave.updateLevel(3500, 1010L)
        wave.updateLevel(3500, 1020L)
        assertEquals(1034L, wave.nextDrawAt(true))
        wave.levelAt(1034L)
        assertEquals(1068L, wave.nextDrawAt(true))
        wave.levelAt(1500L)
        wave.levelAt(1534L)
        assertEquals(1684L, wave.nextDrawAt(true))
        wave.levelAt(2400L)
        assertEquals(Long.MAX_VALUE, wave.nextDrawAt(true))
        wave.updateLevel(3500, 2410L)
        wave.reset()
        assertEquals(Long.MAX_VALUE, wave.nextDrawAt(true))
    }

    @Test
    fun staticPhaseOnlyNeedsLevelChangesAndExpiry() {
        val wave = VoiceWaveform()
        wave.levelAt(1000L, false)
        wave.updateLevel(875, 1010L)
        assertEquals(1034L, wave.nextDrawAt(false))
        assertEquals(0.5f, wave.levelAt(1034L, false), 0f)
        assertEquals(1510L, wave.nextDrawAt(false))
        wave.updateLevel(875, 1110L)
        assertEquals(1610L, wave.nextDrawAt(false))
        assertEquals(0f, wave.levelAt(1610L, false), 0f)
        assertEquals(Long.MAX_VALUE, wave.nextDrawAt(false))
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
