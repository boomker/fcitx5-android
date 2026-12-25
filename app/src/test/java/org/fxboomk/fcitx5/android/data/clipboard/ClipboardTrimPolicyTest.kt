package org.fxboomk.fcitx5.android.data.clipboard

import android.content.ClipDescription
import org.fxboomk.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class ClipboardTrimPolicyTest {

    @Test
    fun trimsOldestEntriesByTimestamp() {
        val entries = listOf(
            clipboardEntry(id = 10, timestamp = 300L),
            clipboardEntry(id = 11, timestamp = 100L),
            clipboardEntry(id = 12, timestamp = 200L),
        )

        assertEquals(listOf(11), findClipboardIdsToTrim(entries, limit = 2))
    }

    @Test
    fun fallsBackToIdOrderWhenTimestampsMatch() {
        val entries = listOf(
            clipboardEntry(id = 21, timestamp = 100L),
            clipboardEntry(id = 22, timestamp = 100L),
            clipboardEntry(id = 23, timestamp = 100L),
        )

        assertEquals(listOf(21), findClipboardIdsToTrim(entries, limit = 2))
    }

    @Test
    fun trimsEverythingWhenLimitIsZero() {
        val entries = listOf(
            clipboardEntry(id = 31, timestamp = 100L),
            clipboardEntry(id = 32, timestamp = 200L),
        )

        assertEquals(listOf(31, 32), findClipboardIdsToTrim(entries, limit = 0))
    }

    @Test
    fun textBudgetIsSharedByLocalRemoteAndExtractedText() {
        val entries = listOf(
            clipboardEntry(1, 1),
            clipboardEntry(2, 2).copy(source = ClipboardEntry.SOURCE_REMOTE),
            clipboardEntry(3, 3).copy(source = ClipboardKeywords.SOURCE),
            clipboardEntry(4, 4).copy(text = "content://image"),
        )
        assertEquals(listOf(1), findClipboardIdsToTrim(entries, limit = 5, textLimit = 2, fileLimit = 1))
    }

    @Test
    fun filesOverBudgetDoNotDisplaceOlderTextFromTotal() {
        val entries = listOf(
            clipboardEntry(1, 1),
            clipboardEntry(2, 2),
            clipboardEntry(3, 3).copy(text = "file:///a.txt", type = "text/plain"),
            clipboardEntry(4, 4).copy(text = "content://image", type = "image/png"),
        )
        assertEquals(listOf(3), findClipboardIdsToTrim(entries, limit = 3, textLimit = 3, fileLimit = 1))
        assertEquals(listOf(1, 3), findClipboardIdsToTrim(entries, limit = 2, textLimit = 3, fileLimit = 1))
        assertEquals(listOf(1, 2), findClipboardIdsToTrim(entries, limit = 2, textLimit = 3, fileLimit = 3))
    }

    @Test
    fun favoritesCountFirstAndAreNeverEvicted() {
        val entries = listOf(clipboardEntry(1, 1).copy(pinned = true), clipboardEntry(2, 2))
        assertEquals(listOf(2), findClipboardIdsToTrim(entries, limit = 1))
        assertEquals(listOf(2), findClipboardIdsToTrim(entries, limit = 0))
    }

    private fun clipboardEntry(id: Int, timestamp: Long) = ClipboardEntry(
        id = id,
        text = "entry-$id",
        timestamp = timestamp,
        type = ClipDescription.MIMETYPE_TEXT_PLAIN,
    )
}
