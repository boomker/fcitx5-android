/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.preedit

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
import android.text.Spanned
import android.text.SpannedString
import android.text.style.DynamicDrawableSpan
import android.text.style.ReplacementSpan
import android.view.View
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.core.text.buildSpannedString
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.FcitxEvent
import org.fxboomk.fcitx5.android.data.theme.Theme
import org.fxboomk.fcitx5.android.input.font.FontProviders
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.textView
import splitties.views.dsl.core.verticalLayout
import kotlin.math.ceil
import kotlin.math.floor

open class PreeditUi(
    override val ctx: Context,
    private val theme: Theme,
    private val setupTextView: (TextView.() -> Unit)? = null,
    private val fontScale: Float = 1f
) : Ui {

    class CursorSpan(ctx: Context, @ColorInt color: Int, metrics: Paint.FontMetricsInt) :
        DynamicDrawableSpan() {
        private val drawable = ShapeDrawable(RectShape()).apply {
            paint.color = color
            setBounds(0, metrics.ascent, ctx.dp(1), metrics.bottom)
        }

        override fun getDrawable() = drawable
    }

    class FixedWidthSpaceSpan(private val width: Int) : ReplacementSpan() {

        override fun getSize(
            paint: Paint,
            text: CharSequence?,
            start: Int,
            end: Int,
            fm: Paint.FontMetricsInt?
        ): Int = width

        override fun draw(
            canvas: Canvas,
            text: CharSequence?,
            start: Int,
            end: Int,
            x: Float,
            top: Int,
            y: Int,
            bottom: Int,
            paint: Paint
        ) = Unit
    }

    private val cursorSpan by lazy {
        CursorSpan(ctx, theme.keyTextColor, upView.paint.fontMetricsInt)
    }

    private val syllableGapWidth by lazy {
        (upView.paint.measureText("a") / 2f).toInt().coerceAtLeast(1)
    }

    private fun createTextView() = textView {
        setTextColor(theme.keyTextColor)
        setupTextView?.invoke(this)
        // Apply preedit font settings after external setup to avoid being overridden
        // by candidate window style hooks.
        val fontSize = org.fxboomk.fcitx5.android.input.font.FontProviders.getFontSize(
            "preedit_font", 16f
        )
        setTextSize(
            android.util.TypedValue.COMPLEX_UNIT_SP,
            (fontSize * fontScale).coerceAtLeast(1f)
        )
        typeface = FontProviders.resolveTypeface("preedit_font", typeface)
    }

    private val upView = createTextView()

    private val downView = createTextView()

    private var cursorPosition = 0
    private var hasCursorSpan = false

    var visible = false
        private set

    override val root: View = verticalLayout {
        add(upView, lParams())
        add(downView, lParams())
    }

    private fun updateTextView(view: TextView, str: CharSequence, visible: Boolean) {
        view.text = str
        view.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private var lastUpdatedData: FcitxEvent.InputPanelEvent.Data? = null

    /** Bounds of the cursor and the preceding character in [root]'s coordinates. */
    internal fun getCursorBounds(bounds: Rect): Boolean {
        val view = if (upView.visibility == View.VISIBLE) upView else downView
        val layout = view.layout ?: return false
        if (view.visibility != View.VISIBLE || view.text.isEmpty()) return false
        val cursor = if (view === upView) cursorPosition else view.text.length
        val start = if (cursor > 0) Character.offsetByCodePoints(view.text, cursor, -1) else 0
        val end = if (view === upView && hasCursorSpan) cursor + 1 else cursor
        val positions = floatArrayOf(layout.getPrimaryHorizontal(start),
            layout.getPrimaryHorizontal(cursor), layout.getPrimaryHorizontal(end))
        val textLeft = view.left + view.totalPaddingLeft
        bounds.set(
            floor(positions.min() + textLeft).toInt(), view.top,
            ceil(positions.max() + textLeft).toInt(), view.bottom,
        )
        // Keep the text padding visible at either end of the composition.
        if (cursor == 0) bounds.left = view.left
        if (end == view.text.length) bounds.right = view.right
        return true
    }

    /**
     * Update preedit views with [inputPanel].
     * @return whether the views were actually updated (data changed)
     */
    fun update(inputPanel: FcitxEvent.InputPanelEvent.Data): Boolean {
        if (inputPanel == lastUpdatedData) return false
        lastUpdatedData = inputPanel
        val activeBkg = theme.genericActiveBackgroundColor
        val auxUp = if (inputPanel.quickPhraseActive) {
            inputPanel.localizedQuickPhraseAuxUp(ctx.getString(R.string.quickphrase_mode_prompt))
        } else inputPanel.auxUp
        val upString: SpannedString
        val upCursor: Int
        if (auxUp.isEmpty()) {
            upString = inputPanel.preedit.toSpannedString(activeBkg)
                .withCompactSyllableGaps()
            upCursor = inputPanel.preedit.cursor
        } else {
            upString = buildSpannedString {
                append(auxUp.toSpannedString(activeBkg))
                append(inputPanel.preedit.toSpannedString(activeBkg))
            }.withCompactSyllableGaps()
            upCursor = inputPanel.preedit.cursor.let {
                if (it < 0) it
                else auxUp.length + it
            }
        }
        val downString = inputPanel.auxDown.toSpannedString(activeBkg)
            .withCompactSyllableGaps()
        val hasUp = upString.isNotEmpty()
        val hasDown = downString.isNotEmpty()
        visible = hasUp || hasDown
        cursorPosition = if (upCursor < 0) upString.length else upCursor.coerceAtMost(upString.length)
        hasCursorSpan = upCursor >= 0 && upCursor < upString.length
        if (!visible) {
            updateTextView(upView, "", false)
            updateTextView(downView, "", false)
            return true
        }
        val upStringWithCursor = if (upCursor < 0 || upCursor == upString.length) {
            upString
        } else buildSpannedString {
            if (upCursor > 0) append(upString, 0, upCursor)
            append('|')
            setSpan(cursorSpan, upCursor, upCursor + 1, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
            append(upString, upCursor, upString.length)
        }
        updateTextView(upView, upStringWithCursor, hasUp)
        updateTextView(downView, downString, hasDown)
        return true
    }

    private fun SpannedString.withCompactSyllableGaps(): SpannedString {
        if (isEmpty()) return this
        return buildSpannedString {
            append(this@withCompactSyllableGaps)
            var i = 0
            while (i < length) {
                if (this@withCompactSyllableGaps[i].isWhitespace()) {
                    val start = i
                    while (i < length && this@withCompactSyllableGaps[i].isWhitespace()) {
                        i++
                    }
                    setSpan(
                        FixedWidthSpaceSpan(syllableGapWidth),
                        start,
                        i,
                        Spanned.SPAN_INCLUSIVE_EXCLUSIVE
                    )
                } else {
                    i++
                }
            }
        }
    }
}
