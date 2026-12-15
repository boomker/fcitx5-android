/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

import org.fxboomk.fcitx5.android.input.EditorSessionTracker

internal data class VoiceActionState(
    val paused: Boolean,
    val hasText: Boolean,
    val trigger: VoiceInputTrigger,
    val finishOnly: Boolean = false,
)

/** One dictated range. Only recognizer results contribute text, never the editor readback. */
internal class VoiceActionSession(
    val editor: EditorSessionTracker,
    private val startCursor: Int,
    trigger: VoiceInputTrigger,
    val onFinished: () -> Unit = {},
) {
    var trigger = trigger
        private set
    private var segments = StringBuilder()
    private var closedWhilePaused = false
    private var awaitingPausedFinal = false
    var partial: String? = null
        private set

    // Capture and Binder threads stamp work before dispatch. A pause invalidates queued work
    // even when the user resumes before Main gets to it.
    @Volatile var epoch = 0
        private set
    val paused get() = epoch % 2 != 0

    val preReadyState get() = if (trigger == VoiceInputTrigger.ToolbarTap) {
        VoiceActionState(paused = false, hasText = false, trigger = trigger, finishOnly = true)
    } else null
    private val hasText get() = segments.isNotEmpty() || partial != null
    val state get() = VoiceActionState(paused, startCursor >= 0 && hasText, trigger)

    fun pause() {
        if (!paused) epoch++
        trigger = VoiceInputTrigger.ToolbarTap
    }

    /** True when the editor must finish the preview before accepting the next segment. */
    fun resume(): Boolean {
        if (!paused) return false
        epoch++
        return closedWhilePaused && freezePartial()
    }

    fun freezePartial(): Boolean {
        val preview = partial ?: return false
        segments.append(preview)
        partial = null
        closedWhilePaused = false
        return true
    }

    fun beginEndStream() {
        // Batch providers (e.g. Qwen Flash) only return text after endStream. Stay paused
        // but invalidate callbacks already queued before that request.
        if (paused && !hasText) {
            epoch += 2
            awaitingPausedFinal = true
        }
    }

    fun updatePartial(text: String, sourceEpoch: Int): Boolean {
        if (paused || epoch != sourceEpoch || text.isBlank()) return false
        partial = text
        return true
    }

    fun finishSegment(text: String, sourceEpoch: Int): Boolean {
        if (epoch != sourceEpoch) return false
        if (paused) {
            if (text.isBlank()) return false
            // Remember the boundary without replacing the frozen preview or writing to the editor.
            if (!awaitingPausedFinal) {
                if (partial != null) closedWhilePaused = true
                return false
            }
            awaitingPausedFinal = false
        }
        partial = null
        if (text.isNotBlank()) segments.append(text)
        return true
    }

    // A warm ServiceConnection can outlive the recording and retain its callback.
    fun clearText() {
        segments = StringBuilder()
        partial = null
        closedWhilePaused = false
        awaitingPausedFinal = false
    }

    fun snapshot(start: Int, end: Int, beforeCursor: (Int) -> CharSequence?): String? {
        val length = segments.length + (partial?.length ?: 0)
        if (length == 0 || startCursor < 0 || start < startCursor || start != end) return null
        if (start - startCursor != length) return null
        val text = segments.toString() + partial.orEmpty()
        return text.takeIf { beforeCursor(length)?.endsWith(it) == true }
    }
}
