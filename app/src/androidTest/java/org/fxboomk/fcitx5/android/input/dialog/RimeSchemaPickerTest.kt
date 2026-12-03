/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.dialog

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.Action
import org.fxboomk.fcitx5.android.core.InputMethodEntry
import org.fxboomk.fcitx5.android.input.keyboard.LangSwitchLongPressBehavior
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.roundToInt

class RimeSchemaPickerTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_FcitxAppTheme)
    private val rime = engine("rime", "中州韵", "rime")
    private val enabled = arrayOf(engine("keyboard-us", "English", "androidkeyboard"), rime, engine("pinyin", "拼音", "pinyin"))
    private val schemas = arrayOf(schema(10, "朙月拼音"), schema(20, "小鹤双拼"))

    @Test
    fun schemasRenderAsIndentedRadioRows() = instrumentation.runOnMainSync {
        val entries = InputMethodData.internalEntries(enabled, schemas, LangSwitchLongPressBehavior.BuiltInAndRime)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
            setBackgroundColor(Color.WHITE)
        }
        var clicked: InputMethodData? = null
        val activeSchemaIndex = entries.indexOfFirst { it.rimeSchemaActionId == 20 }
        val adapter = InputMethodListAdapter(entries, 0, activeSchemaIndex) { clicked = it }
        val holders = entries.indices.map { index ->
            adapter.onCreateViewHolder(container, 0).also {
                adapter.onBindViewHolder(it, index)
                container.addView(it.itemView)
            }
        }
        container.measure(View.MeasureSpec.makeMeasureSpec(dp(320), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        container.layout(0, 0, container.measuredWidth, container.measuredHeight)
        val parent = holders[1].ui
        val firstChild = holders[2].ui
        val lastChild = holders[3].ui
        assertTrue(parent.title.typeface.isBold)
        assertEquals(View.GONE, parent.schemaRadio.visibility)
        assertFalse(parent.schemaRadio.isChecked)
        assertFalse(parent.root.isClickable)
        assertFalse(parent.root.performClick())
        assertEquals(null, clicked)
        assertEquals(View.VISIBLE, firstChild.schemaRadio.visibility)
        assertEquals(View.VISIBLE, lastChild.schemaRadio.visibility)
        // Only the schema currently in use shows a selected radio button.
        assertFalse(firstChild.schemaRadio.isChecked)
        assertTrue(lastChild.schemaRadio.isChecked)
        assertEquals(1, holders.count { it.ui.schemaRadio.isChecked })
        assertTrue(lastChild.root.isActivated)
        assertEquals(View.GONE, firstChild.subtitle.visibility)
        // The whole schema row is indented, not just its title.
        assertEquals(dp(12), firstChild.root.paddingStart - parent.root.paddingStart)
        assertTrue(firstChild.root.top >= parent.root.bottom)
        lastChild.root.performClick()
        assertEquals(20, clicked?.rimeSchemaActionId)

        val bitmap = Bitmap.createBitmap(container.width, container.height, Bitmap.Config.ARGB_8888)
        container.draw(Canvas(bitmap))
        File(instrumentation.targetContext.cacheDir, "rime-schema-radio.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    @Test
    fun defaultModeShowsEnabledRimeSchemasAsAGroup() = instrumentation.runOnMainSync {
        val entries = InputMethodData.internalEntries(
            enabled,
            schemas,
            LangSwitchLongPressBehavior.Default,
            hasEnabledRimeSchemas = true
        )
        val parent = FrameLayout(context)
        var clicked: InputMethodData? = null
        val activeSchemaIndex = entries.indexOfFirst { it.rimeSchemaActionId == 20 }
        val adapter = InputMethodListAdapter(entries, 0, activeSchemaIndex) { clicked = it }
        val holders = entries.indices.map { index ->
            adapter.onCreateViewHolder(parent, 0).also { adapter.onBindViewHolder(it, index) }
        }

        val heading = holders[entries.indexOfFirst { it.uniqueName == "rime-schemas" }].ui
        assertTrue(heading.title.typeface.isBold)
        assertEquals(View.GONE, heading.schemaRadio.visibility)
        assertFalse(heading.root.isClickable)
        val firstSchema = holders.single { it.ui.title.text == "朙月拼音" }.ui
        assertEquals(View.VISIBLE, firstSchema.schemaRadio.visibility)
        assertTrue(firstSchema.root.paddingStart > heading.root.paddingStart)
        assertTrue(firstSchema.root.performClick())
        assertEquals(10, clicked?.rimeSchemaActionId)
    }

    @Test
    fun recyclingResetsHeadersIndentationAndClickTargets() = instrumentation.runOnMainSync {
        val schemaRows = InputMethodData.internalEntries(enabled, schemas, LangSwitchLongPressBehavior.RimeOnly)
        val rows = schemaRows + InputMethodData("keyboard-us", "English", false)
        val parent = FrameLayout(context)
        var clicked: InputMethodData? = null
        val adapter = InputMethodListAdapter(rows, rows.lastIndex) { clicked = it }
        val holder = adapter.onCreateViewHolder(parent, 0)
        val normalPaddingStart = holder.ui.root.paddingStart

        adapter.onBindViewHolder(holder, 0)
        assertTrue(holder.ui.title.typeface.isBold)
        assertEquals(View.GONE, holder.ui.schemaRadio.visibility)
        assertFalse(holder.ui.root.isClickable)
        assertFalse(holder.ui.root.performClick())
        assertEquals(null, clicked)

        adapter.onBindViewHolder(holder, 1)
        assertFalse(holder.ui.title.typeface.isBold)
        assertEquals(View.VISIBLE, holder.ui.schemaRadio.visibility)
        assertTrue(holder.ui.root.paddingStart > normalPaddingStart)
        assertTrue(holder.ui.root.performClick())
        assertEquals(10, clicked?.rimeSchemaActionId)

        adapter.onBindViewHolder(holder, rows.lastIndex)
        assertEquals(View.VISIBLE, holder.ui.schemaRadio.visibility)
        assertTrue(holder.ui.schemaRadio.isChecked)
        assertEquals(View.GONE, holder.ui.subtitle.visibility)
        assertEquals(normalPaddingStart, holder.ui.root.paddingStart)
        assertFalse(holder.ui.title.typeface.isBold)
        assertTrue(holder.ui.root.performClick())
        assertEquals("keyboard-us", clicked?.uniqueName)

        adapter.onBindViewHolder(holder, 0)
        assertEquals(View.GONE, holder.ui.schemaRadio.visibility)
        assertFalse(holder.ui.schemaRadio.isChecked)
        assertFalse(holder.ui.root.isActivated)
        assertFalse(holder.ui.root.isClickable)
    }

    @Test
    fun shuangpinGroupUsesCompactHeaderAndSingleChoiceRows() = instrumentation.runOnMainSync {
        val custom = engine("shuangpin-my-layout", "我的方案", "pinyin")
        val engines = arrayOf(enabled[0], engine("shuangpin-xiaohe", "小鹤双拼", "pinyin"), rime, custom, enabled[2])
        val entries = InputMethodData.internalEntries(engines, schemas, LangSwitchLongPressBehavior.BuiltInAndRime) +
            InputMethodData("other-ime", "其他输入法", true, secondaryName = "其他应用", imeId = "other-ime")
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
            setBackgroundColor(Color.WHITE)
        }
        var clicked: InputMethodData? = null
        val selectedIndex = entries.indexOfFirst { it.uniqueName == custom.uniqueName }
        val adapter = InputMethodListAdapter(entries, selectedIndex) { clicked = it }
        val holders = entries.indices.map { index ->
            adapter.onCreateViewHolder(container, 0).also {
                adapter.onBindViewHolder(it, index)
                container.addView(it.itemView)
            }
        }
        container.measure(View.MeasureSpec.makeMeasureSpec(dp(360), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        container.layout(0, 0, container.measuredWidth, container.measuredHeight)
        val header = holders[1].ui
        val firstScheme = holders[2].ui
        assertEquals(context.getString(R.string.text_keyboard_layout_manage_shuangpin), header.title.text)
        assertEquals(dp(32), header.root.height)
        assertEquals(dp(48), firstScheme.root.height)
        assertEquals(dp(12), firstScheme.root.paddingStart - header.root.paddingStart)
        assertEquals(header.root.bottom, firstScheme.root.top)
        assertFalse(header.root.isClickable)
        assertEquals(1, holders.count { it.ui.schemaRadio.isChecked })
        holders.forEachIndexed { index, holder ->
            assertEquals(if (entries[index].isGroupHeader) View.GONE else View.VISIBLE, holder.ui.schemaRadio.visibility)
        }
        val selected = holders[selectedIndex].ui
        val accessibilityInfo = AccessibilityNodeInfoCompat.wrap(selected.root.createAccessibilityNodeInfo())
        assertTrue(accessibilityInfo.isCheckable)
        assertEquals(AccessibilityNodeInfoCompat.CHECKED_STATE_TRUE, accessibilityInfo.getChecked())
        val uncheckedInfo = AccessibilityNodeInfoCompat.wrap(firstScheme.root.createAccessibilityNodeInfo())
        assertEquals(AccessibilityNodeInfoCompat.CHECKED_STATE_FALSE, uncheckedInfo.getChecked())
        assertTrue(selected.root.performClick())
        assertEquals(custom.uniqueName, clicked?.uniqueName)
        assertEquals(View.VISIBLE, holders.last().ui.subtitle.visibility)

        val bitmap = Bitmap.createBitmap(container.width, container.height, Bitmap.Config.ARGB_8888)
        container.draw(Canvas(bitmap))
        File(instrumentation.targetContext.cacheDir, "language-picker-grouped.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    @Test
    fun rimeEngineWithoutSchemaExpansionHidesRadioButRemainsSelectable() = instrumentation.runOnMainSync {
        listOf(LangSwitchLongPressBehavior.BuiltInOnly).forEach { behavior ->
            val entries = InputMethodData.internalEntries(
                enabled,
                schemas,
                behavior,
                hasEnabledRimeSchemas = true
            )
            val parent = FrameLayout(context)
            var clicked: InputMethodData? = null
            val selectedIndex = entries.indexOfFirst { it.uniqueName == "rime" }
            val adapter = InputMethodListAdapter(entries, selectedIndex) { clicked = it }
            val holders = entries.indices.map { index ->
                adapter.onCreateViewHolder(parent, 0).also { adapter.onBindViewHolder(it, index) }
            }
            val rimeHolder = holders[selectedIndex].ui
            assertEquals(View.GONE, rimeHolder.schemaRadio.visibility)
            assertTrue(rimeHolder.title.typeface.isBold)
            assertTrue(rimeHolder.schemaRadio.isChecked)
            assertTrue(rimeHolder.root.isActivated)
            assertTrue(rimeHolder.root.isClickable)
            assertTrue(rimeHolder.root.performClick())
            assertEquals("rime", clicked?.uniqueName)
            assertTrue(holders.filterIndexed { index, _ -> index != selectedIndex }
                .all { it.ui.schemaRadio.visibility == View.VISIBLE })
        }
    }

    @Test
    fun rimeHeadingNeverBecomesASelectableEngine() = instrumentation.runOnMainSync {
        val entries = InputMethodData.internalEntries(enabled, schemas, LangSwitchLongPressBehavior.BuiltInAndRime)
        val parent = FrameLayout(context)
        var clicked = false
        // Even a stale enabled-engine index cannot activate the Rime group heading.
        val adapter = InputMethodListAdapter(entries, 1) { clicked = true }
        val holders = entries.indices.map { index ->
            adapter.onCreateViewHolder(parent, 0).also { adapter.onBindViewHolder(it, index) }
        }
        val heading = holders[1].ui
        assertEquals(View.GONE, heading.schemaRadio.visibility)
        assertFalse(heading.root.isActivated)
        assertFalse(heading.root.isClickable)
        assertFalse(heading.root.performClick())
        assertFalse(clicked)
        assertEquals(0, holders.count { it.ui.schemaRadio.isChecked })
    }

    @Test
    fun selectedRadioStaysVisibleInLightAndDarkThemes() = instrumentation.runOnMainSync {
        for (nightMode in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
            val configuration = Configuration(context.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightMode
            }
            val themedContext = ContextThemeWrapper(context.createConfigurationContext(configuration), R.style.Theme_FcitxAppTheme)
            val parent = FrameLayout(themedContext)
            val adapter = InputMethodListAdapter(listOf(InputMethodData("pinyin", "拼音", false)), 0) {}
            val holder = adapter.onCreateViewHolder(parent, 0)
            adapter.onBindViewHolder(holder, 0)
            val row = holder.ui.root
            row.measure(View.MeasureSpec.makeMeasureSpec(dp(320), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            row.layout(0, 0, row.measuredWidth, row.measuredHeight)
            val radio = holder.ui.schemaRadio
            val bitmap = Bitmap.createBitmap(radio.width, radio.height, Bitmap.Config.ARGB_8888)
            radio.draw(Canvas(bitmap))
            assertEquals(holder.ui.title.currentTextColor, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
            bitmap.recycle()
        }
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
    private fun engine(id: String, name: String, addon: String) =
        InputMethodEntry(id, name, "", "", "", "zh", addon, false)
    private fun schema(id: Int, label: String) = Action(id, false, false, false, "", "", label, "", null)
}
