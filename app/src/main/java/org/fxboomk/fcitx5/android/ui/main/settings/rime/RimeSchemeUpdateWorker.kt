/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings.rime

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.*
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.FcitxAPI
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.input.config.rimeupdate.RimeSchemeDownload
import org.fxboomk.fcitx5.android.input.config.rimeupdate.RimeSchemePayload
import org.fxboomk.fcitx5.android.input.config.rimeupdate.RimeSchemeTask
import org.fxboomk.fcitx5.android.input.config.rimeupdate.RimeSchemeTransaction
import org.fxboomk.fcitx5.android.input.config.rimeupdate.requireSpace

class RimeSchemeUpdateWorker(context: Context, parameters: WorkerParameters) :
    CoroutineWorker(context, parameters) {
    private val client by lazy {
        OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).followSslRedirects(false).build()
    }

    private suspend fun FcitxAPI.deployState(): String? =
        getAddonSubConfig("rime", "deploy-status").findByName("cfg")?.findByName("State")?.value

    private suspend fun install(target: RimeUpdateTarget, payload: File) =
        RimeSchemeUpdates.profileLock.withLock {
            val context = applicationContext
            target.verify(context)
            val name = "RimeSchemeUpdate-$id"
            val connection = FcitxDaemon.connect(name)
            try {
                connection.runOnReady {
                    val root = File(target.path)
                    check(root.isDirectory || root.mkdirs())
                    val supportsStatus = deployState() != null
                    var started = false
                    try {
                        RimeSchemeTransaction.install(root, payload) {
                            target.verify(context)
                            started = deployRime()
                            check(started) { context.getString(R.string.scheme_update_deploy_unavailable) }
                            // Older independently installed plugins only acknowledge the action.
                            if (supportsStatus) {
                                val state = withTimeoutOrNull(10 * 60_000L) {
                                    var result = deployState()
                                    while (result == "running") {
                                        delay(250)
                                        result = deployState()
                                    }
                                    result
                                }
                                check(state == "success") { context.getString(R.string.scheme_update_failed) }
                            }
                        }
                    } catch (error: Exception) {
                        if (started && error.suppressed.isEmpty()) {
                            runCatching { deployRime() }
                            throw IOException(context.getString(R.string.scheme_update_rolled_back), error)
                        }
                        throw error
                    }
                }
            } finally {
                FcitxDaemon.disconnect(name)
            }
        }

    private val notificationId = 0x53000000 or (id.hashCode() and 0x00ffffff)
    private val notifications get() = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    override suspend fun getForegroundInfo() = foreground("", "", null, false)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        RimeSchemeUpdates.workerLock.withLock { execute() }
    }

    @SuppressLint("MissingPermission") // Foreground work is also allowed with notifications disabled.
    private suspend fun execute(): Result {
        val directory = RimeSchemeUpdates.directory(applicationContext, id)
        val payload = File(directory, "payload")
        val scratch = File(directory, "scratch")
        val downloads = File(directory, "downloads")
        val complete = File(directory, "completed")
        var installing = false
        var retryable = false
        var keepDownloads = false
        var index = 0
        var total = 0
        var label = ""
        fun data(phase: String, bytes: Long = 0, size: Long = 0, speed: Long = 0) = workDataOf(
            PHASE to phase, INDEX to index, COUNT to total, NAME to label,
            BYTES to bytes, TOTAL to size, SPEED to speed, TARGET to inputData.getString(TARGET))
        suspend fun phase(value: String) {
            setProgress(data(value))
            setForeground(foreground(applicationContext.getString(phaseLabel(value)), label, null, installing))
        }
        try {
            if (complete.isFile) return Result.success(workDataOf(TARGET to inputData.getString(TARGET), FILES to complete.readText().toInt()))
            val request = RimeSchemeUpdates.request(applicationContext, id)
            require(inputData.getString(TARGET) == Json.encodeToString(request.target)) { "更新目标与任务快照不一致" }
            total = request.tasks.size
            phase("prepare")
            request.target.verify(applicationContext)
            listOf(payload, scratch).forEach { check(it.deleteRecursively()) }
            check(payload.mkdirs())
            check(downloads.isDirectory || downloads.mkdirs())
            request.tasks.forEachIndexed { ordinal, task ->
                currentCoroutineContext().ensureActive()
                index = ordinal + 1; label = task.name
                val file = File(downloads, task.id)
                retryable = task.remote
                val step = if (task.remote) "download" else "local"
                phase(step)
                var pending: ListenableFuture<Void>? = null
                val publish: (Long, Long, Long) -> Unit = { bytes, size, speed ->
                    pending = setProgressAsync(data(step, bytes, size, speed))
                    runCatching {
                        if (NotificationManagerCompat.from(applicationContext).areNotificationsEnabled()) {
                            val title = applicationContext.getString(phaseLabel(step))
                            notifications.notify(notificationId, notification(title, label, percent(bytes, size), false))
                        }
                    }
                }
                try {
                    if (task.remote) RimeSchemeDownload.download(client, task.source, file, publish)
                    else copyLocal(task, file, publish)
                } finally {
                    withContext(NonCancellable) { runCatching { pending?.get() } }
                }
                retryable = false
                phase(if (task.unpack) "extract" else "copy")
                val coroutine = currentCoroutineContext()
                try {
                    RimeSchemePayload.stage(file, task, scratch, payload) { coroutine.ensureActive() }
                } catch (error: IllegalArgumentException) {
                    throw IOException(applicationContext.getString(R.string.scheme_update_bad_archive), error)
                }
            }
            currentCoroutineContext().ensureActive()
            request.target.verify(applicationContext)
            val count = payload.walkTopDown().count(File::isFile)
            if (count > 0) {
                installing = true
                phase("install")
                withContext(NonCancellable) {
                    install(request.target, payload)
                    RimeSchemeTransaction.write(complete, count.toString())
                }
            } else RimeSchemeTransaction.write(complete, "0")
            return Result.success(workDataOf(TARGET to inputData.getString(TARGET), FILES to count))
        } catch (error: CancellationException) {
            keepDownloads = !installing
            if (keepDownloads) withContext(NonCancellable) { runCatching { setProgress(data("waiting")) } }
            throw error
        } catch (error: Exception) {
            if (retryable && error is IOException && runAttemptCount < 2) {
                keepDownloads = true
                phase("waiting")
                return Result.retry()
            }
            return Result.failure(workDataOf(ERROR to (error.message ?: error.javaClass.simpleName).take(1000),
                TARGET to inputData.getString(TARGET), INDEX to index, COUNT to total, NAME to label))
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                runCatching { listOf(payload, scratch).forEach { check(it.deleteRecursively()) } }
                if (keepDownloads) keepDownloads = runCatching {
                    WorkManager.getInstance(applicationContext).getWorkInfoById(id).get()?.state != WorkInfo.State.CANCELLED
                }.getOrDefault(true)
                if (!keepDownloads) runCatching { downloads.deleteRecursively() }
            }
        }
    }

    private suspend fun copyLocal(task: RimeSchemeTask, fileOut: File, progress: (Long, Long, Long) -> Unit) {
        val uri = if (task.source.startsWith('/')) Uri.fromFile(File(task.source)) else Uri.parse(task.source)
        val file = if (uri.scheme == "file") File(java.net.URI(uri.toString())) else null
        require(file == null || file.isFile && file.canRead()) { "无法读取本地文件，请通过文件选择器重新授权" }
        val size = if (file != null) file.length() else runCatching {
            applicationContext.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0).coerceAtLeast(0) else 0
            } ?: 0
        }.getOrDefault(0)
        require(size <= RimeSchemeDownload.MAX_BYTES) { applicationContext.getString(R.string.scheme_update_size_limit) }
        requireSpace(fileOut.parentFile!!, size)
        val input = if (file != null) file.inputStream()
            else applicationContext.contentResolver.openInputStream(uri) ?: error("无法读取本地文件，请重新选择并授权")
        input.use { source ->
            fileOut.outputStream().use { output ->
                val buffer = ByteArray(32 * 1024)
                var bytes = 0L
                var sampledBytes = 0L
                var sampledAt = System.nanoTime()
                var spaceAt = 0L
                progress(0, size, 0)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = source.read(buffer); if (n < 0) break
                    bytes += n
                    require(bytes <= RimeSchemeDownload.MAX_BYTES) { applicationContext.getString(R.string.scheme_update_size_limit) }
                    output.write(buffer, 0, n)
                    if (bytes - spaceAt >= 1024 * 1024) { requireSpace(fileOut.parentFile!!); spaceAt = bytes }
                    val now = System.nanoTime()
                    if (now - sampledAt >= 1_000_000_000L) {
                        progress(bytes, size, (bytes - sampledBytes) * 1_000_000_000L / (now - sampledAt))
                        sampledBytes = bytes; sampledAt = now
                    }
                }
                require(bytes > 0 && (size == 0L || bytes == size)) { applicationContext.getString(R.string.scheme_update_size_limit) }
                output.fd.sync()
                progress(bytes, bytes, 0)
            }
        }
    }

    private fun notification(title: String, name: String, percent: Int?, installing: Boolean): Notification {
        if (Build.VERSION.SDK_INT >= 26) notifications.createNotificationChannel(NotificationChannel(WORK_CHANNEL,
            applicationContext.getString(R.string.scheme_update_title), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(applicationContext, notificationId,
            Intent(applicationContext, RimeSchemeUpdateActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(applicationContext, WORK_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(applicationContext.getString(R.string.scheme_update_title))
            .setContentText(title).setSubText(if (percent == null) name else "$name · $percent%")
            .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true)
            .setProgress(100, percent ?: 0, percent == null).apply {
                if (!installing) addAction(android.R.drawable.ic_menu_close_clear_cancel,
                    applicationContext.getString(android.R.string.cancel), WorkManager.getInstance(applicationContext).createCancelPendingIntent(id))
            }.build()
    }
    private fun foreground(title: String, name: String, percent: Int?, installing: Boolean): ForegroundInfo =
        if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(notificationId, notification(title, name, percent, installing), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(notificationId, notification(title, name, percent, installing))

    internal companion object {
        fun percent(bytes: Long, total: Long) =
            if (total > 0) (bytes * 100 / total).coerceIn(0, 100).toInt() else null

        const val TARGET = "target"
        const val PHASE = "phase"
        const val INDEX = "index"
        const val COUNT = "count"
        const val NAME = "name"
        const val BYTES = "bytes"
        const val TOTAL = "total"
        const val SPEED = "speed"
        const val ERROR = "error"
        const val FILES = "files"
        private const val WORK_CHANNEL = "rime-custom-updates"
        fun phaseLabel(phase: String?) = when (phase) {
            "download" -> R.string.scheme_update_downloading
            "local" -> R.string.scheme_update_local
            "extract" -> R.string.scheme_update_extracting
            "copy" -> R.string.scheme_update_copying
            "install" -> R.string.scheme_update_installing
            "waiting" -> R.string.scheme_update_waiting
            else -> R.string.scheme_update_preparing
        }
    }
}
