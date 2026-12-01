/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.keyboard

import android.content.res.Configuration
import android.graphics.Typeface
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.theme.ThemePreset
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class ImageTextKeyLayoutTest {
    @Test
    fun commaAndEmojiStayVisibleAndSeparateWhenRowsShrinkAndGrow() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            for (orientation in listOf(Configuration.ORIENTATION_PORTRAIT, Configuration.ORIENTATION_LANDSCAPE)) {
                val context = instrumentation.targetContext.let {
                    it.createConfigurationContext(Configuration(it.resources.configuration).apply {
                        this.orientation = orientation
                    })
                }
                fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
                for (font in listOf(Typeface.SANS_SERIF, Typeface.SERIF, Typeface.MONOSPACE)) {
                    val key = ImageTextKeyView(context, ThemePreset.MaterialLight,
                        KeyDef.Appearance.ImageText(displayText = ",", textSize = 23f,
                            src = R.drawable.ic_baseline_tag_faces_24))
                    key.mainText.typeface = font
                    for (height in listOf(64, 32, 24, 48, 64)) {
                        repeat(2) {
                            key.measure(
                                View.MeasureSpec.makeMeasureSpec(dp(48), View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(dp(height), View.MeasureSpec.EXACTLY),
                            )
                            key.layout(0, 0, dp(48), dp(height))
                        }
                        val ink = key.mainText.renderedGlyphBounds().apply {
                            offset(key.mainText.left.toFloat(), key.mainText.top.toFloat())
                        }
                        val appearance = key.getChildAt(0)
                        val message = "orientation=$orientation height=$height font=$font ink=$ink"
                        assertTrue("Comma must remain visible: $message", ink.width() > 0 && ink.height() > 0)
                        assertTrue("Emoji must remain visible: $message", key.img.width > 0 && key.img.height > 0)
                        assertTrue("Emoji overlaps comma: $message", key.img.bottom <= ink.top)
                        assertTrue("Emoji escapes key: $message", key.img.top >= key.vMargin)
                        assertTrue("Comma escapes key: $message", ink.bottom <= appearance.height - key.vMargin + 1)
                    }
                }
            }
        }
    }
}
