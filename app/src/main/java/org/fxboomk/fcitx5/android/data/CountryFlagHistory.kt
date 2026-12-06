/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import org.fxboomk.fcitx5.android.FcitxApplication
import org.fxboomk.fcitx5.android.utils.FlagEmoji

/** The most recently selected country flag, shared by candidates and the emoji panel. */
class CountryFlagHistory(internal val preferences: SharedPreferences) {
    companion object {
        const val PREFERENCE_KEY = "preferred_country_flag"

        val shared by lazy {
            CountryFlagHistory(
                FcitxApplication.getInstance().directBootAwareContext.getSharedPreferences(
                    RecentlyUsed.PREFERENCE_NAME,
                    Context.MODE_PRIVATE
                )
            )
        }
    }

    val recentRegion: String
        get() = preferences.getString(PREFERENCE_KEY, "").orEmpty()
            .takeIf { FlagEmoji.countryFlag(it) != null }.orEmpty()

    fun remember(flag: String): Boolean {
        val region = FlagEmoji.regionFromFlag(flag) ?: return false
        if (region != recentRegion) {
            preferences.edit { putString(PREFERENCE_KEY, region) }
        }
        return true
    }
}
