/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.clipboard

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import org.fxboomk.fcitx5.android.data.theme.Theme
import org.fxboomk.fcitx5.android.input.keyboard.CustomGestureView
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.textView
import splitties.views.dsl.core.wrapContent
import splitties.views.gravityCenter
import splitties.views.setPaddingDp

class TokenizedClipboardTokenUi(
    override val ctx: Context,
    private val theme: Theme
) : Ui {
    private val tokenBackground = GradientDrawable().apply {
        cornerRadius = ctx.dp(12).toFloat()
    }

    val textView = textView {
        gravity = gravityCenter
        minLines = 1
        maxLines = 1
        textSize = 16f
        includeFontPadding = false
        setPaddingDp(12, 8, 12, 8)
    }

    override val root = CustomGestureView(ctx).apply {
        isClickable = true
        minimumHeight = ctx.dp(40)
        minimumWidth = ctx.dp(40)
        background = tokenBackground
        foreground = RippleDrawable(
            ColorStateList.valueOf(theme.keyPressHighlightColor),
            null,
            GradientDrawable().apply {
                cornerRadius = ctx.dp(12).toFloat()
                setColor(Color.WHITE)
            }
        )
        add(textView, lParams(wrapContent, wrapContent, gravityCenter))
    }

    fun setText(text: String) {
        textView.text = text
    }

    fun setSelected(selected: Boolean) {
        root.isSelected = selected
        textView.setTextColor(if (selected) theme.accentKeyTextColor else theme.keyTextColor)
        tokenBackground.setColor(if (selected) theme.accentKeyBackgroundColor else theme.keyBackgroundColor)
    }
}
