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
}
