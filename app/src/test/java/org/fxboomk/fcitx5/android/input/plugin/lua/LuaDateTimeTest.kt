/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.lua

import org.fxboomk.fcitx5.android.ui.main.LuaFormatList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.time.ZonedDateTime

class LuaDateTimeTest {
    private val defaults = "date\torq\t111000000000\ntime\tosj\t111000000\t0\ntimestamp\tots\n"
    private val sample = ZonedDateTime.parse("2026-02-05T09:05:06+08:00")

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
        assertEquals("2026年02月05日 09点05分06秒", date.examples(sample)[11])
        val saved = date.updated()
        assertEquals(original.copy(dateMask = "111000000001", dateOrder = "b0123456789a"), saved)
        val time = LuaFormatList(LuaPlugin.Time, saved)
        time.move(2, 0)
        time.prefix = true
        time.mask[time.ids[1].digitToInt(16)] = '1'
        val examples = time.examples(sample)
        assertEquals(listOf("上午 9:05", "9:05 AM", "9:05:06 AM"), time.ids.take(3).map { examples[it.digitToInt()] })
        assertEquals(saved.copy(timeMask = "111100000", timeOrder = "034125678", timePrefix = true), time.updated())
        assertEquals(LuaDateTime(timeOrder = "340125678"), original)
    }

    @Test
    fun dateExamplesUseLocalDateAndOffsetInWireOrder() {
        val date = LuaFormatList(LuaPlugin.Date, LuaDateTime())
        assertEquals(listOf(
            "2026-02-05", "2026年2月5日", "二〇二六年二月五日", "2026年02月05日",
            "2026/02/05", "2026.02.05", "2026.02.05 09:05:06", "Feb 05th, 2026",
            "05th February, 2026", "February 05th, 2026", "2026-02-05T09:05:06+08:00",
            "2026年02月05日 09点05分06秒",
        ), date.examples(sample))
        val midnight = ZonedDateTime.parse("2027-01-01T00:00:00Z")
        assertEquals("2027-01-01T00:00:00Z", date.examples(midnight)[10])
        assertEquals("二〇二六年十二月三十一日", date.examples(midnight.minusSeconds(1))[2])
        for (day in listOf("01st", "02nd", "03rd", "11th", "12th", "13th", "21st", "22nd", "23rd", "31st")) {
            assertEquals("January $day, 2027", date.examples(midnight.withDayOfMonth(day.take(2).toInt()))[9])
        }
    }

    @Test
    fun timeExamplesMatchChinesePeriodsAndKeepAmPmIndependent() {
        val time = LuaFormatList(LuaPlugin.Time, LuaDateTime())
        assertEquals(listOf(
            "09:05", "9时5分", "九时五分", "9:05 AM", "9:05:06 AM", "09:05:06",
            "09点05分", "09点05分06秒", "09时05分06秒",
        ), time.examples(sample))
        assertEquals("〇时", time.examples(sample.withHour(0).withMinute(0))[2])
        time.prefix = true
        assertEquals(listOf(
            "夜晚 7:05", "夜晚 7时5分", "夜晚 七时五分", "7:05 PM", "7:05:06 PM", "夜晚 7:05:06",
            "夜晚 7点05分", "夜晚 7点05分06秒", "夜晚 7时05分06秒",
        ), time.examples(sample.withHour(19)))
        for ((hour, text) in mapOf(0 to "午夜 12", 1 to "凌晨 1", 6 to "早上 6", 8 to "上午 8",
            12 to "中午 12", 13 to "下午 1", 18 to "夜晚 6")) {
            assertEquals("$text:05", time.examples(sample.withHour(hour))[0])
        }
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
