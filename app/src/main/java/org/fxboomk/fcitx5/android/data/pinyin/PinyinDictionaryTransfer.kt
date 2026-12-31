/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.data.pinyin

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
    private const val TIMEOUT_MS = 15_000
    private const val TOTAL_TIMEOUT_MS = 60_000L
    private val extensions = listOf(".dict.disable", ".dict", ".scel", ".txt")

    class DuplicateDictionaryException : IOException("Dictionary already exists")
    class DownloadTooLargeException : IOException("Dictionary download exceeds 64 MiB")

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

    /** Serialize the final collision check and rename, including concurrent local/remote imports. */
    @Synchronized
    fun install(directory: File, sourceName: String, convert: (File) -> Unit): File {
        val name = dictionaryName(sourceName)
        val target = File(directory, "$name.dict")
        if (target.exists() || File(directory, "$name.dict.disable").exists()) throw DuplicateDictionaryException()
        val staging = temporaryDirectory(directory)
        try {
            val converted = File(staging, "converted.dict")
            convert(converted)
            if (!converted.isFile || converted.length() == 0L) throw IOException("Dictionary conversion produced no data")
            if (target.exists() || File(directory, "$name.dict.disable").exists()) throw DuplicateDictionaryException()
            if (!converted.renameTo(target)) throw IOException("Cannot install dictionary")
            return target
        } finally {
            staging.deleteRecursively()
        }
    }

    fun copyBounded(input: InputStream, output: OutputStream, limit: Long, checkCancelled: () -> Unit) {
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
    }

    fun <T> withDownload(value: String, cache: File, checkCancelled: () -> Unit = {}, consume: (File) -> T): T {
        var uri = validateUrl(value)
        val started = System.nanoTime()
        fun checkDeadline() {
            checkCancelled()
            if ((System.nanoTime() - started) / 1_000_000 >= TOTAL_TIMEOUT_MS) throw SocketTimeoutException("Dictionary download timed out")
        }
        repeat(6) { redirect ->
            checkDeadline()
            val connection = uri.toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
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
                    uri = next
                } else {
                    if (status != HttpURLConnection.HTTP_OK) throw IOException("HTTP $status")
                    if (connection.contentLengthLong > MAX_DOWNLOAD_BYTES) throw DownloadTooLargeException()
                    val name = remoteFileName(uri.toString(), connection.getHeaderField("Content-Disposition"))
                    val directory = temporaryDirectory(cache)
                    try {
                        val file = File(directory, name)
                        connection.inputStream.use { input ->
                            file.outputStream().use { output -> copyBounded(input, output, MAX_DOWNLOAD_BYTES, ::checkDeadline) }
                        }
                        if (file.length() == 0L) throw IOException("Empty dictionary download")
                        if (connection.contentLengthLong >= 0 && file.length() != connection.contentLengthLong) throw IOException("Incomplete dictionary download")
                        checkDeadline()
                        return consume(file)
                    } finally {
                        directory.deleteRecursively()
                    }
                }
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Too many dictionary download redirects")
    }
}
