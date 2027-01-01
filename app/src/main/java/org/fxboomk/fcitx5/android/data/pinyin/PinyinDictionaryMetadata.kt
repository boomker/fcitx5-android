/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.data.pinyin

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Properties

internal data class PinyinDictionaryMetadata(
    val source: Source?,
    val alias: String? = null,
    val installedSha256: String? = null,
    val installedModified: Long? = null,
) {
    sealed interface Source {
        data class Url(val address: String) : Source
        data class Recommendation(val id: String, val version: Long, val sha256: String) : Source
    }

    companion object {
        fun fingerprint(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.forEachBlock(DEFAULT_BUFFER_SIZE) { buffer, size -> digest.update(buffer, 0, size) }
            return digest.digest().toHexString()
        }

        fun alias(value: String): String? = value.trim().takeIf { it.isNotEmpty() }?.also {
            require(it.length <= 120 && it.none(Char::isISOControl)) { "Invalid dictionary alias" }
        }
    }
}

/** Kept in private app storage because a user-supplied URL may contain query credentials. */
internal class PinyinDictionaryMetadataStore(private val directory: File) {
    private fun file(name: String): File {
        require(PinyinDictionaryTransfer.dictionaryName("$name.dict") == name)
        return File(directory, name)
    }

    fun read(name: String): PinyinDictionaryMetadata? {
        val file = file(name)
        if (!file.exists()) return null
        val data = Properties().apply { file.inputStream().use(::load) }
        val source = when (data.getProperty("type")) {
            "local" -> null
            "url" -> PinyinDictionaryMetadata.Source.Url(data.getProperty("url"))
            "recommended" -> PinyinDictionaryMetadata.Source.Recommendation(
                data.getProperty("id"), data.getProperty("version").toLong(), data.getProperty("sha256")
            )
            else -> throw IOException("Invalid dictionary source metadata")
        }
        return PinyinDictionaryMetadata(
            source, data.getProperty("alias"), data.getProperty("installed-sha256"),
            data.getProperty("installed-modified")?.toLong()
        )
    }

    // Listing can skip hashing unchanged files. Always verify before trusting an update source.
    fun readVerified(name: String, dictionary: File, listing: Boolean = false): PinyinDictionaryMetadata? =
        read(name)?.also { record ->
            val expected = record.installedSha256 ?: return@also
            if (listing && record.installedModified == dictionary.lastModified()) return@also
            if (expected != PinyinDictionaryMetadata.fingerprint(dictionary)) {
                throw IOException("Dictionary content does not match its metadata")
            }
        }

    fun setAlias(name: String, value: String?): PinyinDictionaryMetadata? {
        val alias = PinyinDictionaryMetadata.alias(value.orEmpty())
        val prior = read(name)
        val updated = if (prior?.source == null && alias == null) null
            else (prior ?: PinyinDictionaryMetadata(null)).copy(alias = alias)
        write(name, updated)
        return updated
    }

    fun write(name: String, metadata: PinyinDictionaryMetadata?) {
        val target = file(name)
        if (metadata == null) {
            if (target.exists() && !target.delete()) throw IOException("Cannot remove dictionary metadata")
            return
        }
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create dictionary metadata directory")
        val data = Properties().apply {
            when (val source = metadata.source) {
                null -> setProperty("type", "local")
                is PinyinDictionaryMetadata.Source.Url -> {
                    setProperty("type", "url")
                    setProperty("url", source.address)
                }
                is PinyinDictionaryMetadata.Source.Recommendation -> {
                    setProperty("type", "recommended")
                    setProperty("id", source.id)
                    setProperty("version", source.version.toString())
                    setProperty("sha256", source.sha256)
                }
            }
            metadata.alias?.let { setProperty("alias", it) }
            metadata.installedSha256?.let { setProperty("installed-sha256", it) }
            metadata.installedModified?.let { setProperty("installed-modified", it.toString()) }
        }
        val staging = File.createTempFile("metadata-", ".tmp", directory)
        try {
            staging.outputStream().use { data.store(it, null) }
            if (!staging.renameTo(target)) throw IOException("Cannot save dictionary metadata")
        } finally {
            staging.delete()
        }
    }
}
