/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.candidates.horizontal

import org.fxboomk.fcitx5.android.core.CandidateWord

/** Measure the ranked prefix, retaining the bounded first slot for an oversized item. */
internal fun measuredCandidateRow(
    candidates: Array<CandidateWord>,
    availableWidth: Int,
    dividerWidth: Int,
    maxCandidateCount: Int,
    measureCandidateWidth: (CandidateWord) -> Int,
): Array<CandidateWord> {
    if (availableWidth <= 0 || maxCandidateCount <= 0) return emptyArray()
    var used = 0L
    var count = 0
    for (candidate in candidates) {
        if (count >= maxCandidateCount) break
        val width = measureCandidateWidth(candidate).coerceAtLeast(0).toLong() + dividerWidth.coerceAtLeast(0)
        if (count > 0 && used + width > availableWidth) break
        used += width
        count++
    }
    return if (count == candidates.size) candidates else candidates.copyOfRange(0, count)
}

/** Width caps for the exact displayed row; short items keep their natural width. */
internal fun protectedCandidateRowWidthLimits(
    candidates: Array<CandidateWord>,
    availableWidth: Int,
    dividerWidth: Int,
    measureCandidateWidth: (CandidateWord) -> Int,
): IntArray {
    if (candidates.isEmpty()) return IntArray(0)
    val widths = candidates.map { measureCandidateWidth(it).coerceAtLeast(0) }
    val budget = (availableWidth.toLong() - dividerWidth.coerceAtLeast(0).toLong() * candidates.size)
        .coerceAtLeast(candidates.size.toLong())
    if (widths.sumOf { it.toLong() } <= budget) return IntArray(candidates.size) { Int.MAX_VALUE }
    var low = 1
    var high = widths.maxOrNull()?.coerceAtLeast(1) ?: 1
    while (low < high) {
        val middle = low + (high - low + 1) / 2
        if (widths.sumOf { minOf(it, middle).toLong() } <= budget) low = middle else high = middle - 1
    }
    return IntArray(candidates.size) { low }
}

/** A new first page follows current native ranking; only later pages skip the shown hint. */
internal fun nativeCandidatesAfterConsumedFallbacks(
    candidates: Array<CandidateWord>,
    indexOffset: Int,
    excludedIndices: Set<Int>,
    isInitialRow: Boolean = indexOffset == 0,
): Array<CandidateWord> {
    if (isInitialRow) {
        if (candidates.none { it.isDeferredFallback }) return candidates
        return candidates.mapIndexedNotNull { index, candidate ->
            val nativeIndex = candidate.nativeIndex.takeIf { it >= 0 } ?: (indexOffset + index)
            candidate.copy(nativeIndex = nativeIndex).takeUnless {
                it.isDeferredFallback
            }
        }.toTypedArray()
    }
    if (excludedIndices.isEmpty()) return candidates
    return candidates.mapIndexedNotNull { index, candidate ->
        val nativeIndex = candidate.nativeIndex.takeIf { it >= 0 } ?: (indexOffset + index)
        candidate.copy(nativeIndex = nativeIndex).takeUnless { nativeIndex in excludedIndices }
    }.toTypedArray()
}

internal data class NativeCandidateContinuation(
    val nextOffset: Int,
    val excludedIndices: Set<Int>,
)

/** Keep gaps available to paging while excluding later items the current row already shows. */
internal fun nativeCandidateContinuation(
    start: Int,
    displayed: Array<CandidateWord>,
    excludedIndices: Set<Int>,
): NativeCandidateContinuation {
    val consumed = displayed.mapIndexedTo(HashSet()) { index, candidate ->
        candidate.nativeIndex.takeIf { it >= 0 } ?: (start + index)
    }
    consumed.addAll(excludedIndices)
    var next = start
    while (next in consumed) next++
    return NativeCandidateContinuation(next, consumed.filterTo(HashSet()) { it >= next })
}

/** The first unseen engine candidate; a recovery item can be consumed ahead of it. */
internal fun nextNativeCandidateOffset(
    start: Int,
    displayed: Array<CandidateWord>,
    excludedIndices: Set<Int>,
): Int = nativeCandidateContinuation(start, displayed, excludedIndices).nextOffset

/** Map the engine cursor only when rendering; keep its original value for navigation. */
internal fun displayedNativeCandidateIndex(
    nativeIndex: Int,
    candidates: Array<CandidateWord>,
    indexOffset: Int,
): Int {
    if (candidates.isEmpty()) return -1
    val mapped = candidates.indexOfFirst { it.nativeIndex >= 0 && it.nativeIndex == nativeIndex }
    return mapped.takeIf { it >= 0 } ?: (nativeIndex - indexOffset).coerceIn(candidates.indices)
}
