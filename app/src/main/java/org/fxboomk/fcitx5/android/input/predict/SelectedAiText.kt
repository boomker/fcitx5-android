/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.predict

import android.view.inputmethod.InputConnection

/** Local editor snapshot; surrounding text never enters the selected-text request. */
internal data class SelectedAiText(
    val text: String,
    val start: Int,
    val end: Int,
    val before: String,
    val after: String,
) {
    fun matches(start: Int, end: Int, text: String, before: String, after: String): Boolean =
        this.start == start && this.end == end && this.text == text &&
            this.before == before && this.after == after
}

/** Keep the caret collapsed throughout voice preview. Editor offsets count UTF-16 units. */
internal fun voiceTextSnapshot(
    text: String,
    start: Int,
    end: Int,
    beforeCursor: String?,
    afterCursor: String?,
): SelectedAiText? {
    if (text.isBlank() || start != end || end < text.length || beforeCursor == null ||
        afterCursor == null || !beforeCursor.endsWith(text)
    ) return null
    return SelectedAiText(text, end - text.length, end, beforeCursor.dropLast(text.length), afterCursor)
}

internal fun InputConnection.readVoiceTextSnapshot(
    text: String,
    start: Int,
    end: Int,
    windowChars: Int,
    confirming: SelectedAiText? = null,
): SelectedAiText? = runCatching {
    if (confirming != null) {
        if (start != confirming.start || end != confirming.end || getSelectedText(0)?.toString() != text) return null
        // A capped editor can expose more prefix once the dictation is selected.
        SelectedAiText(
            text, start, end,
            getTextBeforeCursor(confirming.before.length, 0)?.toString() ?: return null,
            getTextAfterCursor(windowChars, 0)?.toString() ?: return null,
        )
    } else {
        if (start != end || !getSelectedText(0).isNullOrEmpty()) return null
        voiceTextSnapshot(
            text, start, end,
            getTextBeforeCursor(windowChars + text.length, 0)?.toString(),
            getTextAfterCursor(windowChars, 0)?.toString(),
        )
    }
}.getOrNull()

internal inline fun SelectedAiText.matchesSelectionTarget(
    start: Int,
    end: Int,
    voice: Boolean,
    partial: Boolean,
    readTarget: () -> SelectedAiText?,
): Boolean = if (voice && partial) start == this.end && end == this.end else readTarget() == this

internal fun selectedAiTextRequest(
    action: AiCandidateAction,
    text: String,
    thinkingEffort: LlmPrefs.ThinkingEffort,
): LlmPredictor.Request? {
    if (text.isBlank() || action == AiCandidateAction.Settings) return null
    return LlmPredictor.Request(
        beforeCursor = text,
        outputMode = when (action) {
            AiCandidateAction.Polish -> LlmOutputMode.LongForm
            AiCandidateAction.Reply -> LlmOutputMode.BriefAnswer
            else -> LlmOutputMode.Suggestions
        },
        taskMode = when (action) {
            AiCandidateAction.Translate -> LlmTaskMode.Translate
            AiCandidateAction.Reply -> LlmTaskMode.QuestionAnswer
            else -> LlmTaskMode.Completion
        },
        thinkingEffort = thinkingEffort,
    )
}
