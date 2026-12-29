/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fxboomk.fcitx5.android.input.candidates.horizontal

import org.fxboomk.fcitx5.android.core.CandidateViewportSnapshot
import org.fxboomk.fcitx5.android.core.CandidateWord
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CandidateViewportProbeTest {
    private fun word(index: Int, text: String, source: Int = -1, count: Int = 0) =
        CandidateWord("", text, "", false, nativeIndex = index, symbolSourceId = source, symbolCount = count)

    private fun snapshot(vararg words: CandidateWord, total: Int = words.size, enabled: Boolean = true) =
        CandidateViewportSnapshot(7, enabled, total, arrayOf(*words))

    private fun probe(
        snapshot: CandidateViewportSnapshot,
        width: Int,
        maxCount: Int = Int.MAX_VALUE,
        measure: (CandidateWord) -> Int = { 20 },
    ): CandidateViewportProbe = probeCandidateViewport(snapshot, width, normalizeRow = { candidates ->
        var used = 0
        candidates.takeWhileIndexed { index, candidate ->
            if (index >= maxCount || index > 0 && used + measure(candidate) > width) false
            else { used += measure(candidate); true }
        }.toTypedArray()
    }, measureCandidateWidth = measure)

    @Test
    fun exhaustedEligiblePrefixNeverFetchesTheDeferredTail() {
        val empty = snapshot(total = 1000).copy(eligibleCount = 0)
        val sparse = snapshot(word(37, "首"), word(907, "末"), total = 1000).copy(eligibleCount = 2)
        assertFalse(probe(empty, 300).needsMoreCandidates)
        val result = probe(sparse, 300)
        assertFalse(result.needsMoreCandidates)
        assertArrayEquals(intArrayOf(37, 907), result.firstPageIndices)
        assertTrue(probe(sparse.copy(eligibleCount = 3), 300).needsMoreCandidates)
        val next = nativeCandidateContinuation(0, result.candidates, emptySet())
        val all = Array(1000) { word(it, "字$it") }
        val rest = nativeCandidatesAfterConsumedFallbacks(all, next.nextOffset, next.excludedIndices, false)
        assertEquals(all.indices.toList(), (result.candidates + rest).map { it.nativeIndex }.sorted())
    }

    @Test
    fun aGapAfterASymbolDoesNotKeepGrowingAnAlreadyFullRow() {
        val sparse = snapshot(
            word(0, "叉"), word(1, "❌", 0, 2), word(37, "茶"), word(93, "末"), total = 1000,
        ).copy(eligibleCount = 200)
        val result = probe(sparse, width = 40)
        assertArrayEquals(intArrayOf(0, 1), result.firstPageIndices)
        assertFalse(result.needsMoreCandidates)
    }

    @Test
    fun keepsOneFoldedHeadAndFillsWithOrdinaryCandidates() {
        val result = probe(snapshot(
            word(0, "叉"), word(1, "❌", 0, 2), word(2, "茶"),
            word(3, "🍵", 2, 1), word(4, "❎", 0, 2), word(5, "查"),
        ), width = 60)

        assertArrayEquals(intArrayOf(0, 1, 2), result.firstPageIndices)
        assertEquals(1, result.firstSymbolIndex)
        assertEquals("❌…", result.candidates[1].textWithComment())
        assertEquals(1, result.candidates.count { it.symbolSourceId >= 0 })
    }

    @Test
    fun quotaDeferredSymbolsLeaveAllFiveSlotsForOrdinaryCandidatesAndRemainOnLaterPages() {
        val input = snapshot(
            word(0, "不会"), word(1, "不"), word(2, "部"), word(3, "步"), word(4, "布"),
            word(5, "🙅", 0, 2).copy(isDeferredFallback = true),
            word(6, "🚫", 0, 2).copy(isDeferredFallback = true),
        )

        val result = probe(input, width = 120, maxCount = 5)

        assertArrayEquals(intArrayOf(0, 1, 2, 3, 4), result.firstPageIndices)
        assertEquals(-1, result.firstSymbolIndex)
        assertFalse(result.candidates.any { it.symbolSourceId >= 0 })
        val continuation = nativeCandidateContinuation(0, result.candidates, emptySet())
        val later = nativeCandidatesAfterConsumedFallbacks(
            input.candidates.drop(continuation.nextOffset).toTypedArray(),
            continuation.nextOffset, continuation.excludedIndices, isInitialRow = false,
        )
        assertArrayEquals(intArrayOf(5, 6), later.map { it.nativeIndex }.toIntArray())
        assertEquals(listOf("🙅", "🚫"), later.map { it.text })
    }

    @Test
    fun aWiderRowKeepsADeferredLaterSourceBehindAllExactCharacters() {
        val result = probe(snapshot(
            word(0, "不会"), word(1, "不"), word(2, "部"), word(3, "步"),
            word(4, "布"), word(5, "补"), word(6, "簿"),
            word(7, "📓", 5, 1).copy(isDeferredFallback = true),
        ), width = 160, maxCount = 7)

        assertArrayEquals(intArrayOf(0, 1, 2, 3, 4, 5, 6), result.firstPageIndices)
        assertEquals(-1, result.firstSymbolIndex)
        assertFalse(result.candidates.any { it.symbolSourceId >= 0 })
    }

    @Test
    fun aQuotaDeferredGroupDoesNotBlockAnEligibleLaterGroup() {
        val result = probe(snapshot(
            word(0, "不会"), word(1, "🙅", 0, 2).copy(isDeferredFallback = true),
            word(2, "不"), word(3, "🚫", 0, 2).copy(isDeferredFallback = true),
            word(4, "部"), word(5, "步"), word(6, "👣", 5, 1), word(7, "布"),
        ), width = 120, maxCount = 5)

        assertArrayEquals(intArrayOf(0, 2, 4, 5, 6), result.firstPageIndices)
        assertEquals(6, result.firstSymbolIndex)
        assertEquals(1, result.candidates.count { it.symbolSourceId >= 0 })
        assertFalse(result.candidates.any { it.isDeferredFallback })
    }

    @Test
    fun aTooWideFirstGroupDoesNotBlockAFittingLaterHead() {
        val result = probe(snapshot(
            word(0, "叉"), word(1, "❌", 0, 2), word(2, "茶"),
            word(3, "❎", 0, 2), word(4, "🍵", 2, 1),
        ), width = 70, measure = { if (it.text == "❌") 100 else 20 })

        assertArrayEquals(intArrayOf(0, 2, 4), result.firstPageIndices)
        assertEquals(4, result.firstSymbolIndex)
        assertEquals("🍵", result.candidates.last().textWithComment())
    }

    @Test
    fun noFittingHeadLeavesOnlyTheMeasuredOrdinaryPrefix() {
        val head = word(1, "❌", 0, 2).copy(comment = "(叉)")
        val result = probe(snapshot(word(0, "叉"), head, word(2, "❎", 0, 2)),
            width = 40, measure = { if (it.symbolSourceId >= 0) 80 else 30 })

        assertArrayEquals(intArrayOf(0), result.firstPageIndices)
        assertEquals(-1, result.firstSymbolIndex)
        assertEquals("(叉)", head.comment)
    }

    @Test
    fun preservesOrderedNativeGapsFromRecoveryPlacement() {
        val input = snapshot(*(0..5).map { word(it, "字$it") }.toTypedArray())
        val result = probeCandidateViewport(input, 120,
            normalizeRow = { candidates -> intArrayOf(0, 4, 2).map { id -> candidates.first { it.nativeIndex == id } }.toTypedArray() },
            measureCandidateWidth = { 20 },
        )

        assertArrayEquals(intArrayOf(0, 4, 2), result.firstPageIndices)
        assertEquals(-1, result.firstSymbolIndex)
    }

    @Test
    fun requestsMoreWhileTheProbeCutsThroughDeferredSymbols() {
        val result = probe(snapshot(word(0, "叉"), word(1, "茶"), word(2, "❌", 0, 2), total = 7),
            width = 40)

        assertTrue(result.needsMoreCandidates)
    }

    @Test
    fun requestsMoreWhenTheBoundarySourceCanHaveAnUnseenHead() {
        val result = probe(snapshot(word(0, "叉"), word(1, "❌", 0, 2), word(2, "茶"), total = 4),
            width = 70, measure = { if (it.symbolSourceId >= 0) 100 else 20 })

        assertTrue(result.needsMoreCandidates)
    }

    @Test
    fun doesNotGrowAWidthAndCountLimitedCompletePrefix() {
        val result = probe(snapshot(word(0, "一"), word(1, "二"), word(2, "三"), total = 9),
            width = 100, maxCount = 2)

        assertArrayEquals(intArrayOf(0, 1), result.firstPageIndices)
        assertFalse(result.needsMoreCandidates)
    }

    @Test
    fun disabledFoldingKeepsLegacySymbolsInTheMeasuredPrefix() {
        val result = probe(snapshot(word(0, "叉"), word(1, "❌", 0, 2), word(2, "❎", 0, 2), enabled = false),
            width = 60)

        assertArrayEquals(intArrayOf(0, 1, 2), result.firstPageIndices)
        assertEquals(-1, result.firstSymbolIndex)
        assertEquals("❌", result.candidates[1].textWithComment())
    }

    @Test
    fun anOversizedOrphanHeadKeepsTheExistingBoundedFirstSlot() {
        val result = probe(snapshot(word(0, "❌", 3, 2), word(1, "❎", 3, 2)),
            width = 40, measure = { 80 })

        assertArrayEquals(intArrayOf(0), result.firstPageIndices)
        assertEquals(0, result.firstSymbolIndex)
    }

    @Test
    fun foldedSymbolsRespectNativeCorrectionOrderAndBestAbbreviationInNarrowRows() {
        val input = snapshot(
            word(0, "补全"), word(1, "符号", 0, 1),
            word(2, "非遗").copy(isFallback = true), word(3, "其他"),
            word(4, "简拼二").copy(isAbbreviation = true),
            word(5, "简拼一").copy(isAbbreviation = true, isBestAbbreviation = true),
        )
        val result = abbreviationProbe(input, width = 150, slots = 3)
        assertArrayEquals(intArrayOf(0, 1, 2), result.firstPageIndices)
        assertEquals(1, result.firstSymbolIndex)
        assertEquals(0, result.candidates.count { it.isAbbreviation })
    }

    @Test
    fun wideViewportKeepsLeadingCorrectionWithoutReservingAbbreviation() {
        val input = snapshot(
            word(0, "非遗").copy(isFallback = true), word(1, "补全"),
            word(2, "其他"), word(3, "简拼二").copy(isAbbreviation = true),
            word(4, "简拼一").copy(isAbbreviation = true, isBestAbbreviation = true),
        )
        val wide = abbreviationProbe(input, width = 200, slots = 5)
        assertArrayEquals(intArrayOf(0, 1, 2, 3), wide.firstPageIndices)
        val narrow = abbreviationProbe(input, width = 150, slots = 5)
        assertArrayEquals(intArrayOf(0, 1, 2), narrow.firstPageIndices)
        val continuation = nativeCandidateContinuation(0, narrow.candidates, emptySet())
        val rest = nativeCandidatesAfterConsumedFallbacks(input.candidates.drop(continuation.nextOffset).toTypedArray(),
            continuation.nextOffset, continuation.excludedIndices, isInitialRow = false)
        assertEquals(input.candidates.indices.toList(),
            (narrow.candidates.toList() + rest).map { it.nativeIndex }.sorted())
    }

    @Test
    fun aFullRowDoesNotRequestADeepBestAbbreviation() {
        val input = snapshot(
            word(0, "补全"), word(1, "简拼二").copy(isAbbreviation = true), total = 5,
        )
        val result = probeCandidateViewport(input, 50, normalizeRow = { candidates ->
            nativeCandidatesAfterConsumedFallbacks(candidates, 0, emptySet()).take(1).toTypedArray()
        }, measureCandidateWidth = { 50 })
        assertFalse(result.needsMoreCandidates)
    }

    @Test
    fun aBestAbbreviationNaturallyInTheSeventhSlotKeepsItsPositionInAnEightSlotRow() {
        val source = (0 until 10).map { index ->
            word(index, "词$index").copy(isAbbreviation = index == 6, isBestAbbreviation = index == 6)
        }.toTypedArray()
        val result = abbreviationProbe(snapshot(*source), width = 400, slots = 8)
        assertArrayEquals((0 until 8).toList().toIntArray(), result.firstPageIndices)
        assertEquals(6, result.candidates.indexOfFirst { it.isBestAbbreviation })
        assertFalse(result.needsMoreCandidates)
    }

    @Test
    fun aDeferredHeadAndLuaResultKeepTheSingleVisibleSlotAndAllLaterIndices() {
        val input = snapshot(
            word(0, "延后纠错").copy(isDeferredFallback = true),
            word(1, "完整双拼"),
            word(2, "最佳简拼").copy(isAbbreviation = true, isBestAbbreviation = true),
            word(3, "时间").copy(isLuaCandidate = true),
        )
        val page = abbreviationProbe(input, width = 50, slots = 1)
        assertArrayEquals(intArrayOf(1), page.firstPageIndices)
        val next = nativeCandidateContinuation(0, page.candidates, emptySet())
        val rest = nativeCandidatesAfterConsumedFallbacks(
            input.candidates.drop(next.nextOffset).toTypedArray(), next.nextOffset, next.excludedIndices, false,
        )
        assertEquals(listOf(0, 2, 3), rest.map { it.nativeIndex })
    }

    @Test
    fun oneSlotKeepsTheFirstEligibleNativeIndexWhenTheBestIsAppended() {
        val input = snapshot(
            word(0, "延后纠错").copy(isDeferredFallback = true),
            word(1, "完整双拼"), word(2, "其他"),
            word(100, "最佳简拼").copy(isAbbreviation = true, isBestAbbreviation = true), total = 140,
        )
        val result = abbreviationProbe(input, width = 50, slots = 1)
        assertArrayEquals(intArrayOf(1), result.firstPageIndices)
        assertFalse(result.needsMoreCandidates)
        val next = nativeCandidateContinuation(0, result.candidates, emptySet())
        assertEquals(0, next.nextOffset)
        assertEquals(setOf(1), next.excludedIndices)
    }

    @Test
    fun aDeepAppendedBestDoesNotPretendToConsumeTheNativePrefixBoundary() {
        val source = (0 until 6).map { word(it, "补全$it") } +
            word(100, "最佳简拼").copy(isAbbreviation = true, isBestAbbreviation = true)
        val result = abbreviationProbe(snapshot(*source.toTypedArray(), total = 140), width = 150, slots = 3)
        assertArrayEquals(intArrayOf(0, 1, 2), result.firstPageIndices)
        assertFalse("A sparse guarantee must not grow the snapshot to the whole native list", result.needsMoreCandidates)
    }

    @Test
    fun deferredCandidatesDoNotStopFetchingWhileTheVisibleRowHasRoom() {
        val input = snapshot(
            word(0, "首项"), word(1, "延后纠错").copy(isDeferredFallback = true),
            word(100, "最佳简拼").copy(isAbbreviation = true, isBestAbbreviation = true), total = 140,
        )

        val result = abbreviationProbe(input, width = 300, slots = 6)

        assertArrayEquals(intArrayOf(0, 100), result.firstPageIndices)
        assertTrue("A deferred candidate does not consume the remaining row width", result.needsMoreCandidates)
    }

    @Test
    fun anAppendedBestDoesNotHideAnActualPrefixCutThroughFoldedSymbols() {
        val input = snapshot(
            word(0, "首项"), word(1, "符号", 0, 2),
            word(100, "最佳简拼").copy(isAbbreviation = true, isBestAbbreviation = true), total = 140,
        )
        val result = abbreviationProbe(input, width = 100, slots = 2)
        assertTrue(result.needsMoreCandidates)
    }

    @Test
    fun aDeferredCandidatePreservesTheGapAndEveryFollowingCandidateExactlyOnce() {
        val all = (0 until 12).map { index ->
            word(index, "词$index").copy(isDeferredFallback = index == 2, isAbbreviation = index in setOf(4, 10), isBestAbbreviation = index == 10)
        }.toTypedArray()
        val input = snapshot(*(all.take(5) + all[10]).toTypedArray(), total = all.size)
        val result = abbreviationProbe(input, width = 150, slots = 3)
        assertArrayEquals(intArrayOf(0, 1, 3), result.firstPageIndices)
        assertFalse(result.needsMoreCandidates)
        val next = nativeCandidateContinuation(0, result.candidates, emptySet())
        assertEquals(2, next.nextOffset)
        assertEquals(setOf(3), next.excludedIndices)
        val later = nativeCandidatesAfterConsumedFallbacks(
            all.drop(next.nextOffset).toTypedArray(), next.nextOffset, next.excludedIndices, isInitialRow = false,
        )
        val visited = (result.candidates.toList() + later).map { it.nativeIndex }
        assertEquals(all.indices.toList(), visited.sorted())
        assertEquals(all.size, visited.distinct().size)
        assertTrue(later.any { it.nativeIndex == 4 && it.isAbbreviation })
    }

    @Test
    fun multipleVisibleSourcesFoldIndependentlyAndUnfoldedSymbolsCountSeparately() {
        val folded = snapshot(
            word(0, "叉"), word(1, "❌", 0, 2), word(2, "❎", 0, 2),
            word(3, "茶"), word(4, "🍵", 3, 1), word(5, "查"),
        )
        val heads = probe(folded, width = 100)
        assertArrayEquals(intArrayOf(0, 1, 3, 4, 5), heads.firstPageIndices)
        assertEquals("❌…", heads.candidates[1].textWithComment())
        val unfolded = folded.copy(candidates = folded.candidates.map {
            if (it.symbolSourceId >= 0) it.copy(symbolCount = 1) else it
        }.toTypedArray())
        val all = probe(unfolded, width = 100)
        assertArrayEquals(intArrayOf(0, 1, 2, 3, 4), all.firstPageIndices)
        assertEquals("❌", all.candidates[1].textWithComment())
        val partial = unfolded.candidates.copyOf()
        partial[2] = partial[2].copy(isDeferredFallback = true)
        assertArrayEquals(intArrayOf(0, 1, 3, 4, 5),
            probe(unfolded.copy(candidates = partial), 100).firstPageIndices)
        val none = partial.map { it.copy(isDeferredFallback = true) }.toTypedArray()
        assertTrue(probe(snapshot(*none), 100).candidates.isEmpty())
    }

    private fun abbreviationProbe(snapshot: CandidateViewportSnapshot, width: Int, slots: Int) =
        probe(snapshot, width, slots) { 50 }

    private fun <T> Array<T>.takeWhileIndexed(predicate: (Int, T) -> Boolean): List<T> {
        val result = ArrayList<T>()
        for ((index, item) in withIndex()) {
            if (!predicate(index, item)) break
            result.add(item)
        }
        return result
    }
}
