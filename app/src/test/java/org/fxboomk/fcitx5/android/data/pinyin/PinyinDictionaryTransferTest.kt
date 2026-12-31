/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.data.pinyin

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

class PinyinDictionaryTransferTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun namesIgnoreQueriesAndDecodeOnceWithoutChangingPlus() {
        assertEquals("词+库.txt", PinyinDictionaryTransfer.remoteFileName(
            "https://example.com/%E8%AF%8D+%E5%BA%93.txt?token=a.dict", null))
        assertEquals("词库.scel", PinyinDictionaryTransfer.remoteFileName(
            "https://example.com/download?id=42", "attachment; filename*=UTF-8''%E8%AF%8D%E5%BA%93.scel"))
        assertEquals("words.dict", PinyinDictionaryTransfer.remoteFileName(
            "https://example.com/download", "attachment; filename=\"words.dict\""))
    }

    @Test fun unsafeAndUnsupportedNamesAreRejected() {
        listOf("../x.txt", "..\\x.txt", ".txt", "a\n.txt", "a\u0000.txt", "a.zip", "a.dict/other.txt")
            .forEach { name -> assertThrows(IllegalArgumentException::class.java) {
                PinyinDictionaryTransfer.dictionaryName(name)
            } }
        assertThrows(IllegalArgumentException::class.java) {
            PinyinDictionaryTransfer.remoteFileName("https://example.com/a%2Fb.txt", null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PinyinDictionaryTransfer.remoteFileName("https://example.com/good.txt", "attachment; filename=\"../bad.txt\"")
        }
    }

    @Test fun onlyHttpAndHttpsWithoutCredentialsAreAccepted() {
        listOf("file:///tmp/a.txt", "ftp://example.com/a.txt", "https://user:pass@example.com/a.txt", "https:///a.txt", "")
            .forEach { assertThrows(IllegalArgumentException::class.java) { PinyinDictionaryTransfer.validateUrl(it) } }
    }

    @Test fun disabledDictionaryUsesOriginalName() {
        assertEquals("words", PinyinDictionaryTransfer.dictionaryName("words.dict.disable"))
        assertEquals("words.v2", PinyinDictionaryTransfer.dictionaryName("words.v2.scel"))
    }

    @Test fun inputIsClosedAndTemporaryFilesRemovedOnConversionFailure() {
        var closed = false
        val input = object : java.io.ByteArrayInputStream("data".toByteArray()) {
            override fun close() { closed = true; super.close() }
        }
        val cache = temporaryFolder.newFolder()
        assertThrows(IOException::class.java) {
            PinyinDictionaryTransfer.withInput(cache, "words.txt", input) { throw IOException("conversion failed") }
        }
        assertTrue(closed)
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test fun failedConversionNeverInstallsPartialDictionary() {
        val dest = temporaryFolder.newFolder()
        assertThrows(IOException::class.java) {
            PinyinDictionaryTransfer.install(dest, "words.txt") {
                it.writeText("partial")
                throw IOException("conversion failed")
            }
        }
        assertTrue(dest.listFiles()!!.isEmpty())
    }

    @Test fun duplicateEnabledOrDisabledDictionaryIsPreserved() {
        listOf("words.dict", "words.dict.disable").forEach { name ->
            val dest = temporaryFolder.newFolder()
            val old = File(dest, name).apply { writeText("original") }
            assertThrows(PinyinDictionaryTransfer.DuplicateDictionaryException::class.java) {
                PinyinDictionaryTransfer.install(dest, "words.scel") { fail("must not convert") }
            }
            assertEquals("original", old.readText())
            assertEquals(1, dest.listFiles()!!.size)
        }
    }

    @Test fun successfulInstallUsesOriginalNameAndRejectsRepeat() {
        val dest = temporaryFolder.newFolder()
        val installed = PinyinDictionaryTransfer.install(dest, "词库.txt") { it.writeText("converted") }
        assertEquals("词库.dict", installed.name)
        assertEquals("converted", installed.readText())
        assertEquals(listOf(installed), dest.listFiles()!!.toList())
        assertThrows(PinyinDictionaryTransfer.DuplicateDictionaryException::class.java) {
            PinyinDictionaryTransfer.install(dest, "词库.dict") { fail("duplicate") }
        }
    }

    @Test fun concurrentImportsOnlyInstallOneDictionary() {
        val directory = temporaryFolder.newFolder()
        val executor = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        try {
            val attempts = (1..2).map { value -> executor.submit<Result<File>> {
                start.await()
                runCatching { PinyinDictionaryTransfer.install(directory, "words.txt") { it.writeText("data$value") } }
            } }
            start.countDown()
            val results = attempts.map { it.get() }
            assertEquals(1, results.count { it.isSuccess })
            assertTrue(results.single { it.isFailure }.exceptionOrNull() is PinyinDictionaryTransfer.DuplicateDictionaryException)
            assertEquals(1, directory.listFiles()!!.size)
            assertTrue(File(directory, "words.dict").readText() in listOf("data1", "data2"))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun inputUsesIsolatedCacheDirectoryAndPreservesUnrelatedFiles() {
        val cache = temporaryFolder.newFolder()
        val unrelated = File(cache, "words.txt").apply { writeText("unrelated") }
        PinyinDictionaryTransfer.withInput(cache, "words.txt", "new".byteInputStream()) {
            assertEquals("new", it.readText())
            assertNotEquals(unrelated, it)
        }
        assertEquals("unrelated", unrelated.readText())
        assertEquals(listOf(unrelated), cache.listFiles()!!.toList())
    }

    @Test fun streamingLimitIsEnforcedWithoutContentLength() {
        assertThrows(PinyinDictionaryTransfer.DownloadTooLargeException::class.java) {
            PinyinDictionaryTransfer.copyBounded("12345".byteInputStream(), ByteArrayOutputStream(), 4) {}
        }
        val output = ByteArrayOutputStream()
        PinyinDictionaryTransfer.copyBounded("1234".byteInputStream(), output, 4) {}
        assertEquals("1234", output.toString())
    }

    @Test fun downloadFollowsRelativeRedirectAndCleansCache() = withServer { server, base ->
        server.createContext("/redirect") { it.responseHeaders.add("Location", "/words.txt?x=.zip"); it.sendResponseHeaders(302, -1); it.close() }
        server.createContext("/words.txt") { it.sendResponseHeaders(200, 4); it.responseBody.use { stream -> stream.write("data".toByteArray()) } }
        val cache = temporaryFolder.newFolder()
        val value = PinyinDictionaryTransfer.withDownload("$base/redirect", cache) {
            assertEquals("words.txt", it.name)
            it.readText()
        }
        assertEquals("data", value)
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test fun headerFilenameWorksForDownloadEndpoints() = withServer { server, base ->
        server.createContext("/download") {
            it.responseHeaders.add("Content-Disposition", "attachment; filename*=UTF-8''%E8%AF%8D%E5%BA%93.txt")
            it.sendResponseHeaders(200, 4); it.responseBody.use { stream -> stream.write("data".toByteArray()) }
        }
        PinyinDictionaryTransfer.withDownload("$base/download?id=1", temporaryFolder.newFolder()) {
            assertEquals("词库.txt", it.name)
            assertEquals("data", it.readText())
        }
    }

    @Test fun badStatusRedirectLoopUnsafeRedirectAndOversizeAreRejected() = withServer { server, base ->
        server.createContext("/bad.txt") { it.sendResponseHeaders(404, -1); it.close() }
        server.createContext("/loop") { it.responseHeaders.add("Location", "/loop"); it.sendResponseHeaders(302, -1); it.close() }
        server.createContext("/unsafe") { it.responseHeaders.add("Location", "file:///tmp/words.txt"); it.sendResponseHeaders(302, -1); it.close() }
        server.createContext("/large.txt") { it.sendResponseHeaders(200, PinyinDictionaryTransfer.MAX_DOWNLOAD_BYTES + 1); it.close() }
        val cache = temporaryFolder.newFolder()
        listOf("bad.txt", "loop", "unsafe", "large.txt").forEach { path ->
            assertThrows(Exception::class.java) {
                PinyinDictionaryTransfer.withDownload("$base/$path", cache) { fail("must not import") }
            }
            assertTrue(cache.listFiles()!!.isEmpty())
        }
    }

    @Test fun cancellationLeavesNoDownloadedFile() = withServer { server, base ->
        server.createContext("/words.txt") { it.sendResponseHeaders(200, 4); it.responseBody.use { stream -> stream.write("data".toByteArray()) } }
        val cache = temporaryFolder.newFolder()
        var checks = 0
        assertThrows(CancellationException::class.java) {
            PinyinDictionaryTransfer.withDownload("$base/words.txt", cache, {
                if (++checks >= 3) throw CancellationException("cancelled")
            }) { fail("must not import after cancellation") }
        }
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    private fun withServer(test: (HttpServer, String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        try { test(server, "http://127.0.0.1:${server.address.port}") }
        finally { server.stop(0) }
    }
}
