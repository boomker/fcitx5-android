/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.lua

import androidx.annotation.StringRes
import org.fxboomk.fcitx5.android.R
import java.io.InputStream
import java.io.OutputStream

/** Built-in catalog. The order also defines the imeapi snapshot returned by JNI. */
internal enum class LuaPlugin(
    val id: String,
    @StringRes val title: Int,
    @StringRes val description: Int,
    val trigger: String?,
    val command: String? = null,
    val example: String? = null,
) {
    Date("pinyin.date", R.string.lua_date, R.string.lua_date_description, "日期", "rq", "rq2024-02-29"),
    Time("pinyin.time", R.string.lua_time, R.string.lua_time_description, "时间", "sj", "sj09:05"),
    Symbol("pinyin.symbol", R.string.lua_symbol, R.string.lua_symbol_description, null, "fh", "fhjt"),
    Timestamp("pinyin.timestamp", R.string.lua_timestamp, R.string.lua_timestamp_description, "时间戳");

    val fileName get() = "$id.lua"

    val assetPath get() = "usr/share/fcitx5/lua/imeapi/extensions/$fileName"

    fun export(output: OutputStream, openAsset: (String) -> InputStream) {
        openAsset(assetPath).use {
            check(it.copyTo(output) > 0) { "Empty asset: $fileName" }
        }
    }
}
