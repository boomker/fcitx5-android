/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.picker

/**
 * 三个面板的组装点。
 *
 * 布局参数对应 Foxy 的 catalog 语义：
 * - 符号使用 6 列网格；emoji 根据面板宽度自动排布（单元格目标宽度 38dp）；
 * - 颜文字是 `multiLine` catalog，使用 3 列网格，超宽条目由 `TextKeyView` 等比缩小字号显示。
 *
 * 符号面板保留独立布局；emoji 与颜文字共用 [EmojiPanelUi]，并可通过底部类别栏互相切换。
 * 三者也继续支持布局按键（LayoutSwitchKey 的 Symbol / Emoji / Kaomoji 目标）切换，
 * 目标名见 [PickerWindow.Key.layerTargetNames]。
 */
fun symbolPicker(): PickerWindow = PickerWindow(
    key = PickerWindow.Key.Symbol,
    catalogType = SymbolCatalogType.Symbols,
    columns = 6,
    textSize = 18f
)

fun emojiPicker(): PickerWindow = PickerWindow(
    key = PickerWindow.Key.Emoji,
    catalogType = SymbolCatalogType.Emoji,
    columns = 6,
    textSize = 22f,
    policy = EmojiPickerPolicy()
)

fun kaomojiPicker(): PickerWindow = PickerWindow(
    key = PickerWindow.Key.Kaomoji,
    catalogType = SymbolCatalogType.Kaomoji,
    columns = 3,
    textSize = 15f
)
