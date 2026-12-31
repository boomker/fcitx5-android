/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.ui.main.settings

import androidx.preference.PreferenceDataStore
import org.fxboomk.fcitx5.android.core.RawConfig

class FcitxRawConfigStore(
    private var cfg: RawConfig,
    /**
     * Boolean switches backed by enum options: option name to (on, off) values.
     */
    private val booleanAliases: Map<String, Pair<String, String>> = emptyMap()
) : PreferenceDataStore() {
    internal var onValueStored: (() -> Unit)? = null

    override fun getBoolean(key: String?, defValue: Boolean): Boolean {
        if (key == null) return defValue
        val alias = booleanAliases[key]
        return if (alias != null) {
            cfg[key].value.equals(alias.first, ignoreCase = true)
        } else {
            cfg[key].value == "True"
        }
    }

    override fun putBoolean(key: String?, value: Boolean) {
        if (key == null) return
        val alias = booleanAliases[key]
        cfg[key].value = if (alias != null) {
            if (value) alias.first else alias.second
        } else {
            if (value) "True" else "False"
        }
        onValueStored?.invoke()
    }

    override fun getInt(key: String?, defValue: Int): Int {
        if (key == null) return defValue
        return cfg[key].value.toInt()
    }

    override fun putInt(key: String?, value: Int) {
        if (key == null) return
        cfg[key].value = value.toString()
        onValueStored?.invoke()
    }

    override fun getString(key: String?, defValue: String?): String? {
        if (key == null) return defValue
        return cfg[key].value
    }

    override fun putString(key: String?, value: String?) {
        if (key == null) return
        cfg[key].value = value ?: ""
        onValueStored?.invoke()
    }

}
