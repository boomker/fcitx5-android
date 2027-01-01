/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.data.pinyin.customphrase

import org.fxboomk.fcitx5.android.core.FcitxUtils
import kotlin.math.absoluteValue

data class PinyinCustomPhrase(
    val key: String,
    val order: Int,
    val value: String,
    // Automatic entries use only the sign of order (1 / -1). All numeric
    // positions, including Int.MAX_VALUE, remain valid fixed positions.
    val autoFollow: Boolean = false,
) {
    val enabled: Boolean get() = order > 0

    fun copyEnabled(e: Boolean): PinyinCustomPhrase {
        return copy(order = (if (e) 1 else -1) * order.absoluteValue)
    }

    fun serialize(autoLabel: String = "auto") =
        "$key,${if (autoFollow) autoLabel else order.absoluteValue}=${FcitxUtils.escapeForValue(value)}"
}
