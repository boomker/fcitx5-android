/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.lua

import org.fxboomk.fcitx5.android.utils.readBounded
import java.io.InputStream
import java.security.MessageDigest

internal data class LuaMetadata(
    val id: String,
    val name: String,
    val version: String,
    val author: String?,
    val description: String?,
)

internal class LuaSource private constructor(val metadata: LuaMetadata, val bytes: ByteArray) {
    val id get() = metadata.id
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    val fileName get() = "$id.$digest.lua"

    companion object {
        const val MAX_BYTES = 256 * 1024
        val validId = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")
        private val header = Regex("--[ \\t]+@(id|name|version|api|author|description)[ \\t]+(.+)")

        fun read(input: InputStream): LuaSource {
            val bytes = input.readBounded(MAX_BYTES)
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            require(text.none { it.isISOControl() && it !in "\n\r\t" })
            val fields = mutableMapOf<String, String>()
            for (line in text.removePrefix("\uFEFF").lineSequence()) {
                val comment = line.trim()
                if (comment.isEmpty()) continue
                if (!comment.startsWith("--")) break
                if (!comment.substring(2).trimStart().startsWith('@')) continue
                val match = requireNotNull(header.matchEntire(comment))
                val (key, raw) = match.destructured
                val value = raw.trim()
                require(value.isNotEmpty() && fields.put(key, value) == null)
            }
            val id = fields.getValue("id")
            require(validId.matches(id) && fields["api"] == "1")
            return LuaSource(
                LuaMetadata(id, fields.getValue("name"), fields.getValue("version"), fields["author"], fields["description"]),
                bytes,
            )
        }
    }
}
