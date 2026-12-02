/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fxboomk.fcitx5.android.input.clipboard

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.ViewCompat
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.clipboard.ClipboardKeywordType
import org.fxboomk.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fxboomk.fcitx5.android.data.theme.Theme
import kotlin.math.roundToInt

internal class ClipboardExtractPopup(
    private val anchor: View,
    private val entry: ClipboardEntry,
    private val extractedKeywords: Map<ClipboardKeywordType, List<String>>,
    private val theme: Theme,
    private val maskSensitive: Boolean,
    private val onPaste: (ClipboardEntry) -> Unit,
    private val onCopy: (ClipboardEntry) -> Unit,
    onDismiss: () -> Unit = {}
) {
    private val context = anchor.context
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt().coerceAtLeast(1)

    private val sections = listOf(
        ClipboardKeywordType.Url,
        ClipboardKeywordType.Phone,
        ClipboardKeywordType.Number,
        ClipboardKeywordType.Email,
        ClipboardKeywordType.Ip
    ).mapNotNull { type -> extractedKeywords[type]?.let { type to it } }

    private val copiedEntry = entry.copy(
        text = sections.flatMap { it.second }.joinToString("\n")
    )

    private val scrollView = ScrollView(context).apply {
        isFillViewport = true
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            sections.forEachIndexed { index, (type, values) ->
                val heading = when (type) {
                    ClipboardKeywordType.Url -> R.string.clipboard_keyword_url
                    ClipboardKeywordType.Phone -> R.string.clipboard_keyword_phone
                    ClipboardKeywordType.Number -> R.string.clipboard_keyword_number
                    ClipboardKeywordType.Email -> R.string.clipboard_keyword_email
                    ClipboardKeywordType.Ip -> R.string.clipboard_keyword_ip
                }
                addView(TextView(context).apply {
                    setText(heading)
                    setTypeface(typeface, Typeface.BOLD)
                    textSize = 16f
                    setTextColor(theme.popupTextColor)
                    setPadding(dp(8), if (index == 0) 0 else dp(8), dp(8), 0)
                    ViewCompat.setAccessibilityHeading(this, true)
                })
                values.forEach { value ->
                    addView(TextView(context).apply {
                        text = if (entry.sensitive && maskSensitive) {
                            ClipboardEntry.BULLET.repeat(minOf(42, value.length))
                        } else {
                            value
                        }
                        textSize = 16f
                        gravity = Gravity.CENTER_VERTICAL
                        minHeight = dp(48)
                        setTextColor(theme.popupTextColor)
                        background = AppCompatResources.getDrawable(context, android.R.drawable.list_selector_background)
                        setPadding(dp(8), dp(4), dp(8), dp(4))
                        setOnClickListener {
                            dismiss()
                            onPaste(entry.copy(text = value))
                        }
                    })
                }
            }
        })
    }

    internal val contentView = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(8))
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(theme.popupBackgroundColor)
        }
        elevation = dp(8).toFloat()

        addView(TextView(context).apply {
            text = context.getString(R.string.clipboard_extract)
            setTypeface(typeface, Typeface.BOLD)
            textSize = 18f
            setTextColor(theme.genericActiveForegroundColor)
            setPadding(dp(8), 0, dp(8), dp(8))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        addView(scrollView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ))

        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(actionButton(R.string.copy) {
                dismiss()
                onCopy(copiedEntry)
            }, LinearLayout.LayoutParams(0, dp(48), 1f))
            addView(actionButton(R.string.cancel, ::dismiss), LinearLayout.LayoutParams(0, dp(48), 1f))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private val window = PopupWindow(
        contentView,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        false
    ).apply {
        isTouchable = true
        isOutsideTouchable = true
        isClippingEnabled = true
        animationStyle = 0
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setOnDismissListener(onDismiss)
    }

    val isShowing: Boolean get() = window.isShowing

    @SuppressLint("RtlHardcoded")
    fun show(): Boolean {
        if (!anchor.isAttachedToWindow || anchor.windowToken == null) return false
        val frame = Rect().also(anchor::getWindowVisibleDisplayFrame)
        if (frame.isEmpty) return false

        val margin = dp(8)
        val width = (frame.width() - 2 * margin).coerceAtLeast(1)
        val minY = frame.top + margin
        val maxY = frame.bottom - margin
        val availableHeight = (maxY - minY).coerceAtLeast(1)
        val heightLimit = maxOf(availableHeight * 2 / 3, dp(144)).coerceAtMost(availableHeight)
        contentView.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightLimit, View.MeasureSpec.AT_MOST)
        )
        window.width = width
        window.height = contentView.measuredHeight

        val (anchorX, anchorY) = IntArray(2).also(anchor::getLocationOnScreen)
        val anchorBottom = anchorY + anchor.height
        val lastTop = (maxY - window.height).coerceAtLeast(minY)
        val above = anchorY - margin - window.height
        val below = anchorBottom + margin
        val top = when {
            above in minY..lastTop -> above
            below in minY..lastTop -> below
            else -> above.coerceIn(minY, lastTop)
        }
        window.showAsDropDown(anchor, frame.left + margin - anchorX, top - anchorBottom, Gravity.TOP or Gravity.LEFT)
        return window.isShowing
    }

    fun dismiss() {
        window.dismiss()
    }

    private fun actionButton(label: Int, onClick: () -> Unit) = TextView(context).apply {
        text = context.getString(label)
        textSize = 16f
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setTextColor(theme.genericActiveForegroundColor)
        background = AppCompatResources.getDrawable(context, android.R.drawable.list_selector_background)
        setOnClickListener { onClick() }
    }
}
