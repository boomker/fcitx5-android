/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.data.clipboard

import java.net.Inet6Address
import java.net.InetAddress

enum class ClipboardKeywordType { Number, Phone, Ip, Url, Email }

/** Shared by history extraction, the context menu and address-field suggestions. */
object ClipboardKeywords {
    const val SOURCE = "keyword"
    const val URL_TIMEOUT_MILLIS = 15_000L

    private val email = Regex("[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)+")
    private val url = Regex("(?i)(?<![A-Za-z0-9_@])https?://[A-Za-z0-9\\[\\]][^\\s<>\"'，。；！？、【】（）]*")
    private val domain = Regex("(?i)(?<![A-Za-z0-9_@.-])(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\\.)+[A-Za-z]{2,63}(?::[0-9]+)?(?:[/?#][^\\s<>\"'，。；！？、【】（）]*)?")
    private val phone = Regex("(?<![0-9])(?:\\+?86[ -]?)?1[3-9][0-9][ -]?[0-9]{4}[ -]?[0-9]{4}(?![0-9])")
    private val ipv4 = Regex("(?<![0-9.])(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?![0-9.])")
    private val ipv6 = Regex("(?<![0-9A-Za-z:])[0-9A-Fa-f]*:[0-9A-Fa-f:.]+(?![0-9A-Za-z:])")
    private val number = Regex("(?<![0-9])[+-]?[0-9]+(?:\\.[0-9]+)?(?![0-9])")

    fun extract(text: String): Map<ClipboardKeywordType, List<String>> {
        val occupied = mutableListOf<IntRange>()
        val result = mutableMapOf<ClipboardKeywordType, List<String>>()
        fun collect(type: ClipboardKeywordType, pattern: Regex, valid: (String) -> Boolean = { true }) {
            val values = pattern.findAll(text).filter { match ->
                occupied.none { match.range.first <= it.last && it.first <= match.range.last } && valid(match.value)
            }.map { match ->
                occupied += match.range
                if (type == ClipboardKeywordType.Url) trimUrl(match.value) else match.value
            }.distinct().toList()
            if (values.isNotEmpty()) result[type] = result[type].orEmpty() + values
        }
        collect(ClipboardKeywordType.Url, url) {
            val host = it.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
            host.isNotEmpty() && host != "www."
        }
        collect(ClipboardKeywordType.Email, email)
        collect(ClipboardKeywordType.Url, domain)
        collect(ClipboardKeywordType.Ip, ipv4) { it.split('.').all { part -> part.toInt() <= 255 } }
        collect(ClipboardKeywordType.Ip, ipv6) {
            it.count { c -> c == ':' } >= 2 && runCatching { InetAddress.getByName(it) is Inet6Address }.getOrDefault(false)
        }
        collect(ClipboardKeywordType.Phone, phone)
        collect(ClipboardKeywordType.Number, number)
        return ClipboardKeywordType.entries.mapNotNull { type -> result[type]?.let { type to it.distinct() } }.toMap()
    }

    private fun trimUrl(value: String): String {
        var url = value.trimEnd('.', ',', ';', '!', '?', ':', '`')
        for ((open, close) in listOf('(' to ')', '[' to ']', '{' to '}')) {
            while (url.endsWith(close) && url.count { it == close } > url.count { it == open }) url = url.dropLast(1)
        }
        return url
    }

    fun recentUrl(text: String, copiedAt: Long, now: Long): String? =
        if (now - copiedAt in 0 until URL_TIMEOUT_MILLIS) extract(text)[ClipboardKeywordType.Url]?.firstOrNull() else null
}
