/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.picker

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.allViews
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.input.FcitxInputMethodService
import org.fxboomk.fcitx5.android.input.InputView
import org.fxboomk.fcitx5.android.input.action.SymbolKeyboardAction
import org.fxboomk.fcitx5.android.input.bar.KawaiiBarComponent
import org.fxboomk.fcitx5.android.input.bar.ui.IdleUi
import org.fxboomk.fcitx5.android.input.config.ConfigurableButton
import org.fxboomk.fcitx5.android.input.editing.GestureEditingTestActivity
import org.fxboomk.fcitx5.android.input.keyboard.KeyboardWindow
import org.fxboomk.fcitx5.android.input.keyboard.NumberKeyboard
import org.fxboomk.fcitx5.android.input.keyboard.TextKeyboard
import org.fxboomk.fcitx5.android.input.wm.InputWindowManager
import org.fxboomk.fcitx5.android.testing.RequireDefaultImeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.ClassRule
import org.junit.Test

/** Exercise real configuration and editor reconnection callbacks for every picker. */
class PickerWindowRotationTest {
    companion object {
        @ClassRule
        @JvmField
        val defaultIme = RequireDefaultImeRule()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val windowManagerField = InputView::class.java.getDeclaredField("windowManager").apply {
        isAccessible = true
    }

    @Test
    fun symbolPanelSurvivesRotationAndFreshInputReturnsToKeyboard() =
        assertPickerSurvivesRotation(PickerWindow.Key.Symbol)

    @Test
    fun emojiPanelSurvivesRotationAndFreshInputReturnsToKeyboard() =
        assertPickerSurvivesRotation(PickerWindow.Key.Emoji)

    @Test
    fun kaomojiPanelSurvivesRotationAndFreshInputReturnsToKeyboard() =
        assertPickerSurvivesRotation(PickerWindow.Key.Kaomoji)

    @Test
    fun toolbarBackFromEveryPickerReturnsToTextAfterNumberOrTextLayout() {
        val activity = instrumentation.startActivitySync(
            Intent(context, GestureEditingTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as GestureEditingTestActivity
        try {
            val service = showEditor(activity, android.R.id.edit, InputType.TYPE_CLASS_TEXT)
            val barField = InputView::class.java.getDeclaredField("kawaiiBar").apply { isAccessible = true }
            val idleUiField = KawaiiBarComponent::class.java.getDeclaredField("_idleUi").apply {
                isAccessible = true
            }
            for (initialLayout in listOf(NumberKeyboard.Name, TextKeyboard.Name)) {
                for (key in PickerWindow.Key.entries) {
                    onMain {
                        windowManager(service).attachWindow(KeyboardWindow)
                        (windowManager(service).getEssentialWindow(KeyboardWindow) as KeyboardWindow)
                            .switchLayout(initialLayout, remember = false)
                    }
                    await("$initialLayout before opening $key") {
                        service.inputView?.allViews?.any {
                            it.isShown && it.width > 0 && it.height > 0 &&
                                if (initialLayout == NumberKeyboard.Name) it is NumberKeyboard
                                else it is TextKeyboard
                        } == true
                    }
                    onMain { windowManager(service).attachWindow(key) }
                    await("$key toolbar back button") {
                        val bar = barField.get(service.inputView) as KawaiiBarComponent
                        val ui = idleUiField.get(bar) as? IdleUi
                        (windowManager(service).currentWindowOrNull() as? PickerWindow)?.key == key &&
                            ui?.menuButton?.isShown == true
                    }
                    onMain {
                        val bar = barField.get(service.inputView) as KawaiiBarComponent
                        val ui = idleUiField.get(bar) as IdleUi
                        assertTrue(ui.menuButton.performClick())
                    }
                    await("toolbar back from $key must show text after $initialLayout") {
                        windowManager(service).currentWindowOrNull() is KeyboardWindow &&
                            service.inputView?.allViews?.filterIsInstance<TextKeyboard>()
                                ?.any { it.isShown && it.width > 0 && it.height > 0 } == true
                    }
                }
            }
        } finally {
            onMain { activity.finish() }
        }
    }

    @Test
    fun toolbarSymbolTogglesBackToTextAfterNumberOrTextLayout() {
        val activity = instrumentation.startActivitySync(
            Intent(context, GestureEditingTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as GestureEditingTestActivity
        try {
            val service = showEditor(activity, android.R.id.edit, InputType.TYPE_CLASS_TEXT)
            val barField = InputView::class.java.getDeclaredField("kawaiiBar").apply { isAccessible = true }
            val idleUiField = KawaiiBarComponent::class.java.getDeclaredField("_idleUi").apply {
                isAccessible = true
            }
            val ui = onMain { idleUiField.get(barField.get(service.inputView)) as IdleUi }
            val buttonsField = ui.buttonsUi.javaClass.getDeclaredField("buttons").apply {
                isAccessible = true
            }
            @Suppress("UNCHECKED_CAST")
            val originalButtons = onMain { buttonsField.get(ui.buttonsUi) as List<ConfigurableButton> }
            try {
                onMain { ui.buttonsUi.updateConfig(listOf(ConfigurableButton(SymbolKeyboardAction.id))) }
                await("toolbar symbol button") {
                    ui.buttonsUi.getButton(SymbolKeyboardAction.id)?.isShown == true
                }
                for (initialLayout in listOf(NumberKeyboard.Name, TextKeyboard.Name)) {
                    for (initialPicker in listOf(null, PickerWindow.Key.Emoji, PickerWindow.Key.Kaomoji)) {
                        onMain {
                            windowManager(service).attachWindow(KeyboardWindow)
                            (windowManager(service).getEssentialWindow(KeyboardWindow) as KeyboardWindow)
                                .switchLayout(initialLayout, remember = false)
                        }
                        await("$initialLayout before toggling symbols") {
                            service.inputView?.allViews?.any {
                                it.isShown && it.width > 0 && it.height > 0 &&
                                    if (initialLayout == NumberKeyboard.Name) it is NumberKeyboard
                                    else it is TextKeyboard
                            } == true
                        }
                        if (initialPicker != null) {
                            onMain { windowManager(service).attachWindow(initialPicker) }
                            await("$initialPicker before toggling symbols") {
                                (windowManager(service).currentWindowOrNull() as? PickerWindow)?.key == initialPicker
                            }
                        }
                        repeat(2) {
                            onMain {
                                val button = requireNotNull(ui.buttonsUi.getButton(SymbolKeyboardAction.id))
                                assertTrue(button.performClick())
                            }
                            await("symbol panel after toolbar click") {
                                (windowManager(service).currentWindowOrNull() as? PickerWindow)?.key == PickerWindow.Key.Symbol
                            }
                            onMain {
                                val button = requireNotNull(ui.buttonsUi.getButton(SymbolKeyboardAction.id))
                                assertTrue(button.performClick())
                            }
                            await("symbol toggle must show text after $initialLayout / $initialPicker") {
                                windowManager(service).currentWindowOrNull() is KeyboardWindow &&
                                    service.inputView?.allViews?.filterIsInstance<TextKeyboard>()
                                        ?.any { it.isShown && it.width > 0 && it.height > 0 } == true
                            }
                        }
                    }
                }
            } finally {
                onMain { ui.buttonsUi.updateConfig(originalButtons) }
            }
        } finally {
            onMain { activity.finish() }
        }
    }

    @Test
    fun cachedPickerSubgroupsSurviveRebuildsIndependently() {
        val activity = instrumentation.startActivitySync(
            Intent(context, GestureEditingTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as GestureEditingTestActivity
        try {
            val service = showEditor(activity, android.R.id.edit, InputType.TYPE_CLASS_TEXT)
            fun open(key: PickerWindow.Key) {
                onMain { windowManager(service).attachWindow(key) }
                await("$key subgroup row") {
                    (windowManager(service).currentWindowOrNull() as? PickerWindow)?.key == key &&
                        subgroupRow(service)?.let { it.isShown && it.width > 0 && !it.isLayoutRequested } == true
                }
            }
            val selected = PickerWindow.Key.entries.associateWith { key ->
                open(key)
                selectNonDefaultSubgroup(service)
            }.toMutableMap()
            // A cached panel must keep the newest selection, rather than replay an old snapshot.
            open(PickerWindow.Key.Symbol)
            selected[PickerWindow.Key.Symbol] = selectNonDefaultSubgroup(service, position = 3)
            open(PickerWindow.Key.Emoji)
            repeat(2) {
                onMain { service.onCreateInputView() }
                await("Emoji subgroup after rebuild $it") {
                    selectedSubgroup(service)?.let { subgroupName(it) == selected[PickerWindow.Key.Emoji] } == true
                }
            }
            // Symbol and Kaomoji were not created between rebuilds; their snapshots must survive.
            selected.forEach { (key, name) ->
                open(key)
                await("$key cached subgroup '$name'") {
                    selectedSubgroup(service)?.let { subgroupName(it) == name } == true
                }
            }
        } finally {
            onMain { activity.finish() }
        }
    }

    @Test
    fun replacedViewsAndQueuedRestoresCannotReopenAnOldPicker() {
        val activity = instrumentation.startActivitySync(
            Intent(context, GestureEditingTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as GestureEditingTestActivity
        try {
            val service = showEditor(activity, android.R.id.edit, InputType.TYPE_CLASS_TEXT)
            onMain {
                windowManager(service).attachWindow(PickerWindow.Key.Emoji)
                service.onCreateInputView()
            }
            await("picker restored after a view-only rebuild") {
                (windowManager(service).currentWindowOrNull() as? PickerWindow)?.key == PickerWindow.Key.Emoji
            }
            onMain {
                val oldWindows = windowManager(service)
                val oldCallback = requireNotNull(oldWindows.onWindowChanged)
                service.onCreateInputView()
                // Leave before the new view's queued restoration can execute.
                windowManager(service).attachWindow(KeyboardWindow)
                // A delayed callback from the replaced view must not change retained state.
                oldCallback(oldWindows.getEssentialWindow(PickerWindow.Key.Symbol))
                assertNull(service.keyboardLayoutState.currentPicker)
            }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(250)
            onMain {
                assertTrue(windowManager(service).currentWindowOrNull() is KeyboardWindow)
                assertNull(service.keyboardLayoutState.currentPicker)
            }
        } finally {
            onMain { activity.finish() }
        }
    }

    private fun assertPickerSurvivesRotation(key: PickerWindow.Key) {
        val resetOnFocus = AppPrefs.getInstance().keyboard.focusChangeResetKeyboard
        val symbolStyle = AppPrefs.getInstance().symbols.symbolPanelStyle
        val originalResetOnFocus = onMain { resetOnFocus.sharedPreferences.all[resetOnFocus.key] }
        val originalSymbolStyle = onMain { symbolStyle.sharedPreferences.all[symbolStyle.key] }
        var activity: GestureEditingTestActivity? = null
        var firstService: FcitxInputMethodService? = null
        var selectedGroupName: String? = null
        try {
            onMain {
                resetOnFocus.setValue(true)
                if (key == PickerWindow.Key.Symbol) symbolStyle.setValue(SymbolPanelStyle.BottomBar)
            }
            activity = instrumentation.startActivitySync(
                Intent(context, GestureEditingTestActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ) as GestureEditingTestActivity
            listOf(
                Configuration.ORIENTATION_PORTRAIT,
                Configuration.ORIENTATION_LANDSCAPE,
                Configuration.ORIENTATION_PORTRAIT,
            ).forEachIndexed { index, orientation ->
                activity = rotate(requireNotNull(activity), orientation)
                val service = showEditor(requireNotNull(activity), android.R.id.edit, InputType.TYPE_CLASS_TEXT)
                if (firstService == null) firstService = service
                assertSame("Rotation must keep the same IME service", firstService, service)
                if (index == 0) {
                    // Select exactly once; later orientations must restore this selection.
                    onMain { windowManager(service).attachWindow(key) }
                }
                await("$key picker after orientation=$orientation") {
                    val input = service.inputView ?: return@await false
                    (windowManager(service).currentWindowOrNull() as? PickerWindow)?.key == key &&
                        input.allViews.filterIsInstance<PickerLayout>().any {
                            it.isShown && it.width > 0 && it.height > 0 && !it.isLayoutRequested
                        }
                }
                instrumentation.waitForIdleSync()
                if (index == 0) {
                    selectedGroupName = selectNonDefaultSubgroup(service)
                }
                await("$key selected subgroup '$selectedGroupName' after orientation=$orientation") {
                    selectedSubgroup(service)?.let { subgroupName(it) == selectedGroupName } == true
                }
                // Delayed start-input callbacks must not replace the restored picker.
                SystemClock.sleep(250)
                onMain {
                    assertEquals(key, (windowManager(service).currentWindowOrNull() as? PickerWindow)?.key)
                    val selected = requireNotNull(selectedSubgroup(service))
                    assertEquals(selectedGroupName, subgroupName(selected))
                    assertTrue("The selected subgroup must remain visible and selected",
                        selected.isSelected && selected.getGlobalVisibleRect(Rect())
                    )
                }
            }

            // The rotation exception must not disable the normal focus-change reset.
            val service = showEditor(requireNotNull(activity), View.generateViewId(), InputType.TYPE_CLASS_NUMBER)
            await("fresh number editor must use the number keyboard") {
                windowManager(service).currentWindowOrNull() is KeyboardWindow &&
                    service.inputView?.allViews?.filterIsInstance<NumberKeyboard>()
                        ?.any { it.isShown && it.width > 0 && it.height > 0 } == true
            }
        } finally {
            onMain {
                try {
                    resetOnFocus.sharedPreferences.edit().apply {
                        if (originalResetOnFocus == null) remove(resetOnFocus.key)
                        else putBoolean(resetOnFocus.key, originalResetOnFocus as Boolean)
                    }.apply()
                    if (key == PickerWindow.Key.Symbol) {
                        symbolStyle.sharedPreferences.edit().apply {
                            if (originalSymbolStyle == null) remove(symbolStyle.key)
                            else putString(symbolStyle.key, originalSymbolStyle as String)
                        }.apply()
                    }
                } finally {
                    activity?.takeUnless { it.isDestroyed }?.finish()
                }
            }
        }
    }

    private fun selectNonDefaultSubgroup(service: FcitxInputMethodService, position: Int = 2): String {
        onMain {
            val row = requireNotNull(subgroupRow(service))
            assertTrue("The test catalog must provide a non-default subgroup",
                requireNotNull(row.adapter).itemCount > position)
            row.scrollToPosition(position)
        }
        await("non-default subgroup touch target") {
            subgroupRow(service)?.findViewHolderForAdapterPosition(position)?.itemView?.let {
                it.isShown && it.getGlobalVisibleRect(Rect())
            } == true
        }
        return onMain {
            val tab = requireNotNull(subgroupRow(service)?.findViewHolderForAdapterPosition(position))
                .itemView as TextView
            val name = subgroupName(tab)
            assertTrue("The subgroup tab must handle a click", tab.performClick())
            name
        }
    }

    private fun subgroupRow(service: FcitxInputMethodService): RecyclerView? =
        service.inputView?.allViews?.filterIsInstance<PickerLayout>()?.singleOrNull { it.isShown }
            ?.allViews?.filterIsInstance<RecyclerView>()?.singleOrNull {
                it.isShown && it.layoutManager is LinearLayoutManager && it.layoutManager !is GridLayoutManager
            }

    private fun selectedSubgroup(service: FcitxInputMethodService): TextView? {
        val row = subgroupRow(service) ?: return null
        return (0 until row.childCount).mapNotNull { row.getChildAt(it) as? TextView }
            .singleOrNull { it.isSelected && it.isShown && it.getGlobalVisibleRect(Rect()) }
    }

    private fun subgroupName(tab: TextView): String =
        tab.contentDescription?.toString()?.takeIf { it.isNotBlank() } ?: tab.text.toString()

    private fun rotate(host: GestureEditingTestActivity, orientation: Int): GestureEditingTestActivity {
        val monitor = instrumentation.addMonitor(GestureEditingTestActivity::class.java.name, null, false)
        val rotated = try {
            val recreatesHost = onMain {
                val changed = host.resources.configuration.orientation != orientation
                host.requestedOrientation = if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
                    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
                changed
            }
            if (recreatesHost) {
                instrumentation.waitForMonitorWithTimeout(monitor, 10_000) as? GestureEditingTestActivity
                    ?: error("The editor activity was not recreated for orientation=$orientation")
            } else host
        } finally {
            instrumentation.removeMonitor(monitor)
        }
        await("editor orientation=$orientation") {
            !rotated.isDestroyed && rotated.resources.configuration.orientation == orientation
        }
        return rotated
    }

    private fun showEditor(host: GestureEditingTestActivity, fieldId: Int, type: Int): FcitxInputMethodService {
        val editor = onMain {
            EditText(host).apply {
                id = fieldId
                inputType = type
                imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                host.setContentView(this)
                requestFocus()
            }
        }
        await("editor focus") { editor.isShown && editor.hasWindowFocus() }
        var nextShow = 0L
        await("IME connected to editor $fieldId", timeoutMs = 25_000) {
            val service = runningService()
            val ready = service?.inputView?.isShown == true &&
                service.currentInputEditorInfo?.fieldId == fieldId &&
                service.currentInputEditorInfo?.inputType == editor.inputType
            if (!ready && SystemClock.uptimeMillis() >= nextShow) {
                host.getSystemService(InputMethodManager::class.java)
                    .showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
                nextShow = SystemClock.uptimeMillis() + 500
            }
            ready
        }
        return onMain { requireNotNull(runningService()) }
    }

    private fun windowManager(service: FcitxInputMethodService): InputWindowManager =
        windowManagerField.get(requireNotNull(service.inputView)) as InputWindowManager

    private fun runningService(): FcitxInputMethodService? {
        val type = Class.forName("android.app.ActivityThread")
        val thread = type.getDeclaredMethod("currentActivityThread").invoke(null)
        val services = type.getDeclaredField("mServices").apply { isAccessible = true }
            .get(thread) as Map<*, *>
        return services.values.filterIsInstance<FcitxInputMethodService>().firstOrNull()
    }

    private fun await(label: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(condition)) return
            SystemClock.sleep(50)
        }
        onMain { assertTrue("Timed out waiting for $label", condition()) }
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }
}
