/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.view.children
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.KeySym
import org.fxboomk.fcitx5.android.data.theme.Theme
import org.fxboomk.fcitx5.android.input.keyboard.KeyDef.Appearance.Border
import org.fxboomk.fcitx5.android.input.keyboard.KeyDef.Appearance.Variant
import org.fxboomk.fcitx5.android.input.picker.PickerWindow
import org.fxboomk.fcitx5.android.input.popup.PopupAction
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.leftOfParent
import splitties.views.dsl.constraintlayout.matchConstraints
import splitties.views.dsl.constraintlayout.rightOfParent
import splitties.views.dsl.core.add
import splitties.views.existingOrNewId
import splitties.views.imageResource

private const val SymbolColumnWidth = 0.15f

/** Reserves the left cell of a digit row; [NumberSymbolColumnView] is laid over these cells. */
private class SymbolColumnSlot : KeyDef(
    Appearance.Text(
        displayText = "",
        textSize = 23f,
        percentWidth = SymbolColumnWidth,
        variant = Variant.Alternative,
        border = Border.Off,
        viewId = R.id.button_number_symbol_column
    ),
    emptySet()
)

/** Commits "%" as is; holding it offers "‰". */
private class PercentKey : KeyDef(
    Appearance.Text(
        displayText = "%",
        textSize = 23f,
        percentWidth = 0.15f,
        variant = Variant.Alternative,
        viewId = R.id.button_number_percent
    ),
    setOf(Behavior.Press(KeyAction.CommitAction("%"))),
    arrayOf(Popup.Keyboard.Explicit(arrayOf("‰")))
)

