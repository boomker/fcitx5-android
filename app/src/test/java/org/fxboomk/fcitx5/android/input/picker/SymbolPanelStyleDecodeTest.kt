/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fxboomk.fcitx5.android.input.picker

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * `symbol_panel_style` 已写进用户偏好，枚举改名后必须继续能读旧值。
 *
 * 横向分组栏曾使用 `TopBar` 和 `BottomBar`，两者都应读取为底部分组栏，
 * 同时保留用户已选择的侧栏风格。
 */
class SymbolPanelStyleDecodeTest {

    @Test
    fun legacyTopBarValueDecodesToBottomBar() {
        assertEquals(SymbolPanelStyle.BottomBar, SymbolPanelStyle.fromStored("TopBar"))
    }

    @Test
    fun currentNamesDecodeAsThemselves() {
        assertEquals(SymbolPanelStyle.Sidebar, SymbolPanelStyle.fromStored("Sidebar"))
        assertEquals(SymbolPanelStyle.BottomBar, SymbolPanelStyle.fromStored("BottomBar"))
    }

    @Test
    fun unknownValueFallsBackToDefaultInsteadOfCrashing() {
        assertEquals(SymbolPanelStyle.BottomBar, SymbolPanelStyle.fromStored("no-such-style"))
        assertEquals(SymbolPanelStyle.BottomBar, SymbolPanelStyle.fromStored(""))
    }
}
