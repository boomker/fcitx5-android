/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fxboomk.fcitx5.android.input

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class CombinationKeyEventsTest {
    @Test
    fun modifiersReflectEachPressAndRelease() {
        val modifiers = listOf(
            KeyEvent.KEYCODE_ALT_LEFT to (KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON),
            KeyEvent.KEYCODE_CTRL_LEFT to (KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON),
            KeyEvent.KEYCODE_SHIFT_LEFT to (KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON),
        )
        for (mask in 0..7) {
            val keys = modifiers.filterIndexed { index, _ -> mask and (1 shl index) != 0 }
            val actual = mutableListOf<Triple<Int, Int, Int>>()
            dispatchCombinationKeys(
                KeyEvent.KEYCODE_A, alt = mask and 1 != 0, ctrl = mask and 2 != 0, shift = mask and 4 != 0,
                down = { code, state -> actual.add(Triple(KeyEvent.ACTION_DOWN, code, state)) },
                up = { code, state -> actual.add(Triple(KeyEvent.ACTION_UP, code, state)) },
            )
            val expected = buildList {
                var held = 0
                for ((code, bits) in keys) {
                    held = held or bits
                    add(Triple(KeyEvent.ACTION_DOWN, code, held))
                }
                add(Triple(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A, held))
                add(Triple(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A, held))
                for ((code, bits) in keys.asReversed()) {
                    held = held and bits.inv()
                    add(Triple(KeyEvent.ACTION_UP, code, held))
                }
            }
            assertEquals("modifier mask $mask", expected, actual)
        }
    }
}
