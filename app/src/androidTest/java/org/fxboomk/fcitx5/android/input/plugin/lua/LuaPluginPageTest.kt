/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.plugin.lua

import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.SwitchCompat
import androidx.fragment.app.Fragment
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.ActivityTestRule
import com.google.android.material.tabs.TabLayout
import java.io.File
import org.fxboomk.fcitx5.android.FcitxApplication
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.daemon.FcitxDaemon
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.ui.main.PluginFragment
import org.fxboomk.fcitx5.android.ui.main.settings.SettingsRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class LuaPluginPageTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @get:Rule val activityRule = ActivityTestRule(MainActivity::class.java)

    @Test
    fun luaTabSwitchesDateAndKeepsTheOtherRows() = checkDateSwitch(drag = false)

    @Test
    fun draggingDateSwitchPersistsAndReloads() = checkDateSwitch(drag = true)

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
        val config = File(context.getExternalFilesDir(null) ?: context.filesDir, "config")
        val store = LuaPluginStore(config)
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
            val persisted = LuaPluginStore(config).enabled()
            assertEquals(original - LuaPlugin.Date, persisted - LuaPlugin.Date)
            assertEquals(!checked, LuaPlugin.Date in persisted)
            assertTrue(FcitxDaemon.isRunning())
        } finally {
            store.setEnabled(LuaPlugin.Date, checked, FcitxDaemon::reloadLuaPlugins)
        }
    }

    private fun PluginFragment.dateSwitch(): SwitchCompat? {
        if (preferenceScreen.preferenceCount != 3) return null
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
