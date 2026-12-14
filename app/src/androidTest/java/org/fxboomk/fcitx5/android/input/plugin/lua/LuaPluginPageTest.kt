/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.lua

import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.allViews
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.ActivityTestRule
import com.google.android.material.tabs.TabLayout
import org.fxboomk.fcitx5.android.FcitxApplication
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.ui.main.LuaFormatList
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.ui.main.PluginFragment
import org.fxboomk.fcitx5.android.ui.main.settings.SettingsRoute
import org.fxboomk.fcitx5.android.ui.main.showLuaFormatDialog
import org.fxboomk.fcitx5.android.ui.main.showLuaShortcutDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.ZonedDateTime

class LuaPluginPageTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule val activityRule = ActivityTestRule(MainActivity::class.java)

    @Test
    fun luaTabSwitchesDateAndKeepsTheOtherRows() = checkDateSwitch(drag = false)

    @Test
    fun draggingDateSwitchPersistsAndReloads() = checkDateSwitch(drag = true)

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun shortcutEditorOnlyChangesTheCode() {
        val initial = LuaDateTime(dateOrder = "b0123456789a", timePrefix = true, timeMask = "100000001")
        for (plugin in listOf(LuaPlugin.Date, LuaPlugin.Time, LuaPlugin.Timestamp)) {
            var saved: LuaDateTime? = null
            instrumentation.runOnMainSync {
                activityRule.activity.showLuaShortcutDialog(plugin, initial) { saved = it }
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                val input = WindowInspector.getGlobalWindowViews().flatMap { it.allViews.toList() }
                    .filterIsInstance<EditText>().single { it.isShown && it.hint == it.context.getString(R.string.lua_shortcut) }
                val root = input.rootView
                assertTrue(root.allViews.none { it is RecyclerView || it is CheckBox || it is SwitchCompat })
                val save = root.findViewById<View>(android.R.id.button1)
                input.setText("UPPER")
                save.performClick()
                assertTrue(input.error != null && saved == null)
                input.setText(if (plugin == LuaPlugin.Timestamp) "ts" else "")
                save.performClick()
                val expected = when (plugin) {
                    LuaPlugin.Date -> initial.copy(dateCode = "")
                    LuaPlugin.Time -> initial.copy(timeCode = "")
                    else -> initial.copy(timestampCode = "ts")
                }
                assertEquals(expected, saved)
            }
            instrumentation.waitForIdleSync()
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun timeFormatRequiresASelectionAndKeepsPrefixInDraft() {
        val activity = activityRule.activity
        val initial = LuaDateTime(timeCode = "custom", timeMask = "000001000", timeOrder = "501234678")
        var saved: LuaDateTime? = null
        lateinit var list: RecyclerView
        lateinit var opened: ZonedDateTime
        lateinit var shown: ZonedDateTime
        instrumentation.runOnMainSync {
            opened = ZonedDateTime.now()
            activity.showLuaFormatDialog(LuaPlugin.Time, initial) { saved = it }
            shown = ZonedDateTime.now()
        }
        instrumentation.waitForIdleSync()
        val formats = LuaFormatList(LuaPlugin.Time, initial)
        lateinit var snapshot: ZonedDateTime
        instrumentation.runOnMainSync {
            val prefix = WindowInspector.getGlobalWindowViews().flatMap { it.allViews.toList() }
                .filterIsInstance<SwitchCompat>().single { it.isShown && it.text == activity.getString(R.string.lua_time_prefix) }
            list = prefix.rootView.allViews.filterIsInstance<RecyclerView>().single()
            val first = requireNotNull(list.findViewHolderForAdapterPosition(1)).itemView
            snapshot = (0L..(shown.toEpochSecond() - opened.toEpochSecond())).map { opened.plusSeconds(it) }.single { at ->
                first.allViews.filterIsInstance<TextView>().any { it.text == formats.examples(at)[5] }
            }
        }
        // Rebind after a second boundary. The prefix must use the original dialog time.
        SystemClock.sleep(1100)
        instrumentation.runOnMainSync {
            val prefix = list.allViews.filterIsInstance<SwitchCompat>().single()
            prefix.performClick()
            list.rootView.findViewById<View>(android.R.id.button3).performClick()
        }
        instrumentation.waitForIdleSync()
        instrumentation.runOnMainSync {
            val first = requireNotNull(list.findViewHolderForAdapterPosition(1)).itemView
            formats.prefix = true
            val expected = formats.examples(snapshot)[5]
            assertTrue(first.allViews.filterIsInstance<TextView>().any { it.text == expected })
            val done = list.rootView.findViewById<TextView>(android.R.id.button3)
            val save = list.rootView.findViewById<View>(android.R.id.button1)
            first.performClick()
            done.performClick()
            assertEquals(activity.getString(R.string.done), done.text)
            save.performClick()
            assertEquals(null, saved)
            first.performClick()
            save.performClick()
            assertEquals(initial.copy(timePrefix = true), saved)
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 29)
    fun draggingFormatsKeepsChecksAndOnlySavesOnConfirmation() {
        val initial = LuaDateTime(dateMask = "101000000000", timeMask = "101000000")
        val activity = activityRule.activity
        for (plugin in listOf(LuaPlugin.Date, LuaPlugin.Time)) {
            for (save in listOf(false, true)) {
                var saved: LuaDateTime? = null
                instrumentation.runOnMainSync {
                    activity.showLuaFormatDialog(plugin, initial) { saved = it }
                }
                instrumentation.waitForIdleSync()
                lateinit var list: RecyclerView
                lateinit var first: View
                lateinit var second: View
                fun row(position: Int) = requireNotNull(list.findViewHolderForAdapterPosition(position)).itemView
                var x = 0f
                var y = 0f
                instrumentation.runOnMainSync {
                    val handle = activity.getString(R.string.clipboard_phrase_drag)
                    list = WindowInspector.getGlobalWindowViews().flatMap { it.allViews.toList() }
                        .filterIsInstance<RecyclerView>().single { view ->
                            view.isShown && view.allViews.any { it.contentDescription == handle }
                        }
                    first = row(1)
                    second = row(2)
                    assertTrue(list.allViews.none { it is EditText || it is CheckBox && it.isShown })
                    assertTrue(!first.performClick())
                    val grip = first.allViews.single { it.contentDescription == handle }
                    x = first.left + grip.x + grip.width / 2f
                    y = first.y + first.height / 2f
                }
                val down = SystemClock.uptimeMillis()
                fun touch(action: Int, step: Int) = instrumentation.runOnMainSync {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                        x, y + step * first.height / 8f, 0)
                    try {
                        assertTrue(list.dispatchTouchEvent(event))
                    } finally {
                        event.recycle()
                    }
                }
                touch(MotionEvent.ACTION_DOWN, 0)
                for (step in 1..9) {
                    SystemClock.sleep(20)
                    touch(MotionEvent.ACTION_MOVE, step)
                }
                touch(MotionEvent.ACTION_UP, 9)
                instrumentation.waitForIdleSync()
                instrumentation.runOnMainSync {
                    assertEquals(second, row(1))
                    assertEquals(first, row(2))
                    val edit = list.rootView.findViewById<TextView>(android.R.id.button3)
                    assertEquals(activity.getString(R.string.edit), edit.text)
                    edit.performClick()
                }
                instrumentation.waitForIdleSync()
                instrumentation.runOnMainSync {
                    val edit = list.rootView.findViewById<TextView>(android.R.id.button3)
                    assertEquals(activity.getString(R.string.done), edit.text)
                    assertTrue(list.allViews.none { it.isShown && it.contentDescription == activity.getString(R.string.clipboard_phrase_drag) })
                    fun check(position: Int) = row(position).allViews.filterIsInstance<CheckBox>().single { it.isShown }
                    assertTrue(check(2).isChecked)
                    assertTrue(!check(1).isChecked)
                    row(1).performClick()
                    assertTrue(check(1).isChecked)
                    check(2).performClick()
                    assertTrue(!check(2).isChecked)
                    edit.performClick()
                    assertEquals(null, saved)
                }
                instrumentation.waitForIdleSync()
                instrumentation.runOnMainSync {
                    assertTrue(list.allViews.none { it is CheckBox && it.isShown })
                    assertTrue(row(1).allViews.any { it.isShown && it.contentDescription == activity.getString(R.string.clipboard_phrase_drag) })
                    list.rootView.findViewById<View>(if (save) android.R.id.button1 else android.R.id.button2).performClick()
                }
                instrumentation.waitForIdleSync()
                val expected = if (!save) null else if (plugin == LuaPlugin.Date)
                    initial.copy(dateOrder = "1023456789ab", dateMask = "011000000000")
                else initial.copy(timeOrder = "102345678", timeMask = "011000000")
                assertEquals(expected, saved)
            }
        }
    }

    private fun touchSwitch(toggle: SwitchCompat, drag: Boolean) {
        val thumb = requireNotNull(toggle.thumbDrawable).bounds
        val start = thumb.exactCenterX()
        val toLeft = toggle.isChecked != (toggle.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        val end = if (toLeft) 0f else toggle.width.toFloat()
        val down = SystemClock.uptimeMillis()
        fun touch(action: Int, offset: Long, x: Float) {
            val event = MotionEvent.obtain(down, down + offset, action, x, thumb.exactCenterY(), 0)
            try {
                assertTrue(toggle.dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
        touch(MotionEvent.ACTION_DOWN, 0, start)
        if (drag) {
            touch(MotionEvent.ACTION_MOVE, 30, (start + end) / 2)
            touch(MotionEvent.ACTION_MOVE, 60, end)
        }
        touch(MotionEvent.ACTION_UP, 70, if (drag) end else start)
    }

    private fun checkDateSwitch(drag: Boolean) {
        val context = FcitxApplication.getInstance().directBootAwareContext
        val store = LuaPluginStore.appStore()
        val original = store.enabled()
        val checked = LuaPlugin.Date in original
        context.startActivity(Intent(context, MainActivity::class.java).apply {
            action = Intent.ACTION_RUN
            putExtra(MainActivity.EXTRA_SETTINGS_ROUTE, SettingsRoute.Plugin)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        awaitPage { fragment ->
            val tabs = (fragment.requireView() as ViewGroup).getChildAt(0) as TabLayout
            assertEquals(3, tabs.tabCount)
            val lua = requireNotNull(tabs.getTabAt(2))
            assertEquals(fragment.getString(R.string.lua_plugins), lua.text)
            lua.select()
            true
        }
        try {
            awaitPage { fragment ->
                val toggle = fragment.dateSwitch() ?: return@awaitPage false
                if (toggle.thumbDrawable?.bounds?.isEmpty != false || !FcitxDaemon.isRunning()) return@awaitPage false
                assertEquals(checked, toggle.isChecked)
                touchSwitch(toggle, drag)
                true
            }
            awaitPage { it.dateSwitch()?.isChecked == !checked }
            // The store holds its lock through native readback and rolls back a failed reload.
            val persisted = LuaPluginStore.appStore().enabled()
            assertEquals(original - LuaPlugin.Date, persisted - LuaPlugin.Date)
            assertEquals(!checked, LuaPlugin.Date in persisted)
            assertTrue(FcitxDaemon.isRunning())
        } finally {
            store.setEnabled(LuaPlugin.Date, checked, FcitxDaemon::reloadLuaPlugins)
        }
    }

    private fun PluginFragment.dateSwitch(): SwitchCompat? {
        if (preferenceScreen.preferenceCount < 4) return null
        val holder = listView.findViewHolderForAdapterPosition(0) ?: return null
        return holder.itemView.findViewById(R.id.lua_plugin_switch)
    }

    private fun awaitPage(predicate: (PluginFragment) -> Boolean) {
        fun find(fragments: List<Fragment>): PluginFragment? = fragments.firstNotNullOfOrNull {
            it as? PluginFragment ?: find(it.childFragmentManager.fragments)
        }
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < deadline) {
            var matched = false
            instrumentation.runOnMainSync {
                val fragment = find(activityRule.activity.supportFragmentManager.fragments)
                if (fragment?.isResumed == true && (fragment.preferenceScreen?.preferenceCount ?: 0) > 0) {
                    matched = predicate(fragment)
                }
            }
            if (matched) return
            SystemClock.sleep(25)
        }
        error("Lua plugin page did not update")
    }
}
