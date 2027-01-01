/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.data.pinyin

import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.data.DataManager
import org.fxboomk.fcitx5.android.data.pinyin.PinyinDictionaryMetadata.Source
import org.fxboomk.fcitx5.android.data.pinyin.PinyinDictionaryTransfer.Existing
import org.fxboomk.fcitx5.android.data.pinyin.dict.BuiltinDictionary
import org.fxboomk.fcitx5.android.data.pinyin.dict.LibIMEDictionary
import org.fxboomk.fcitx5.android.data.pinyin.dict.PinyinDictionary
import org.fxboomk.fcitx5.android.utils.appContext
import org.fxboomk.fcitx5.android.utils.errorArg
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CancellationException

object PinyinDictManager {

    private val pinyinDicDir = File(
        appContext.getExternalFilesDir(null)!!, "data/pinyin/dictionaries"
    ).also { it.mkdirs() }

    private val builtinPinyinDictDir = File(
        DataManager.dataDir, "usr/share/fcitx5/pinyin/dictionaries"
    )

    private val nativeDir = File(appContext.applicationInfo.nativeLibraryDir)
    private val metadata = PinyinDictionaryMetadataStore(File(appContext.noBackupFilesDir, "pinyin-dictionary-metadata"))

    internal class RemoteDictionaryContentException(cause: Throwable) : IOException(cause)

    private val scel2org5 by lazy { File(nativeDir, scel2org5Name) }

    fun listDictionaries(): List<PinyinDictionary> {
        val builtin = mutableListOf<PinyinDictionary>()
        builtinPinyinDictDir.listFiles()?.forEach {
            if (it.extension == PinyinDictionary.Type.LibIME.ext) {
                builtin.add(BuiltinDictionary(it))
            }
        }
        builtin.sortBy { it.name }
        val user = mutableListOf<PinyinDictionary>()
        pinyinDicDir.listFiles()?.forEach {
            PinyinDictionary.new(it)?.let { dict ->
                if (dict is LibIMEDictionary) {
                    dict.metadata = readMetadata(dict.name)
                    user.add(dict)
                }
            }
        }
        user.sortBy { it.name }
        return builtin + user
    }

    private fun readMetadata(name: String): PinyinDictionaryMetadata? = try {
        metadata.read(name)
    } catch (_: Exception) {
        // Leave a dictionary with unreadable metadata usable as an ordinary dictionary.
        null
    }

    private fun install(
        file: File,
        name: String = PinyinDictionaryTransfer.dictionaryName(file.name),
        existing: Existing = Existing.Reject,
        checkCancelled: () -> Unit = {},
        source: Source? = null,
        expectedSource: Source? = null,
        defaultAlias: String? = null
    ): LibIMEDictionary {
        if (builtinPinyinDictDir.resolve("$name.dict").exists()) {
            throw PinyinDictionaryTransfer.DuplicateDictionaryException()
        }
        val raw =
            PinyinDictionary.new(file) ?: errorArg(R.string.exception_dict_filename, file.path)
        var updatedMetadata: PinyinDictionaryMetadata? = null
        val installed = PinyinDictionaryTransfer.install(pinyinDicDir, "$name.dict", existing, checkCancelled, {
            val previous = readMetadata(name).takeIf { existing != Existing.Reject }
            if (expectedSource != null && previous?.source != expectedSource) {
                throw IOException("Dictionary source changed during download")
            }
            val previousSource = previous?.source
            updatedMetadata = when {
                source != null -> PinyinDictionaryMetadata(source, if (previous == null) defaultAlias else previous.alias)
                previous != null && previousSource is Source.Recommendation -> previous.copy(source = previousSource.copy(sha256 = ""))
                else -> previous
            }
            if (updatedMetadata == previous && existing != Existing.Reject) null
            else {
                val before = if (existing == Existing.Reject) readMetadata(name) else previous
                val rollback = { metadata.write(name, before) }
                metadata.write(name, updatedMetadata)
                rollback
            }
        }) {
            if (raw is LibIMEDictionary) pinyinDictValidate(file.absolutePath)
            raw.toLibIMEDictionary(it)
        }
        val new = LibIMEDictionary(installed).also { it.metadata = updatedMetadata }
        Timber.d("Converted $raw to $new")
        return new
    }

