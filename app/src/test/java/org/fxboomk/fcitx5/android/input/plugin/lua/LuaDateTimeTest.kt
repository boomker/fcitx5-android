/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.lua

import org.fxboomk.fcitx5.android.ui.main.LuaFormatList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class LuaDateTimeTest {
    private val defaults = "date\torq\t111000000000\ntime\tosj\t111000000\t0\ntimestamp\tots\n"

    @Test
    fun canonicalSettingsAllowEmptyAndExactLengthCodes() {
        assertEquals(defaults, LuaDateTime().encode())
        for (value in listOf(LuaDateTime(), LuaDateTime("", "", ""), LuaDateTime("a".repeat(32), "b", "c",
            "000000000001", "000000001", true))) {
            assertEquals(value, LuaDateTime.decode(value.encode().toByteArray()))
        }
    }

    @Test
    fun formatOrdersAreOptionalCanonicalPermutations() {
        val ordered = LuaDateTime(dateOrder = "ba1098765432", timeOrder = "876543210")
        assertEquals(defaults + "order\tba1098765432\t876543210\n", ordered.encode())
        assertEquals(ordered, LuaDateTime.decode(ordered.encode().toByteArray()))
        assertEquals(defaults, LuaDateTime.decode(defaults.toByteArray()).encode())
        for (value in listOf(LuaDateTime(dateOrder = "b0123456789a"), LuaDateTime(timeOrder = "801234567"))) {
            assertEquals(defaults + "order\t${value.dateOrder}\t${value.timeOrder}\n", value.encode())
            assertEquals(value, LuaDateTime.decode(value.encode().toByteArray()))
        }
    }

    @Test
    fun malformedOrderRowsAndOversizedSettingsAreRejected() {
        val row = "order\tb0123456789a\t801234567\n"
        val invalid = listOf(
            "order\t0123456789ab\t012345678\n", row.replace('b', 'a'), row.replace('b', 'B'),
            row.replace("b", ""), row.replace('b', 'c'), row.replace("80", "00"), row.replace("80", "90"),
            row.replace("80", "0"), row.replace("order", "Order"), row.substringBeforeLast('\t') + "\n",
            row.trimEnd() + "\textra\n", row.dropLast(1), row + row, row + "\n",
        )
        for (suffix in invalid) assertThrows(suffix, IllegalArgumentException::class.java) {
            LuaDateTime.decode((defaults + suffix).toByteArray())
        }
        assertThrows(IllegalArgumentException::class.java) { LuaDateTime(dateOrder = "0123456789aa") }
        assertThrows(IllegalArgumentException::class.java) { LuaDateTime(timeOrder = "012345677") }
        assertThrows(IllegalArgumentException::class.java) { LuaDateTime.decode(ByteArray(257)) }
    }

    @Test
    fun draggingAndCheckingUseOriginalIdsAndOnlyChangeTheDraft() {
        val original = LuaDateTime(timeOrder = "340125678")
        val date = LuaFormatList(LuaPlugin.Date, original)
        date.move(11, 0)
        date.mask[date.ids.first().digitToInt(16)] = '1'
        assertEquals("2026年02月05日 09点05分06秒", date.example(11))
        val saved = date.updated("orq")
        assertEquals(original.copy(dateMask = "111000000001", dateOrder = "b0123456789a"), saved)
        val time = LuaFormatList(LuaPlugin.Time, saved)
        time.move(2, 0)
        time.prefix = true
        time.mask[time.ids[1].digitToInt(16)] = '1'
        assertEquals(listOf("上午 9:05", "9:05 AM", "9:05:06 AM"), time.ids.take(3).map { time.example(it.digitToInt()) })
        assertEquals(saved.copy(timeMask = "111100000", timeOrder = "034125678", timePrefix = true), time.updated("osj"))
        assertEquals(LuaDateTime(timeOrder = "340125678"), original)
        assertEquals(saved.copy(timestampCode = "ts"), LuaFormatList(LuaPlugin.Timestamp, saved).updated("ts"))
    }

    @Test
    fun malformedAndAmbiguousSettingsAreRejectedWithoutNormalization() {
        val invalidCodes = listOf("ORQ", "orQ", " orq", "orq ", "orq*", "日期", "a".repeat(33), "osj", "ots", "a\tb")
        val invalid = invalidCodes.map { defaults.replace("orq", it) } + listOf(
            defaults.replace("osj", "ots"), defaults.replace("111", "000"),
            defaults.replaceFirst("111", "11"), defaults.replaceFirst("111", "112"),
            defaults.replace("111000000\t", "000000000\t"), defaults.replace("\t0\n", "\t2\n"),
            "\uFEFF$defaults", defaults.replace("\n", "\r\n"), defaults.dropLast(1), defaults + "\n",
            defaults.replace("date", "time"), defaults.replace("timestamp", "Timestamp"),
        )
        for (text in invalid) assertThrows(text, IllegalArgumentException::class.java) {
            LuaDateTime.decode(text.toByteArray())
        }
        assertThrows(IOException::class.java) { LuaDateTime.decode(byteArrayOf(-1)) }
    }
}
