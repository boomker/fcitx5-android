/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceActionGestureTest {
    private val gesture = VoiceActionGesture()

    @Test
    fun toolbarAndFreshTouchesNeverArmSlides() {
        gesture.down(0, 24f, 50f)
        assertFalse(gesture.enter(0, true))
        gesture.reset()
        gesture.startHold { _, _ -> true }
        gesture.down(0, 24f, 50f)
        assertFalse(gesture.enter(0, true))
    }

    @Test
    fun holdUsesOriginalSpacePointerEvenWhenAnotherFingerWasFirst() {
        gesture.down(2, 30f, 40f)
        gesture.down(31, 100f, 300f)
        gesture.startHold { x, y -> x == 100f && y == 300f }
        assertEquals(31, gesture.owner)
        gesture.down(6, 100f, 300f)
        assertFalse(gesture.enter(6, true))
        gesture.up(2)
        gesture.up(6)
        assertTrue(gesture.enter(31, true))
    }

    @Test
    fun disabledButtonDoesNotConsumeSlideAndPauseCannotRetriggerOnReentry() {
        gesture.down(5, 100f, 300f)
        gesture.startHold { _, _ -> true }
        assertFalse(gesture.enter(5, false))
        assertTrue(gesture.enter(5, true))
        assertFalse(gesture.enter(5, true))
        gesture.up(5)
        gesture.down(5, 100f, 300f)
        assertFalse(gesture.enter(5, true))
    }

    @Test
    fun releaseAndCancellationDisarmEvenWithReusedPointerIds() {
        gesture.down(1, 0f, 0f)
        gesture.startHold { _, _ -> true }
        gesture.up(1)
        assertFalse(gesture.enter(1, true))
        gesture.down(1, 0f, 0f)
        gesture.startHold { _, _ -> true }
        gesture.reset()
        assertFalse(gesture.enter(1, true))
        gesture.startHold { _, _ -> true }
        assertFalse(gesture.enter(1, true))
    }

    @Test
    fun ambiguousSpaceTouchesCannotTakeOverARecording() {
        gesture.down(0, 1f, 2f)
        gesture.down(1, 3f, 4f)
        gesture.startHold { _, _ -> true }
        assertFalse(gesture.enter(0, true))
        assertFalse(gesture.enter(1, true))
    }
}
