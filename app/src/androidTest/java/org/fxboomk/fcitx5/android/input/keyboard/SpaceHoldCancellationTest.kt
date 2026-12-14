/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.core.view.allViews
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.data.theme.ThemePreset
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class SpaceHoldCancellationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun vivoCancellationEndsHoldOnce() = checkCancellation(true) { send(MotionEvent.ACTION_CANCEL) }

    @Test
    fun frameworkCancellationEndsHoldOnce() = checkCancellation(false) { send(MotionEvent.ACTION_CANCEL) }

    @Test
    fun vivoLayoutReloadEndsHoldBeforeRemovingKeys() = checkCancellation(true) { rebuild() }

    @Test
    fun frameworkKeyboardDetachEndsHoldBeforeWindowRemoval() = checkCancellation(false) { onDetach() }

    @Test
    fun vivoWindowRemovalEndsHold() = checkCancellation(true) { (parent as FrameLayout).removeView(this) }

    private fun checkCancellation(vivo: Boolean, cancel: RecordingKeyboard.() -> Unit) {
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        val prefs = AppPrefs.getInstance()
        val workaround = prefs.advanced.vivoKeypressWorkaround
        val behavior = prefs.keyboard.spaceKeyLongPressBehavior
        val originalWorkaround = workaround.getValue()
        val originalBehavior = behavior.getValue()
        lateinit var keyboard: RecordingKeyboard
        try {
            instrumentation.runOnMainSync {
                workaround.setValue(vivo)
                behavior.setValue(SpaceLongPressBehavior.VoiceHold)
                keyboard = RecordingKeyboard(activity)
                activity.setContentView(FrameLayout(activity).apply { addView(keyboard, 480, 160) })
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync { keyboard.send(MotionEvent.ACTION_DOWN) }
            assertTrue("Space long press was never dispatched", keyboard.held.await(3, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                val key = keyboard.allViews.filterIsInstance<KeyView>().single()
                keyboard.cancel()
                val expected = listOf(KeyAction.SpaceLongPressAction, KeyAction.VoiceInputHoldEnd)
                assertEquals(expected, keyboard.actions)
                assertFalse(key.isPressed)
                // A late release and repeated teardown must neither click nor end a second hold.
                keyboard.send(MotionEvent.ACTION_UP)
                keyboard.onDetach()
                assertEquals(expected, keyboard.actions)
            }
        } finally {
            instrumentation.runOnMainSync {
                activity.finish()
                behavior.setValue(originalBehavior)
                workaround.setValue(originalWorkaround)
            }
        }
    }

    private class RecordingKeyboard(context: Context) :
        BaseKeyboard(context, ThemePreset.MaterialLight, { listOf(listOf(SpaceKey(1f))) }) {
        val actions = mutableListOf<KeyAction>()
        val held = CountDownLatch(1)
        private var downTime = 0L

        fun rebuild() = reloadLayout()

        fun send(action: Int) {
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) downTime = now
            val event = MotionEvent.obtain(downTime, now, action, width / 2f, height / 2f, 0)
            try {
                dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }

        @SuppressLint("MissingSuperCall")
        override fun onAction(action: KeyAction, source: KeyActionListener.Source) {
            actions += action
            if (action == KeyAction.SpaceLongPressAction) held.countDown()
        }
    }
}
