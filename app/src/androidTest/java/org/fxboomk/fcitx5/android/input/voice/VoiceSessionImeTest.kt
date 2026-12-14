/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.EditText
import androidx.core.view.allViews
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.fcitx.fcitx5.android.common.ipc.IVoiceInputCallback
import org.fcitx.fcitx5.android.common.ipc.IVoiceInputProvider
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.input.InputView
import org.fxboomk.fcitx5.android.input.action.VoiceInputAction
import org.fxboomk.fcitx5.android.input.bar.ui.VoiceWaveView
import org.fxboomk.fcitx5.android.input.keyboard.SpaceLongPressBehavior
import org.fxboomk.fcitx5.android.input.wm.InputWindowManager
import org.fxboomk.fcitx5.android.testing.RequireDefaultImeRule
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.ui.main.keyboardtest.KeyboardTestDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.ClassRule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** Opt in with -e testMicrophone true. PCM is counted and discarded in process. */
@SdkSuppress(minSdkVersion = 29)
class VoiceSessionImeTest {
    companion object {
        @ClassRule @JvmField val defaultIme = RequireDefaultImeRule()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val manager = VoiceInputProviderManager

    private class Sink : IVoiceInputProvider.Stub() {
        val packets = AtomicInteger()
        var ends = 0
        var failEnd = false
        lateinit var callback: IVoiceInputCallback
        override fun isAvailable() = true
        override fun getPreferredConfig() = Bundle()
        override fun configure(params: Bundle?) = Unit
        override fun startSession(cb: IVoiceInputCallback) {
            callback = cb
            cb.onReady()
        }
        override fun feedAudio(pcm: ByteArray?, offset: Int, len: Int, ptsMs: Long) {
            if (len > 0) packets.incrementAndGet()
        }
        override fun endStream() {
            ends++
            if (failEnd) error("test endStream failure")
            callback.onSessionEnded()
        }
        override fun cancelSession() = Unit
        override fun stopSession() = Unit
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 6000
        while (SystemClock.uptimeMillis() < deadline) {
            var done = false
            onMain { done = condition() }
            if (done) return
            SystemClock.sleep(40)
        }
        throw AssertionError(message)
    }

    @Test
    fun cancelledFailedAndSupersededHoldsRestoreTheLiveToolbar() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("testMicrophone") == "true")
        assumeTrue(manager.hasAudioPermission(context))
        val provider = Sink()
        val id = "test:voice-session"
        val prefs = AppPrefs.getInstance().keyboard
        val preferred = prefs.preferredVoiceInput
        val behavior = prefs.spaceKeyLongPressBehavior
        val oldProvider = preferred.getValue()
        val oldBehavior = behavior.getValue()
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        var dialog: KeyboardTestDialog? = null
        lateinit var input: InputView
        lateinit var space: View
        fun finishButton() = input.allViews.firstOrNull {
            it.isShown && it.contentDescription == context.getString(R.string.voice_input_finish)
        }
        fun waveShown() = input.allViews.any { it is VoiceWaveView && it.isShown }
        var down = 0L
        fun touch(action: Int) {
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) down = now
            val event = MotionEvent.obtain(down, now, action, space.width / 2f, space.height / 2f, 0)
            try { space.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        fun hold() {
            val before = provider.packets.get()
            onMain {
                space = input.allViews.first { it.tag == R.id.button_space && it.isShown }
                assertEquals(id, preferred.getValue())
                touch(MotionEvent.ACTION_DOWN)
            }
            await("no audio from hold") { manager.isActive() && waveShown() && provider.packets.get() > before }
            onMain { assertTrue(finishButton() == null) }
        }
        fun awaitEnd() = await("session or waveform still active") { !manager.isActive() && !waveShown() }
        try {
            onMain {
                VoiceInputProviderRegistry.register(VoiceInputProviderRegistry.Entry(id, id, context.packageName, provider))
                preferred.setValue(id)
                behavior.setValue(SpaceLongPressBehavior.VoiceHold)
                dialog = KeyboardTestDialog(activity).also { it.show() }
            }
            await("IME missing") {
                val view = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
                    .filterIsInstance<InputView>().firstOrNull { it.isShown } ?: return@await false
                input = view
                view.allViews.any { it.isShown && it.tag == R.id.button_space }
            }
            hold()
            onMain { touch(MotionEvent.ACTION_CANCEL) }
            awaitEnd()
            assertEquals(1, provider.ends)
            provider.failEnd = true
            hold()
            onMain { touch(MotionEvent.ACTION_UP) }
            awaitEnd()
            assertEquals(2, provider.ends)
            provider.failEnd = false
            hold()
            onMain { manager.stop(input.service) }
            awaitEnd()
            onMain { touch(MotionEvent.ACTION_UP) }
            hold()
            onMain {
                val stale = provider.callback
                manager.stop(input.service)
                val windows = InputView::class.java.getDeclaredField("windowManager")
                    .apply { isAccessible = true }.get(input) as InputWindowManager
                VoiceInputAction.execute(input.context, input.service, input.fcitx, windows, null, null)
                touch(MotionEvent.ACTION_UP)
                stale.onSessionEnded()
            }
            instrumentation.waitForIdleSync()
            await("late release or teardown hid the next toolbar session") {
                manager.isActive() && waveShown() && finishButton() != null
            }
            onMain {
                assertEquals(2, provider.ends)
                assertTrue(requireNotNull(finishButton()).performClick())
            }
            awaitEnd()
            assertEquals(3, provider.ends)

            hold()
            val otherField = View.generateViewId()
            onMain {
                val other = EditText(activity).apply { this.id = otherField }
                requireNotNull(dialog).panel.addView(other)
                assertTrue(other.requestFocus())
            }
            await("editor change did not close the voice strip") {
                input.service.currentInputEditorInfo?.fieldId == otherField &&
                    input.isShown && !manager.isActive() && !waveShown()
            }
            onMain { touch(MotionEvent.ACTION_UP) }
        } finally {
            onMain {
                if (manager.isActive()) manager.stop(context)
                VoiceInputProviderRegistry.unregister(id)
                preferred.setValue(oldProvider)
                behavior.setValue(oldBehavior)
                dialog?.dismiss()
                activity.finish()
                assertFalse(manager.isActive())
            }
        }
    }
}
