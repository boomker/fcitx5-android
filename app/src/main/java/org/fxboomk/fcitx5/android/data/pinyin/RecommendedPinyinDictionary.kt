/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.data.pinyin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipFile

internal enum class RecommendedPinyinDictionary(val alias: String, plugin: String) {
    Moegirl("moegirl", "pinyin_moegirl"),
    Wikipedia("wikipedia", "pinyin_zhwiki"),
    Wikisource("wikisource", "pinyin_zhwikisource");

    val packageName = "org.fcitx.fcitx5.android.plugin.$plugin"
    val stableName = "fdroid-$plugin"

    data class Release(val version: Long, val apkName: String, val size: Long, val sha256: String)

    class BatchIndex(private val download: () -> String) {
        private val index by lazy {
            runCatching { Json.parseToJsonElement(download()) as? JsonObject ?: throw IOException("Invalid F-Droid index") }
        }

        fun release(dictionary: RecommendedPinyinDictionary): Release = dictionary.latestRelease(index.getOrThrow())
    }

    fun latestRelease(index: String): Release = BatchIndex { index }.release(this)

    private fun latestRelease(root: JsonObject): Release {
        val versions = root.obj("packages").obj(packageName).obj("versions")
        val newest = versions.values.asSequence().map { item ->
            val release = item as? JsonObject ?: throw IOException("Invalid F-Droid release")
            release.obj("manifest").number("versionCode") to release
        }.maxWithOrNull(compareBy({ it.first }, { (it.second["added"] as? JsonPrimitive)?.longOrNull ?: 0 }))
            ?: throw IOException("No F-Droid release for $packageName")
        val file = newest.second.obj("file")
        val name = file.string("name").removePrefix("/")
        if (!Regex("""${Regex.escape(packageName)}-[A-Za-z0-9._-]+\.apk""").matches(name)) {
            throw IOException("Invalid F-Droid APK filename")
        }
        val size = file.number("size")
        if (size > PinyinDictionaryTransfer.MAX_DOWNLOAD_BYTES) throw PinyinDictionaryTransfer.DownloadTooLargeException()
        val sha256 = file.string("sha256")
        if (!Regex("[0-9a-f]{64}").matches(sha256)) throw IOException("Invalid F-Droid APK digest")
        return Release(newest.first, name, size, sha256)
    }

    fun fetchRelease(checkCancelled: () -> Unit): Release = batchIndex(checkCancelled).release(this)

    fun <T> withDictionary(
        release: Release, cache: File, checkCancelled: () -> Unit, consume: (File) -> T
    ): T = PinyinDictionaryTransfer.withRepositoryApk(
        "$REPOSITORY/${release.apkName}", cache, release.size, checkCancelled
    ) { apk ->
        val dictionary = File(apk.parentFile, "$stableName.dict")
        extractDictionary(apk, release, dictionary, checkCancelled)
        consume(dictionary)
    }

    fun extractDictionary(apk: File, release: Release, destination: File, checkCancelled: () -> Unit = {}) {
        if (apk.length() != release.size) throw IOException("F-Droid APK size mismatch")
        val digest = MessageDigest.getInstance("SHA-256")
        checkCancelled()
        apk.forEachBlock(DEFAULT_BUFFER_SIZE) { buffer, size ->
            checkCancelled()
            digest.update(buffer, 0, size)
        }
        if (digest.digest().toHexString() != release.sha256) throw IOException("F-Droid APK digest mismatch")
        ZipFile(apk).use { zip ->
            if (zip.size() > MAX_APK_ENTRIES) throw IOException("Too many entries in F-Droid APK")
            val entry = zip.entries().asSequence().singleOrNull { candidate ->
                checkCancelled()
                !candidate.isDirectory && candidate.name.startsWith(ASSETS) &&
                    candidate.name.removePrefix(ASSETS).let { it.endsWith(".dict") && '/' !in it && '\\' !in it }
            } ?: throw IOException("Expected one dictionary asset in F-Droid APK")
            if (entry.size > PinyinDictionaryTransfer.MAX_DOWNLOAD_BYTES) throw PinyinDictionaryTransfer.DownloadTooLargeException()
            if (entry.size <= 0) throw IOException("Empty dictionary asset")
            zip.getInputStream(entry).use { input ->
                destination.outputStream().use { output ->
                    PinyinDictionaryTransfer.copyBounded(input, output, entry.size, checkCancelled)
                }
            }
            if (destination.length() != entry.size) throw IOException("Incomplete dictionary asset")
        }
    }

    companion object {
        fun batchIndex(checkCancelled: () -> Unit) = BatchIndex {
            PinyinDictionaryTransfer.downloadRepositoryIndex("$REPOSITORY/index-v2.json", checkCancelled)
        }

        const val REPOSITORY = "https://f5a.torus.icu/fdroid/repo"
        internal const val ASSETS = "assets/usr/share/fcitx5/pinyin/dictionaries/"
        private const val MAX_APK_ENTRIES = 4096

        private fun JsonObject.obj(key: String): JsonObject =
            get(key) as? JsonObject ?: throw IOException("Missing F-Droid index object $key")

        private fun JsonObject.string(key: String): String =
            (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
                ?: throw IOException("Missing F-Droid index string $key")

        private fun JsonObject.number(key: String): Long =
            (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it > 0 }
                ?: throw IOException("Invalid F-Droid index number $key")
    }
}
