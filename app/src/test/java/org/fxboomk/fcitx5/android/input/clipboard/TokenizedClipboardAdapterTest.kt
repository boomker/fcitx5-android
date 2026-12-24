/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.clipboard

import org.junit.Assert.assertEquals
import org.junit.Test

class TokenizedClipboardAdapterTest {
    @Test fun draggingBackwardsRestoresTokensOutsideCurrentRange() {
        val selected = mutableSetOf<Int>()
        val original = mutableMapOf<Int, Boolean>()

        applyDragSelection(selected, original, true, null, 2..2)
        applyDragSelection(selected, original, true, 2..2, 2..5)
        applyDragSelection(selected, original, true, 2..5, 2..3)

        assertEquals(setOf(2, 3), selected)
    }

    @Test fun draggingBackwardsRestoresPreviousSelectionState() {
        val selected = mutableSetOf(0, 1, 2, 5)
        val original = mutableMapOf<Int, Boolean>()

        applyDragSelection(selected, original, false, null, 2..2)
        applyDragSelection(selected, original, false, 2..2, 2..5)
        applyDragSelection(selected, original, false, 2..5, 2..3)

        assertEquals(setOf(0, 1, 5), selected)
    }

    @Test fun crossingTheAnchorRestoresPreselectedWordsOnBothSides() {
        val selected = mutableSetOf(1, 6)
        val original = mutableMapOf<Int, Boolean>()
        applyDragSelection(selected, original, true, null, 3..7)
        assertEquals(setOf(0, 2, 4, 5, 7), applyDragSelection(selected, original, true, 3..7, 0..3))
        assertEquals(setOf(0, 1, 2, 3, 6), selected)
        applyDragSelection(selected, original, true, 0..3, 3..4)
        assertEquals(setOf(1, 3, 4, 6), selected)
    }
}
