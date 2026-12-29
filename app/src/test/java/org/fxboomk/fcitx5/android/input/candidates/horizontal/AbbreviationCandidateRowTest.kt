/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fxboomk.fcitx5.android.input.candidates.horizontal

import org.fxboomk.fcitx5.android.core.CandidateWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AbbreviationCandidateRowTest {
    private fun words(best: Int = 6, fallback: Int = -1) = Array(10) { index ->
        CandidateWord("", "词$index", "", nativeIndex = index,
            isAbbreviation = index == best || index == 2 || index == 8,
            isBestAbbreviation = index == best, isFallback = index == fallback)
    }

    private fun row(
        source: Array<CandidateWord>,
        width: Int = 150,
        slots: Int = 5,
        divider: Int = 0,
        measure: (CandidateWord) -> Int = { 50 },
    ): Array<CandidateWord> = measuredCandidateRow(
        nativeCandidatesAfterConsumedFallbacks(source, 0, emptySet()),
        width, divider, slots, measure,
    )

    @Test
    fun `natural best abbreviation keeps its score order`() {
        val source = words(best = 1)
        assertEquals(listOf(0, 1, 2), row(source).map { it.nativeIndex })
        assertEquals(1, row(source).count { it.isBestAbbreviation })
    }

    @Test
    fun `naturally leading best abbreviation is not moved to the last slot`() {
        assertEquals(listOf(0, 1, 2), row(words(best = 0)).map { it.nativeIndex })
    }

    @Test
    fun `homepage filtering and native order preserve every later native index once`() {
        val source = words()
        for (width in listOf(50, 100, 150, 250, 1000)) {
            val first = row(source, width, 20)
            val continuation = nativeCandidateContinuation(0, first, emptySet())
            val later = nativeCandidatesAfterConsumedFallbacks(
                source.drop(continuation.nextOffset).toTypedArray(), continuation.nextOffset,
                continuation.excludedIndices, isInitialRow = false,
            )
            val visited = (first.toList() + later).map { it.nativeIndex }
            assertEquals(source.indices.toList(), visited.sorted())
            assertEquals(source.size, visited.distinct().size)
            assertEquals(width >= 350, first.any { it.isBestAbbreviation })
        }
    }

    @Test
    fun `nonbest abbreviations remain on later pages and expanded lists`() {
        val source = words()
        val later = nativeCandidatesAfterConsumedFallbacks(source, 0, emptySet(), isInitialRow = false)
        assertEquals(source.toList(), later.toList())
        assertEquals(3, later.count { it.isAbbreviation })
    }

    @Test
    fun `one available slot keeps the native head including a leading abbreviation`() {
        for (best in listOf(0, 6)) {
            val source = words(best = best)
            assertEquals(source.first(), row(source, width = 50, slots = 1).single())
        }
    }

    @Test
    fun `manual deferral suppresses preferred recovery even beside a best abbreviation`() {
        val source = words(fallback = -1).also {
            it[0] = it[0].copy(isDeferredFallback = true, isPreferredFallback = true)
        }
        for (slots in listOf(1, 2, 3, 4, 6)) {
            val actual = row(source, width = slots * 50, slots = slots)
            assertFalse(actual.any { it.isPreferredFallback || it.isDeferredFallback })
            if (slots == 1) assertEquals(source[1], actual.single())
            else assertEquals(slots >= 6, actual.any { it.isBestAbbreviation })
        }
        assertEquals(source.toList(),
            nativeCandidatesAfterConsumedFallbacks(source, 0, emptySet(), false).toList())
    }

    @Test
    fun `width caps preserve short text while bounding longer protected choices`() {
        val source = words(fallback = 4)
        val actual = arrayOf(source[0], source[6])
        val limits = protectedCandidateRowWidthLimits(actual, 100, 0) {
            if (it.nativeIndex == 0) 20 else 320
        }
        assertEquals(listOf(0, 6), actual.map { it.nativeIndex })
        assertEquals(listOf(20, 80), actual.mapIndexed { index, candidate ->
            minOf(if (candidate.nativeIndex == 0) 20 else 320, limits[index])
        })
    }

    @Test
    fun `ordinary rows and learned corrections keep existing native rank without abbreviation flags`() {
        val ordinary = words().map { it.copy(isAbbreviation = false, isBestAbbreviation = false) }.toTypedArray()
        assertFalse(row(ordinary).any { it.isAbbreviation })
        assertEquals(listOf(0, 1, 2), row(ordinary).take(3).map { it.nativeIndex })
        assertTrue(protectedCandidateRowWidthLimits(ordinary.take(2).toTypedArray(), 100, 0) { 40 }
            .all { it == Int.MAX_VALUE })
    }

    @Test
    fun `empty space does not publish a clickable protected candidate`() {
        assertTrue(row(words(), width = 0).isEmpty())
        assertTrue(row(words(), slots = 0).isEmpty())
    }

    @Test
    fun `homepage keeps ranked abbreviation and correction order`() {
        val source = Array(6) { index ->
            CandidateWord(
                "", "词$index", "", nativeIndex = index,
                isAbbreviation = index == 3 || index == 5,
                isBestAbbreviation = index == 5,
                isFallback = index == 1,
            )
        }
        val row = nativeCandidatesAfterConsumedFallbacks(source, 0, emptySet())
            .take(4)
        assertEquals(listOf(0, 1, 2, 3), row.map { it.nativeIndex })
        val continuation = nativeCandidateContinuation(0, row.toTypedArray(), emptySet())
        val later = nativeCandidatesAfterConsumedFallbacks(
            source.drop(continuation.nextOffset).toTypedArray(),
            continuation.nextOffset,
            continuation.excludedIndices,
            isInitialRow = false,
        )
        assertEquals(source.map { it.nativeIndex },
            (row + later).map { it.nativeIndex })
    }
}
