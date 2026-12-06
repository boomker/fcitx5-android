/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.utils

import android.icu.util.ULocale
import java.util.Locale

/** Region selection shared by pinyin suggestions and emoji search. */
object FlagEmoji {
    const val NEUTRAL = "🏳️"

    private val countryCodes by lazy { Locale.getISOCountries().toSet() }

    fun regionForLanguageTag(languageTag: String): String {
        if (languageTag.isBlank()) return ""
        val locale = ULocale.forLanguageTag(languageTag)
        if (locale.language.isEmpty() || locale.language == "und") return ""
        val region = locale.country.ifEmpty { ULocale.addLikelySubtags(locale).country }
        return region.takeIf { it in countryCodes }.orEmpty()
    }

    fun countryFlag(region: String): String? = region.takeIf { it in countryCodes }?.let {
        buildString {
            it.forEach { letter -> append(Character.toChars(0x1f1e6 + letter.code - 'A'.code)) }
        }
    }

    fun regionFromFlag(flag: String): String? {
        if (flag.length != 4 || flag.codePointCount(0, flag.length) != 2) return null
        val first = flag.codePointAt(0)
        val second = flag.codePointAt(2)
        if (first !in 0x1f1e6..0x1f1ff || second !in 0x1f1e6..0x1f1ff) return null
        val region = "${('A'.code + first - 0x1f1e6).toChar()}${('A'.code + second - 0x1f1e6).toChar()}"
        return region.takeIf { it in countryCodes }
    }
}
