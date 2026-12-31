/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.status

import android.content.Intent
import android.content.SharedPreferences
import android.graphics.drawable.ShapeDrawable
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.view.allViews
import androidx.core.view.children
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.Action
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.data.theme.ThemeManager
import org.fxboomk.fcitx5.android.input.FcitxInputMethodService
import org.fxboomk.fcitx5.android.input.bar.ui.ToolButton
import org.fxboomk.fcitx5.android.input.keyboard.GlassKeyDrawable
import org.fxboomk.fcitx5.android.input.keyboard.KeyView
import org.fxboomk.fcitx5.android.input.keyboard.KeyDef
import org.fxboomk.fcitx5.android.input.keyboard.KeyboardWindow
import org.fxboomk.fcitx5.android.input.keyboard.TextKeyView
import org.fxboomk.fcitx5.android.input.status.StatusAreaEntry.Android.Type
import org.fxboomk.fcitx5.android.input.status.StatusAreaWindow.Page
import org.fxboomk.fcitx5.android.input.wm.InputWindowManager
import org.fxboomk.fcitx5.android.testing.RequireDefaultImeRule
import org.fxboomk.fcitx5.android.ui.main.MainActivity
import org.fxboomk.fcitx5.android.ui.main.keyboardtest.KeyboardTestDialog
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.ClassRule
import org.junit.Test

