/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.ShapeDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inspector.WindowInspector
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.allViews
import androidx.preference.PreferenceManager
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
import org.fxboomk.fcitx5.android.input.predict.AiCandidateAction
import org.fxboomk.fcitx5.android.input.predict.AiSuggestionStripComponent
import org.fxboomk.fcitx5.android.input.predict.LlmClient
import org.fxboomk.fcitx5.android.input.predict.LlmOutputMode
import org.fxboomk.fcitx5.android.input.predict.LlmPredictionBackend
import org.fxboomk.fcitx5.android.input.predict.LlmPredictor
import org.fxboomk.fcitx5.android.input.predict.LlmPrefs
import org.fxboomk.fcitx5.android.input.predict.LlmTaskMode
import org.fxboomk.fcitx5.android.input.wm.InputWindowManager
import org.fxboomk.fcitx5.android.testing.RequireDefaultImeRule
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.ui.main.keyboardtest.KeyboardTestDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    private val provider = Sink()
    private val providerId = "test:voice-session"
    private lateinit var input: InputView

    private class Sink : IVoiceInputProvider.Stub() {
        val packets = AtomicInteger()
        var ends = 0
        var endStreamFinal: String? = null
        var failEnd = false
        var deferReady = false
        lateinit var callback: IVoiceInputCallback
        val started get() = ::callback.isInitialized
        override fun isAvailable() = true
        override fun getPreferredConfig() = Bundle()
        override fun configure(params: Bundle?) = Unit
        override fun startSession(cb: IVoiceInputCallback) {
            callback = cb
            if (!deferReady) cb.onReady()
        }
        override fun feedAudio(pcm: ByteArray?, offset: Int, len: Int, ptsMs: Long) {
            if (len > 0) packets.incrementAndGet()
        }
        override fun endStream() {
            ends++
            if (failEnd) error("test endStream failure")
            endStreamFinal?.let { callback.onSegmentFinal(it) }
            callback.onSessionEnded()
        }
        override fun cancelSession() = Unit
        override fun stopSession() = Unit
    }

    private fun onMain(block: () -> Unit) {
        // Rethrow on the test thread so a failed UI assertion still runs the fixture's finally blocks.
        var failure: Throwable? = null
        instrumentation.runOnMainSync { failure = runCatching(block).exceptionOrNull() }
        failure?.let { throw it }
    }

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

    private fun withVoiceIme(block: (MainActivity, KeyboardTestDialog) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("testMicrophone") == "true")
        assumeTrue(manager.hasAudioPermission(context))
        val prefs = AppPrefs.getInstance().keyboard
        val preferred = prefs.preferredVoiceInput
        val behavior = prefs.spaceKeyLongPressBehavior
        val oldProvider = preferred.getValue()
        val oldBehavior = behavior.getValue()
        val llm = PreferenceManager.getDefaultSharedPreferences(context)
        val enabled = llm.all[LlmPrefs.KEY_ENABLED] as? Boolean
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        var dialog: KeyboardTestDialog? = null
        try {
            onMain {
                // Disable automatic predictions before opening the editor, even on configured devices.
                llm.edit().putBoolean(LlmPrefs.KEY_ENABLED, false).apply()
                VoiceInputProviderRegistry.register(
                    VoiceInputProviderRegistry.Entry(providerId, providerId, context.packageName, provider)
                )
                preferred.setValue(providerId)
                behavior.setValue(SpaceLongPressBehavior.VoiceHold)
                dialog = KeyboardTestDialog(activity).also { it.show() }
            }
            await("IME missing") {
                val view = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
                    .filterIsInstance<InputView>().firstOrNull { it.isShown } ?: return@await false
                input = view
                view.service.currentInputEditorInfo?.fieldId == R.id.keyboard_test_input &&
                    view.allViews.any { it.isShown && it.tag == R.id.button_space && it.width > 0 && it.height > 0 }
            }
            block(activity, requireNotNull(dialog))
        } finally {
            onMain {
                if (manager.isActive()) manager.stop(context)
                VoiceInputProviderRegistry.unregister(providerId)
                preferred.setValue(oldProvider)
                behavior.setValue(oldBehavior)
                dialog?.dismiss()
                activity.finish()
                llm.edit().apply {
                    if (enabled == null) remove(LlmPrefs.KEY_ENABLED) else putBoolean(LlmPrefs.KEY_ENABLED, enabled)
                }.apply()
                assertFalse(manager.isActive())
            }
        }
    }

    private fun button(label: Int): View? {
        val description = input.context.getString(label)
        return input.allViews.firstOrNull { it.isShown && it.contentDescription == description }
    }

    private fun waveShown() = input.allViews.any { it is VoiceWaveView && it.isShown }
    private fun spaceKey() = input.allViews.firstOrNull { it.tag == R.id.button_space && it.isShown }

    private fun translateActionLabel() =
        if (canUseVoiceAi(input.service)) R.string.gesture_action_translate else R.string.voice_action_retract

    private fun polishActionLabel() =
        if (canUseVoiceAi(input.service)) R.string.gesture_action_polish else R.string.voice_action_send

    private fun keyboardRestored() = manager.actionState.value == null && spaceKey() != null &&
        button(R.string.voice_action_finish) == null &&
        button(R.string.voice_action_pause) == null &&
        button(R.string.voice_action_resume) == null && button(R.string.gesture_action_translate) == null &&
        button(R.string.gesture_action_polish) == null && button(R.string.voice_action_retract) == null &&
        button(R.string.voice_action_send) == null

    private fun awaitEnd() = await("session or waveform still active, or keyboard not restored") {
        !manager.isActive() && !waveShown() && keyboardRestored()
    }

    private fun startToolbar() {
        val windows = InputView::class.java.getDeclaredField("windowManager")
            .apply { isAccessible = true }.get(input) as InputWindowManager
        VoiceInputAction.execute(input.context, input.service, input.fcitx, windows, null, null)
    }

    private fun View.pointOnScreen(xFraction: Float, yFraction: Float): Pair<Float, Float> {
        val xy = IntArray(2)
        getLocationOnScreen(xy)
        return xy[0] + width * xFraction to xy[1] + height * yFraction
    }

    private fun View.centerOnScreen() = pointOnScreen(0.5f, 0.5f)

    // Keep the same pointer and raw screen coordinates even if the original key is now covered.
    private inner class Finger {
        private var down = 0L
        private var point = 0f to 0f

        fun sendAt(action: Int, position: Pair<Float, Float>) {
            point = position
            send(action)
        }

        fun send(action: Int, target: View? = null, second: View? = null) {
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) down = now
            if (target != null) point = target.centerOnScreen()
            val origin = IntArray(2)
            input.getLocationOnScreen(origin)
            val points = listOfNotNull(point, second?.centerOnScreen())
            val properties = Array(points.size) { index ->
                MotionEvent.PointerProperties().apply { id = index; toolType = MotionEvent.TOOL_TYPE_FINGER }
            }
            val coords = Array(points.size) { index ->
                MotionEvent.PointerCoords().apply {
                    x = points[index].first
                    y = points[index].second
                    pressure = 1f
                    size = 1f
                }
            }
            val event = MotionEvent.obtain(
                down, now, action, points.size, properties, coords, 0, 0, 1f, 1f,
                0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0
            )
            try {
                event.offsetLocation(-origin[0].toFloat(), -origin[1].toFloat())
                input.dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }

        fun tap(label: Int) {
            send(MotionEvent.ACTION_DOWN, requireNotNull(button(label)))
            send(MotionEvent.ACTION_UP)
        }
    }

    private fun laidOutAction(label: Int) = (button(label) as? Button)?.takeIf {
        it.isLaidOut && !it.isLayoutRequested && it.width > 0 && it.height > 0 && it.layout != null
    }

    private enum class IconPosition(val index: Int) { Left(0), Top(1), Right(2) }

    private fun assertActionLabel(action: Button, icon: IconPosition) {
        val label = action.contentDescription.toString()
        action.compoundDrawables.forEachIndexed { index, drawable ->
            if (index == icon.index) assertTrue("$label needs a $icon icon", drawable?.bounds?.isEmpty == false)
            else assertNull("$label has an extra icon at $index", drawable)
        }
        assertEquals(label, action.text.toString())
        val layout = requireNotNull(action.layout)
        assertEquals(label, 1, layout.lineCount)
        assertEquals(label, 0, layout.getEllipsisCount(0))
        assertEquals(label, label.length, layout.getLineEnd(0))
        val availableWidth = action.width - action.compoundPaddingLeft - action.compoundPaddingRight
        val availableHeight = action.height - action.compoundPaddingTop - action.compoundPaddingBottom
        val lineWidth = layout.getLineWidth(0)
        assertTrue("$label needs $lineWidth px, has $availableWidth px", lineWidth <= availableWidth)
        assertTrue("$label needs ${layout.height} px vertically, has $availableHeight px", layout.height <= availableHeight)
    }

    private fun assertSelectedAction(action: Button) {
        assertTrue("${action.contentDescription} must stay selected under the holding finger", action.isSelected)
        val surface = (action.background as RippleDrawable).getDrawable(0) as ShapeDrawable
        assertEquals(input.theme.accentKeyBackgroundColor, surface.paint.color)
        assertEquals(input.theme.accentKeyTextColor, action.currentTextColor)
        val icon = action.compoundDrawables.firstNotNullOf { it }
        val expectedIcon = requireNotNull(icon.constantState).newDrawable().mutate().apply {
            bounds = icon.bounds
            setTint(input.theme.accentKeyTextColor)
        }
        val actual = Bitmap.createBitmap(icon.bounds.width(), icon.bounds.height(), Bitmap.Config.ARGB_8888)
        val expected = Bitmap.createBitmap(actual.width, actual.height, Bitmap.Config.ARGB_8888)
        try {
            icon.draw(Canvas(actual))
            expectedIcon.draw(Canvas(expected))
            assertTrue("selected icon must use accent text color", actual.sameAs(expected))
        } finally {
            actual.recycle()
            expected.recycle()
        }
    }

    private fun keyboardFinishReady(): Boolean {
        val finish = laidOutAction(R.string.voice_action_finish) ?: return false
        assertTrue("finish must be on the keyboard", finish.parent is VoiceActionPanel)
        assertTrue("finish must be tappable", finish.isEnabled && finish.isClickable)
        assertActionLabel(finish, IconPosition.Left)
        return true
    }

    private fun awaitActions(trigger: VoiceInputTrigger, paused: Boolean = false, afterPackets: Int = 0) {
        await("voice actions not ready for $trigger, paused=$paused, packets must exceed $afterPackets") {
            val state = manager.actionState.value ?: return@await false
            val ready = state.trigger == trigger && state.paused == paused && !state.finishOnly &&
                manager.isActive() && waveShown() && provider.packets.get() > afterPackets
            if (!ready) return@await false
            val aiAvailable = canUseVoiceAi(input.service)
            val leftLabel = if (aiAvailable) R.string.gesture_action_translate else R.string.voice_action_retract
            val rightLabel = if (aiAvailable) R.string.gesture_action_polish else R.string.voice_action_send
            val left = laidOutAction(leftLabel) ?: return@await false
            val centerLabel = if (paused) R.string.voice_action_resume else R.string.voice_action_pause
            val middle = laidOutAction(centerLabel) ?: return@await false
            val right = laidOutAction(rightLabel) ?: return@await false
            if (trigger == VoiceInputTrigger.ToolbarTap) {
                if (!keyboardFinishReady()) return@await false
            } else {
                assertNull(button(R.string.voice_action_finish))
            }
            if (trigger == VoiceInputTrigger.SpaceHold && !paused) {
                val hint = button(R.string.voice_action_release_to_end) as? TextView ?: return@await false
                if (!hint.isLaidOut || hint.isLayoutRequested) return@await false
                assertEquals(input.context.getString(R.string.voice_action_release_to_end), hint.text.toString())
            } else {
                assertNull(button(R.string.voice_action_release_to_end))
            }
            if (trigger == VoiceInputTrigger.ToolbarTap) {
                for (action in listOf(left, middle, right)) assertFalse(action.isSelected)
            }
            assertActionLabel(left, IconPosition.Right)
            assertActionLabel(middle, IconPosition.Top)
            assertActionLabel(right, IconPosition.Left)
            assertEquals("pause/resume must be round", middle.width, middle.height)
            assertTrue("pause/resume should be smaller than the side actions", middle.height < minOf(left.height, right.height))
            assertTrue(left.centerOnScreen().first < middle.centerOnScreen().first)
            assertTrue(middle.centerOnScreen().first < right.centerOnScreen().first)
            val panel = input.allViews.filterIsInstance<VoiceActionPanel>().single { it.isShown }
            assertEquals(panel.pointOnScreen(0f, 0f).first, left.pointOnScreen(0f, 0f).first, 0f)
            assertEquals(panel.pointOnScreen(1f, 0f).first, right.pointOnScreen(1f, 0f).first, 0f)
            val panelMidY = panel.centerOnScreen().second
            val spaceY = requireNotNull(spaceKey()).centerOnScreen().second
            for (action in listOf(left, middle, right)) {
                val y = action.centerOnScreen().second
                assertTrue(
                    "${action.contentDescription} should be in the lower half above space",
                    y > panelMidY && y < spaceY
                )
            }
            assertTrue("pause overlaps the hold point", middle.pointOnScreen(0.5f, 1f).second < spaceY)
            assertTrue(middle.isEnabled)
            assertNull(button(if (paused) R.string.voice_action_pause else R.string.voice_action_resume))
            true
        }
    }

    private fun pauseHeldSpaceAndRelease(finger: Finger) {
        onMain {
            finger.send(MotionEvent.ACTION_MOVE, requireNotNull(button(R.string.voice_action_pause)))
            val state = requireNotNull(manager.actionState.value)
            assertFalse("pause must wait for the holding finger to release", state.paused)
            assertEquals(VoiceInputTrigger.SpaceHold, state.trigger)
        }
        // The selected button only performs its action when the original pointer is lifted.
        onMain {
            assertTrue(requireNotNull(button(R.string.voice_action_pause)).isSelected)
            finger.send(MotionEvent.ACTION_UP)
        }
        awaitActions(VoiceInputTrigger.ToolbarTap, paused = true)
        onMain {
            finger.send(MotionEvent.ACTION_MOVE)
            assertTrue(requireNotNull(manager.actionState.value).paused)
            finger.send(MotionEvent.ACTION_MOVE, requireNotNull(button(translateActionLabel())))
            finger.send(MotionEvent.ACTION_MOVE, requireNotNull(button(R.string.voice_action_resume)))
            assertTrue(requireNotNull(manager.actionState.value).paused)
            finger.send(MotionEvent.ACTION_UP)
        }
        instrumentation.waitForIdleSync()
        awaitActions(VoiceInputTrigger.ToolbarTap, paused = true)
        val pausedPackets = provider.packets.get()
        SystemClock.sleep(350) // Observe several capture intervals after releasing the space key.
        assertEquals(pausedPackets, provider.packets.get())
        onMain {
            assertTrue(manager.isActive())
            val state = requireNotNull(manager.actionState.value)
            assertTrue(state.paused)
            assertEquals(VoiceInputTrigger.ToolbarTap, state.trigger)
            assertEquals(0, provider.ends)
        }
    }

    @Test
    fun onlyHoldingFingerCanSlideToPauseAndReleaseKeepsHandsFreeUntilResumeTap() = withVoiceIme { _, dialog ->
        val finger = Finger()
        onMain { finger.send(MotionEvent.ACTION_DOWN, requireNotNull(spaceKey())) }
        awaitActions(VoiceInputTrigger.SpaceHold)
        onMain {
            val pause = requireNotNull(button(R.string.voice_action_pause))
            val outside = requireNotNull(button(translateActionLabel()))
            val index = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            finger.send(MotionEvent.ACTION_POINTER_DOWN or index, second = outside)
            finger.send(MotionEvent.ACTION_MOVE, second = pause)
            assertFalse("another finger must not select pause", pause.isSelected)
            assertFalse(requireNotNull(manager.actionState.value).paused)
            finger.send(MotionEvent.ACTION_POINTER_UP or index, second = pause)
            assertFalse(pause.isSelected)
            assertFalse(requireNotNull(manager.actionState.value).paused)
        }
        pauseHeldSpaceAndRelease(finger)
        val pausedPackets = provider.packets.get()
        onMain {
            assertEquals("", dialog.panel.input.text.toString())
            finger.tap(R.string.voice_action_resume)
        }
        awaitActions(VoiceInputTrigger.ToolbarTap, afterPackets = pausedPackets)
        onMain {
            finger.send(MotionEvent.ACTION_DOWN, requireNotNull(button(translateActionLabel())))
            finger.send(MotionEvent.ACTION_MOVE, requireNotNull(button(R.string.voice_action_pause)))
            finger.send(MotionEvent.ACTION_UP)
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertFalse(requireNotNull(manager.actionState.value).paused)
            finger.tap(R.string.voice_action_finish)
        }
        awaitEnd()
        assertEquals(1, provider.ends)
        onMain { assertEquals("", dialog.panel.input.text.toString()) }
    }

    @Test
    fun keyboardFinishAfterSpacePauseCommitsOnlyTheLatestPartialOnce() = withVoiceIme { _, dialog ->
        val editor = dialog.panel.input
        val finger = Finger()
        dictate(editor, finger)
        pauseHeldSpaceAndRelease(finger)
        onMain {
            provider.callback.onPartialResult("迟到的中间结果")
            provider.callback.onSegmentFinal("迟到的最终结果")
        }
        instrumentation.waitForIdleSync()
        awaitText(editor, "前文今天天气好", "后文")
        onMain { finger.tap(R.string.voice_action_finish) }
        awaitEnd()
        instrumentation.waitForIdleSync()
        awaitText(editor, "前文今天天气好", "后文")
        onMain {
            assertEquals(1, provider.ends)
            val text = requireNotNull(editor.text)
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(text))
            assertEquals(-1, BaseInputConnection.getComposingSpanEnd(text))
        }
    }

    @Test
    fun pausedToolbarCommitsEndStreamFinalOnceWithoutPartial() =
        verifyPausedEndStreamFinal(VoiceInputTrigger.ToolbarTap)

    @Test
    fun pausedSpaceHoldCommitsEndStreamFinalOnceWithoutPartial() =
        verifyPausedEndStreamFinal(VoiceInputTrigger.SpaceHold)

    private fun verifyPausedEndStreamFinal(trigger: VoiceInputTrigger) = withVoiceIme { _, dialog ->
        val editor = dialog.panel.input
        val finger = Finger()
        onMain {
            provider.endStreamFinal = "最终结果"
            if (trigger == VoiceInputTrigger.ToolbarTap) startToolbar()
            else finger.send(MotionEvent.ACTION_DOWN, requireNotNull(spaceKey()))
        }
        awaitActions(trigger)
        if (trigger == VoiceInputTrigger.ToolbarTap) {
            onMain { finger.tap(R.string.voice_action_pause) }
            awaitActions(trigger, paused = true)
        } else {
            pauseHeldSpaceAndRelease(finger)
        }
        onMain {
            assertFalse(requireNotNull(manager.actionState.value).hasText)
            assertEquals("", editor.text.toString())
            assertEquals(0, provider.ends)
            finger.tap(R.string.voice_action_finish)
        }
        awaitCommittedText(editor, "最终结果")
    }

    private fun awaitCommittedText(editor: EditText, expected: String) {
        awaitEnd()
        instrumentation.waitForIdleSync()
        awaitText(editor, expected, "")
        onMain {
            assertEquals(1, provider.ends)
            val text = requireNotNull(editor.text)
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(text))
            assertEquals(-1, BaseInputConnection.getComposingSpanEnd(text))
        }
    }

    @Test
    fun matchingFinalWhilePausedPreservesPreviewAndStartsNewSegmentOnResume() = withVoiceIme { _, dialog ->
        val editor = dialog.panel.input
        val finger = Finger()
        onMain { startToolbar() }
        awaitActions(VoiceInputTrigger.ToolbarTap)
        onMain { provider.callback.onPartialResult("第一段") }
        awaitText(editor, "第一段", "")
        onMain { finger.tap(R.string.voice_action_pause) }
        awaitActions(VoiceInputTrigger.ToolbarTap, paused = true)
        onMain { provider.callback.onSegmentFinal("第一段") }
        instrumentation.waitForIdleSync()
        awaitText(editor, "第一段", "")
        val before = provider.packets.get()
        onMain {
            assertTrue(requireNotNull(manager.actionState.value).paused)
            val text = requireNotNull(editor.text)
            assertEquals(0, BaseInputConnection.getComposingSpanStart(text))
            assertEquals(text.length, BaseInputConnection.getComposingSpanEnd(text))
            finger.tap(R.string.voice_action_resume)
        }
        awaitActions(VoiceInputTrigger.ToolbarTap, afterPackets = before)
        onMain { provider.callback.onPartialResult("第二段") }
        awaitText(editor, "第一段第二段", "")
        onMain { finger.tap(R.string.voice_action_finish) }
        awaitCommittedText(editor, "第一段第二段")
    }

    @Test
    fun physicalCandidateBarExpandsForToolbarFinishAndCollapsesAfterTap() = withVoiceIme { _, dialog ->
        fun collapsed(): Boolean {
            val window = requireNotNull(input.findViewById<View>(R.id.input_window))
            return input.isPhysicalCandidateBarMode && window.visibility == View.INVISIBLE && window.height == 1
        }
        var wasFloating = false
        try {
            onMain {
                wasFloating = input.isFloating
                input.setPhysicalCandidateBarMode(true)
            }
            await("physical keyboard window did not collapse") { collapsed() }
            onMain { startToolbar() }
            await("finish unavailable in physical candidate bar mode") {
                input.isPhysicalCandidateBarMode && manager.isActive() && provider.packets.get() > 0 &&
                    manager.actionState.value?.trigger == VoiceInputTrigger.ToolbarTap && keyboardFinishReady()
            }
            onMain {
                Finger().tap(R.string.voice_action_finish)
            }
            await("physical keyboard window did not collapse after finish") {
                !manager.isActive() && manager.actionState.value == null && !waveShown() &&
                    button(R.string.voice_action_finish) == null && collapsed()
            }
            onMain {
                assertEquals(1, provider.ends)
                assertEquals("", dialog.panel.input.text.toString())
            }
        } finally {
            onMain {
                input.setPhysicalCandidateBarMode(false)
                if (wasFloating && !input.isFloating) input.toggleFloatingMode(persist = false)
            }
        }
        awaitEnd()
    }

    @Test
    fun releasingSpaceWithoutPauseStillFinishesRecording() = withVoiceIme { _, dialog ->
        val finger = Finger()
        lateinit var spaceCenter: Pair<Float, Float>
        onMain {
            val space = requireNotNull(spaceKey())
            spaceCenter = space.centerOnScreen()
            finger.send(MotionEvent.ACTION_DOWN, space)
        }
        awaitActions(VoiceInputTrigger.SpaceHold)
        onMain {
            val hint = requireNotNull(button(R.string.voice_action_release_to_end))
            assertEquals(spaceCenter.first, hint.centerOnScreen().first, 1f)
            assertEquals(spaceCenter.second, hint.centerOnScreen().second, 1f)
            finger.send(MotionEvent.ACTION_UP)
        }
        awaitEnd()
        assertEquals(1, provider.ends)
        onMain {
            assertEquals("", dialog.panel.input.text.toString())
            assertNull(button(R.string.voice_action_release_to_end))
        }
    }

    @Test
    fun keyboardFinishWhileToolbarIsLoadingIgnoresLateReadyForCapture() = withVoiceIme { _, dialog ->
        onMain {
            provider.deferReady = true
            startToolbar()
        }
        await("keyboard finish unavailable while the provider is loading") {
            val state = manager.actionState.value ?: return@await false
            provider.started && manager.isActive() && state.trigger == VoiceInputTrigger.ToolbarTap &&
                state.finishOnly && keyboardFinishReady()
        }
        onMain {
            assertFalse(button(R.string.voice_action_pause)?.isEnabled == true)
            assertNull(button(R.string.voice_action_resume))
            assertEquals(0, provider.packets.get())
            Finger().tap(R.string.voice_action_finish)
        }
        // Let the posted click run before releasing the provider's pending callback.
        await("finish did not dismiss the loading controls") { keyboardRestored() }
        onMain {
            assertEquals(0, provider.ends)
            provider.callback.onReady()
        }
        awaitEnd()
        instrumentation.waitForIdleSync()
        onMain {
            assertEquals(1, provider.ends)
            assertEquals(0, provider.packets.get())
            assertFalse(manager.isActive())
            assertFalse(waveShown())
            assertTrue(keyboardRestored())
            assertEquals("", dialog.panel.input.text.toString())
        }
    }

    private fun awaitText(editor: EditText, before: String, after: String) {
        await("unexpected dictation text or cursor position") {
            val cursor = input.service.currentInputSelection
            editor.text.toString() == before + after && editor.selectionStart == before.length &&
                editor.selectionEnd == before.length && cursor.start == before.length && cursor.end == before.length
        }
    }

    private fun dictate(editor: EditText, hold: Finger? = null) {
        onMain {
            editor.setText("前文后文")
            editor.setSelection(2)
        }
        awaitText(editor, "前文", "后文")
        onMain {
            if (hold == null) startToolbar()
            else hold.send(MotionEvent.ACTION_DOWN, requireNotNull(spaceKey()))
        }
        awaitActions(if (hold == null) VoiceInputTrigger.ToolbarTap else VoiceInputTrigger.SpaceHold)
        onMain {
            assertNull(manager.takeTextForAction(input.service))
            assertTrue(manager.isActive())
            provider.callback.onPartialResult("今")
        }
        awaitText(editor, "前文今", "后文")
        onMain {
            provider.callback.onPartialResult("今天")
            provider.callback.onSegmentFinal("今天")
            provider.callback.onPartialResult("天")
            provider.callback.onPartialResult("天气好")
        }
        awaitText(editor, "前文今天天气好", "后文")
        await("partial text unavailable for actions") { manager.actionState.value?.hasText == true }
    }

    @Test
    fun disabledAiLeavesDictationIntactAndToolbarPauseStillWorks() = withVoiceIme { _, dialog ->
        val editor = dialog.panel.input
        val finger = Finger()
        dictate(editor)
        onMain {
            assertFalse(canUseVoiceAi(input.service))
            assertNull(button(R.string.gesture_action_translate))
            assertNull(button(R.string.gesture_action_polish))
            assertTrue(requireNotNull(button(R.string.voice_action_retract)).isEnabled)
            assertTrue(requireNotNull(button(R.string.voice_action_send)).isEnabled)
            assertFalse(requestVoiceAiAction(input, AiCandidateAction.Translate))
            assertFalse(requestVoiceAiAction(input, AiCandidateAction.Polish))
            assertTrue(manager.isActive())
            finger.send(MotionEvent.ACTION_DOWN, requireNotNull(button(R.string.voice_action_retract)))
            finger.send(MotionEvent.ACTION_MOVE, requireNotNull(button(R.string.voice_action_pause)))
            assertFalse(requireNotNull(manager.actionState.value).paused)
            finger.send(MotionEvent.ACTION_UP)
        }
        instrumentation.waitForIdleSync()
        onMain { assertFalse(requireNotNull(manager.actionState.value).paused) }
        fun tapRoundButton(label: Int, paused: Boolean) {
            onMain {
                val center = requireNotNull(button(label))
                finger.sendAt(MotionEvent.ACTION_DOWN, center.pointOnScreen(0.05f, 0.05f))
                finger.send(MotionEvent.ACTION_UP)
            }
            instrumentation.waitForIdleSync()
            onMain {
                val state = requireNotNull(manager.actionState.value)
                assertEquals("corner outside the circle triggered a tap", paused, state.paused)
                finger.tap(label)
            }
        }
        tapRoundButton(R.string.voice_action_pause, paused = false)
        awaitActions(VoiceInputTrigger.ToolbarTap, paused = true)
        awaitText(editor, "前文今天天气好", "后文")
        val before = provider.packets.get()
        tapRoundButton(R.string.voice_action_resume, paused = true)
        awaitActions(VoiceInputTrigger.ToolbarTap, afterPackets = before)
        onMain { finger.tap(R.string.voice_action_finish) }
        awaitEnd()
        awaitText(editor, "前文今天天气好", "后文")
    }

    @Test
    fun unavailableAiRetractButtonRemovesTheVoicePreview() = withVoiceIme { _, dialog ->
        val editor = dialog.panel.input
        val finger = Finger()
        dictate(editor)
        onMain {
            assertFalse(canUseVoiceAi(input.service))
            assertTrue(requireNotNull(button(R.string.voice_action_retract)).isEnabled)
            finger.tap(R.string.voice_action_retract)
        }
        awaitEnd()
        awaitText(editor, "前文", "后文")
    }

    @Test
    fun unavailableAiSendButtonCommitsTheVoicePreview() = withVoiceIme { _, dialog ->
        val editor = dialog.panel.input
        val finger = Finger()
        dictate(editor)
        onMain {
            assertFalse(canUseVoiceAi(input.service))
            assertTrue(requireNotNull(button(R.string.voice_action_send)).isEnabled)
            finger.tap(R.string.voice_action_send)
        }
        awaitEnd()
        awaitText(editor, "前文今天天气好", "后文")
        onMain {
            assertEquals(1, provider.ends)
            val text = requireNotNull(editor.text)
            assertEquals(-1, BaseInputConnection.getComposingSpanStart(text))
            assertEquals(-1, BaseInputConnection.getComposingSpanEnd(text))
        }
    }

    private class VoiceBackend(val answer: String) : LlmPredictionBackend {
        val calls = AtomicInteger()
        @Volatile var request: LlmPredictor.Request? = null

        override suspend fun predict(
            config: LlmPrefs.Config,
            request: LlmPredictor.Request,
            onPartialText: ((String) -> Unit)?
        ): LlmClient.PredictionResponse {
            calls.incrementAndGet()
            this.request = request
            return LlmClient.PredictionResponse(listOf(answer), "")
        }
    }

    // Same injection point as GestureEditingIntegrationTest. Both runtimes stay in process.
    private fun withFakeModel(backend: VoiceBackend, block: () -> Unit) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val keys = listOf(
            LlmPrefs.KEY_ENABLED, LlmPrefs.KEY_AUTO_PREDICT_ENABLED, LlmPrefs.KEY_PROVIDER, LlmPrefs.KEY_RUNTIME,
            LlmPrefs.KEY_BASE_URL, LlmPrefs.KEY_ENABLED_BASE_URLS, LlmPrefs.KEY_MODEL,
            LlmPrefs.KEY_PREDICTION_DISPLAY_MODE
        )
        val originals = prefs.all.filterKeys { it in keys }
        val strip = InputView::class.java.getDeclaredField("aiSuggestionStrip")
            .apply { isAccessible = true }.get(input) as AiSuggestionStripComponent
        val delegate = strip.javaClass.getDeclaredField("predictor\$delegate").apply { isAccessible = true }
        val created = strip.javaClass.getDeclaredField("predictorCreated").apply { isAccessible = true }
        val originalDelegate = delegate.get(strip)
        val originalCreated = created.getBoolean(strip)
        val predictor = LlmPredictor(context, remoteBackend = backend, localBackend = backend)
        val endpoint = "http://127.0.0.1:1/v1"
        try {
            onMain {
                strip.dismissVisibleSuggestions()
                delegate.set(strip, lazyOf(predictor))
                created.setBoolean(strip, true)
                prefs.edit().putBoolean(LlmPrefs.KEY_ENABLED, true)
                    .putBoolean(LlmPrefs.KEY_AUTO_PREDICT_ENABLED, false)
                    .putString(LlmPrefs.KEY_RUNTIME, LlmPrefs.Runtime.Remote.value)
                    .putString(LlmPrefs.KEY_PROVIDER, LlmPrefs.Provider.Custom.value)
                    .putString(LlmPrefs.KEY_BASE_URL, endpoint)
                    .putStringSet(LlmPrefs.KEY_ENABLED_BASE_URLS, setOf(endpoint))
                    .putString(LlmPrefs.KEY_MODEL, "test-voice-model")
                    .putString(LlmPrefs.KEY_PREDICTION_DISPLAY_MODE, LlmPrefs.PredictionDisplayMode.FloatingWindow.value)
                    .apply()
                assertTrue(canUseVoiceAi(input.service))
            }
            block()
        } finally {
            onMain {
                strip.dismissVisibleSuggestions()
                predictor.close()
                val edit = prefs.edit()
                keys.forEach { key ->
                    when (val value = originals[key]) {
                        is Boolean -> edit.putBoolean(key, value)
                        is String -> edit.putString(key, value)
                        is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
                        else -> edit.remove(key)
                    }
                }
                edit.apply()
                delegate.set(strip, originalDelegate)
                created.setBoolean(strip, originalCreated)
            }
        }
    }

    private fun verifyVoiceAi(label: Int, answer: String, task: LlmTaskMode, output: LlmOutputMode) =
        withVoiceIme { _, dialog ->
            val editor = dialog.panel.input
            val backend = VoiceBackend(answer)
            withFakeModel(backend) {
                val hold = if (label == R.string.gesture_action_polish) Finger() else null
                dictate(editor, hold)
                await("AI action still disabled") { button(label)?.isEnabled == true }
                if (hold == null) {
                    val finger = Finger()
                    onMain {
                        finger.send(MotionEvent.ACTION_DOWN, requireNotNull(button(R.string.voice_action_pause)))
                        finger.send(MotionEvent.ACTION_MOVE, requireNotNull(button(label)))
                        finger.send(MotionEvent.ACTION_UP)
                    }
                    instrumentation.waitForIdleSync()
                    onMain {
                        assertEquals(0, backend.calls.get())
                        assertFalse(requireNotNull(manager.actionState.value).paused)
                        // The outer top corner is above the visible translation arc.
                        val translate = requireNotNull(button(label))
                        finger.sendAt(MotionEvent.ACTION_DOWN, translate.pointOnScreen(0.05f, 0.05f))
                        finger.send(MotionEvent.ACTION_UP)
                    }
                    instrumentation.waitForIdleSync()
                }
                onMain {
                    if (hold == null) {
                        assertTrue("transparent corner triggered translation", manager.isActive())
                        assertEquals(0, backend.calls.get())
                        Finger().tap(label)
                    } else {
                        val polish = requireNotNull(button(label))
                        hold.send(MotionEvent.ACTION_MOVE) // Still on the original space key.
                        assertFalse(requireNotNull(manager.actionState.value).paused)
                        // Slide through the transparent lower inner corner into the visible arc.
                        hold.sendAt(MotionEvent.ACTION_MOVE, polish.pointOnScreen(0.05f, 0.95f))
                        assertTrue("transparent corner triggered polishing", manager.isActive())
                        assertFalse(requireNotNull(manager.actionState.value).paused)
                        assertEquals(0, backend.calls.get())
                        hold.send(MotionEvent.ACTION_MOVE, polish)
                        assertTrue("polish must be selected before release", polish.isSelected)
                        assertEquals(0, backend.calls.get())
                        hold.send(MotionEvent.ACTION_UP)
                    }
                }
                await("missing voice result preview") {
                    val state = input.currentAiSuggestionPresentationState()
                    state.isPanelOpen && !state.isLoading && state.singleTextCommitText == answer
                }
                val request = requireNotNull(backend.request)
                assertEquals(1, backend.calls.get())
                assertEquals("今天天气好", request.beforeCursor)
                assertEquals("", request.recentCommittedText)
                assertEquals("", request.historyText)
                assertEquals(task, request.taskMode)
                assertEquals(output, request.outputMode)
                onMain {
                    assertFalse(manager.isActive())
                    assertNull(manager.actionState.value)
                    assertEquals("前文今天天气好后文", editor.text.toString())
                    input.commitAiSuggestionFromUi(answer)
                }
                await("confirmation did not replace only the dictated range") {
                    editor.text.toString() == "前文${answer}后文"
                }
                awaitEnd()
            }
        }

    @Test
    fun translationPreviewsOnlyCurrentDictationUntilConfirmed() = verifyVoiceAi(
        R.string.gesture_action_translate, "Lovely weather today", LlmTaskMode.Translate, LlmOutputMode.Suggestions
    )

    @Test
    fun polishPreviewsOnlyCurrentDictationUntilConfirmed() = verifyVoiceAi(
        R.string.gesture_action_polish, "今日天气晴好", LlmTaskMode.Completion, LlmOutputMode.LongForm
    )

    @Test
    fun heldFingerMustReenterTranslationAfterTextEnablesIt() = withVoiceIme { _, dialog ->
        val editor = dialog.panel.input
        val backend = VoiceBackend("Lovely weather today")
        val finger = Finger()
        val label = R.string.gesture_action_translate
        withFakeModel(backend) {
            onMain { finger.send(MotionEvent.ACTION_DOWN, requireNotNull(spaceKey())) }
            awaitActions(VoiceInputTrigger.SpaceHold)
            onMain {
                val translate = requireNotNull(button(label))
                assertFalse(translate.isEnabled)
                finger.send(MotionEvent.ACTION_MOVE, translate)
                assertFalse("disabled translation must not be selected", translate.isSelected)
                provider.callback.onPartialResult("今天天气好")
            }
            awaitText(editor, "今天天气好", "")
            await("translation was not enabled by the partial") { button(label)?.isEnabled == true }
            onMain {
                val index = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
                val pause = requireNotNull(button(R.string.voice_action_pause))
                finger.send(MotionEvent.ACTION_POINTER_DOWN or index, second = requireNotNull(spaceKey()))
                finger.send(MotionEvent.ACTION_MOVE, second = pause)
                finger.send(MotionEvent.ACTION_POINTER_UP or index, second = pause)
                finger.send(MotionEvent.ACTION_MOVE) // The holding finger has not moved since translation was disabled.
            }
            instrumentation.waitForIdleSync()
            onMain {
                assertEquals(0, backend.calls.get())
                assertTrue(manager.isActive())
                assertEquals(VoiceInputTrigger.SpaceHold, requireNotNull(manager.actionState.value).trigger)
                finger.send(MotionEvent.ACTION_MOVE, requireNotNull(spaceKey()))
                assertTrue(manager.isActive())
                finger.send(MotionEvent.ACTION_MOVE, requireNotNull(button(label)))
                assertTrue(requireNotNull(button(label)).isSelected)
                assertEquals(0, backend.calls.get())
                finger.send(MotionEvent.ACTION_UP)
            }
            await("reentering translation did not open the preview") {
                input.currentAiSuggestionPresentationState().singleTextCommitText == backend.answer
            }
            awaitEnd()
            assertEquals(1, backend.calls.get())
            val request = requireNotNull(backend.request)
            assertEquals(LlmTaskMode.Translate, request.taskMode)
            assertEquals("今天天气好", request.beforeCursor)
            awaitText(editor, "今天天气好", "")
        }
    }

    @Test
    fun failedTranslationAfterCursorMoveStillAllowsSlidingToPause() = withVoiceIme { _, dialog ->
        val editor = dialog.panel.input
        val backend = VoiceBackend("Unexpected translation")
        val finger = Finger()
        val label = R.string.gesture_action_translate
        withFakeModel(backend) {
            onMain { finger.send(MotionEvent.ACTION_DOWN, requireNotNull(spaceKey())) }
            awaitActions(VoiceInputTrigger.SpaceHold)
            onMain { provider.callback.onSegmentFinal("第一段") }
            awaitText(editor, "第一段", "")
            await("translation unavailable") { button(label)?.isEnabled == true }
            // Invalidate the dictated range while keeping the action enabled and the original finger down.
            onMain { editor.setSelection(0) }
            awaitText(editor, "", "第一段")
            onMain {
                val translate = requireNotNull(button(label))
                assertTrue(translate.isEnabled)
                finger.send(MotionEvent.ACTION_MOVE, translate)
                assertTrue(manager.isActive())
                assertEquals(VoiceInputTrigger.SpaceHold, requireNotNull(manager.actionState.value).trigger)
                assertEquals(0, backend.calls.get())
            }
            SystemClock.sleep(200) // Selection must outlive the old 120 ms pressed flash.
            onMain {
                val translate = requireNotNull(button(label)) as Button
                assertSelectedAction(translate)
                finger.send(MotionEvent.ACTION_MOVE, requireNotNull(spaceKey()))
                assertFalse("leaving translation must clear selection", translate.isSelected)
            }
            pauseHeldSpaceAndRelease(finger)
            onMain { finger.tap(R.string.voice_action_finish) }
            awaitEnd()
            assertEquals(0, backend.calls.get())
            assertEquals(1, provider.ends)
            awaitText(editor, "", "第一段")
        }
    }

    @Test
    fun movingCursorAfterPreviewCannotReplaceUnrelatedText() = withVoiceIme { _, dialog ->
        val editor = dialog.panel.input
        val backend = VoiceBackend("新候选")
        withFakeModel(backend) {
            dictate(editor)
            await("polish unavailable") { button(R.string.gesture_action_polish)?.isEnabled == true }
            onMain { Finger().tap(R.string.gesture_action_polish) }
            await("missing preview before cursor change") {
                input.currentAiSuggestionPresentationState().singleTextCommitText == backend.answer
            }
            onMain { editor.setSelection(0) }
            awaitText(editor, "", "前文今天天气好后文")
            onMain { input.commitAiSuggestionFromUi(backend.answer) }
            instrumentation.waitForIdleSync()
            onMain { assertEquals("前文今天天气好后文", editor.text.toString()) }
        }
    }

    @Test
    fun cancelledFailedAndSupersededHoldsRestoreTheLiveToolbar() = withVoiceIme { activity, dialog ->
        lateinit var space: View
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
                assertEquals(providerId, AppPrefs.getInstance().keyboard.preferredVoiceInput.getValue())
                touch(MotionEvent.ACTION_DOWN)
            }
            awaitActions(VoiceInputTrigger.SpaceHold, afterPackets = before)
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
            startToolbar()
            touch(MotionEvent.ACTION_UP)
            stale.onSessionEnded()
        }
        instrumentation.waitForIdleSync()
        awaitActions(VoiceInputTrigger.ToolbarTap)
        onMain {
            assertEquals(2, provider.ends)
            Finger().tap(R.string.voice_action_finish)
        }
        awaitEnd()
        assertEquals(3, provider.ends)

        hold()
        val otherField = View.generateViewId()
        onMain {
            val other = EditText(activity).apply { this.id = otherField }
            dialog.panel.addView(other)
            assertTrue(other.requestFocus())
        }
        await("editor change did not close the voice strip") {
            input.service.currentInputEditorInfo?.fieldId == otherField &&
                input.isShown && !manager.isActive() && !waveShown() && keyboardRestored()
        }
        onMain { touch(MotionEvent.ACTION_UP) }
    }
}
