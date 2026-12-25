/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.data.prefs

import android.content.SharedPreferences
import androidx.core.content.edit

internal fun migrateClipboardHistory(preferences: SharedPreferences) {
    val legacyKeys = listOf("clipboard_limit", "clipboard_limit_local", "clipboard_limit_remote", "clipboard_limit_media")
    if (legacyKeys.none(preferences::contains)) return

    // Previous versions initialized the limits even when the default-on switch was never touched.
    val old = preferences.all
    val fallback = old["clipboard_limit"] as? Int ?: 100
    fun limit(key: String) = (old[key] as? Int ?: fallback).coerceIn(0, 500)
    fun tier(value: Int) = when {
        value <= 100 -> 100
        value <= 300 -> 300
        value <= 500 -> 500
        else -> 1000
    }

    // Local text and extracted keywords used to have separate quotas of the same size.
    val local = limit("clipboard_limit_local")
    val remote = limit("clipboard_limit_remote")
    val media = limit("clipboard_limit_media")
    val text = tier(2 * local + remote)
    val file = tier(media)
    val legacyCapacity = 2 * local + remote + media
    preferences.edit {
        if ("clipboard_enable" !in old) putBoolean("clipboard_enable", true)
        if ("clipboard_limit_text" !in old) putInt("clipboard_limit_text", text)
        if ("clipboard_limit_file" !in old) putInt("clipboard_limit_file", file)
        if ("clipboard_limit_total" !in old) putInt("clipboard_limit_total", when {
                legacyCapacity > 1000 -> 2000
                legacyCapacity > 500 -> 1000
                else -> 500
            })
        legacyKeys.forEach { remove(it) }
    }
}
