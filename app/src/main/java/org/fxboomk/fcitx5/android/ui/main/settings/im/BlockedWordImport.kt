/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings.im

import java.io.InputStream
import java.io.Writer
import org.fxboomk.fcitx5.android.core.BlockedWordReplacement
import org.fxboomk.fcitx5.android.utils.readBounded

internal object BlockedWordImport {
    private const val MAX_FILE_BYTES = 1024 * 1024
    private const val MAX_WORDS = 50_000

    data class Entries(val words: List<String>, val replacements: Map<String, BlockedWordReplacement>)

    fun read(input: InputStream, csvPairs: Boolean = false): Entries {
        val text = input.readBounded(MAX_FILE_BYTES).decodeToString(throwOnInvalidSequence = true)
            .removePrefix("\uFEFF")
        val first = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
        val header = first.split(',', '\t', limit = 4).map { it.trim().removeSurrounding("\"") }
        val hasHeader = header.size >= 2 && header[0] in listOf("word", "屏蔽词", "被屏蔽词", "屏蔽詞", "被屏蔽詞") &&
            header[1] in listOf("replacement", "替换词", "替換詞")
        if (hasHeader && header.size > 2) {
            require(header.size == 3 && header[2] in listOf("in_phrases", "词组中也替换", "詞組中也替換"))
        }
        // Unmarked comma lists have always meant independent words, even for .csv files.
        val delimiter = when {
            hasHeader -> if ('\t' in first) '\t' else ','
            csvPairs -> ','
            '\t' in text && text.lineSequence().any { '\t' in it.trim() } -> '\t'
            else -> return Entries(parse(text).also { require(it.isNotEmpty()) }, emptyMap())
        }
        validate(text)
        val words = linkedSetOf<String>()
        val rules = mutableMapOf<String, BlockedWordReplacement>()
        var skipHeader = hasHeader
        readRows(text, delimiter) { row ->
            if (row.all(String::isBlank)) return@readRows
            if (skipHeader) {
                skipHeader = false
                return@readRows
            }
            val word = row[0]
            require(word.isNotBlank())
            words.add(word)
            require(words.size <= MAX_WORDS)
            val replacement = row.getOrNull(1).orEmpty()
            val phrases = when (row.getOrNull(2)?.lowercase()) {
                null, "", "0", "false" -> false
                "1", "true" -> true
                else -> throw IllegalArgumentException("Invalid phrase flag")
            }
            if (replacement.isBlank()) {
                require(!phrases)
            } else {
                val rule = BlockedWordReplacement(replacement, phrases)
                val previous = rules.put(word, rule)
                require(previous == null || previous == rule)
            }
        }
        require(words.isNotEmpty())
        return Entries(words.toList(), rules)
    }

    // Quoted fields preserve delimiters, whitespace, doubled quotes and embedded line breaks.
    private fun readRows(text: String, delimiter: Char, consume: (List<String>) -> Unit) {
        var i = 0
        val row = ArrayList<String>(3)
        while (i < text.length) {
            row.clear()
            while (true) {
                require(row.size < 3)
                if (text.getOrNull(i) == '"') {
                    i++
                    val field = StringBuilder()
                    while (true) {
                        val end = text.indexOf('"', i)
                        require(end >= 0)
                        field.append(text, i, end)
                        i = end + 1
                        if (text.getOrNull(i) != '"') break
                        field.append('"')
                        i++
                    }
                    row.add(field.toString())
                    require(i == text.length || text[i] == delimiter || text[i] in "\r\n")
                } else {
                    val start = i
                    while (i < text.length && text[i] != delimiter && text[i] !in "\r\n") i++
                    row.add(text.substring(start, i).trim())
                }
                if (text.getOrNull(i) != delimiter) break
                i++
            }
            consume(row)
            while (i < text.length && text[i] in "\r\n") i++
        }
    }

    fun write(out: Writer, words: List<String>, replacements: Map<String, BlockedWordReplacement>) {
        fun field(value: String) {
            if (value != value.trim() || value.any { it in ",\"\r\n\t" }) {
                out.append('"').append(value.replace("\"", "\"\"")).append('"')
            } else {
                out.append(value)
            }
        }
        val phrases = replacements.values.any { it.inPhrases }
        out.write(if (phrases) "word,replacement,in_phrases\n" else "word,replacement\n")
        for (word in words) {
            val rule = replacements[word]
            field(word)
            out.append(',')
            if (rule != null) field(rule.text)
            if (phrases) out.write(if (rule?.inPhrases == true) ",1" else ",0")
            out.append('\n')
        }
    }

    private fun validate(text: String) {
        require(text.none { it.isISOControl() && it !in "\r\n\t" })
    }

    fun parse(text: String): List<String> {
        validate(text)
        val words = linkedSetOf<String>()
        for (part in text.removePrefix("\uFEFF").splitToSequence(',', '\r', '\n')) {
            val word = part.trim()
            if (word.isNotEmpty()) words.add(word)
            require(words.size <= MAX_WORDS)
        }
        return words.toList()
    }
}
