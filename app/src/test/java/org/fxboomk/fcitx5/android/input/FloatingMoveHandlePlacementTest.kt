/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input

import org.junit.Assert.assertEquals
import org.junit.Test

class FloatingMoveHandlePlacementTest {
    @Test
    fun clampsMoveHandleWithinTheVisibleContainer() {
        assertEquals(0f, FloatingMoveHandlePlacement.clampHandleTop(-12f, 300f, 24f), 0f)
        assertEquals(276f, FloatingMoveHandlePlacement.clampHandleTop(400f, 300f, 24f), 0f)
        assertEquals(80f, FloatingMoveHandlePlacement.clampHandleTop(80f, 300f, 24f), 0f)
    }

    @Test
    fun keepsTheHandleAtTheTopWhenItCannotFitInTheContainer() {
        assertEquals(0f, FloatingMoveHandlePlacement.clampHandleTop(20f, 20f, 24f), 0f)
    }

    @Test
    fun keepsTheFourWayMoveHandleInsideTheKeyboardBounds() {
        assertEquals(100f, FloatingMoveHandlePlacement.clampHandleWithinKeyboard(
            preferredStart = 70f,
            keyboardStart = 100f,
            keyboardExtent = 300f,
            handleExtent = 24f,
        ), 0f)
        assertEquals(376f, FloatingMoveHandlePlacement.clampHandleWithinKeyboard(
            preferredStart = 450f,
            keyboardStart = 100f,
            keyboardExtent = 300f,
            handleExtent = 24f,
        ), 0f)
        assertEquals(240f, FloatingMoveHandlePlacement.clampHandleWithinKeyboard(
            preferredStart = 240f,
            keyboardStart = 100f,
            keyboardExtent = 300f,
            handleExtent = 24f,
        ), 0f)
    }
}
