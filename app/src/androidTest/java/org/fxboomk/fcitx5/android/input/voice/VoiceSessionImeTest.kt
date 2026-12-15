/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inspector.WindowInspector
import android.widget.EditText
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

    private fun finishButton() = button(R.string.voice_input_finish)
    private fun waveShown() = input.allViews.any { it is VoiceWaveView && it.isShown }
    private fun spaceKey() = input.allViews.firstOrNull { it.tag == R.id.button_space && it.isShown }

    private fun keyboardRestored() = manager.actionState.value == null && spaceKey() != null &&
        finishButton() == null && button(R.string.voice_action_finish) == null &&
        button(R.string.voice_action_pause) == null &&
        button(R.string.voice_action_resume) == null && button(R.string.gesture_action_translate) == null &&
        button(R.string.gesture_action_polish) == null

    private fun awaitEnd() = await("session or waveform still active, or keyboard not restored") {
        !manager.isActive() && !waveShown() && keyboardRestored()
    }

    private fun startToolbar() {
        val windows = InputView::class.java.getDeclaredField("windowManager")
            .apply { isAccessible = true }.get(input) as InputWindowManager
        VoiceInputAction.execute(input.context, input.service, input.fcitx, windows, null, null)
    }

    private fun View.centerOnScreen(): Pair<Float, Float> {
        val xy = IntArray(2)
        getLocationOnScreen(xy)
        return xy[0] + width / 2f to xy[1] + height / 2f
    }

    // Keep the same pointer and raw screen coordinates even if the original key is now covered.
    private inner class Finger {
        private var down = 0L
        private var point = 0f to 0f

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

    private fun awaitActions(trigger: VoiceInputTrigger) {
        await("voice actions not laid out for $trigger") {
            manager.actionState.value?.trigger == trigger && manager.isActive() && waveShown() &&
                provider.packets.get() > 0 && (finishButton() != null) == (trigger == VoiceInputTrigger.ToolbarTap) &&
                listOf(R.string.gesture_action_translate, R.string.voice_action_pause, R.string.gesture_action_polish)
                    .all { button(it)?.let { view -> view.width > 0 && view.height > 0 } == true }
        }
        onMain {
            val left = requireNotNull(button(R.string.gesture_action_translate))
            val middle = requireNotNull(button(R.string.voice_action_pause))
            val right = requireNotNull(button(R.string.gesture_action_polish))
            assertTrue(left.centerOnScreen().first < middle.centerOnScreen().first)
            assertTrue(middle.centerOnScreen().first < right.centerOnScreen().first)
            assertTrue(middle.isEnabled)
            assertNull(button(R.string.voice_action_resume))
        }
    }

    private fun pauseHeldSpaceAndRelease(finger: Finger) {
        onMain {
            finger.send(MotionEvent.ACTION_MOVE, requireNotNull(button(R.string.voice_action_pause)))
            val state = requireNotNull(manager.actionState.value)
            assertTrue("pause must take effect on MOVE", state.paused)
            assertEquals(VoiceInputTrigger.ToolbarTap, state.trigger)
        }
        await("missing hands-free actions before release") {
            button(R.string.voice_action_resume) != null && finishButton() != null
        }
        onMain {
            finger.send(MotionEvent.ACTION_MOVE)
            assertTrue(requireNotNull(manager.actionState.value).paused)
            finger.send(MotionEvent.ACTION_MOVE, requireNotNull(button(R.string.gesture_action_translate)))
            finger.send(MotionEvent.ACTION_MOVE, requireNotNull(button(R.string.voice_action_resume)))
            assertTrue(requireNotNull(manager.actionState.value).paused)
            finger.send(MotionEvent.ACTION_UP)
        }
        instrumentation.waitForIdleSync()
        await("missing keyboard finish button after release") {
            button(R.string.voice_action_finish)?.let { it.isEnabled && it.width > 0 && it.height > 0 } == true
        }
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
            val outside = requireNotNull(button(R.string.gesture_action_translate))
            val index = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            finger.send(MotionEvent.ACTION_POINTER_DOWN or index, second = outside)
            finger.send(MotionEvent.ACTION_MOVE, second = pause)
            assertFalse(requireNotNull(manager.actionState.value).paused)
            finger.send(MotionEvent.ACTION_POINTER_UP or index, second = pause)
            assertFalse(requireNotNull(manager.actionState.value).paused)
        }
        pauseHeldSpaceAndRelease(finger)
        val pausedPackets = provider.packets.get()
        onMain {
            assertEquals("", dialog.panel.input.text.toString())
            finger.tap(R.string.voice_action_resume)
        }
        await("resume tap did not restart hands-free audio") {
            val state = manager.actionState.value
            state?.paused == false && state.trigger == VoiceInputTrigger.ToolbarTap && finishButton() != null &&
                button(R.string.voice_action_pause) != null &&
                provider.packets.get() > pausedPackets
        }
        onMain {
            finger.send(MotionEvent.ACTION_DOWN, requireNotNull(button(R.string.gesture_action_translate)))
            finger.send(MotionEvent.ACTION_MOVE, requireNotNull(button(R.string.voice_action_pause)))
            finger.send(MotionEvent.ACTION_UP)
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertFalse(requireNotNull(manager.actionState.value).paused)
            assertTrue(requireNotNull(finishButton()).performClick())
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
    fun releasingSpaceWithoutPauseStillFinishesRecording() = withVoiceIme { _, dialog ->
        val finger = Finger()
        onMain { finger.send(MotionEvent.ACTION_DOWN, requireNotNull(spaceKey())) }
        awaitActions(VoiceInputTrigger.SpaceHold)
        onMain { finger.send(MotionEvent.ACTION_UP) }
        awaitEnd()
        assertEquals(1, provider.ends)
        onMain { assertEquals("", dialog.panel.input.text.toString()) }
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
            for (label in listOf(R.string.gesture_action_translate, R.string.gesture_action_polish)) {
                assertFalse(requireNotNull(button(label)).isEnabled)
                finger.tap(label)
            }
            assertFalse(requestVoiceAiAction(input, AiCandidateAction.Translate))
            assertFalse(requestVoiceAiAction(input, AiCandidateAction.Polish))
            assertTrue(manager.isActive())
            finger.send(MotionEvent.ACTION_DOWN, requireNotNull(button(R.string.gesture_action_translate)))
            finger.send(MotionEvent.ACTION_MOVE, requireNotNull(button(R.string.voice_action_pause)))
            assertFalse(requireNotNull(manager.actionState.value).paused)
            finger.send(MotionEvent.ACTION_UP)
        }
        instrumentation.waitForIdleSync()
        onMain {
            assertFalse(requireNotNull(manager.actionState.value).paused)
            finger.tap(R.string.voice_action_pause)
        }
        await("toolbar tap did not pause with AI disabled") {
            manager.actionState.value?.paused == true && button(R.string.voice_action_resume) != null
        }
        awaitText(editor, "前文今天天气好", "后文")
        val before = provider.packets.get()
        onMain { finger.tap(R.string.voice_action_resume) }
        await("toolbar resume tap did not restart audio") {
            manager.actionState.value?.paused == false && finishButton() != null && provider.packets.get() > before
        }
        onMain { assertTrue(requireNotNull(finishButton()).performClick()) }
        awaitEnd()
        awaitText(editor, "前文今天天气好", "后文")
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
                    }
                }
                onMain {
                    if (hold == null) Finger().tap(label)
                    else hold.send(MotionEvent.ACTION_MOVE, requireNotNull(button(label)))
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
                    hold?.send(MotionEvent.ACTION_UP)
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
            await("no audio from hold") { manager.isActive() && waveShown() && provider.packets.get() > before }
            onMain { assertTrue(finishButton() == null) }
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
