/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.data.clipboard

import org.junit.Assert.*
import org.junit.Test

class ClipboardKeywordsTest {
    @Test fun extractsWholeValuesWithoutFragments() {
        val result = ClipboardKeywords.extract("金额 -12.50，手机 +86 138-1234-5678，IP 192.168.1.1，链接 https://example.com/a?id=42，邮箱 foo42@example.com")
        assertEquals(listOf("-12.50"), result[ClipboardKeywordType.Number])
        assertEquals(listOf("+86 138-1234-5678"), result[ClipboardKeywordType.Phone])
        assertEquals(listOf("192.168.1.1"), result[ClipboardKeywordType.Ip])
        assertEquals(listOf("https://example.com/a?id=42"), result[ClipboardKeywordType.Url])
        assertEquals(listOf("foo42@example.com"), result[ClipboardKeywordType.Email])
    }

    @Test fun ignoresAbsentTypesAndDeduplicates() {
        assertTrue(ClipboardKeywords.extract("没有可提取的内容").isEmpty())
        assertEquals(listOf("42"), ClipboardKeywords.extract("42 42")[ClipboardKeywordType.Number])
        assertNull(ClipboardKeywords.extract("999.1.2.3")[ClipboardKeywordType.Ip])
        assertNull(ClipboardKeywords.extract("1234567890123")[ClipboardKeywordType.Phone])
    }

    @Test fun handlesIpv6AndUrlPunctuation() {
        assertEquals(listOf("2001:db8::1", "::1"), ClipboardKeywords.extract("地址 2001:db8::1 和 ::1")[ClipboardKeywordType.Ip])
        assertEquals(listOf("https://example.com/a_(b)", "www.example.org"),
            ClipboardKeywords.extract("(https://example.com/a_(b)). 还有 www.example.org。")[ClipboardKeywordType.Url])
    }

    @Test fun trimsTrailingGraveFromUrl() {
        assertEquals(
            listOf("https://example.com/docs"),
            ClipboardKeywords.extract("文档 https://example.com/docs`")[ClipboardKeywordType.Url]
        )
    }

    @Test fun suggestionExpiresFromCopyTimeNotFocusTime() {
        val text = "分享 https://example.com 给你"
        assertEquals("https://example.com", ClipboardKeywords.recentUrl(text, 1000, 15999))
        assertNull(ClipboardKeywords.recentUrl(text, 1000, 16000))
        assertNull(ClipboardKeywords.recentUrl(text, 1000, 999))
        assertNull(ClipboardKeywords.recentUrl("没有网址", 1000, 1001))
    }

    @Test fun recognizesBareDomainsWithoutExtractingEmailDomains() {
        val result = ClipboardKeywords.extract("打开 example.com/path?q=1 或 www.example.org，邮件 user@sub.example.com")
        assertEquals(listOf("example.com/path?q=1", "www.example.org"), result[ClipboardKeywordType.Url])
        assertEquals(listOf("user@sub.example.com"), result[ClipboardKeywordType.Email])
        assertNull(result[ClipboardKeywordType.Number])
    }
}
