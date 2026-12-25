/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.clipboard

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.clipboard.ClipboardCategory
import org.fxboomk.fcitx5.android.data.clipboard.ClipboardSearchCategory
import org.fxboomk.fcitx5.android.data.theme.ThemePreset
import org.fxboomk.fcitx5.android.input.bar.ui.TitleUi
import splitties.dimensions.dp
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardCategoryButtonsTest {

    @Test
    fun clipboardCategorySelectionKeepsBackgroundInstancesAndUpdatesState() {
        instrumentation.runOnMainSync {
            val ui = ClipboardUi(targetContext, theme)
            val buttons = categoryButtons<ClipboardCategory>(ui)
            val backgrounds = buttons.mapValues { it.value.background }

            assertInitiallyUnselected(buttons.values)
            assertFalse(buttons.containsKey(ClipboardCategory.Favorites))
            assertEquals(
                listOf(
                    ClipboardCategory.All,
                    ClipboardCategory.Local,
                    ClipboardCategory.Media,
                    ClipboardCategory.Keywords,
                    ClipboardCategory.Remote
                ),
                buttons.keys.toList()
            )

            ui.setSelectedCategory(ClipboardCategory.Favorites)
            assertTrue(buttons.values.none { it.isSelected })
            assertEquals(View.GONE, ui.categoryBar.visibility)
            ui.setSelectedCategory(ClipboardCategory.Local)
            ui.setSelectedCategory(ClipboardCategory.Local)
            assertSelection(buttons, ClipboardCategory.Local)

            buttons.forEach { (category, button) ->
                assertSame("background changed for $category", backgrounds.getValue(category), button.background)
            }
        }
    }

    @Test
    fun sectionSwitcherDefaultsToClipboardAndKeepsFavoritesActionsAccessible() {
        instrumentation.runOnMainSync {
            val ui = ClipboardUi(targetContext, theme)
            val buttons = sectionButtons(ui)
            val backgrounds = buttons.mapValues { it.value.background }
            assertSelection(buttons, false)
            val clicked = mutableListOf<Boolean>()
            ui.setOnSectionSelectedListener { phrases ->
                clicked += phrases
                ui.setSelectedCategory(
                    if (phrases) ClipboardCategory.Favorites else ClipboardCategory.Local
                )
            }

            buttons.getValue(true).performClick()
            assertSelection(buttons, true)
            assertEquals(View.GONE, ui.categoryBar.visibility)
            ui.switchUiByState(ClipboardStateMachine.State.AddMore)
            assertEquals(1, ui.viewAnimator.displayedChild)
            assertEquals(View.VISIBLE, ui.settingsButton.visibility)
            assertEquals(View.VISIBLE, ui.searchButton.visibility)

            buttons.getValue(false).performClick()
            assertSelection(buttons, false)
            assertEquals(View.VISIBLE, ui.categoryBar.visibility)
            assertEquals(listOf(true, false), clicked)
            buttons.forEach { (section, button) ->
                assertSame(backgrounds.getValue(section), button.background)
            }
        }
    }

    @Test
    fun sectionSwitcherFitsTheTitleBarAt320DpAcrossLocales() {
        instrumentation.runOnMainSync {
            for (language in listOf("en", "de", "es", "ja", "ko", "ru", "zh-CN", "zh-TW")) {
                val config = android.content.res.Configuration(targetContext.resources.configuration)
                config.setLocale(Locale.forLanguageTag(language))
                val context = targetContext.createConfigurationContext(config)
                val ui = ClipboardUi(context, theme)
                val title = TitleUi(context, theme)
                title.addLeadingExtension(ui.sectionSwitcher)
                title.addExtension(ui.extension, showTitle = true)
                val width = context.dp(320)
                val height = context.dp(40)
                title.root.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
                )
                title.root.layout(0, 0, width, height)
                assertTrue("Sections overlap toolbar actions in $language",
                    ui.sectionSwitcher.right <= ui.extension.left)
                assertTrue("Section capsule is too tall in $language",
                    ui.sectionSwitcher.getChildAt(0).height <= context.dp(30))
                val buttons = sectionButtons(ui)
                assertEquals("Section gap in $language", context.dp(4),
                    buttons.getValue(true).left - buttons.getValue(false).right)
                assertTrue("Search must precede delete in $language",
                    ui.searchButton.right <= ui.deleteAllButton.left)
                assertTrue("Delete must precede settings in $language",
                    ui.deleteAllButton.right <= ui.settingsButton.left)
                assertEquals(context.getText(R.string.clipboard_phrases),
                    buttons.getValue(true).contentDescription)
            }
        }
    }

    @Test
    fun searchCategorySelectionKeepsBackgroundInstancesAndPreservesClickCallbacks() {
        instrumentation.runOnMainSync {
            val ui = ClipboardSearchUi(targetContext, theme)
            val buttons = categoryButtons<ClipboardSearchCategory>(ui)
            val backgrounds = buttons.mapValues { it.value.background }
            val selected = mutableListOf<ClipboardSearchCategory>()

            assertInitiallyUnselected(buttons.values)
            ui.setOnCategorySelectedListener(selected::add)
            ui.setSelectedCategory(ClipboardSearchCategory.Local)

            buttons.getValue(ClipboardSearchCategory.Local).performClick()
            buttons.getValue(ClipboardSearchCategory.Local).performClick()

            assertEquals(
                listOf(ClipboardSearchCategory.Local, ClipboardSearchCategory.Local),
                selected
            )
            assertSelection(buttons, ClipboardSearchCategory.Local)
            buttons.forEach { (category, button) ->
                assertSame("background changed for $category", backgrounds.getValue(category), button.background)
            }
        }
    }

    @Test
    fun remoteCategoriesFollowPluginAvailabilityWithoutAffectingOtherCategories() {
        instrumentation.runOnMainSync {
            val clipboardUi = ClipboardUi(targetContext, theme)
            val clipboardButtons = categoryButtons<ClipboardCategory>(clipboardUi)
            val searchUi = ClipboardSearchUi(targetContext, theme)
            val searchButtons = categoryButtons<ClipboardSearchCategory>(searchUi)

            for (available in listOf(false, true, false)) {
                clipboardUi.setRemoteCategoryVisible(available)
                searchUi.setRemoteCategoryVisible(available)
                assertEquals(if (available) View.VISIBLE else View.GONE,
                    clipboardButtons.getValue(ClipboardCategory.Remote).visibility)
                assertEquals(if (available) View.VISIBLE else View.GONE,
                    searchButtons.getValue(ClipboardSearchCategory.Remote).visibility)
                assertTrue(clipboardButtons.filterKeys { it != ClipboardCategory.Remote }
                    .values.all { it.visibility == View.VISIBLE })
                assertTrue(searchButtons.filterKeys { it != ClipboardSearchCategory.Remote }
                    .values.all { it.visibility == View.VISIBLE })
            }
        }
    }

    @Test
    fun disabledHistoryKeepsEnablePromptWhenRecordsExistAndEnablesDirectly() {
        instrumentation.runOnMainSync {
            val ui = ClipboardUi(targetContext, theme)
            val machine = ClipboardStateMachine.new(
                ClipboardStateMachine.State.EnableListening, empty = false, listening = false,
                block = ui::switchUiByState
            )
            ui.switchUiByState(machine.currentState)
            machine.push(ClipboardStateMachine.TransitionEvent.ClipboardDbUpdated,
                ClipboardStateMachine.BooleanKey.ClipboardDbEmpty to false)
            assertEquals(2, ui.viewAnimator.displayedChild)
            ui.enableUi.enableButton.setOnClickListener {
                machine.push(ClipboardStateMachine.TransitionEvent.ClipboardListeningUpdated,
                    ClipboardStateMachine.BooleanKey.ClipboardListeningEnabled to true)
            }
            ui.enableUi.enableButton.performClick()
            assertEquals(ClipboardStateMachine.State.Normal, machine.currentState)
            assertEquals(0, ui.viewAnimator.displayedChild)
        }
    }

    @Test
    fun searchSurfaceColorsBecomeFrostedOnlyForImageThemes() {
        val translucentThemeColor = 0x80ff0000.toInt()
        assertEquals(
            translucentThemeColor,
            clipboardSearchSurfaceColor(theme, translucentThemeColor)
        )

        val imageTheme = theme.copy(backgroundAssetPath = "unused-test-background.png")
        val frostedColor = clipboardSearchSurfaceColor(imageTheme, translucentThemeColor)
        assertTrue(Color.alpha(frostedColor) >= 230)
        assertTrue(Color.red(frostedColor) > Color.blue(frostedColor))
    }

    private fun assertInitiallyUnselected(buttons: Collection<TextView>) {
        buttons.forEach { button ->
            assertFalse(button.isSelected)
            assertEquals(theme.keyBackgroundColor, fillColor(button))
            assertEquals(theme.keyTextColor, button.currentTextColor)
        }
    }

    private fun <T> assertSelection(buttons: Map<T, TextView>, selectedCategory: T) {
        buttons.forEach { (category, button) ->
            val selected = category == selectedCategory
            assertEquals(selected, button.isSelected)
            assertEquals(
                if (selected) theme.accentKeyBackgroundColor else theme.keyBackgroundColor,
                fillColor(button)
            )
            assertEquals(
                if (selected) theme.accentKeyTextColor else theme.keyTextColor,
                button.currentTextColor
            )
            if (selected) assertTrue(button.isSelected)
        }
    }

    private fun fillColor(button: TextView): Int {
        val ripple = button.background as RippleDrawable
        val fill = ripple.getDrawable(0) as GradientDrawable
        return fill.color?.defaultColor ?: error("Category fill color is missing")
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> categoryButtons(ui: Any): Map<T, TextView> =
        ui.javaClass.getDeclaredField("categoryButtons").run {
            isAccessible = true
            get(ui) as Map<T, TextView>
        }

    @Suppress("UNCHECKED_CAST")
    private fun sectionButtons(ui: ClipboardUi): Map<Boolean, TextView> =
        ClipboardUi::class.java.getDeclaredField("sectionButtons").run {
            isAccessible = true
            get(ui) as Map<Boolean, TextView>
        }

    companion object {
        private val instrumentation = InstrumentationRegistry.getInstrumentation()
        private val targetContext = instrumentation.targetContext
        private val theme = ThemePreset.MaterialLight
    }
}
