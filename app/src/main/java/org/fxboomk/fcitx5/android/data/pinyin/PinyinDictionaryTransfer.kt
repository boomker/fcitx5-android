/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.data.pinyin

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLDecoder

/** File boundaries shared by local imports and remote downloads. No converter writes to a live dictionary. */
internal object PinyinDictionaryTransfer {
    const val MAX_DOWNLOAD_BYTES = 64L * 1024 * 1024
    private const val MAX_INDEX_BYTES = 1024L * 1024
    private const val TIMEOUT_MS = 15_000
    private const val TOTAL_TIMEOUT_MS = 60_000L
    private val extensions = listOf(".dict.disable", ".dict", ".scel", ".txt")

    class DuplicateDictionaryException(val replaceableName: String? = null) : IOException("Dictionary already exists")
    class DownloadTooLargeException : IOException("Dictionary download exceeds 64 MiB")

    enum class Existing { Reject, Require }

    private enum class DownloadKind(val fixedFileName: String?, val totalTimeoutMs: Long = TOTAL_TIMEOUT_MS) {
        Url(null), Index("index-v2.json"), Apk("plugin.apk", 10 * 60_000L)
    }

    fun dictionaryName(fileName: String): String {
        require(fileName.isNotBlank() && fileName.toByteArray(Charsets.UTF_8).size <= 240 &&
            fileName.none { it == '/' || it == '\\' || it.isISOControl() } &&
            !fileName.startsWith('.') && fileName == fileName.trim()) { "Invalid dictionary filename" }
        val suffix = extensions.firstOrNull { fileName.endsWith(it) }
            ?: throw IllegalArgumentException("Unsupported dictionary format")
        return fileName.removeSuffix(suffix).also { require(it.isNotBlank()) { "Invalid dictionary filename" } }
    }

    fun validateUrl(value: String): URI {
        val uri = URI(value.trim())
        require(uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) { "Use an HTTP or HTTPS URL" }
        require(!uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.port in -1..65535) { "Invalid download URL" }
        return uri
    }

    fun remoteFileName(url: String, contentDisposition: String?): String {
        val encoded = contentDisposition?.let {
            Regex("(?:^|;)\\s*filename\\*\\s*=\\s*([^;]+)", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1)?.trim()
        }
        val plain = contentDisposition?.let {
            Regex("(?:^|;)\\s*filename\\s*=\\s*(?:\"([^\"]*)\"|([^;]*))", RegexOption.IGNORE_CASE)
                .find(it)?.let { match -> match.groupValues[1].ifEmpty { match.groupValues[2].trim() } }
        }
        val name = when {
            encoded != null -> {
                val parts = encoded.trim('"').split('\'', limit = 3)
                require(parts.size == 3 && parts[0].equals("UTF-8", true)) { "Unsupported filename encoding" }
                URLDecoder.decode(parts[2].replace("+", "%2B"), "UTF-8")
            }
            plain != null -> plain
            // Select the encoded segment first, so an encoded slash cannot become a path separator.
            else -> URLDecoder.decode(URI(url).rawPath.orEmpty().substringAfterLast('/').replace("+", "%2B"), "UTF-8")
        }
        dictionaryName(name)
        return name
    }

    private fun temporaryDirectory(parent: File): File {
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Cannot create dictionary directory")
        return File.createTempFile("pinyin-import-", ".tmp", parent).also {
            if (!it.delete() || !it.mkdir()) throw IOException("Cannot create temporary dictionary directory")
        }
    }

