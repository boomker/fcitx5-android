/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.config.rimeupdate

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

// Do not count reclaimable cache space when reserving room for a rollback.
@Suppress("UsableSpace")
internal fun requireSpace(directory: File, remaining: Long = 0) {
    if (remaining < 0 || directory.usableSpace - remaining < 32L * 1024 * 1024) {
        throw IOException("Insufficient storage for Rime update")
    }
}

/** The worker owns the private directory and holds its lock until download returns. */
internal object RimeSchemeDownload {
    const val MAX_BYTES = 512L * 1024 * 1024
    private val contentRange = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")

    private fun strongEtag(value: String?) = value?.takeIf {
        it.length in 2..1024 && it.first() == '"' && it.last() == '"' &&
            it.substring(1, it.lastIndex).all { c -> c.code in 0x21..0x7e && c != '"' }
    }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private fun digest(file: File, context: CoroutineContext): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                context.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                hash.update(buffer, 0, count)
            }
        }
        return hash.digest().hex()
    }

    private data class State(val total: Long, val etag: String?, val digest: String?)

    // Bind the checkpoint to the source without storing signed URLs in plaintext.
    private fun readState(file: File, source: String): State? {
        if (!file.exists()) return null
        if (file.length() > 4096) throw IOException("Oversized download checkpoint")
        val lines = file.readLines()
        if (lines.size != 4 || lines[0] != source) return null
        val total = lines[1].toLongOrNull()?.takeIf { it in 0..MAX_BYTES } ?: return null
        return State(total, strongEtag(lines[2]), lines[3].takeUnless { it == "-" })
    }

    private fun writeState(file: File, source: String, state: State) {
        val temp = File.createTempFile("rime", ".tmp", file.parentFile)
        try {
            temp.outputStream().use {
                it.write(listOf(source, state.total, state.etag ?: "-", state.digest ?: "-")
                    .joinToString("\n").toByteArray())
                it.fd.sync()
            }
            if (!temp.renameTo(file)) throw IOException("Cannot save download checkpoint")
        } finally {
            temp.delete()
        }
    }

    private fun File.discard() {
        if (exists() && !delete()) throw IOException("Cannot discard stale download data")
    }

    suspend fun download(
        client: OkHttpClient,
        url: String,
        destination: File,
        progress: (bytes: Long, total: Long, speed: Long) -> Unit
    ): Unit = withContext(Dispatchers.IO) {
        val parent = destination.absoluteFile.parentFile ?: throw IOException("Missing download directory")
        val directory = File(parent.parentFile?.canonicalFile, parent.name)
        val target = File(directory, destination.name)
        val checkpoint = File(directory, destination.name + ".resume")
        if (!directory.isDirectory || directory.canonicalFile != directory ||
            listOf(target, checkpoint).any { it.canonicalFile != it || (it.exists() && !it.isFile) })
            throw IOException("Unsafe download path")

        val source = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).hex()
        val state = readState(checkpoint, source)
        val saved = target.length()
        val context = currentCoroutineContext()
        if (state?.digest != null && saved > 0 && saved == state.total &&
            digest(target, context) == state.digest) {
            context.ensureActive()
            progress(saved, saved, 0)
            return@withContext
        }
        val validator = state?.etag?.takeIf {
            state.digest == null && saved in 1 until MAX_BYTES && (state.total == 0L || saved < state.total)
        }
        var missingRetries = 0
        while (true) {
            context.ensureActive()
            val resumeTag = validator.takeIf { missingRetries == 0 }
            val request = Request.Builder().url(url).header("Accept-Encoding", "identity").apply {
                if (resumeTag != null) {
                    header("Range", "bytes=$saved-")
                    header("If-Range", resumeTag)
                }
            }.build()
            val call = client.newCall(request)
            // Synchronous I/O on Dispatchers.IO keeps the lock until both streams close.
            // Cancellation still interrupts a blocked header or body read via Call.cancel().
            val missing = suspendCancellableCoroutine<Boolean> { continuation ->
                continuation.invokeOnCancellation { call.cancel() }
                continuation.resumeWith(runCatching {
                    call.execute().use { reply ->
                        context.ensureActive()
                        if (reply.code == 404 || reply.code == 416) {
                            checkpoint.discard()
                            target.discard()
                            if (reply.code == 404) return@use true
                            throw IOException("Server rejected download range")
                        }
                        receive(
                            reply, target, checkpoint, source, resumeTag, state?.total ?: 0L,
                            context, progress
                        )
                        false
                    }
                })
            }
            if (!missing) break
            if (++missingRetries > 3) throw IOException("Download HTTP 404")
            progress(0, 0, 0)
        }
    }

    private fun receive(
        reply: Response,
        target: File,
        checkpoint: File,
        source: String,
        validator: String?,
        savedTotal: Long,
        context: CoroutineContext,
        progress: (Long, Long, Long) -> Unit
    ) {
        val directory = target.parentFile!!
        val saved = target.length()
        if (reply.code != 200 && reply.code != 206) throw IOException("Download HTTP ${reply.code}")
        if (reply.headers("Content-Encoding").any { !it.equals("identity", true) })
            throw IOException("Unexpected content encoding")

        val length = reply.body.contentLength()
        val etag = strongEtag(reply.headers("ETag").singleOrNull())
        val start: Long
        val total: Long
        if (reply.code == 206) {
            val range = contentRange.matchEntire(reply.headers("Content-Range").singleOrNull().orEmpty())
                ?: throw IOException("Invalid Content-Range")
            val (first, last, size) = range.destructured
            total = size.toLongOrNull() ?: throw IOException("Invalid range size")
            if (validator == null || first.toLongOrNull() != saved ||
                total <= saved || last.toLongOrNull() != total - 1 ||
                (length >= 0 && length != total - saved))
                throw IOException("Unexpected download range")
            if ((reply.header("ETag") != null && etag != validator) ||
                (savedTotal != 0L && savedTotal != total)) {
                checkpoint.discard()
                target.discard()
                throw IOException("Download version changed")
            }
            start = saved
        } else {
            if (length == 0L || reply.header("Content-Range") != null)
                throw IOException("Invalid full download response")
            start = 0L
            total = length.coerceAtLeast(0)
        }
        if (total > MAX_BYTES) throw IOException("Download exceeds size limit")
        requireSpace(directory, total - start)
        // Never pair old bytes with a replacement response's validator.
        if (start == 0L) checkpoint.discard()
        progress(start, total, 0)
        context.ensureActive()
        if (!target.exists() && !target.createNewFile()) throw IOException("Unsafe download file")
        RandomAccessFile(target, "rw").use { output ->
            if (start == 0L) {
                output.setLength(0)
                output.fd.sync()
            }
            val tag = if (start == 0L) etag else validator
            if (tag != null) writeState(checkpoint, source, State(total, tag, null))
            output.seek(start)
            stream(reply, output, directory, start, total, context, progress)
        }
        val bytes = target.length()
        val hash = digest(target, context)
        context.ensureActive()
        writeState(checkpoint, source, State(bytes, null, hash))
        progress(bytes, bytes, 0)
    }

    private fun stream(
        reply: Response,
        output: RandomAccessFile,
        directory: File,
        start: Long,
        total: Long,
        context: CoroutineContext,
        progress: (Long, Long, Long) -> Unit
    ) {
        var bytes = start
        var sampledBytes = start
        var sampledAt = System.nanoTime()
        var spaceCheckedAt = start
        val input = reply.body.byteStream()
        val buffer = ByteArray(32 * 1024)
        while (true) {
            context.ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            bytes += count
            if (bytes > MAX_BYTES || (total > 0 && bytes > total))
                throw IOException("Download exceeds declared size")
            output.write(buffer, 0, count)
            if (bytes - spaceCheckedAt >= 1024 * 1024) {
                requireSpace(directory, (total - bytes).coerceAtLeast(0))
                spaceCheckedAt = bytes
            }
            val now = System.nanoTime()
            if (now - sampledAt >= 1_000_000_000L) {
                output.fd.sync()
                progress(bytes, total, (bytes - sampledBytes) * 1_000_000_000L / (now - sampledAt))
                sampledAt = now
                sampledBytes = bytes
            }
        }
        context.ensureActive()
        if (bytes == 0L || (total > 0 && bytes != total)) throw IOException("Incomplete download")
        output.fd.sync()
    }
}
