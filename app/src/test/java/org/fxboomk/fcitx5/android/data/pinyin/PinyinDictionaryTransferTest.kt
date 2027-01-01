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
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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

    @Test fun confirmedReplacementPreservesEnabledOrDisabledPathAndOldBytesOnFailure() {
        listOf("words.dict", "words.dict.disable").forEach { name ->
            val dest = temporaryFolder.newFolder()
            val original = File(dest, name).apply { writeText("old dictionary") }
            val existing = PinyinDictionaryTransfer.Existing.Require
            assertThrows(IOException::class.java) {
                PinyinDictionaryTransfer.install(dest, "words.txt", existing) {
                    it.writeText("partial")
                    throw IOException("invalid dictionary")
                }
            }
            assertEquals("old dictionary", original.readText())
            val replacement = PinyinDictionaryTransfer.install(dest, "words.txt", existing) { it.writeText("new dictionary") }
            assertEquals(original, replacement)
            assertEquals("new dictionary", replacement.readText())
            assertEquals(listOf(original), dest.listFiles()!!.toList())
        }
    }

    @Test fun localAliasNeedsNoPreviousMetadataAndClearingRemovesIt() {
        val directory = temporaryFolder.newFolder()
        val store = PinyinDictionaryMetadataStore(directory)
        assertNull(store.read("words"))
        val saved = store.setAlias("words", "  本地词库  ")
        assertEquals("本地词库", saved?.alias)
        assertNull(saved?.source)
        assertEquals(saved, PinyinDictionaryMetadataStore(directory).read("words"))
        listOf("a\nb", "a".repeat(121)).forEach { invalid ->
            assertThrows(IllegalArgumentException::class.java) { store.setAlias("words", invalid) }
            assertEquals(saved, store.read("words"))
        }
        assertThrows(IllegalArgumentException::class.java) { store.setAlias("../words", "test") }
        assertNull(store.setAlias("words", "  "))
        assertNull(store.read("words"))
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun restoredOrUncommittedBytesCannotReuseAnotherDictionarySource() {
        val store = PinyinDictionaryMetadataStore(temporaryFolder.newFolder())
        val dictionary = temporaryFolder.newFile("words.dict")
        val newer = temporaryFolder.newFile("converted.dict").apply { writeText("new") }
        for (source in listOf(
            PinyinDictionaryMetadata.Source.Recommendation("moegirl", 2, "a".repeat(64)),
            PinyinDictionaryMetadata.Source.Url("https://example.com/private?token=secret")
        )) {
            dictionary.writeText("old")
            val metadata = PinyinDictionaryMetadata(source, "alias", PinyinDictionaryMetadata.fingerprint(newer))
            store.write("words", metadata) // Interrupted after metadata commit and before dictionary rename.
            assertThrows(IOException::class.java) { store.readVerified("words", dictionary) }
            dictionary.writeText("new")
            assertEquals(metadata, store.readVerified("words", dictionary))
            store.setAlias("words", "renamed")
            assertEquals(metadata.copy(alias = "renamed"), store.readVerified("words", dictionary))
            dictionary.writeText("old") // Older backup with the same filename and size.
            assertThrows(IOException::class.java) { store.readVerified("words", dictionary) }
        }
    }

    @Test fun settingAnAliasDoesNotReplaceUnreadableSourceMetadata() {
        val directory = temporaryFolder.newFolder()
        val store = PinyinDictionaryMetadataStore(directory)
        val file = File(directory, "words").apply { writeText("type=unknown") }
        assertThrows(IOException::class.java) { store.setAlias("words", "本地别名") }
        assertEquals("type=unknown", file.readText())
    }

    @Test fun changingOrClearingAliasPreservesOriginalRemoteSource() {
        val store = PinyinDictionaryMetadataStore(temporaryFolder.newFolder())
        listOf(
            PinyinDictionaryMetadata.Source.Url("https://example.com/dict?token=private"),
            PinyinDictionaryMetadata.Source.Recommendation("moegirl", 12, "a".repeat(64))
        ).forEach { source ->
            store.write("words", PinyinDictionaryMetadata(source))
            store.setAlias("words", "自定义")
            assertEquals(PinyinDictionaryMetadata(source, "自定义"), store.read("words"))
            store.setAlias("words", null)
            assertEquals(PinyinDictionaryMetadata(source), store.read("words"))
        }
    }

    @Test fun remoteReplacementUsesOriginalUrlAndStableNameAcrossDifferentDownloads() = withServer { server, base ->
        val cache = temporaryFolder.newFolder()
        val dest = temporaryFolder.newFolder()
        val metadata = PinyinDictionaryMetadataStore(temporaryFolder.newFolder())
        val url = "$base/original?token=private"
        val source = PinyinDictionaryMetadata(PinyinDictionaryMetadata.Source.Url(url), "自定义别名")
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        server.createContext("/original") {
            assertEquals("token=private", it.requestURI.rawQuery)
            val attempt = attempts.incrementAndGet()
            it.responseHeaders.add("Location", if (attempt == 1) "/words.txt" else "/updated.txt")
            it.sendResponseHeaders(302, -1)
            it.close()
        }
        server.createContext("/words.txt") {
            it.sendResponseHeaders(200, 3)
            it.responseBody.use { body -> body.write("old".toByteArray()) }
        }
        server.createContext("/updated.txt") {
            if (attempts.get() == 3) {
                it.sendResponseHeaders(503, -1)
                it.close()
            } else {
                it.sendResponseHeaders(200, 3)
                it.responseBody.use { body -> body.write("new".toByteArray()) }
            }
        }
        val initial = PinyinDictionaryTransfer.withDownload(url, cache) { download ->
            PinyinDictionaryTransfer.install(dest, download.name) { download.copyTo(it) }
        }
        metadata.write("words", source)
        val disabled = File(dest, "words.dict.disable")
        assertTrue(initial.renameTo(disabled))
        fun update() = PinyinDictionaryTransfer.withDownload(
            (metadata.read("words")!!.source as PinyinDictionaryMetadata.Source.Url).address, cache
        ) { download ->
            assertEquals("updated.txt", download.name)
            PinyinDictionaryTransfer.install(dest, "words.dict", PinyinDictionaryTransfer.Existing.Require) {
                download.copyTo(it)
            }
        }
        assertEquals(disabled, update())
        assertEquals("new", disabled.readText())
        assertThrows(IOException::class.java) { update() }
        assertEquals("new", disabled.readText())
        assertEquals(source, metadata.read("words"))
        assertEquals(listOf(disabled), dest.listFiles()!!.toList())
        assertTrue(cache.listFiles()!!.isEmpty())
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

    @Test fun repositoryIndexIsFreshAndBoundedEvenForChunkedResponses() = withServer { server, base ->
        val responses = listOf("第一版", "newer", "", "x".repeat(1024 * 1024 + 1)).iterator()
        server.createContext("/index") {
            it.sendResponseHeaders(200, 0)
            it.responseBody.use { stream -> stream.write(responses.next().toByteArray()) }
        }
        fun fetch() = PinyinDictionaryTransfer.downloadRepositoryIndex("$base/index", {})
        assertEquals("第一版", fetch())
        assertEquals("newer", fetch())
        assertThrows(IOException::class.java) { fetch() }
        assertThrows(PinyinDictionaryTransfer.DownloadTooLargeException::class.java) { fetch() }
    }

    @Test fun repositoryIndexRejectsCrossOriginRedirectAndHonorsCancellation() = withServer { server, base ->
        server.createContext("/redirect") {
            it.responseHeaders.add("Location", base.replace("127.0.0.1", "localhost") + "/index")
            it.sendResponseHeaders(302, -1)
            it.close()
        }
        server.createContext("/index") {
            it.sendResponseHeaders(200, 4)
            it.responseBody.use { stream -> stream.write("data".toByteArray()) }
        }
        val redirectError = assertThrows(IOException::class.java) {
            PinyinDictionaryTransfer.downloadRepositoryIndex("$base/redirect", {})
        }
        assertEquals("Dictionary repository redirected outside its origin", redirectError.message)
        var checks = 0
        assertThrows(CancellationException::class.java) {
            PinyinDictionaryTransfer.downloadRepositoryIndex("$base/index", {
                if (++checks >= 3) throw CancellationException("cancelled")
            })
        }
    }

    @Test fun repositoryApkIsVerifiedBeforeExtractionAndCleanedOnFailure() = withServer { server, base ->
        val cache = temporaryFolder.newFolder()
        val bytes = ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry(RecommendedPinyinDictionary.ASSETS + "sample.dict"))
                zip.write("dictionary".toByteArray())
            }
        }.toByteArray()
        server.createContext("/plugin.apk") {
            it.sendResponseHeaders(200, 0)
            it.responseBody.use { stream -> stream.write(bytes) }
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
        val release = RecommendedPinyinDictionary.Release(1, "plugin.apk", bytes.size.toLong(), hash)
        fun fetch(expected: RecommendedPinyinDictionary.Release) = PinyinDictionaryTransfer.withRepositoryApk(
            "$base/${expected.apkName}", cache, expected.size, {}
        ) { apk ->
            val destination = apk.resolveSibling("sample.dict")
            RecommendedPinyinDictionary.Wikisource.extractDictionary(apk, expected, destination)
            destination.readText()
        }
        assertEquals("dictionary", fetch(release))
        assertTrue(cache.listFiles()!!.isEmpty())
        assertThrows(IOException::class.java) { fetch(release.copy(sha256 = "0".repeat(64))) }
        assertTrue(cache.listFiles()!!.isEmpty())
        assertThrows(PinyinDictionaryTransfer.DownloadTooLargeException::class.java) {
            fetch(release.copy(size = release.size - 1))
        }
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test fun onlyRepositoryApkCanContinueBeyondSixtySecondsAndStopsAtTenMinutes() = withServer { server, base ->
        val cache = temporaryFolder.newFolder()
        server.createContext("/repository") {
            it.sendResponseHeaders(200, 4)
            it.responseBody.use { stream -> stream.write("data".toByteArray()) }
        }
        fun clock(elapsedMs: Long): () -> Long {
            var checks = 0
            // Start the virtual clock after the response and first body chunk arrive.
            return { if (checks++ < 4) 0 else elapsedMs * 1_000_000 }
        }
        fun index(ms: Long) = PinyinDictionaryTransfer.downloadRepositoryIndex("$base/repository", {}, clock(ms))
        fun apk(ms: Long) = PinyinDictionaryTransfer.withRepositoryApk(
            "$base/repository", cache, 4, {}, clock(ms)
        ) { it.readText() }
        assertEquals("data", index(59_999))
        assertThrows(SocketTimeoutException::class.java) { index(60_000) }
        assertEquals("data", apk(60_000))
        assertEquals("data", apk(599_999))
        assertThrows(SocketTimeoutException::class.java) { apk(600_000) }
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    private fun withServer(test: (HttpServer, String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.start()
        try { test(server, "http://127.0.0.1:${server.address.port}") }
        finally { server.stop(0) }
    }
}
