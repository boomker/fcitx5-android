/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.clipboard

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.clipboard.ClipboardKeywordType
import org.fxboomk.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fxboomk.fcitx5.android.data.theme.ThemePreset
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import splitties.dimensions.dp

class ClipboardExtractPopupTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun mixedKeywordsRenderTogetherCopyAndCancel() {
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        var popup: ClipboardExtractPopup? = null
        try {
            lateinit var anchor: View
            instrumentation.runOnMainSync {
                anchor = View(activity)
                activity.setContentView(FrameLayout(activity).apply {
                    addView(anchor, FrameLayout.LayoutParams(activity.dp(240), activity.dp(64)))
                })
            }
            instrumentation.waitForIdleSync()

            val values = linkedMapOf(
                ClipboardKeywordType.Url to listOf("https://example.com/a"),
                ClipboardKeywordType.Phone to listOf("+86 138-1234-5678"),
                ClipboardKeywordType.Number to listOf("42"),
                ClipboardKeywordType.Email to listOf("foo@example.com"),
                ClipboardKeywordType.Ip to listOf("192.168.1.1")
            )
            var copied: ClipboardEntry? = null
            instrumentation.runOnMainSync {
                val firstPopup = ClipboardExtractPopup(
                    anchor,
                    ClipboardEntry(id = 1, text = "mixed source"),
                    values,
                    ThemePreset.MaterialLight,
                    maskSensitive = false,
                    onPaste = { error("Copy must not paste an extracted value") },
                    onCopy = { copied = it }
                )
                popup = firstPopup
                assertTrue("Popup must attach to the visible anchor", firstPopup.show())

                val textViews = descendants(firstPopup.contentView).filterIsInstance<TextView>().toList()
                listOf(
                    R.string.clipboard_keyword_url to "https://example.com/a",
                    R.string.clipboard_keyword_phone to "+86 138-1234-5678",
                    R.string.clipboard_keyword_number to "42",
                    R.string.clipboard_keyword_email to "foo@example.com",
                    R.string.clipboard_keyword_ip to "192.168.1.1"
                ).forEach { (label, value) ->
                    val heading = textViews.single { it.text.toString() == activity.getString(label) }
                    val row = textViews[textViews.indexOf(heading) + 1]
                    assertEquals(value, row.text.toString())
                    assertTrue("Extracted value should be clickable", row.isClickable)
                }
                assertTrue(textViews.any { it.text.toString() == activity.getString(R.string.copy) })
                assertTrue(textViews.any { it.text.toString() == activity.getString(R.string.cancel) })

                textViews.single { it.text.toString() == activity.getString(R.string.copy) }.performClick()
                assertEquals(
                    listOf(
                        "https://example.com/a",
                        "+86 138-1234-5678",
                        "42",
                        "foo@example.com",
                        "192.168.1.1"
                    ).joinToString("\n"),
                    copied?.text
                )
                assertFalse("Copy should close the popup", firstPopup.isShowing)

                val secondPopup = ClipboardExtractPopup(
                    anchor,
                    ClipboardEntry(id = 1, text = "mixed source"),
                    values,
                    ThemePreset.MaterialLight,
                    maskSensitive = false,
                    onPaste = { error("Cancel must not paste an extracted value") },
                    onCopy = { error("Cancel must not copy extracted values") }
                )
                popup = secondPopup
                assertTrue(secondPopup.show())
                descendants(secondPopup.contentView).filterIsInstance<TextView>()
                    .single { it.text.toString() == activity.getString(R.string.cancel) }
                    .performClick()
                assertFalse("Cancel should close the popup", secondPopup.isShowing)
            }
        } finally {
            instrumentation.runOnMainSync {
                popup?.dismiss()
                activity.finish()
            }
        }
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
        }
    }
}