@SuppressLint("ViewConstructor")
class NumberKeyboard(
    context: Context,
    theme: Theme,
) : BaseKeyboard(context, theme, { _ -> Layout }) {

    companion object {
        const val Name = "Number"

        private fun numPadSym(sym: Int) = KeyAction.SymAction(KeySym(sym), NumLockState)

        private fun commit(text: String) = NumberSymbolColumnView.Item(text, KeyAction.CommitAction(text))

        /** Symbols of the scrollable left column, top to bottom. */
        internal val SymbolColumnItems: List<NumberSymbolColumnView.Item> = listOf(
            NumberSymbolColumnView.Item("+", numPadSym(0xffab)),
            NumberSymbolColumnView.Item("-", numPadSym(0xffad)),
            NumberSymbolColumnView.Item("*", numPadSym(0xffaa)),
            NumberSymbolColumnView.Item("/", numPadSym(0xffaf)),
            commit("("),
            commit(")"),
            commit(">"),
            commit("<"),
            commit("≥"),
            commit("≤"),
            commit("!"),
            commit("^"),
            commit("√"),
            commit(":"),
            commit("@"),
            commit("#"),
            commit("~"),
        )

        val Layout: List<List<KeyDef>> = listOf(
            listOf(
                SymbolColumnSlot(),
                NumPadKey("1", 0xffb1, 30f, 0f),
                NumPadKey("2", 0xffb2, 30f, 0f),
                NumPadKey("3", 0xffb3, 30f, 0f),
                PercentKey(),
            ),
            listOf(
                SymbolColumnSlot(),
                NumPadKey("4", 0xffb4, 30f, 0f),
                NumPadKey("5", 0xffb5, 30f, 0f),
                NumPadKey("6", 0xffb6, 30f, 0f),
                MiniSpaceKey()
            ),
            listOf(
                SymbolColumnSlot(),
                NumPadKey("7", 0xffb7, 30f, 0f),
                NumPadKey("8", 0xffb8, 30f, 0f),
                NumPadKey("9", 0xffb9, 30f, 0f),
                BackspaceKey()
            ),
            listOf(
                LayoutSwitchKey("ABC", TextKeyboard.Name),
                NumPadKey(",", 0xffac, 23f, 0.1f, KeyDef.Appearance.Variant.Alternative),
                LayoutSwitchKey(
                    displayText = "!?#",
                    to = PickerWindow.Key.Symbol.name,
                    percentWidth = 0.13333f,
                    variant = KeyDef.Appearance.Variant.AltForeground,
                    viewId = R.id.button_symbol_layout_switch
                ),
                NumPadKey("0", 0xffb0, 30f, 0.23334f),
                NumPadKey("=", 0xffbd, 23f, 0.13333f, KeyDef.Appearance.Variant.AltForeground),
                NumPadKey(".", 0xffae, 23f, 0.1f, KeyDef.Appearance.Variant.Alternative),
                ReturnKey()
            )
        )
    }

    val backspace: ImageKeyView? by lazy { findKeyViewById<ImageKeyView>(R.id.button_backspace) }
    val space: TextKeyView? by lazy { findKeyViewById<TextKeyView>(R.id.button_mini_space) }
    val `return`: ImageKeyView? by lazy { findKeyViewById<ImageKeyView>(R.id.button_return) }

    // Looked up instead of stored: BaseKeyboard's constructor runs reloadLayout
    // before this class's own properties are initialized.
    private val symbolColumn: NumberSymbolColumnView?
        get() = children.firstNotNullOfOrNull { it as? NumberSymbolColumnView }

    private fun symbolColumnSlots(): List<KeyView> = children
        .filter { it !is NumberSymbolColumnView }
        .filterIsInstance<ViewGroup>()
        .flatMap { it.children }
        .filterIsInstance<KeyView>()
        .filter { it.tag == R.id.button_number_symbol_column }
        .toList()

    @SuppressLint("ClickableViewAccessibility")
    override fun reloadLayout() {
        super.reloadLayout()
        addSymbolColumn()
        findKeyViewById<KeyView>(R.id.button_number_percent)?.let { percent ->
            percent.setOnTouchListener { _, event ->
                // The shared gesture handler emits Up on cancellation; close the popup first.
                if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    onPopupAction(PopupAction.DismissAction(percent.id))
                }
                false
            }
        }
    }

    private fun addSymbolColumn() {
        val slots = symbolColumnSlots()
        val firstRow = slots.firstOrNull()?.parent as? View ?: return
        val lastRow = slots.last().parent as? View ?: return
        slots.forEach {
            // The column draws and handles these cells.
            it.visibility = View.INVISIBLE
            it.isEnabled = false
        }
        val column = NumberSymbolColumnView(
            context, theme, SymbolColumnItems, horizontalGapScale, currentTextScale
        ) { onAction(it) }
        // Matches the slots of unsplit rows; alignSymbolColumnToSlots corrects split rows.
        add(column, lParams(matchConstraints, matchConstraints) {
            topToTop = firstRow.existingOrNewId
            bottomToBottom = lastRow.existingOrNewId
            leftOfParent()
            rightOfParent()
            horizontalBias = 0f
            matchConstraintPercentWidth = SymbolColumnWidth
        })
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        alignSymbolColumnToSlots()
    }

    /** Split rows resize the slots, so the column follows their laid-out bounds. */
    private fun alignSymbolColumnToSlots() {
        val column = symbolColumn ?: return
        val bounds = Rect()
        symbolColumnSlots().forEach { slot ->
            val row = slot.parent as? View ?: return@forEach
            bounds.union(row.left + slot.left, row.top + slot.top, row.left + slot.right, row.top + slot.bottom)
        }
        if (bounds.isEmpty) return
        if (bounds.left == column.left && bounds.top == column.top &&
            bounds.right == column.right && bounds.bottom == column.bottom
        ) return
        column.measure(
            MeasureSpec.makeMeasureSpec(bounds.width(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(bounds.height(), MeasureSpec.EXACTLY)
        )
        column.layout(bounds.left, bounds.top, bounds.right, bounds.bottom)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        // The vivo keypress workaround intercepts every gesture and routes it to row keys only.
        val column = symbolColumn
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && column != null &&
            ev.x >= column.left && ev.x < column.right && ev.y >= column.top && ev.y < column.bottom
        ) return false
        return super.onInterceptTouchEvent(ev)
    }

    override fun setTextScale(scale: Float) {
        super.setTextScale(scale)
        symbolColumn?.setTextScale(scale)
    }

    override fun onThemeUpdate(newTheme: Theme) {
        symbolColumn?.updateTheme(newTheme)
    }

    override fun onReturnDrawableUpdate(returnDrawable: Int) {
        val drawable = resolveGboardReturnDrawable(returnDrawable)
        `return`?.img?.imageResource = drawable
    }

    /** Popups stay off in this keyboard, except the list held on the percent key. */
    @SuppressLint("MissingSuperCall")
    override fun onPopupAction(action: PopupAction) {
        if (action.viewId != findKeyViewById<KeyView>(R.id.button_number_percent)?.id) return
        super.onPopupAction(action)
        // Popup keys are sent through the engine; commit them as is, like the keys here.
        if (action is PopupAction.TriggerAction) {
            (action.outAction as? KeyAction.FcitxKeyAction)?.let {
                action.outAction = KeyAction.CommitAction(it.act)
            }
        }
    }

}
