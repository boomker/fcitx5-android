/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.ui.main.settings.im

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.fxboomk.fcitx5.android.core.BlockedWordReplacement
import org.fxboomk.fcitx5.android.core.BlockedWordSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockedWordPagesTest {
    @Test
    fun resumingAfterPickerAndSwitchingTabsReusesEvenEmptyResults() = runBlocking {
        val reads = mutableListOf<Boolean>()
        val pages = BlockedWordPages { prediction ->
            reads.add(prediction)
            val word = "word-${reads.size}"
            if (prediction) BlockedWordSnapshot(emptyList(), emptyMap()) else
                BlockedWordSnapshot(listOf(word), mapOf(word to BlockedWordReplacement("X", false)))
        }
        pages.load(false)
        pages.load(false)
        assertEquals(listOf(false), reads)
        pages.load(true)
        val predictions = pages.state.value.predictions
        pages.load(true)
        pages.load(false)
        pages.load(false, refresh = true)
        assertEquals(listOf(false, true, false), reads)
        assertSame(predictions, pages.state.value.predictions)
        assertEquals(listOf("word-3"), pages.state.value.forType(false))
        assertEquals(setOf("word-3"), pages.state.value.replacementsFor(false).keys)
    }

    @Test
    fun returningToThePagePicksUpExternalBlocksWithoutRereadingOnPickerReturn() = runBlocking {
        var version = 1L
        var reads = 0
        val pages = BlockedWordPages(revision = { version }) {
            reads++
            BlockedWordSnapshot(listOf("词$version"), emptyMap())
        }
        pages.load(false)
        pages.load(false)
        assertEquals(1, reads)
        version++
        pages.load(false)
        assertEquals(listOf("词2"), pages.state.value.forType(false))
        assertEquals(2, reads)
        pages.load(false)
        assertEquals(2, reads)
    }

    @Test
    fun concurrentLoadsPreserveSearchAndCancellationAllowsRetry() = runBlocking {
        var reads = 0
        val release = CompletableDeferred<Unit>()
        val pages = BlockedWordPages {
            reads++
            release.await()
            BlockedWordSnapshot(listOf("中文"), emptyMap())
        }
        val cancelled = launch(start = CoroutineStart.UNDISPATCHED) { pages.load(true) }
        cancelled.cancelAndJoin()
        val first = launch(start = CoroutineStart.UNDISPATCHED) { pages.load(true) }
        val second = launch(start = CoroutineStart.UNDISPATCHED) { pages.load(true) }
        pages.state.value = pages.state.value.copy(query = "文")
        release.complete(Unit)
        first.join()
        second.join()
        assertEquals(2, reads)
        assertEquals("文", pages.state.value.query)
        assertEquals(listOf("中文"), pages.state.value.forType(true))
        assertTrue(pages.state.value.forType(false).isEmpty())
    }

    @Test
    fun oversizedLabelsDoNotSplitASurrogatePairOrChangeTheWord() {
        val prefix = "甲".repeat(255)
        val word = prefix + "🙂" + "好".repeat(1_000_000)
        assertEquals(prefix + "…", word.blockedWordLabel())
        assertSame(prefix, prefix.blockedWordLabel())
        assertEquals(1_000_257, word.length)
    }
}
