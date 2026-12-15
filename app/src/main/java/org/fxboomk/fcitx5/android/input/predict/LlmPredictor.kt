package org.fxboomk.fcitx5.android.input.predict

import timber.log.Timber

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "LlmPredictor"

internal enum class LlmOutputMode {
    Suggestions,
    LongForm,
    BriefAnswer,
}

internal enum class LlmTaskMode {
    Completion,
    QuestionAnswer,
    Translate,
}

internal class LlmPredictor(
    private val appContext: Context,
    private val client: LlmClient = LlmClient(
        thinkingSuppressionStore = LlmSharedPrefsThinkingSuppressionStore.fromContext(appContext.applicationContext),
    ),
    private val remoteBackend: LlmPredictionBackend = RemoteLlmPredictionBackend(client),
    private val localBackend: LlmPredictionBackend = LocalLlmPredictionBackend(appContext = appContext.applicationContext),
    private val configReader: (Context) -> LlmPrefs.Config = { LlmPrefs.read(it) },
) {
    internal class RequestTracker {
        private var activeRequestId = 0L

        fun replaceActiveRequest(): Long = synchronized(this) {
            activeRequestId += 1
            activeRequestId
        }

        fun invalidate() {
            synchronized(this) {
                activeRequestId += 1
            }
        }

        fun isActive(requestId: Long): Boolean = synchronized(this) {
            requestId == activeRequestId
        }
    }

    data class Request(
        val beforeCursor: String,
        val recentCommittedText: String = "",
        val historyText: String = "",
        val outputMode: LlmOutputMode = LlmOutputMode.Suggestions,
        val taskMode: LlmTaskMode = LlmTaskMode.Completion,
        val enableThinking: Boolean = false,
        val thinkingEffort: LlmPrefs.ThinkingEffort = LlmPrefs.ThinkingEffort.Off,
    ) {
        val effectiveThinkingEffort: LlmPrefs.ThinkingEffort
            get() = when {
                thinkingEffort != LlmPrefs.ThinkingEffort.Off -> thinkingEffort
                enableThinking -> LlmPrefs.ThinkingEffort.High
                else -> LlmPrefs.ThinkingEffort.Off
            }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val requestTracker = RequestTracker()
    private var pendingJob: Job? = null
    private var prewarmJob: Job? = null

    fun request(
        request: Request,
        onResult: (List<String>) -> Unit,
        onError: ((Throwable) -> Unit)? = null,
        onPartial: ((String) -> Unit)? = null,
        configOverride: LlmPrefs.Config? = null,
    ) {
        val config = configOverride ?: configReader(appContext)
        val backend = selectPredictionBackend(config, remoteBackend, localBackend)
        val requestId = requestTracker.replaceActiveRequest()
        pendingJob?.cancel()
        pendingJob = null
        if (!config.isUsable || request.beforeCursor.isBlank()) {
            onResult(emptyList())
            return
        }
        startPrewarmIfNeeded(config, backend)

        pendingJob = scope.launch {
            val runningJob = checkNotNull(coroutineContext[Job])
            try {
                delay(config.debounceMs)
                if (!runningJob.isActive || !requestTracker.isActive(requestId)) {
                    return@launch
                }
                val result = runCatching {
                    backend.predict(
                        config = config,
                        request = request,
                        onPartialText = if (
                            request.outputMode == LlmOutputMode.LongForm ||
                            request.taskMode == LlmTaskMode.QuestionAnswer ||
                            request.taskMode == LlmTaskMode.Translate
                        ) {
                            { partial ->
                                scope.launch {
                                    if (runningJob.isActive && requestTracker.isActive(requestId)) {
                                        onPartial?.invoke(partial)
                                    }
                                }
                            }
                        } else {
                            null
                        },
                    )
                }

                if (!runningJob.isActive || !requestTracker.isActive(requestId)) {
                    return@launch
                }

                result.onSuccess {
                    val limit = if (
                        request.outputMode == LlmOutputMode.LongForm ||
                        request.taskMode == LlmTaskMode.QuestionAnswer ||
                        request.taskMode == LlmTaskMode.Translate
                    ) {
                        1
                    } else {
                        normalizedPredictionCandidateLimit(config.maxPredictionCandidates)
                    }
                    onResult(it.suggestions.take(limit))
                }.onFailure {
                    requestTracker.invalidate()
                    if (onError != null) {
                        onError.invoke(it)
                    } else {
                        onResult(emptyList())
                    }
                }
            } finally {
                if (pendingJob === runningJob) {
                    pendingJob = null
                }
            }
        }
    }

    private fun startPrewarmIfNeeded(
        config: LlmPrefs.Config,
        backend: LlmPredictionBackend,
    ) {
        val warmable = backend as? WarmablePredictionBackend ?: return
        if (prewarmJob?.isActive == true) return
        prewarmJob = scope.launch(Dispatchers.Default) {
            runCatching {
                warmable.prewarm(config)
            }.onFailure { error ->
                Timber.tag(TAG).w(error, "local prewarm failed: ${error.message}")
            }
        }.also { job ->
            job.invokeOnCompletion {
                if (prewarmJob === job) {
                    prewarmJob = null
                }
            }
        }
    }

    fun cancel() {
        requestTracker.invalidate()
        pendingJob?.cancel()
        pendingJob = null
    }

    fun hasPendingRequest(): Boolean = pendingJob?.isActive == true

    fun close() {
        cancel()
        scope.cancel()
    }
}
