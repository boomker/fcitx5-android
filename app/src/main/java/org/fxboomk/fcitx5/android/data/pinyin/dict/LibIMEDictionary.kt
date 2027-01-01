/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.data.pinyin.dict

import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.pinyin.PinyinDictManager
import org.fxboomk.fcitx5.android.data.pinyin.PinyinDictionaryMetadata
import org.fxboomk.fcitx5.android.data.pinyin.PinyinDictionaryTransfer
import org.fxboomk.fcitx5.android.utils.errorArg
import java.io.File

class LibIMEDictionary(file: File) : PinyinDictionary() {

    override var file: File = file
        private set

    var isEnabled: Boolean = true
        private set

    override val type: Type = Type.LibIME

    internal var metadata: PinyinDictionaryMetadata? = null
    internal var metadataUnavailable = false

    val displayName: String
        get() = metadata?.alias ?: (metadata?.source as? PinyinDictionaryMetadata.Source.Recommendation)?.id ?: name

    override val name: String
        get() = if (isEnabled) super.name
        else file.name.removeSuffix(".${type.ext}.$DISABLE")

    init {
        ensureFileExists()
        isEnabled = when {
            file.extension == type.ext -> {
                true
            }
            file.name.endsWith(".${type.ext}.$DISABLE") -> {
                false
            }
            else -> errorArg(R.string.exception_libime_dict_filename, file.name)
        }
    }

    fun enable() = setEnabled(true)

    fun disable() = setEnabled(false)

    private fun setEnabled(enabled: Boolean) = synchronized(PinyinDictionaryTransfer) {
        if (isEnabled != enabled) {
            val suffix = if (enabled) "" else ".$DISABLE"
            val newFile = file.resolveSibling("$name.${type.ext}$suffix")
            if (!newFile.exists() && file.renameTo(newFile)) {
                file = newFile
                isEnabled = enabled
            }
        }
    }

    override fun toTextDictionary(dest: File): TextDictionary {
        ensureTxt(dest)
        PinyinDictManager.pinyinDictConv(
            file.absolutePath,
            dest.absolutePath,
            PinyinDictManager.MODE_BIN_TO_TXT
        )
        return TextDictionary(dest)
    }

    override fun toLibIMEDictionary(dest: File): LibIMEDictionary {
        ensureBin(dest)
        file.copyTo(dest)
        return LibIMEDictionary(dest)
    }

    companion object {
        const val DISABLE = "disable"
    }
}
