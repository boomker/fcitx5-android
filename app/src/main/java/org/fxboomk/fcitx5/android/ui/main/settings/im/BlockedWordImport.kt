/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings.im

import java.io.InputStream
import org.fxboomk.fcitx5.android.utils.readBounded

internal object BlockedWordImport {
    private const val MAX_FILE_BYTES = 1024 * 1024
    private const val MAX_WORDS = 50_000

    fun read(input: InputStream): List<String> {
        val bytes = input.readBounded(MAX_FILE_BYTES)
        return parse(bytes.decodeToString(throwOnInvalidSequence = true)).also { require(it.isNotEmpty()) }
    }

    fun parse(text: String): List<String> {
        require(text.none { it.isISOControl() && it !in "\r\n\t" })
        val words = linkedSetOf<String>()
        for (part in text.removePrefix("\uFEFF").splitToSequence(',', '\r', '\n')) {
            val word = part.trim()
            if (word.isNotEmpty()) words.add(word)
            require(words.size <= MAX_WORDS)
        }
        return words.toList()
    }
}
