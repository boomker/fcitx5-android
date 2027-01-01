/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.data.pinyin.customphrase

import org.fxboomk.fcitx5.android.core.FcitxUtils
import org.fxboomk.fcitx5.android.utils.readBounded
import java.io.InputStream
import java.io.Writer

/** One native pinyin/customphrase record per line. Multiline values use quoted escapes. */
internal object CustomPhraseFile {
    private const val MAX_BYTES = 4 * 1024 * 1024
    private const val MAX_ENTRIES = 50_000
    private val header = Regex("[A-Za-z]+,-?(?:[0-9]+|auto)=")

    class InvalidLine(val number: Int) : IllegalArgumentException()

    fun read(input: InputStream): List<PinyinCustomPhrase> {
        val text = input.readBounded(MAX_BYTES).decodeToString(throwOnInvalidSequence = true)
        val result = mutableListOf<PinyinCustomPhrase>()
        for ((index, line) in text.removePrefix("\uFEFF").lineSequence().withIndex()) {
            if ('\u0000' in line) throw InvalidLine(index + 1)
            if (line.isBlank() || line.startsWith('#') || line.startsWith(';')) continue
            require(result.size < MAX_ENTRIES)
            try {
                result.add(parseLine(line))
            } catch (_: IllegalArgumentException) {
                throw InvalidLine(index + 1)
            }
        }
        require(result.isNotEmpty())
        return result
    }

    private fun parseLine(line: String): PinyinCustomPhrase {
        val prefix = requireNotNull(header.matchAt(line, 0)).value
        val key = prefix.substringBefore(',')
        val token = prefix.substring(key.length + 1, prefix.lastIndex)
        val order = when (token) {
            "auto" -> 1
            "-auto" -> -1
            else -> token.toInt()
        }
        require(order != 0 && order != Int.MIN_VALUE)
        val value = decodeValue(line.substring(prefix.length))
        require(value.isNotEmpty())
        return PinyinCustomPhrase(key, order, value, autoFollow = token.endsWith("auto"))
    }

    // FcitxUtils is permissive about malformed escapes. Reject them before unescaping.
    private fun decodeValue(raw: String): String {
        if (!raw.startsWith('"')) return raw
        require(raw.length > 2 && raw.endsWith('"'))
        var i = 1
        while (i < raw.lastIndex) {
            when (raw[i++]) {
                '"' -> throw IllegalArgumentException()
                '\\' -> require(i < raw.lastIndex && raw[i++] in "\\\"nfrtv")
            }
        }
        return FcitxUtils.unescapeForValue(raw)
    }

    fun additions(
        existing: List<PinyinCustomPhrase>,
        incoming: List<PinyinCustomPhrase>,
    ): List<PinyinCustomPhrase> {
        val seen = existing.mapTo(hashSetOf()) { it.key to it.value }
        return incoming.filter { seen.add(it.key to it.value) }
    }

    fun write(output: Writer, items: List<PinyinCustomPhrase>) {
        for (item in items) {
            // The list label uses absolute order, but the file must retain disabled items.
            val order = when {
                !item.autoFollow -> item.order.toString()
                item.enabled -> "auto"
                else -> "-auto"
            }
            output.append(item.key).append(',').append(order).append('=')
                .append(FcitxUtils.escapeForValue(item.value)).append('\n')
        }
    }
}
