/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.ui.main.settings.theme

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.theme.ThemeMonet
import org.fxboomk.fcitx5.android.data.theme.ThemePreset
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.utils.AppLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CustomThemeActivityTest {

    @Test
    fun launchesSavedBackgroundThemeWithoutSnapshotCrash() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val croppedFile = createBitmapFile(context, "cropped")
        val sourceFile = createBitmapFile(context, "source")
        val theme = ThemePreset.TransparentLight.deriveCustomBackground(
            name = "launch-test",
            croppedBackgroundImage = croppedFile.absolutePath,
            originBackgroundImage = sourceFile.absolutePath
        )
        val intent = Intent(context, CustomThemeActivity::class.java).apply {
            putExtra(CustomThemeActivity.ORIGIN_THEME, theme)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val activity = instrumentation.startActivitySync(intent) as CustomThemeActivity
        try {
            assertFalse(activity.isFinishing)
            assertTrue(findText(activity.window.decorView, context.getString(R.string.change_background_image)))
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            croppedFile.delete()
            sourceFile.delete()
        }
    }

    @Test
    fun colorLabelsFollowAppLanguageInBothEditors() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val original = AppLanguage.selectedTag(context)

        fun selectLanguage(tag: String) {
            // AppCompat needs an active settings activity to apply the app locale.
            val host = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            instrumentation.runOnMainSync {
                try {
                    AppLanguage.select(host, tag)
                } finally {
                    host.finish()
                }
            }
            instrumentation.waitForIdleSync()
            assertEquals(tag, AppLanguage.selectedTag(context))
        }

        fun checkLabels(intent: Intent, labels: List<String>) {
            val activity = instrumentation.startActivitySync(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            try {
                instrumentation.runOnMainSync {
                    for (label in labels) {
                        assertTrue("Missing $label in ${activity.localClassName}", findText(activity.window.decorView, label))
                    }
                }
            } finally {
                instrumentation.runOnMainSync { activity.finish() }
                instrumentation.waitForIdleSync()
            }
        }

        try {
            for ((tag, labels) in listOf(
                "zh-CN" to listOf("按键背景", "候选词文字", "激活项前景色"),
                "en" to listOf("Key Background", "Candidate Text", "Generic Active Foreground")
            )) {
                selectLanguage(tag)
                val theme = ThemePreset.MaterialLight.deriveCustomNoBackground("language-test")
                checkLabels(CustomThemeActivity.Contract().createIntent(context, theme), labels)
                if (ThemeMonet.supportsCustomMappingEditor(context)) {
                    checkLabels(MonetThemeEditorActivity.Contract().createIntent(context, ThemeMonet.getLight()), labels)
                }
            }
        } finally {
            selectLanguage(original)
        }
    }

    private fun findText(view: View, text: String): Boolean = when (view) {
        is TextView -> view.text == text
        is ViewGroup -> (0 until view.childCount).any { findText(view.getChildAt(it), text) }
        else -> false
    }

    private fun createBitmapFile(context: Context, name: String): File {
        val file = File.createTempFile("custom_theme_$name", ".png", context.cacheDir)
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            }
        } finally {
            bitmap.recycle()
        }
        return file
    }
}