class StatusAreaAppearanceTest {
    companion object {
        @ClassRule
        @JvmField
        val defaultIme = RequireDefaultImeRule()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private var activity: MainActivity? = null
    private var dialog: KeyboardTestDialog? = null
    private lateinit var service: FcitxInputMethodService
    private var savedPrefs = emptyList<Triple<SharedPreferences, String, Any?>>()

    @Before
    fun openEditor() {
        val prefs = ThemeManager.prefs
        val appPrefs = AppPrefs.getInstance()
        onMain {
            savedPrefs = listOf(prefs.keyboardGlassEnabled, prefs.keyBorder,
                prefs.followSystemDayNightTheme, prefs.normalModeTheme,
                appPrefs.keyboard.keepLettersUppercase, appPrefs.internal.needNotifications)
                .map { Triple(it.sharedPreferences, it.key, it.sharedPreferences.all[it.key]) }
            appPrefs.internal.needNotifications.setValue(false)
        }
        activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as MainActivity
        onMain { dialog = KeyboardTestDialog(requireNotNull(activity)).also { it.show() } }
        await("real IME connected to the test editor") {
            val running = runningService()
            if (running?.inputView?.isShown == true && running.currentInputConnection != null &&
                running.currentInputEditorInfo?.fieldId == R.id.keyboard_test_input) {
                service = running
                true
            } else false
        }
    }

    @After
    fun restoreEditorAndPreferences() {
        onMain {
            if (::service.isInitialized && service.inputView != null) {
                windowManager().attachWindow(KeyboardWindow)
            }
            dialog?.dismiss()
            savedPrefs.groupBy { it.first }.forEach { (storage, values) ->
                storage.edit().apply {
                    values.forEach { (_, key, value) ->
                        when (value) {
                            null -> remove(key)
                            is Boolean -> putBoolean(key, value)
                            is String -> putString(key, value)
                            else -> error("Unexpected appearance preference type: $key")
                        }
                    }
                }.commit()
            }
            ThemeManager.refreshThemes()
            activity?.finish()
        }
        instrumentation.waitForIdleSync()
    }

    @Test
    fun thirdTabAndSwipesReachAppearanceWithAndWithoutEngineActions() {
        openAppearance()
        onMain {
            val window = status()
            val tabs = (window.onCreateLeadingBarExtension() as ViewGroup)
                .children.filterIsInstance<ToolButton>().toList()
            assertEquals(3, tabs.size)
            assertEquals(context.getString(R.string.status_area_appearance_tab), tabs[2].contentDescription)
            assertTrue(tabs[2].isShown)
            // Exercise the actual update/render path without depending on the selected engine.
            window.onStatusAreaUpdate(arrayOf(Action(1, false, false, false,
                "appearance-test", "", "Test action", "", null)))
            assertTrue(tabs[0].performClick())
            assertEquals(Page.Main, window.currentPage)
            swipe(window, left = true)
            assertEquals(Page.InputMethod, window.currentPage)
            swipe(window, left = true)
            assertEquals(Page.Appearance, window.currentPage)
            swipe(window, left = false)
            assertEquals(Page.InputMethod, window.currentPage)
            swipe(window, left = false)
            assertEquals(Page.Main, window.currentPage)

            window.onStatusAreaUpdate(emptyArray())
            assertEquals(View.GONE, tabs[1].visibility)
            assertTrue(tabs[2].performClick())
            assertEquals(Page.Appearance, window.currentPage)
            swipe(window, left = false)
            assertEquals(Page.Main, window.currentPage)
            swipe(window, left = true)
            assertEquals(Page.Appearance, window.currentPage)
            assertEquals(listOf(Type.KeyboardGlass, Type.ThemeMode, Type.KeyBorder, Type.UppercaseLabels),
                entries().map { it.type })
            assertEquals(listOf(R.string.status_area_glass_effect, R.string.status_area_theme_mode,
                R.string.key_border, R.string.status_area_uppercase_labels).map(context::getString),
                entries().map { it.label })
        }
    }

    @Test
    fun appearanceSwitchesUpdatePreferencesAndHighlightWithoutChangingCapsOrShift() {
        val prefs = ThemeManager.prefs
        val uppercase = AppPrefs.getInstance().keyboard.keepLettersUppercase
        onMain {
            prefs.keyboardGlassEnabled.setValue(false)
            prefs.keyBorder.setValue(false)
            uppercase.setValue(false)
        }
        instrumentation.waitForIdleSync()
        openKeyboard()
        var caps = false
        var shift = false
        var macroCaps = false
        onMain {
            caps = service.isSimulatedCapsLockOn()
            shift = service.isVirtualShiftLockOn()
            macroCaps = service.isSimulatedCapsLockOnByMacroTap()
        }
        for (enabled in listOf(true, false)) {
            for (type in listOf(Type.KeyboardGlass, Type.KeyBorder, Type.UppercaseLabels)) {
                var oldInputView = service.inputView
                var letterBefore: String? = null
                onMain {
                    oldInputView = service.inputView
                    if (type == Type.UppercaseLabels) letterBefore = alphabeticKeyLabel()
                }
                openAppearance()
                clickEntry(type)
                await("$type preference and appearance page after toggle") {
                    val actual = when (type) {
                        Type.KeyboardGlass -> prefs.keyboardGlassEnabled.getValue()
                        Type.KeyBorder -> prefs.keyBorder.getValue()
                        else -> uppercase.getValue()
                    }
                    actual == enabled && service.inputView?.saveStatusAreaPage() == Page.Appearance &&
                        entries().single { it.type == type }.active == enabled
                }
                if (type == Type.KeyboardGlass || type == Type.KeyBorder) {
                    await("$type rebuilds the input view") { service.inputView !== oldInputView }
                }
                assertHighlight(type, enabled)
                assertAccessibilityToggle(type, enabled)
                // The appearance page replaces the keyboard window. Inspect the real keys
                // after returning to it, so detached cached keys cannot satisfy the checks.
                openKeyboard()
                if (type == Type.UppercaseLabels) {
                    val previous = requireNotNull(letterBefore) { "The test keyboard has no alphabetic key" }
                    val expected = if (enabled) previous.uppercase() else previous.lowercase()
                    await("uppercase key labels update") { alphabeticKeyLabel() == expected }
                }
                await("$type visible keyboard style") {
                    val keys = visibleKeys()
                    when (type) {
                        Type.KeyboardGlass -> keys.isNotEmpty() &&
                            keys.any { it.getChildAt(0).background is GlassKeyDrawable } == enabled
                        Type.KeyBorder -> keys.isNotEmpty() && keys.all { it.bordered == enabled }
                        else -> true
                    }
                }
                onMain {
                    assertEquals(caps, service.isSimulatedCapsLockOn())
                    assertEquals(shift, service.isVirtualShiftLockOn())
                    assertEquals(macroCaps, service.isSimulatedCapsLockOnByMacroTap())
                }
            }
            openKeyboard()
            onMain {
                assertEquals(caps, service.isSimulatedCapsLockOn())
                assertEquals(shift, service.isVirtualShiftLockOn())
                assertEquals(macroCaps, service.isSimulatedCapsLockOnByMacroTap())
                assertEquals("", dialog!!.panel.input.text.toString())
            }
        }
    }

    @Test
    fun themeToggleInvertsTheActiveSystemThemeAndRestoresAppearanceAfterViewReplacement() {
        val prefs = ThemeManager.prefs
        onMain { prefs.followSystemDayNightTheme.setValue(true) }
        instrumentation.waitForIdleSync()
        // Make the stored manual theme disagree with the active system theme. Disabling
        // follow-system before choosing the target would now choose the wrong direction.
        onMain {
            prefs.normalModeTheme.setValue(if (ThemeManager.activeTheme.isDark)
                ThemeManager.getCurrentLightTheme() else ThemeManager.getCurrentDarkTheme())
        }
        instrumentation.waitForIdleSync()
        openAppearance()
        repeat(2) {
            val oldView = service.inputView
            val wasDark = ThemeManager.activeTheme.isDark
            val target = if (wasDark) ThemeManager.getCurrentLightTheme() else ThemeManager.getCurrentDarkTheme()
            assertHighlight(Type.ThemeMode, wasDark)
            clickEntry(Type.ThemeMode)
            await("theme inversion and appearance page in the replacement InputView") {
                service.inputView !== oldView && service.inputView?.theme?.name == target.name &&
                    ThemeManager.activeTheme.name == target.name && ThemeManager.activeTheme.isDark != wasDark &&
                    service.inputView?.saveStatusAreaPage() == Page.Appearance
            }
            onMain {
                assertFalse(prefs.followSystemDayNightTheme.getValue())
                assertEquals(target.name, prefs.normalModeTheme.getValue().name)
                assertEquals(Page.Appearance, status().currentPage)
            }
            assertHighlight(Type.ThemeMode, !wasDark)
        }
    }

    private fun openKeyboard() {
        onMain { windowManager().attachWindow(KeyboardWindow) }
        await("visible keyboard keys") {
            windowManager().currentWindowOrNull() is KeyboardWindow && visibleKeys().isNotEmpty()
        }
    }

    private fun visibleKeys() = service.inputView?.allViews
        ?.filterIsInstance<KeyView>()
        ?.filter { it.isShown && it.isLaidOut && it.width > 0 && it.height > 0 }
        ?.toList().orEmpty()

    private fun openAppearance() {
        onMain { service.inputView!!.executeButtonAction("more") }
        await("status area") { windowManager().currentWindowOrNull() is StatusAreaWindow }
        onMain {
            val tabs = status().onCreateLeadingBarExtension() as ViewGroup
            assertTrue(tabs.children.filterIsInstance<ToolButton>().single {
                it.contentDescription == context.getString(R.string.status_area_appearance_tab)
            }.performClick())
        }
        await("appearance entries laid out") {
            service.inputView?.saveStatusAreaPage() == Page.Appearance && status().view.childCount == 4
        }
    }

    private fun clickEntry(type: Type) {
        await("$type entry attached") {
            val window = status()
            val position = entries().indexOfFirst { it.type == type }
            window.view.findViewHolderForAdapterPosition(position)?.itemView?.isShown == true
        }
        onMain {
            val window = status()
            val position = entries().indexOfFirst { it.type == type }
            assertTrue(window.view.findViewHolderForAdapterPosition(position)!!.itemView.performClick())
        }
        instrumentation.waitForIdleSync()
    }

    private fun assertHighlight(type: Type, active: Boolean) {
        await("$type rendered highlight") {
            val window = status()
            val entry = entries().single { it.type == type }
            val position = entries().indexOf(entry)
            val holder = window.view.findViewHolderForAdapterPosition(position) as? StatusAreaAdapter.Holder
                ?: return@await false
            val theme = service.inputView!!.theme
            entry.active == active && (holder.ui.bkg.background as ShapeDrawable).paint.color ==
                if (active) theme.genericActiveBackgroundColor else theme.keyBackgroundColor
        }
    }

    private fun swipe(window: StatusAreaWindow, left: Boolean) {
        val distance = 100 * context.resources.displayMetrics.density
        val start = if (left) distance * 2 else distance
        val end = if (left) distance else distance * 2
        val time = SystemClock.uptimeMillis()
        for ((action, x, elapsed) in listOf(Triple(MotionEvent.ACTION_DOWN, start, 0L),
            Triple(MotionEvent.ACTION_MOVE, (start + end) / 2, 50L),
            Triple(MotionEvent.ACTION_UP, end, 100L))) {
            val event = MotionEvent.obtain(time, time + elapsed, action, x, 1f, 0)
            try { window.view.dispatchTouchEvent(event) } finally { event.recycle() }
        }
    }

    private fun entries() = (status().view.adapter as StatusAreaAdapter).entries
        .filterIsInstance<StatusAreaEntry.Android>()

    private fun alphabeticKeyLabel(): String? = service.inputView?.allViews
        ?.filterIsInstance<TextKeyView>()
        ?.firstOrNull { key ->
            val appearance = key.def
            appearance is KeyDef.Appearance.Text &&
                appearance.displayText.length == 1 && appearance.displayText[0].isLetter()
        }?.mainText?.text?.toString()

    private fun assertAccessibilityToggle(type: Type, checked: Boolean) {
        var info: AccessibilityNodeInfo? = null
        onMain {
            val window = status()
            val position = entries().indexOfFirst { it.type == type }
            info = window.view.findViewHolderForAdapterPosition(position)?.itemView
                ?.createAccessibilityNodeInfo()
        }
        val node = requireNotNull(info) { "Accessibility node missing for $type" }
        try {
            assertEquals("android.widget.Switch", node.className)
            assertTrue(node.isClickable)
            assertTrue(node.isCheckable)
            assertEquals(checked, node.isChecked)
        } finally {
            node.recycle()
        }
    }

    private fun status() = windowManager().currentWindowOrNull() as StatusAreaWindow

    private fun windowManager(): InputWindowManager = service.inputView!!.let { input ->
        input.javaClass.getDeclaredField("windowManager").apply { isAccessible = true }
            .get(input) as InputWindowManager
    }

    private fun runningService(): FcitxInputMethodService? {
        val clazz = Class.forName("android.app.ActivityThread")
        val thread = clazz.getDeclaredMethod("currentActivityThread").invoke(null)
        val services = clazz.getDeclaredField("mServices").apply { isAccessible = true }.get(thread) as Map<*, *>
        return services.values.filterIsInstance<FcitxInputMethodService>().firstOrNull()
    }

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 8000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            onMain { ready = condition() }
            if (ready) return
            SystemClock.sleep(50)
        }
        onMain { assertTrue("Timed out waiting for $description", condition()) }
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)
}
