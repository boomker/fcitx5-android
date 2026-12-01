/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.keyboard

import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

class CustomGestureViewCancelTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    /** A scrolling parent cancels the touched item; that item must still click on the next tap. */
    @Test
    fun cancelledTouchDoesNotBlockLaterTapsWhenSwipeIsOff() {
        val clicks = onMain {
            var count = 0
            val view = CustomGestureView(context).apply {
                setOnClickListener { count++ }
                layout(0, 0, 100, 100)
            }
            val afterCancel = mutableListOf<Int>()
            send(view, MotionEvent.ACTION_DOWN, MotionEvent.ACTION_CANCEL)
            afterCancel += count
            repeat(2) {
                send(view, MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)
                afterCancel += count
            }
            afterCancel
        }

        assertEquals(listOf(0, 1, 2), clicks)
    }

    private fun send(view: CustomGestureView, vararg actions: Int) {
        val now = SystemClock.uptimeMillis()
        actions.forEachIndexed { index, action ->
            val event = MotionEvent.obtain(now, now + index * 16L, action, 50f, 50f, 0)
            try {
                view.onTouchEvent(event)
            } finally {
                event.recycle()
            }
        }
    }

    private fun <T> onMain(block: () -> T): T {
        val result = arrayOfNulls<Any?>(1)
        instrumentation.runOnMainSync { result[0] = block() }
        @Suppress("UNCHECKED_CAST")
        return result[0] as T
    }
}
