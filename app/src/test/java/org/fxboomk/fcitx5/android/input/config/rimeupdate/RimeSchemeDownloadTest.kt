/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.config.rimeupdate

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

class RimeSchemeDownloadTest {
    @get:Rule val temp = TemporaryFolder()
    private val target get() = File(temp.root, "scheme.zip")
    private val url = "https://example.org/scheme"
    private val requests = mutableListOf<Request>()
    private val progress = mutableListOf<Triple<Long, Long, Long>>()
    private val replies = ArrayDeque<Response.Builder>()
    private val client = OkHttpClient.Builder().addInterceptor {
        requests += it.request()
        replies.removeFirst().request(it.request()).build()
    }.build()

    private fun reply(
        text: String = "",
        length: Long = text.length.toLong(),
        code: Int = 200,
        tag: String? = null,
        range: String? = null
    ): Response.Builder {
        val builder = Response.Builder().protocol(Protocol.HTTP_1_1).code(code).message("test")
            .body(Buffer().writeUtf8(text).asResponseBody(null, length))
        if (tag != null) builder.header("ETag", tag)
        if (range != null) builder.header("Content-Range", range)
        replies += builder
        return builder
    }

    private suspend fun download(source: String = url) {
        RimeSchemeDownload.download(client, source, target) { bytes, total, speed ->
            progress += Triple(bytes, total, speed)
        }
    }

    private suspend fun expectFailure() {
        try {
            download()
            fail("Expected download failure")
        } catch (_: IOException) {
        }
    }

    private suspend fun interrupt(tag: String = "\"v1\"") {
        reply("abc", 6, tag = tag)
        expectFailure()
        assertEquals("abc", target.readText())
    }

    @Test fun strongValidatorResumesAndCompletedDownloadIsRechecked() = runBlocking {
        interrupt()
        reply("def", code = 206, range = "bytes 3-5/6")
        download()
        assertEquals("identity", requests.last().header("Accept-Encoding"))
        assertEquals("bytes=3-", requests.last().header("Range"))
        assertEquals("\"v1\"", requests.last().header("If-Range"))
        assertEquals(Triple(3L, 6L, 0L), progress[1])
        assertEquals(Triple(6L, 6L, 0L), progress.last())
        assertEquals("abcdef", target.readText())
        download()
        assertEquals(2, requests.size)
        target.writeText("broken")
        reply("repair")
        download()
        assertNull(requests.last().header("Range"))
        assertEquals("repair", target.readText())
    }

    @Test fun weakOrMalformedTagsAndDifferentSourcesNeverResume() = runBlocking {
        for (tag in listOf("W/\"v1\"", "unquoted", "\"a\"b\"")) {
            target.delete()
            interrupt(tag)
            reply("full")
            download()
            assertNull(requests.last().header("Range"))
        }
        target.delete()
        interrupt()
        reply("other")
        download("$url/other")
        assertNull(requests.last().header("Range"))
        assertEquals("other", target.readText())
    }

    @Test fun ignoredRangeReplacesThePrefixAndUnknownLengthFinishesAtEof() = runBlocking {
        interrupt()
        reply("new", -1)
        download()
        assertEquals(Triple(0L, 0L, 0L), progress[1])
        assertEquals(Triple(3L, 3L, 0L), progress.last())
        assertEquals("new", target.readText())
    }

    @Test fun interruptionBeforeTruncationCannotBindOldBytesToNewTag() = runBlocking {
        interrupt()
        reply("replacement", tag = "\"v2\"")
        try {
            RimeSchemeDownload.download(client, url, target) { _, _, _ ->
                throw IOException("Interrupted before truncation")
            }
            fail("Expected interruption")
        } catch (error: IOException) {
            assertEquals("Interrupted before truncation", error.message)
        }
        assertEquals("abc", target.readText())
        reply("replacement")
        download()
        assertNull(requests.last().header("Range"))
        assertEquals("replacement", target.readText())
    }

    @Test fun invalidRangeCannotAppend() = runBlocking {
        interrupt()
        for (range in listOf("bytes 2-4/5", "bytes 3-4/6", "bytes 3-5/*", "bytes 3-6/7")) {
            reply("def", code = 206, range = range)
            expectFailure()
            assertEquals("abc", target.readText())
        }
    }

    @Test fun changedValidatorOrRejectedRangeForcesFreshRequest() = runBlocking {
        for (code in listOf(206, 416)) {
            target.delete()
            interrupt()
            reply("def", code = code, range = "bytes 3-5/6", tag = "\"v2\"")
            expectFailure()
            assertFalse(target.exists())
            reply("full")
            download()
            assertNull(requests.last().header("Range"))
        }
    }

    @Test fun rejectsEmptyEncodedOversizedUnsolicitedAndOverlongBodies() = runBlocking {
        reply("")
        reply("zip").header("Content-Encoding", "gzip")
        reply("abc", RimeSchemeDownload.MAX_BYTES + 1)
        reply("abc", code = 206, range = "bytes 0-2/3")
        reply("abc", 2)
        repeat(5) { expectFailure() }
        assertEquals(0L, target.length())
    }

    @Test fun onlyMissingResponsesGetLocalRetries() = runBlocking {
        repeat(4) { reply(code = 404) }
        expectFailure()
        assertEquals(4, requests.size)
        reply(code = 503)
        expectFailure()
        assertEquals(5, requests.size)
    }

    @Test fun symlinksCannotRedirectDownloadsOrCheckpoints() = runBlocking {
        val outside = temp.newFile().apply { writeText("untouched") }
        for (file in listOf(target, File(temp.root, "scheme.zip.resume"))) {
            Files.createSymbolicLink(file.toPath(), outside.toPath())
            expectFailure()
            file.delete()
        }
        assertTrue(requests.isEmpty())
        assertEquals("untouched", outside.readText())
    }

    @Test fun cancellationDuringResponseWaitsForCallbackToExit() = runBlocking {
        reply("payload", tag = "\"v2\"")
        val entered = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val job = launch {
            RimeSchemeDownload.download(client, url, target) { _, _, _ ->
                entered.complete(Unit)
                release.await(3, java.util.concurrent.TimeUnit.SECONDS)
            }
        }
        try {
            withTimeout(3000) { entered.await() }
            job.cancel()
            assertFalse(job.isCompleted)
        } finally {
            release.countDown()
        }
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(target.exists())
    }

    @Test fun cancellationStopsBlockedCallBeforeReturning() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val blocked = OkHttpClient.Builder().addInterceptor {
            entered.complete(Unit)
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!it.call().isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
            if (it.call().isCanceled()) stopped.complete(Unit)
            throw IOException("Stopped")
        }.build()
        val job = launch { RimeSchemeDownload.download(blocked, url, target) { _, _, _ -> } }
        withTimeout(3000) {
            entered.await()
            job.cancelAndJoin()
        }
        assertTrue(stopped.isCompleted)
        assertFalse(target.exists())
    }
}
