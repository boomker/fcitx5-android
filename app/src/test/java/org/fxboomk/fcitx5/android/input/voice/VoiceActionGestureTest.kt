/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceActionGestureTest {
    private val gesture = VoiceActionGesture<Any>()
    private val ai = Any()
    private val pause = Any()

    private fun select(id: Int, target: Any?, enabled: Boolean = true) =
        gesture.select(id, target, enabled)

    private fun release(id: Int, target: Any?, enabled: Boolean = true, activate: (Any) -> Boolean = { true }) =
        gesture.release(id, target, enabled, activate)

    @Test
    fun toolbarAndFreshTouchesNeverArmSlides() {
        gesture.down(0, 24f, 50f)
        assertFalse(select(0, pause))
        gesture.reset()
        gesture.startHold { _, _ -> true }
        gesture.down(0, 24f, 50f)
        assertFalse(select(0, pause))
    }

    @Test
    fun holdUsesOriginalSpacePointerEvenWhenAnotherFingerWasFirst() {
        gesture.down(2, 30f, 40f)
        gesture.down(31, 100f, 300f)
        gesture.startHold { x, y -> x == 100f && y == 300f }
        assertEquals(31, gesture.owner)
        gesture.down(6, 100f, 300f)
        assertFalse(select(6, pause))
        gesture.up(2)
        gesture.up(6)
        assertTrue(select(31, pause))
        assertTrue(release(31, pause))
    }

    @Test
    fun enablingButtonUnderStationaryOwnerNeedsReleaseToActivate() {
        gesture.down(5, 100f, 300f)
        gesture.startHold { _, _ -> true }
        assertFalse(select(5, ai, enabled = false))
        gesture.down(6, 0f, 0f)
        assertFalse(select(6, pause))
        assertTrue(select(5, ai))
        assertFalse(select(6, null))
        assertEquals(5, gesture.owner)
        var activations = 0
        assertTrue(release(5, ai) {
            activations++
            true
        })
        assertEquals(1, activations)
    }

    @Test
    fun disabledButtonDoesNotConsumeSlideAndPauseCannotRetriggerOnReentry() {
        gesture.down(5, 100f, 300f)
        gesture.startHold { _, _ -> true }
        assertFalse(select(5, ai, enabled = false))
        assertTrue(select(5, pause))
        assertFalse(release(5, null))
        assertEquals(-1, gesture.owner)
    }

    @Test
    fun failedRequestAllowsSlidingDirectlyToPause() {
        gesture.down(5, 100f, 300f)
        gesture.startHold { _, _ -> true }
        var attempts = 0
        assertTrue(select(5, ai, enabled = true))
        assertFalse(release(5, ai, enabled = true) {
            attempts++
            false
        })
        assertEquals(1, attempts)
        assertEquals(-1, gesture.owner)
    }

    @Test
    fun failedRequestCanRetryOnlyAfterExitAndSuccessConsumesHold() {
        gesture.down(5, 100f, 300f)
        gesture.startHold { _, _ -> true }
        assertTrue(select(5, ai, enabled = true))
        assertFalse(release(5, ai, enabled = true) { false })
        assertEquals(-1, gesture.owner)
        assertFalse(select(5, null))
        gesture.down(5, 100f, 300f)
        gesture.startHold { _, _ -> true }
        assertTrue(select(5, ai))
        assertTrue(release(5, ai))
    }

    @Test
    fun releaseAndCancellationDisarmEvenWithReusedPointerIds() {
        gesture.down(1, 0f, 0f)
        gesture.startHold { _, _ -> true }
        gesture.up(1)
        assertFalse(select(1, pause))
        gesture.down(1, 0f, 0f)
        gesture.startHold { _, _ -> true }
        gesture.reset()
        assertFalse(select(1, pause))
        gesture.startHold { _, _ -> true }
        assertFalse(select(1, pause))
    }

    @Test
    fun ambiguousSpaceTouchesCannotTakeOverARecording() {
        gesture.down(0, 1f, 2f)
        gesture.down(1, 3f, 4f)
        gesture.startHold { _, _ -> true }
        assertFalse(select(0, pause))
        assertFalse(select(1, pause))
    }
}