    fun <T> withInput(cache: File, name: String, stream: InputStream, consume: (File) -> T): T = stream.use { input ->
        dictionaryName(name)
        val directory = temporaryDirectory(cache)
        try {
            val file = File(directory, name)
            file.outputStream().use { input.copyTo(it) }
            consume(file)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun destination(directory: File, name: String, existing: Existing): File {
        val enabled = File(directory, "$name.dict")
        val disabled = File(directory, "$name.dict.disable")
        if (enabled.exists() && disabled.exists()) throw DuplicateDictionaryException()
        val current = listOf(enabled, disabled).firstOrNull { it.exists() }
        if (current != null) {
            if (!current.isFile) throw DuplicateDictionaryException()
            if (existing == Existing.Reject) throw DuplicateDictionaryException(name)
            return current
        }
        if (existing == Existing.Require) throw IOException("Dictionary no longer exists")
        return enabled
    }

    /** Convert in the target directory, then publish with a single rename on the same filesystem. */
    fun install(
        directory: File,
        sourceName: String,
        existing: Existing = Existing.Reject,
        checkCancelled: () -> Unit = {},
        beforeCommit: () -> (() -> Unit)? = { null },
        convert: (File) -> Unit
    ): File {
        val name = dictionaryName(sourceName)
        synchronized(this) { destination(directory, name, existing) }
        val staging = temporaryDirectory(directory)
        try {
            val converted = File(staging, "converted.dict")
            convert(converted)
            if (!converted.isFile || converted.length() == 0L) throw IOException("Dictionary conversion produced no data")
            return synchronized(this) {
                checkCancelled()
                val target = destination(directory, name, existing)
                val rollback = beforeCommit()
                if (!converted.renameTo(target)) {
                    rollback?.invoke()
                    throw IOException("Cannot install dictionary")
                }
                target
            }
        } finally {
            staging.deleteRecursively()
        }
    }

    fun copyBounded(input: InputStream, output: OutputStream, limit: Long, checkCancelled: () -> Unit): Long {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var count = 0L
        while (true) {
            checkCancelled()
            val read = input.read(buffer)
            if (read < 0) break
            count += read
            if (count > limit) throw DownloadTooLargeException()
            output.write(buffer, 0, read)
        }
        checkCancelled()
        return count
    }

    fun <T> withDownload(value: String, cache: File, checkCancelled: () -> Unit = {}, consume: (File) -> T): T =
        downloadFile(value, cache, DownloadKind.Url, MAX_DOWNLOAD_BYTES, checkCancelled, System::nanoTime, consume)

    fun downloadRepositoryIndex(
        url: String, checkCancelled: () -> Unit, nanoTime: () -> Long = System::nanoTime
    ): String {
        val index = ByteArrayOutputStream()
        download(url, DownloadKind.Index, MAX_INDEX_BYTES, checkCancelled, nanoTime) { index }
        return index.toString("UTF-8")
    }

    fun <T> withRepositoryApk(
        url: String,
        cache: File,
        limit: Long,
        checkCancelled: () -> Unit,
        nanoTime: () -> Long = System::nanoTime,
        consume: (File) -> T
    ): T = downloadFile(url, cache, DownloadKind.Apk, limit, checkCancelled, nanoTime, consume)

    private fun <T> downloadFile(
        value: String,
        cache: File,
        kind: DownloadKind,
        limit: Long,
        checkCancelled: () -> Unit,
        nanoTime: () -> Long,
        consume: (File) -> T
    ): T {
        val directory = temporaryDirectory(cache)
        try {
            val (name, count) = download(value, kind, limit, checkCancelled, nanoTime) {
                File(directory, it).outputStream()
            }
            val file = File(directory, name)
            if (file.length() != count) throw IOException("Incomplete dictionary download")
            checkCancelled()
            return consume(file)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun download(
        value: String,
        kind: DownloadKind,
        limit: Long,
        checkCancelled: () -> Unit,
        nanoTime: () -> Long,
        openOutput: (String) -> OutputStream
    ): Pair<String, Long> {
        var uri = validateUrl(value)
        val original = uri
        val started = nanoTime()
        fun checkDeadline() {
            checkCancelled()
            if ((nanoTime() - started) / 1_000_000 >= kind.totalTimeoutMs) throw SocketTimeoutException("Dictionary download timed out")
        }
        repeat(6) { redirect ->
            checkDeadline()
            val connection = uri.toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                connection.setRequestProperty("Accept-Encoding", "identity")
                val status = connection.responseCode
                checkDeadline()
                if (status in listOf(301, 302, 303, 307, 308)) {
                    if (redirect == 5) throw IOException("Too many dictionary download redirects")
                    val location = connection.getHeaderField("Location") ?: throw IOException("Missing redirect URL")
                    val next = validateUrl(uri.resolve(location).toString())
                    require(!(uri.scheme.equals("https", true) && next.scheme.equals("http", true))) { "Insecure download redirect" }
                    if (kind != DownloadKind.Url &&
                        (!next.host.equals(original.host, true) || next.port != original.port)) {
                        throw IOException("Dictionary repository redirected outside its origin")
                    }
                    uri = next
                } else {
                    if (status != HttpURLConnection.HTTP_OK) throw IOException("HTTP $status")
                    val length = connection.contentLengthLong
                    if (length > limit) throw DownloadTooLargeException()
                    val name = kind.fixedFileName ?: remoteFileName(uri.toString(), connection.getHeaderField("Content-Disposition"))
                    val count = connection.inputStream.use { input ->
                        openOutput(name).use { output -> copyBounded(input, output, limit, ::checkDeadline) }
                    }
                    if (count == 0L) throw IOException("Empty dictionary download")
                    if (length >= 0 && count != length) throw IOException("Incomplete dictionary download")
                    checkDeadline()
                    return name to count
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Too many dictionary download redirects")
    }
}
