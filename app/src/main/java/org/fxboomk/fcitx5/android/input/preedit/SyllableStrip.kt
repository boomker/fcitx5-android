/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.preedit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.isVisible
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.CandidateAction
import org.fxboomk.fcitx5.android.core.FcitxEvent
import org.fxboomk.fcitx5.android.data.theme.Theme
import org.fxboomk.fcitx5.android.input.font.FontProviders
import splitties.dimensions.dp

internal fun preeditSyllableActions(
    panel: FcitxEvent.InputPanelEvent.Data,
    enabled: Boolean,
    legacyTabFallback: Boolean = false,
): List<CandidateAction> {
    if (!enabled || panel.preedit.isEmpty()) return emptyList()
    // A supported but empty projection must not fall back to expanded-panel tabs.
    val actions = panel.syllables ?: if (legacyTabFallback) panel.tabs else emptyArray()
    val result = mutableListOf<CandidateAction>()
    var separator: CandidateAction? = null
    for (action in actions) {
        if (action.isSeparator) {
            if (panel.syllables != null && result.isNotEmpty()) separator = action
            continue
        }
        if (action.id >= 0 &&
            action.text.isNotEmpty() && action.text.all { it in 'a'..'z' || it == 'ü' || it == ':' }) {
            separator?.let { result += it }
            separator = null
            result += action
        }
    }
    return result
}

/** The current native syllable actions, preserving their positional action IDs. */
@SuppressLint("ViewConstructor")
internal class SyllableStrip(context: Context, private val theme: Theme) : HorizontalScrollView(context) {
    var onSelect: ((CandidateAction, FcitxEvent.InputPanelEvent.Data) -> Unit)? = null

