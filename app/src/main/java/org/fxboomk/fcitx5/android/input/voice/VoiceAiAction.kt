/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

import android.text.InputType
import org.fxboomk.fcitx5.android.core.CapabilityFlag
import org.fxboomk.fcitx5.android.core.CapabilityFlags
import org.fxboomk.fcitx5.android.input.FcitxInputMethodService
import org.fxboomk.fcitx5.android.input.InputView
import org.fxboomk.fcitx5.android.input.predict.AiCandidateAction
import org.fxboomk.fcitx5.android.input.predict.GenAiLocalLlmRuntime
import org.fxboomk.fcitx5.android.input.predict.LlmLocalModelManager
import org.fxboomk.fcitx5.android.input.predict.LlmPrefs
import java.net.URI

internal fun isVoiceAiModelUsable(config: LlmPrefs.Config, localModelReady: () -> Boolean): Boolean {
    if (!config.isUsable) return false
    if (config.isLocalOnDevice) return localModelReady()
    // An empty enabled list must not fall back to a disabled primary endpoint.
    return config.remoteEndpoints.isNotEmpty() && config.remoteEndpoints.all { endpoint ->
        val uri = runCatching { URI(endpoint.baseUrl) }.getOrNull()
        endpoint.model.isNotBlank() && uri != null && !uri.host.isNullOrBlank() &&
            (uri.scheme == "http" || uri.scheme == "https") && (uri.port == -1 || uri.port in 1..65535)
    }
}

internal fun voiceAiConfig(service: FcitxInputMethodService): LlmPrefs.Config? {
    val info = service.currentInputEditorInfo ?: return null
    if (info.inputType == InputType.TYPE_NULL || service.jsAppInputConnection != null ||
        service.applicationInputConnection == null || service.editorSession.capture() == null ||
        service.hardwarePredictionSession.isSuppressed ||
        CapabilityFlags.fromEditorInfo(info).has(CapabilityFlag.PasswordOrSensitive)
    ) return null
    val context = service.applicationContext
    val config = LlmPrefs.read(context)
    val usable = isVoiceAiModelUsable(config) {
        val model = LlmLocalModelManager.currentModel(context) ?: return@isVoiceAiModelUsable false
        model.compatibility.state != LlmLocalModelManager.Compatibility.Incompatible &&
            model.file.isFile && model.file.length() > 0 && GenAiLocalLlmRuntime.isAvailable()
    }
    return if (usable) config.copy(debounceMs = 0) else null
}

internal fun canUseVoiceAi(service: FcitxInputMethodService): Boolean = voiceAiConfig(service) != null

internal fun requestVoiceAiAction(input: InputView, action: AiCandidateAction): Boolean {
    if (action != AiCandidateAction.Translate && action != AiCandidateAction.Polish) return false
    val service = input.service
    if (service.inputView !== input) return false
    val token = service.editorSession.capture() ?: return false
    val connection = service.applicationInputConnection ?: return false
    val text = VoiceInputProviderManager.takeTextForAction(service) { dictated ->
        input.canRequestVoiceTextAiAction(action, dictated) && token.isCurrent() &&
            service.applicationInputConnection === connection && service.inputView === input
    } ?: return false
    if (text.isBlank() || !token.isCurrent() || service.applicationInputConnection !== connection ||
        service.inputView !== input
    ) return false
    return input.requestVoiceTextAiAction(action, text)
}
