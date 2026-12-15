/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

import org.fxboomk.fcitx5.android.input.predict.AiCandidateAction
import org.fxboomk.fcitx5.android.input.predict.LlmPrefs
import org.fxboomk.fcitx5.android.input.predict.SelectedAiText
import org.fxboomk.fcitx5.android.input.predict.selectedAiTextRequest
import org.fxboomk.fcitx5.android.input.predict.voiceTextSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceAiActionTest {
    private val endpoint = LlmPrefs.RemoteEndpoint("http://127.0.0.1:8080/v1", "test", "")
    private val remote = LlmPrefs.Config(
        enabled = true,
        autoPredictEnabled = false,
        backend = LlmPrefs.Backend.ChatCompletions,
        baseUrl = endpoint.baseUrl,
        model = endpoint.model,
        apiKey = "",
        debounceMs = 200,
        sampleCount = 1,
        maxContextChars = 64,
        preferLastCommit = true,
        remoteEndpoints = listOf(endpoint),
    )

    @Test
    fun explicitRemoteActionNeedsAnEnabledValidEndpointButNoLocalModel() {
        assertTrue(isVoiceAiModelUsable(remote) { error("unexpected local lookup") })
        listOf(
            remote.copy(enabled = false),
            remote.copy(model = " "),
            remote.copy(remoteEndpoints = emptyList()),
            remote.copy(remoteEndpoints = listOf(endpoint.copy(baseUrl = "http://"))),
            remote.copy(remoteEndpoints = listOf(endpoint.copy(baseUrl = "invalid url"))),
            remote.copy(remoteEndpoints = listOf(endpoint.copy(model = ""))),
        ).forEach { config -> assertFalse(isVoiceAiModelUsable(config) { true }) }
    }

    @Test
    fun localActionNeedsTheInstalledModelAndNeverFallsBackToRemote() {
        val local = remote.copy(runtime = LlmPrefs.Runtime.LocalOnDevice)
        assertFalse(isVoiceAiModelUsable(local) { false })
        assertFalse(isVoiceAiModelUsable(local.copy(enabled = false)) { true })
        assertTrue(isVoiceAiModelUsable(local.copy(baseUrl = "", remoteEndpoints = emptyList())) { true })
    }

    @Test
    fun onlyTheLastDictatedRangeGoesToEitherModelTask() {
        val text = " 你好😀\n"
        val before = "前文$text"
        val end = before.length + text.length
        val target = requireNotNull(voiceTextSnapshot(text, end, end, before + text, "后文"))
        assertEquals(SelectedAiText(text, before.length, end, before, "后文"), target)
        for (action in listOf(AiCandidateAction.Translate, AiCandidateAction.Polish)) {
            val request = requireNotNull(selectedAiTextRequest(action, target.text, remote.thinkingEffort))
            assertEquals(text, request.beforeCursor)
            assertEquals("", request.historyText)
            assertEquals("", request.recentCommittedText)
        }
    }

    @Test
    fun staleAmbiguousAndUnavailableTargetsCannotMatchThePreview() {
        val original = requireNotNull(voiceTextSnapshot("词", 2, 2, "前词", "后"))
        assertNotEquals(original, voiceTextSnapshot("词", 3, 3, "前词词", "后"))
        assertNotEquals(original, voiceTextSnapshot("词", 2, 2, "改词", "后"))
        assertNotEquals(original, voiceTextSnapshot("词", 2, 2, "前词", "改"))
        assertNull(voiceTextSnapshot("词", 1, 2, "前词", "后"))
        assertNull(voiceTextSnapshot("词", 2, 2, "前改", "后"))
        assertNull(voiceTextSnapshot("词", 2, 2, null, "后"))
        assertNull(voiceTextSnapshot("词", 2, 2, "前词", null))
        assertNull(voiceTextSnapshot("词", 0, 0, "词", ""))
        assertNull(voiceTextSnapshot(" ", 2, 2, "前 ", "后"))
        assertNull(voiceTextSnapshot("", 2, 2, "前词", "后"))
    }
}