    private val items = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        // These groups describe input order, independently of the interface locale.
        layoutDirection = View.LAYOUT_DIRECTION_LTR
    }
    private var shownActions = emptyList<CandidateAction>()
    private var shownPanel: FcitxEvent.InputPanelEvent.Data? = null
    private var showItems = true
    private var previewWidth: Int? = null

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(items, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        isVisible = false
    }

    fun update(
        panel: FcitxEvent.InputPanelEvent.Data,
        enabled: Boolean,
        showItems: Boolean = true,
        legacyTabFallback: Boolean = false,
    ) {
        val actions = preeditSyllableActions(panel, enabled, legacyTabFallback)
        val sameItems = shownPanel === panel && shownActions == actions
        this.showItems = showItems
        if (!sameItems) {
            cancelPendingSelection()
            shownPanel = panel
            shownActions = actions
            for (index in 0 until items.childCount) {
                items.getChildAt(index).setOnClickListener(null)
            }
            items.removeAllViews()
            val hasPositionGroups = actions.any { it.isSeparator }
            var lastGroup = false
            actions.forEach { action ->
                if (action.isSeparator) {
                    lastGroup = true
                    items.addView(divider())
                } else {
                    val position = when {
                        !hasPositionGroups -> null
                        lastGroup -> R.string.preedit_syllable_last
                        else -> R.string.preedit_syllable_first
                    }
                    items.addView(item(action, panel, position))
                }
            }
            scrollTo(0, 0)
        }
        updatePreview()
    }

    private fun cancelPendingSelection() {
        MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_CANCEL, 0f, 0f, 0).also {
            items.dispatchTouchEvent(it)
            it.recycle()
        }
        items.cancelPendingInputEvents()
    }

    /** Include hidden choices so width and font changes can restore the full strip. */
    fun measureNaturalWidth(): Int {
        val naturalSize = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var width = paddingLeft + paddingRight + items.paddingLeft + items.paddingRight
        for (index in 0 until items.childCount) {
            val child = items.getChildAt(index)
            val params = child.layoutParams as LinearLayout.LayoutParams
            val widthSpec = if (params.width >= 0) {
                MeasureSpec.makeMeasureSpec(params.width, MeasureSpec.EXACTLY)
            } else naturalSize
            child.measure(widthSpec, naturalSize)
            width += child.measuredWidth + params.leftMargin + params.rightMargin
        }
        items.forceLayout()
        forceLayout()
        return width
    }

    /** A null width restores every choice; a constrained preview prefers the tail group. */
    fun setPreviewWidth(width: Int?) {
        previewWidth = width
        updatePreview()
    }

    private fun updatePreview() {
        val selected = BooleanArray(shownActions.size) { previewWidth == null }
        val separator = shownActions.indexOfFirst { it.isSeparator }
        previewWidth?.let { available ->
            measureNaturalWidth()
            var remaining = (available - paddingLeft - paddingRight -
                items.paddingLeft - items.paddingRight).coerceAtLeast(0)
            val order = if (separator >= 0) {
                (separator + 1 until shownActions.size).toList() + (0 until separator).toList()
            } else shownActions.indices.toList()
            var hasTail = false
            var hasHead = false
            for (index in order) {
                val child = items.getChildAt(index)
                val params = child.layoutParams as LinearLayout.LayoutParams
                var width = child.measuredWidth + params.leftMargin + params.rightMargin
                val needsDivider = separator >= 0 && index < separator && hasTail && !hasHead
                if (needsDivider) {
                    val divider = items.getChildAt(separator)
                    val dividerParams = divider.layoutParams as LinearLayout.LayoutParams
                    width += divider.measuredWidth + dividerParams.leftMargin + dividerParams.rightMargin
                }
                if (width <= remaining) {
                    selected[index] = true
                    remaining -= width
                    if (separator >= 0 && index > separator) hasTail = true else hasHead = true
                    if (needsDivider) selected[separator] = true
                }
            }
        }
        val visible = showItems && selected.any { it }
        val changed = isVisible != visible || selected.indices.any {
            items.getChildAt(it).isVisible != selected[it]
        }
        if (changed) cancelPendingSelection()
        selected.forEachIndexed { index, show -> items.getChildAt(index).isVisible = show }
        isVisible = visible
        if (changed) scrollTo(0, 0)
    }

    private fun divider() = View(context).apply {
        setBackgroundColor(theme.dividerColor)
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(context.dp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            setMargins(context.dp(4), context.dp(3), context.dp(4), context.dp(3))
        }
    }

    private fun item(
        action: CandidateAction,
        panel: FcitxEvent.InputPanelEvent.Data,
        positionDescription: Int?,
    ) =
        object : AppCompatTextView(context) {
            override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(info)
                info.className = Button::class.java.name
                info.isCheckable = action.isCheckable
                AccessibilityNodeInfoCompat.wrap(info).setChecked(
                    if (action.isChecked) AccessibilityNodeInfoCompat.CHECKED_STATE_TRUE
                    else AccessibilityNodeInfoCompat.CHECKED_STATE_FALSE
                )
            }
        }.apply {
            text = action.text
            isSingleLine = true
            includeFontPadding = false
            gravity = Gravity.CENTER
            minWidth = context.dp(40)
            setPadding(context.dp(8), 0, context.dp(8), 0)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, FontProviders.getFontSize("preedit_font", 16f))
            typeface = FontProviders.resolveTypeface("preedit_font", typeface)
            setTextColor(theme.keyTextColor)
            isActivated = action.isChecked
            isSelected = action.isChecked
            isFocusable = true
            contentDescription = positionDescription?.let {
                context.getString(it, action.text)
            } ?: action.text
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), ColorDrawable(theme.keyPressHighlightColor))
                addState(intArrayOf(android.R.attr.state_activated), ColorDrawable(theme.genericActiveBackgroundColor))
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener {
                if (isVisible && this@SyllableStrip.isVisible && shownPanel === panel && action in shownActions) {
                    onSelect?.invoke(action, panel)
                }
            }
        }
}
