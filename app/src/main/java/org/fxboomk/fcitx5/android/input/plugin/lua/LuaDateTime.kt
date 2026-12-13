/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.lua

/** Wire order and masks are shared with the Android Lua runtime. Never normalize codes. */
internal data class LuaDateTime(
    val dateCode: String = "orq",
    val timeCode: String = "osj",
    val timestampCode: String = "ots",
    val dateMask: String = "111000000000",
    val timeMask: String = "111000000",
    val timePrefix: Boolean = false,
    val dateOrder: String = DEFAULT_DATE_ORDER,
    val timeOrder: String = DEFAULT_TIME_ORDER,
) {
    init {
        val codes = listOf(dateCode, timeCode, timestampCode).filter { it.isNotEmpty() }
        require(codes.all { code.matches(it) } && codes.distinct().size == codes.size)
        require(dateMask.validMask(12) && timeMask.validMask(9))
        require(dateOrder.isPermutation(DEFAULT_DATE_ORDER))
        require(timeOrder.isPermutation(DEFAULT_TIME_ORDER))
    }

    private fun String.validMask(size: Int) = length == size && '1' in this && all { it == '0' || it == '1' }

    fun shortcut(plugin: LuaPlugin): String? = when (plugin) {
        LuaPlugin.Date -> dateCode
        LuaPlugin.Time -> timeCode
        LuaPlugin.Timestamp -> timestampCode
        LuaPlugin.Symbol -> null
    }

    fun encode(): String {
        val base = "date\t$dateCode\t$dateMask\ntime\t$timeCode\t$timeMask\t${if (timePrefix) 1 else 0}\ntimestamp\t$timestampCode\n"
        val encoded = if (dateOrder == DEFAULT_DATE_ORDER && timeOrder == DEFAULT_TIME_ORDER) base else
            base + "order\t$dateOrder\t$timeOrder\n"
        require(encoded.toByteArray().size <= MAX_BYTES)
        return encoded
    }

    private fun String.isPermutation(of: String) = length == of.length && toSet() == of.toSet()

    companion object {
        private val code = Regex("[a-z]{1,32}")
        const val DEFAULT_DATE_ORDER = "0123456789ab"
        const val DEFAULT_TIME_ORDER = "012345678"
        private const val MAX_BYTES = 256

        fun decode(bytes: ByteArray): LuaDateTime {
            require(bytes.size <= MAX_BYTES)
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            val rows = text.split('\n')
            require(rows.size == 4 || rows.size == 5)
            val (date, time, timestamp) = rows.take(3).map { it.split('\t') }
            require(date.size == 3 && time.size == 4 && timestamp.size == 2)
            val order = if (rows.size == 5) rows[3].split('\t') else emptyList()
            if (rows.size == 5) require(order.size == 3 && order[0] == "order")
            return LuaDateTime(
                date[1], time[1], timestamp[1], date[2], time[2], time[3] == "1",
                order.getOrNull(1) ?: DEFAULT_DATE_ORDER,
                order.getOrNull(2) ?: DEFAULT_TIME_ORDER,
            )
                .also { require(it.encode() == text) }
        }
    }
}
