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

    private fun move(id: Int, target: Any?) = gesture.enter(id, target, enabled = true) { true }

    @Test
    fun toolbarAndFreshTouchesNeverArmSlides() {
        gesture.down(0, 24f, 50f)
        assertFalse(move(0, pause))
        gesture.reset()
        gesture.startHold { _, _ -> true }
        gesture.down(0, 24f, 50f)
        assertFalse(move(0, pause))
    }

    @Test
    fun holdUsesOriginalSpacePointerEvenWhenAnotherFingerWasFirst() {
        gesture.down(2, 30f, 40f)
        gesture.down(31, 100f, 300f)
        gesture.startHold { x, y -> x == 100f && y == 300f }
        assertEquals(31, gesture.owner)
        gesture.down(6, 100f, 300f)
        assertFalse(move(6, pause))
        gesture.up(2)
        gesture.up(6)
        assertTrue(move(31, pause))
    }

    @Test
    fun enablingButtonUnderStationaryOwnerDoesNotActivateIt() {
        gesture.down(5, 100f, 300f)
        gesture.startHold { _, _ -> true }
        assertFalse(gesture.enter(5, ai, enabled = false) { error("Disabled action") })
        gesture.down(6, 0f, 0f)
        assertFalse(move(6, pause))
        assertFalse(move(5, ai))
        assertFalse(move(6, null))
        assertFalse(move(5, ai))
        assertEquals(5, gesture.owner)
        assertFalse(move(5, null))
        assertTrue(move(5, ai))
    }

    @Test
    fun disabledButtonDoesNotConsumeSlideAndPauseCannotRetriggerOnReentry() {
        gesture.down(5, 100f, 300f)
        gesture.startHold { _, _ -> true }
        assertFalse(gesture.enter(5, ai, enabled = false) { error("Disabled action") })
        assertTrue(move(5, pause))
        assertFalse(move(5, null))
        assertFalse(move(5, pause))
        gesture.up(5)
        gesture.down(5, 100f, 300f)
        assertFalse(move(5, pause))
    }

    @Test
    fun failedRequestAllowsSlidingDirectlyToPause() {
        gesture.down(5, 100f, 300f)
        gesture.startHold { _, _ -> true }
        var attempts = 0
        assertFalse(gesture.enter(5, ai, enabled = true) {
            attempts++
            false
        })
        assertEquals(1, attempts)
        assertEquals(5, gesture.owner)
        assertFalse(move(5, ai))
        assertTrue(move(5, pause))
        assertFalse(move(5, ai))
    }

    @Test
    fun failedRequestCanRetryOnlyAfterExitAndSuccessConsumesHold() {
        gesture.down(5, 100f, 300f)
        gesture.startHold { _, _ -> true }
        assertFalse(gesture.enter(5, ai, enabled = true) { false })
        assertFalse(gesture.enter(5, ai, enabled = true) { error("Repeated request") })
        assertFalse(move(5, null))
        assertTrue(move(5, ai))
        assertEquals(-1, gesture.owner)
        assertFalse(move(5, null))
        assertFalse(move(5, ai))
        assertFalse(move(5, pause))
    }

    @Test
    fun releaseAndCancellationDisarmEvenWithReusedPointerIds() {
        gesture.down(1, 0f, 0f)
        gesture.startHold { _, _ -> true }
        gesture.up(1)
        assertFalse(move(1, pause))
        gesture.down(1, 0f, 0f)
        gesture.startHold { _, _ -> true }
        gesture.reset()
        assertFalse(move(1, pause))
        gesture.startHold { _, _ -> true }
        assertFalse(move(1, pause))
    }

    @Test
    fun ambiguousSpaceTouchesCannotTakeOverARecording() {
        gesture.down(0, 1f, 2f)
        gesture.down(1, 3f, 4f)
        gesture.startHold { _, _ -> true }
        assertFalse(move(0, pause))
        assertFalse(move(1, pause))
    }
}
