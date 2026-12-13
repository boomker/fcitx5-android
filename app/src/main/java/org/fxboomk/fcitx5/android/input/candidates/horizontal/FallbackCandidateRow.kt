/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.candidates.horizontal

import org.fxboomk.fcitx5.android.core.CandidateWord

/** Move reserved hints before a Lua run, including when the run continues on the next row. */
private fun keepLuaCandidatesTogether(
    source: Array<CandidateWord>,
    row: Array<CandidateWord>,
): Array<CandidateWord> {
    if (row.none { it.isLuaCandidate }) return row
    val result = row.toMutableList()
    var start = 0
    while (start < source.size) {
        if (!source[start].isLuaCandidate) {
            start++
            continue
        }
        var end = start + 1
        while (end < source.size && source[end].isLuaCandidate) end++
        val run = source.sliceArray(start until end)
        val positions = result.indices.filter { i -> run.any { it === result[i] } }
        if (positions.isNotEmpty()) {
            val first = positions.first()
            val boundary = if (positions.size < run.size) result.size else positions.last() + 1
            val hints = result.subList(first, boundary).filter { item -> run.none { it === item } }
            if (hints.isNotEmpty()) {
                result.subList(first, boundary).removeAll { item -> hints.any { it === item } }
                result.addAll(first, hints)
            }
        }
        start = end
    }
    return result.toTypedArray()
}

/** Keep preferred recovery first; reserve other default hints only when at least four candidates fit. */
internal fun placeFallbackCandidateInRow(
    candidates: Array<CandidateWord>,
    availableWidth: Int,
    dividerWidth: Int,
    maxCandidateCount: Int,
    measureCandidateWidth: (CandidateWord) -> Int,
): Array<CandidateWord> {
    val preferred = candidates.firstOrNull { it.isPreferredFallback && !it.isDeferredFallback }
    val fallback = candidates.firstOrNull {
        it.isFallback && !it.isPreferredFallback && !it.isDeferredFallback
    }
    if (preferred == null && fallback == null) return candidates
    val divider = dividerWidth.coerceAtLeast(0)
    if (availableWidth <= 0 || maxCandidateCount <= 0) return emptyArray()
    fun fitRow(order: List<CandidateWord>): Array<CandidateWord> {
        var occupied = 0L
        val row = order.take(maxCandidateCount).takeWhile { candidate ->
            val width = measureCandidateWidth(candidate).coerceAtLeast(0).toLong() + divider
            val fits = occupied == 0L || occupied + width <= availableWidth
            if (fits) occupied += width
            fits
        }.toTypedArray()
        return keepLuaCandidatesTogether(candidates, row)
    }
    if (preferred != null) {
        return fitRow(listOf(preferred) + candidates.filter { it !== preferred })
    }
    if (maxCandidateCount >= 4) {
        val proposed = candidates.filter { it !== fallback }.toMutableList()
        proposed.add(minOf(1, proposed.size), requireNotNull(fallback))
        val reserved = fitRow(proposed)
        if (reserved.size >= 4) return reserved
    }
    return fitRow(candidates.toList())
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

/** Keep the best abbreviation in score order if visible, otherwise reserve the final slot. */
internal fun placeAbbreviationCandidateInRow(
    candidates: Array<CandidateWord>,
    availableWidth: Int,
    dividerWidth: Int,
    maxCandidateCount: Int,
    measureCandidateWidth: (CandidateWord) -> Int,
): Array<CandidateWord> {
    val preferred = candidates.firstOrNull { it.isPreferredFallback && !it.isDeferredFallback }
    val ordered = if (preferred == null || candidates.firstOrNull() === preferred) {
        candidates
    } else {
        (listOf(preferred) + candidates.filter { it !== preferred }).toTypedArray()
    }
    val best = ordered.firstOrNull { it.isBestAbbreviation }
        ?: return placeFallbackCandidateInRow(
            ordered, availableWidth, dividerWidth, maxCandidateCount, measureCandidateWidth,
        )
    if (availableWidth <= 0 || maxCandidateCount <= 0) return emptyArray()
    val divider = dividerWidth.coerceAtLeast(0)
    val capacity = minOf(maxCandidateCount, (availableWidth / (divider + 1)).coerceAtLeast(1))
    fun place(fallback: CandidateWord?): Array<CandidateWord> {
        if (capacity == 1 && ordered.any { it.isLuaCandidate }) {
            // A reservation must not replace the higher-ranked trigger word.
            // Learned ranking already arrives in native order.
            return arrayOf(ordered.first())
        }
        if (capacity == 1) return arrayOf(ordered.first().takeIf {
            !it.isDeferredFallback && (it.isFallback || it.isPreferredFallback)
        } ?: best)

        val natural = if (fallback != null) {
            placeFallbackCandidateInRow(ordered, availableWidth, divider, capacity, measureCandidateWidth)
        } else {
            var occupied = 0L
            ordered.takeWhile { candidate ->
                val width = measureCandidateWidth(candidate).coerceAtLeast(0).toLong() + divider
                val fits = occupied == 0L || occupied + width <= availableWidth
                if (fits) occupied += width
                fits
            }.take(capacity).toTypedArray()
        }
        if (natural.any { it === best }) return keepLuaCandidatesTogether(ordered, natural)

        val first = ordered.firstOrNull { it !== best && it !== fallback }
        val required = buildList {
            if (first != null && capacity >= if (fallback != null) 3 else 2) add(first)
            fallback?.let(::add)
            add(best)
        }.toTypedArray()
        val caps = protectedCandidateRowWidthLimits(required, availableWidth, divider, measureCandidateWidth)
        val widthOf: (CandidateWord) -> Int = { candidate ->
            val requiredIndex = required.indexOfFirst { it === candidate }
            val cap = caps.getOrNull(requiredIndex) ?: Int.MAX_VALUE
            measureCandidateWidth(candidate).coerceIn(0, cap) + divider
        }
        var occupied = widthOf(best).toLong() + (fallback?.let(widthOf) ?: 0)
        val row = ArrayList<CandidateWord>()
        val reservedCount = if (fallback != null) 2 else 1
        for (candidate in ordered) {
            if (candidate === best || candidate === fallback) continue
            if (row.size + reservedCount >= capacity) break
            val width = widthOf(candidate)
            if (occupied + width > availableWidth) break
            row.add(candidate)
            occupied += width
        }
        if (fallback != null && row.isEmpty()) return arrayOf(best, fallback)
        fallback?.let { row.add(minOf(1, row.size), it) }
        row.add(best)
        return keepLuaCandidatesTogether(ordered, row.toTypedArray())
    }
    val fallback = ordered.firstOrNull {
        it.isFallback && !it.isPreferredFallback && !it.isDeferredFallback
    }
    if (fallback != null && capacity >= 4) {
        val reserved = place(fallback)
        if (reserved.size >= 4) return reserved
    }
    return place(null)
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
