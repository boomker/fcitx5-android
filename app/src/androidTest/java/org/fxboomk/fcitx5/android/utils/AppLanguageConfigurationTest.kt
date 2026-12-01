/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.utils

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

class AppLanguageConfigurationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun wrappingKeepsTheSelectedLanguageAndItsLayoutDirection() {
        val capturing = CapturingContext(context)

        AppLanguage.wrap(capturing)

        val expected = localeOverride()
        assertEquals(expected.locales, capturing.configuration.locales)
        assertEquals(expected.layoutDirection, capturing.configuration.layoutDirection)
    }

    @Test
    fun wrappingDoesNotFreezeTheCurrentDisplayConfiguration() {
        val source = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            orientation = Configuration.ORIENTATION_LANDSCAPE
            screenWidthDp = 800
            screenHeightDp = 400
            smallestScreenWidthDp = 400
            densityDpi = 320
            fontScale = 1.3f
        })
        val capturing = CapturingContext(source)

        AppLanguage.wrap(capturing)

        val actual = capturing.configuration
        assertEquals(Configuration.ORIENTATION_UNDEFINED, actual.orientation)
        assertEquals(Configuration.SCREEN_WIDTH_DP_UNDEFINED, actual.screenWidthDp)
        assertEquals(Configuration.SCREEN_HEIGHT_DP_UNDEFINED, actual.screenHeightDp)
        assertEquals(Configuration.SMALLEST_SCREEN_WIDTH_DP_UNDEFINED, actual.smallestScreenWidthDp)
        assertEquals(Configuration.DENSITY_DPI_UNDEFINED, actual.densityDpi)
        assertEquals(0f, actual.fontScale, 0f)
        // Equality also checks window bounds/rotation, UI mode and other non-locale fields.
        assertEquals(
            "Only language and its layout direction may be overridden",
            localeOverride(),
            actual
        )
    }

    private fun localeOverride(): Configuration {
        val selected = AppLanguage.selectedTag(context)
        return Configuration().apply {
            setLocales(
                if (selected.isEmpty()) Resources.getSystem().configuration.locales
                else LocaleList.forLanguageTags(selected)
            )
        }
    }

    private class CapturingContext(base: Context) : ContextWrapper(base) {
        lateinit var configuration: Configuration
            private set

        override fun createConfigurationContext(overrideConfiguration: Configuration): Context {
            configuration = Configuration(overrideConfiguration)
            return baseContext
        }
    }
}
