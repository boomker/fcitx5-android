/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.lua

import androidx.annotation.StringRes
import org.fxboomk.fcitx5.android.R
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** Closed catalog. The order also defines the imeapi snapshot returned by JNI. */
internal enum class LuaPlugin(
    val id: String,
    @StringRes val title: Int,
    @StringRes val description: Int,
    val trigger: String?,
    val command: String,
    val example: String,
) {
    Date("pinyin.date", R.string.lua_date, R.string.lua_date_description, "日期", "rq", "rq2024-02-29"),
    Time("pinyin.time", R.string.lua_time, R.string.lua_time_description, "时间", "sj", "sj09:05"),
    Symbol("pinyin.symbol", R.string.lua_symbol, R.string.lua_symbol_description, null, "fh", "fhjt");

    val version = "1.0.0"
    val fileName get() = "$id.lua"

    fun export(output: OutputStream, openAsset: (String) -> InputStream) {
        openAsset("usr/share/fcitx5/lua/imeapi/extensions/$fileName").use {
            check(it.copyTo(output) > 0) { "Empty asset: $fileName" }
        }
    }
}

/** Empty files under FCITX_CONFIG_HOME are the single source of truth, including at startup. */
internal class LuaPluginStore(private val configDir: File) {
    private fun marker(plugin: LuaPlugin) = configDir.resolve("lua/disabled/${plugin.id}.disabled")

    fun enabled(): Set<LuaPlugin> = synchronized(lock) {
        LuaPlugin.entries.filterTo(mutableSetOf()) { !marker(it).isFile }
    }

    fun setEnabled(plugin: LuaPlugin, enabled: Boolean, reload: (String) -> Boolean) = synchronized(lock) {
        val file = marker(plugin)
        if (enabled == !file.isFile) return@synchronized
        fun write(value: Boolean) {
            if (value) {
                check(file.delete()) { "Cannot delete ${file.name}" }
            } else {
                file.parentFile!!.mkdirs()
                check(file.createNewFile()) { "Cannot create ${file.name}" }
            }
        }
        fun snapshot() = LuaPlugin.entries.joinToString("") { if (marker(it).isFile) "0" else "1" }

        write(enabled)
        try {
            check(reload(snapshot())) { "imeapi did not apply the Lua plugin settings" }
        } catch (failure: Exception) {
            // A failed readback can also mean that the new state was partially loaded.
            runCatching {
                write(!enabled)
                check(reload(snapshot())) { "Could not restore imeapi" }
            }.onFailure(failure::addSuppressed)
            throw failure
        }
    }

    private companion object {
        val lock = Any()
    }
}
