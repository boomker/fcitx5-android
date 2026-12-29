/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.core

/** Display and commit behavior for a blocked word. Empty text is never valid. */
data class BlockedWordReplacement(val text: String, val inPhrases: Boolean)

/** A single candidate type at one publication. Identity comparisons stay constant-time in UI state. */
class BlockedWordSnapshot(
    val words: List<String>,
    val replacements: Map<String, BlockedWordReplacement>,
)

/** Check the complete operation before allocating JNI arrays or copying a shared rule per word. */
internal object BlockedWordLimits {
    private const val MAX_REPLACEMENT_BYTES = 4 * 1024
    const val MAX_BATCH_BYTES = 8 * 1024 * 1024

    class TooLarge : IllegalArgumentException()

    fun valid(
        words: Collection<String>,
        replacements: Map<String, BlockedWordReplacement>,
        types: Int = 1,
    ): Boolean = fits(words, types) { word -> replacements[word]?.text?.replacementBytes() ?: 0 }

    fun valid(
        words: Collection<String>,
        replacement: BlockedWordReplacement?,
        types: Int = 1,
    ): Boolean {
        val bytes = replacement?.text?.replacementBytes() ?: 0
        if (bytes < 0 || bytes.toLong() * words.size > MAX_BATCH_BYTES) return false
        return fits(words, types) { bytes }
    }

    private inline fun fits(words: Collection<String>, types: Int, ruleSize: (String) -> Int): Boolean {
        if (types !in 1..2) return false
        var remaining = MAX_BATCH_BYTES / types
        for (word in words) {
            val bytes = ruleSize(word)
            if (bytes < 0 || bytes > remaining) return false
            remaining -= bytes
            if (word.length > remaining) return false
            remaining -= word.encodeToByteArray().size
            if (remaining < 0) return false
        }
        return true
    }

    private fun String.replacementBytes(): Int {
        if (length > MAX_REPLACEMENT_BYTES) return -1
        val bytes = encodeToByteArray().size
        return if (bytes <= MAX_REPLACEMENT_BYTES) bytes else -1
    }
}
