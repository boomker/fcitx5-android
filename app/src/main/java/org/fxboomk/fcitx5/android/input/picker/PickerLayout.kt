/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.picker

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import androidx.constraintlayout.widget.ConstraintLayout
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.theme.Theme
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyActionListener
import org.fxboomk.fcitx5.android.input.keyboard.KeyDef
import org.fxboomk.fcitx5.android.input.keyboard.LayoutSwitchKey
import org.fxboomk.fcitx5.android.input.keyboard.TextKeyView
import org.fxboomk.fcitx5.android.input.keyboard.TextKeyboard
import org.fxboomk.fcitx5.android.input.popup.PopupActionListener
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.leftOfParent
import splitties.views.dsl.constraintlayout.matchConstraints
import splitties.views.dsl.constraintlayout.rightOfParent
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.add

/**
 * 符号面板的外层布局：**面板独占整个键盘区域**。
 *
 * 这里刻意不放底部嵌入式键盘行。早期版本沿用旧结构在底部保留了一行
 * `ABC , <切换> 空格 . 回车`，但符号面板的按键本身是「点一下即时上屏」，
 * 空格/回车/逗号在面板里没有意义，那行只会白白吃掉约 1/4 的键盘高度。
 *
 * 键盘级操作只有 ABC 与 ⌫ 两枚小键，位置随面板风格而定（左侧分组栏时在左栏底部，
 * 顶部分组栏风格时分居顶栏两端，见 [SymbolPanelUi] 与 [SymbolPanelStyle]）；
 * **面板之间的切换属于布局按键的配置**，不在这里硬编码。
 */
@SuppressLint("ViewConstructor")
class PickerLayout(
    context: Context,
    theme: Theme,
    catalogType: SymbolCatalogType,
    columns: Int,
    textSize: Float,
    policy: PickerPolicy,
    keyActionListener: KeyActionListener,
    popupActionListener: PopupActionListener,
    onSearchStateChanged: (Boolean) -> Unit = {}
) : ConstraintLayout(context) {

    internal val pickerPanel = when (catalogType) {
        SymbolCatalogType.Symbols -> SymbolPanelUi(
            ctx = context,
            theme = theme,
            catalogType = catalogType,
            columns = columns,
            textSize = textSize,
            policy = policy,
            keyActionListener = keyActionListener,
            popupActionListener = popupActionListener
        ).let { panel ->
            PickerPanelLifecycle(
                panel.root, panel::attach, panel::refresh, panel::scrollToTop, panel::detach,
                panel::saveGroupSelection, panel::restoreGroupSelection, null
            )
        }
        SymbolCatalogType.Emoji, SymbolCatalogType.Kaomoji -> EmojiPanelUi(
            ctx = context,
            theme = theme,
            catalogType = catalogType,
            columns = columns,
            textSize = textSize,
            policy = policy,
            keyActionListener = keyActionListener,
            popupActionListener = popupActionListener,
            onSearchStateChanged = onSearchStateChanged
        ).let { panel ->
            PickerPanelLifecycle(
                panel.root, panel::attach, panel::refresh, panel::scrollToTop, panel::detach,
                panel::saveGroupSelection, panel::restoreGroupSelection, panel.searchHandler
            )
        }
    }

    init {
        pickerPanel.root.id = View.generateViewId()
        add(pickerPanel.root, lParams(matchConstraints, matchConstraints) {
            topOfParent()
            bottomOfParent()
            leftOfParent()
            rightOfParent()
        })
    }
}

internal class PickerPanelLifecycle(
    val root: View,
    private val onAttach: () -> Unit,
    private val onRefresh: () -> Unit,
    private val onScrollToTop: () -> Unit,
    private val onDetach: () -> Unit,
    val saveGroupSelection: () -> PickerGroupSelection?,
    val restoreGroupSelection: (PickerGroupSelection) -> Unit,
    val searchHandler: EmojiPanelUi.SearchHandler?
) {
    fun attach() = onAttach()
    fun refresh() = onRefresh()
    fun scrollToTop() = onScrollToTop()
    fun detach() = onDetach()
}

internal fun pickerBackToKeyboardKey(
    context: Context,
    theme: Theme,
    keyActionListener: KeyActionListener
): TextKeyView {
    val key = LayoutSwitchKey("ABC", TextKeyboard.Name)
    return TextKeyView(context, theme, key.appearance as KeyDef.Appearance.Text).apply {
        contentDescription = context.getString(R.string.back_to_keyboard)
        isFocusable = true
        swipeEnabled = false
        setOnClickListener {
            keyActionListener.onKeyAction(
                KeyAction.LayoutSwitchAction(key.to), KeyActionListener.Source.Keyboard
            )
        }
    }
}