    fun importFromFile(file: File): Result<LibIMEDictionary> = runCatching { install(file) }

    fun importFromInputStream(stream: InputStream, name: String): Result<LibIMEDictionary> =
        importFromInputStream(stream, name, null) {}

    internal fun importFromInputStream(
        stream: InputStream, name: String, replaceName: String?, checkCancelled: () -> Unit
    ): Result<LibIMEDictionary> = runCatching {
        PinyinDictionaryTransfer.withInput(appContext.cacheDir, name, stream) {
            if (replaceName == null) install(it, checkCancelled = checkCancelled)
            else {
                require(PinyinDictionaryTransfer.dictionaryName(it.name) == replaceName) { "Dictionary filename changed" }
                install(it, replaceName, Existing.Require, checkCancelled)
            }
        }
    }

    internal fun importFromUrl(
        address: String, checkCancelled: () -> Unit, replaceName: String? = null
    ): LibIMEDictionary {
        val source = Source.Url(address)
        return PinyinDictionaryTransfer.withDownload(address, appContext.cacheDir, checkCancelled) { file ->
            remoteContent {
                if (replaceName == null) install(file, checkCancelled = checkCancelled, source = source)
                else install(file, replaceName, Existing.Require, checkCancelled, source, expectedSource = source)
            }
        }
    }

    internal fun importRecommended(
        recommendation: RecommendedPinyinDictionary, checkCancelled: () -> Unit,
        previous: Source.Recommendation? = null
    ): LibIMEDictionary? {
        val cache = appContext.cacheDir
        val release = recommendation.fetchRelease(checkCancelled)
        if (previous != null && (release.version < previous.version ||
                release.version == previous.version && release.sha256 == previous.sha256)) return null
        val source = Source.Recommendation(recommendation.alias, release.version, release.sha256)
        return recommendation.withDictionary(release, cache, checkCancelled) { file ->
            remoteContent {
                install(file, recommendation.stableName, if (previous == null) Existing.Reject else Existing.Require,
                    checkCancelled, source, previous, recommendation.alias)
            }
        }
    }

    private inline fun <T> remoteContent(block: () -> T): T = try {
        block()
    } catch (e: Exception) {
        when (e) {
            is PinyinDictionaryTransfer.DuplicateDictionaryException, is CancellationException -> throw e
            else -> throw RemoteDictionaryContentException(e)
        }
    }

    internal fun rename(dictionary: LibIMEDictionary, alias: String?) = synchronized(PinyinDictionaryTransfer) {
        if (dictionary.file.parentFile != pinyinDicDir || !dictionary.file.isFile) {
            throw IOException("Missing user dictionary")
        }
        dictionary.metadata = metadata.setAlias(dictionary.name, alias)
    }

    internal fun delete(dictionary: LibIMEDictionary) = synchronized(PinyinDictionaryTransfer) {
        if (dictionary.file.delete()) {
            runCatching { metadata.write(dictionary.name, null) }
                .onFailure { Timber.w("Could not remove pinyin dictionary metadata") }
        }
    }

    fun sougouDictConv(src: String, dest: String) {
        val process = Runtime.getRuntime()
            .exec(
                arrayOf(scel2org5.absolutePath, "-o", dest, src),
                arrayOf("LD_LIBRARY_PATH=${nativeDir.absolutePath}")
            )
        process.waitFor()
        if (process.exitValue() != 0) {
            throw IOException(process.errorStream.bufferedReader().readText())
        }
    }

    @JvmStatic
    external fun pinyinDictConv(src: String, dest: String, mode: Boolean)

    @JvmStatic
    private external fun pinyinDictValidate(src: String)

    const val MODE_BIN_TO_TXT = true
    const val MODE_TXT_TO_BIN = false
    private const val scel2org5Name = "libscel2org5.so"

}
