/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.core.view.children
import org.fxboomk.fcitx5.android.data.theme.Theme
import org.fxboomk.fcitx5.android.input.keyboard.KeyDef.Appearance.Border
import org.fxboomk.fcitx5.android.input.keyboard.KeyDef.Appearance.Variant
import splitties.dimensions.dp
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.wrapContent
import kotlin.math.min

/**
 * The scrollable symbol column on the left of [NumberKeyboard].
 *
 * It covers the left cells of the three digit rows with one key background and lists
 * [VisibleItemCount] items at a time in portrait, or two per row in landscape with extra
 * vertical spacing. Swiping up or down reveals the rest. Being a [KeyView]
 * lets the glass blur mask clip it like a normal key, and keeps the scrolled-out items from
 * being collected as blur regions of their own.
 */
@SuppressLint("ViewConstructor")
class NumberSymbolColumnView(
    ctx: Context,
    theme: Theme,
    items: List<Item>,
    horizontalGapScale: Float,
    textScale: Float,
    private val onItemAction: (KeyAction) -> Unit
) : KeyView(
    ctx,
    theme,
    KeyDef.Appearance.Text(displayText = "", textSize = 23f, variant = Variant.Alternative),
    horizontalGapScale
) {

    class Item(val label: String, val action: KeyAction)

    /** Arranges equally tall rows, with two items per row in landscape. */
    private class ItemList(ctx: Context) : ViewGroup(ctx) {
        var itemHeight = 0
        var columnCount = 1

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val childHeightSpec = MeasureSpec.makeMeasureSpec(itemHeight, MeasureSpec.EXACTLY)
            children.forEachIndexed { index, child ->
                val column = index % columnCount
                val childWidth = width * (column + 1) / columnCount - width * column / columnCount
                child.measure(
                    MeasureSpec.makeMeasureSpec(childWidth, MeasureSpec.EXACTLY), childHeightSpec
                )
            }
            val rowCount = (childCount + columnCount - 1) / columnCount
            setMeasuredDimension(width, itemHeight * rowCount)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            children.forEachIndexed { index, child ->
                val column = index % columnCount
                val top = index / columnCount * itemHeight
                val width = r - l
                child.layout(
                    width * column / columnCount, top,
                    width * (column + 1) / columnCount, top + itemHeight
                )
            }
        }
    }

    private val itemViews: List<TextKeyView> = items.map { item ->
        // The column draws the shared background, so items only show text and press feedback.
        TextKeyView(
            ctx,
            theme,
            KeyDef.Appearance.Text(
                displayText = item.label,
                textSize = 23f,
                variant = Variant.Alternative,
                border = Border.Off,
                margin = false
            )
        ).apply {
            mainText.setFontTypeFace("key_main_font")
            setTextScale(textScale)
            setOnClickListener { onItemAction(item.action) }
        }
    }

    private val itemList = ItemList(ctx).apply {
        itemViews.forEach { addView(it) }
    }

    private val scrollView = ScrollView(ctx).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        // Focus would make ScrollView jump to the focused item on layout.
        isFocusable = false
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        if (bordered) {
            // Keep pressed items inside the rounded key background.
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radius)
                }
            }
            clipToOutline = true
        }
        addView(itemList, FrameLayout.LayoutParams(matchParent, wrapContent))
        setOnScrollChangeListener { _, _, _, _, _ -> this@NumberSymbolColumnView.invalidate() }
    }

    private val indicatorWidth = dp(2f)
    private val indicatorTrackInset = dp(10f)
    private val indicatorEndInset = dp(6f)
    private val indicatorMinLength = dp(16f)
    private val indicatorRect = RectF()
    private val indicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = indicatorColor(theme)
    }

    private var touchOffsetX = 0f
    private var touchOffsetY = 0f

    init {
        add(scrollView, lParams(matchParent, matchParent) {
            setMargins(hMargin, vMargin, hMargin, vMargin)
        })
    }

    private fun indicatorColor(theme: Theme): Int {
        val color = theme.altKeyTextColor
        return (color and 0x00ffffff) or ((Color.alpha(color) * 3 / 5) shl 24)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val listHeight = MeasureSpec.getSize(heightMeasureSpec) - vMargin * 2
        val landscape = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val columnCount = if (landscape) 2 else 1
        // Extra height spaces the labels out while keeping the whole cell responsive to taps.
        val itemHeight = (listHeight / VisibleItemCount).coerceAtLeast(1) + if (landscape) dp(4) else 0
        if (itemList.itemHeight != itemHeight || itemList.columnCount != columnCount) {
            itemList.itemHeight = itemHeight
            itemList.columnCount = columnCount
            // ScrollView skips measuring when its own and its child's specs are unchanged.
            scrollView.forceLayout()
            itemList.forceLayout()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            // Like other keys, the margins around the background still respond: the whole
            // gesture is shifted into the list by the offset that brings its down point inside.
            val list = scrollView
            if (list.width > 0 && list.height > 0) {
                touchOffsetX = event.x.coerceIn(list.left.toFloat(), list.right - 1f) - event.x
                touchOffsetY = event.y.coerceIn(list.top.toFloat(), list.bottom - 1f) - event.y
            } else {
                touchOffsetX = 0f
                touchOffsetY = 0f
            }
        }
        event.offsetLocation(touchOffsetX, touchOffsetY)
        try {
            return super.dispatchTouchEvent(event)
        } finally {
            event.offsetLocation(-touchOffsetX, -touchOffsetY)
        }
    }

    // Items handle taps and the list handles scrolling; the column itself has no key action.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = false

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        drawScrollIndicator(canvas)
    }

    /** A thin thumb at the end edge tells that the list scrolls and where it is. */
    private fun drawScrollIndicator(canvas: Canvas) {
        val viewportHeight = scrollView.height
        val contentHeight = itemList.height
        if (viewportHeight <= 0 || contentHeight <= viewportHeight) return
        val trackLength = viewportHeight - indicatorTrackInset * 2
        if (trackLength <= 0f) return
        val thumbLength = (trackLength * viewportHeight / contentHeight)
            .coerceIn(min(indicatorMinLength, trackLength), trackLength)
        val progress = (scrollView.scrollY.toFloat() / (contentHeight - viewportHeight)).coerceIn(0f, 1f)
        val thumbTop = scrollView.top + indicatorTrackInset + (trackLength - thumbLength) * progress
        val centerX = scrollView.right - indicatorEndInset
        val halfWidth = indicatorWidth / 2f
        indicatorRect.set(centerX - halfWidth, thumbTop, centerX + halfWidth, thumbTop + thumbLength)
        canvas.drawRoundRect(indicatorRect, halfWidth, halfWidth, indicatorPaint)
    }

    override fun setTextScale(scale: Float) {
        itemViews.forEach { it.setTextScale(scale) }
    }

    override fun updateTheme(newTheme: Theme) {
        super.updateTheme(newTheme)
        itemViews.forEach { it.updateTheme(newTheme) }
        indicatorPaint.color = indicatorColor(newTheme)
        invalidate()
    }

    companion object {
        /** Items shown at once in the portrait single-column layout. */
        const val VisibleItemCount = 4
    }
}
