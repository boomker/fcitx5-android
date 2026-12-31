/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.keyboard

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.allViews
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.input.FcitxInputMethodService
import org.fxboomk.fcitx5.android.input.candidates.CandidateViewHolder
import org.fxboomk.fcitx5.android.input.editing.GestureEditingTestActivity
import org.fxboomk.fcitx5.android.testing.RequireDefaultImeRule
import org.fxboomk.fcitx5.android.testing.isImeVisibleForEditor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.ClassRule
import org.junit.Test
import java.io.File

/** Exercise actual touch dispatch through the IME into an Android text editor. */
class NumberKeyboardInteractionTest {
    companion object {
        @ClassRule
        @JvmField
        val defaultIme = RequireDefaultImeRule()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun scrollingDoesNotCommitAndEveryColumnSymbolCommits() = withEditor { editor, _, keyboard ->
        val column = onMain { keyboard.allViews.filterIsInstance<NumberSymbolColumnView>().single() }
        val scroll = onMain { column.allViews.filterIsInstance<ScrollView>().single() }
        val items = onMain { column.allViews.filterIsInstance<TextKeyView>().toList() }
        val symbols = listOf("+", "-", "*", "/", "(", ")", ">", "<", "≥", "≤", "!", "^", "√", ":", "@", "#", "~")
        onMain { assertEquals(symbols, items.map { it.mainText.text.toString() }) }

        onMain { scroll.scrollTo(0, 0) }
        val bounds = visibleBounds(scroll)
        val x = bounds.exactCenterX()
        val startY = bounds.top + bounds.height() * 0.85f
        val endY = bounds.top + bounds.height() * 0.15f
        val downTime = SystemClock.uptimeMillis()
        send(downTime, MotionEvent.ACTION_DOWN, x, startY)
        try {
            repeat(8) { step ->
                SystemClock.sleep(60)
                send(downTime, MotionEvent.ACTION_MOVE, x, startY + (endY - startY) * (step + 1) / 8f)
            }
            // Stop before lifting so a fling cannot race the deterministic item taps below.
            SystemClock.sleep(150)
        } finally {
            send(downTime, MotionEvent.ACTION_UP, x, endY)
        }
        await { scroll.scrollY > 0 }
        instrumentation.waitForIdleSync()
        onMain { assertEquals("Scrolling must not type the touched symbol", "", editor.text.toString()) }
        onMain { scroll.scrollTo(0, items[8].top) }
        instrumentation.waitForIdleSync()
        screenshot("number-keyboard-column.png")

        var expected = ""
        items.forEachIndexed { index, item ->
            onMain { scroll.scrollTo(0, item.top - (scroll.height - item.height) / 2) }
            instrumentation.waitForIdleSync()
            tap(item)
            expected += symbols[index]
            awaitEditorText(editor, expected)
        }
    }

    @Test
    fun percentTapAndPerMilleLongPressCommitTheirOwnCharacters() = withEditor { editor, service, keyboard ->
        val percent = percentKey(keyboard)
        tap(percent)
        awaitEditorText(editor, "%")
        holdPercent(percent, service, MotionEvent.ACTION_UP, capturePopup = true)
        awaitEditorText(editor, "%‰")
        tap(percent)
        awaitEditorText(editor, "%‰%")
    }

    @Test
    fun cancellingPerMillePopupDoesNotCommitAndNextPercentTapStillWorks() = withEditor { editor, service, keyboard ->
        val percent = percentKey(keyboard)
        holdPercent(percent, service, MotionEvent.ACTION_CANCEL)
        await { !perMillePopupShown(service) }
        instrumentation.waitForIdleSync()
        SystemClock.sleep(200)
        onMain { assertEquals("Cancelling the popup must not type a character", "", editor.text.toString()) }
        tap(percent)
        awaitEditorText(editor, "%")
    }

    @Test
    fun advancedMathSuggestionsDisplayAndCommitFromTheCandidateBar() = withEditor { editor, service, keyboard ->
        val equals = onMain {
            keyboard.allViews.filterIsInstance<TextKeyView>().single { it.mainText.text.toString() == "=" }
        }
        fun candidate(expected: String): CandidateViewHolder? =
            service.inputView?.allViews?.filterIsInstance<RecyclerView>()?.flatMap { row ->
                (0 until row.childCount).asSequence().mapNotNull {
                    row.getChildViewHolder(row.getChildAt(it)) as? CandidateViewHolder
                }
            }?.singleOrNull { it.text == expected && it.itemView.isShown }

        for ((expression, expected) in listOf(
            "5!" to "120", "2^3" to "8", "√9" to "3", "√2" to "1.414",
            "3>2" to "true", "3<2" to "false",
            "3≥3" to "true", "3≤2" to "false",
            "3>=3" to "true", "3<=2" to "false",
        )) {
            onMain {
                editor.setText(expression)
                editor.setSelection(expression.length)
            }
            await { service.currentInputSelection.run { start == expression.length && end == expression.length } }
            tap(equals)
            awaitEditorText(editor, "$expression=")
            await(failureMessage = { "Missing calculator candidate for $expression= → $expected" }) {
                candidate(expected) != null
            }
            if (expression == "3>2") {
                // Allow the compositor to display the newly bound candidate row.
                SystemClock.sleep(250)
                screenshot("number-keyboard-comparison.png")
            }
            tap(onMain { requireNotNull(candidate(expected)).itemView })
            awaitEditorText(editor, "$expression=$expected")
        }
    }

    private fun percentKey(keyboard: NumberKeyboard) = onMain {
        keyboard.allViews.filterIsInstance<KeyView>().single { it.tag == R.id.button_number_percent }
    }

    private fun holdPercent(
        percent: KeyView,
        service: FcitxInputMethodService,
        endAction: Int,
        capturePopup: Boolean = false
    ) {
        val bounds = visibleBounds(percent)
        val downTime = SystemClock.uptimeMillis()
        send(downTime, MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY())
        try {
            await { perMillePopupShown(service) }
            if (capturePopup) screenshot("number-keyboard-permille.png")
        } finally {
            send(downTime, endAction, bounds.exactCenterX(), bounds.exactCenterY())
        }
    }

    private fun perMillePopupShown(service: FcitxInputMethodService): Boolean =
        service.inputView?.allViews?.filterIsInstance<TextView>()
            ?.any { it.isShown && it.text.toString() == "‰" } == true

    private fun tap(view: View) {
        val bounds = visibleBounds(view)
        val downTime = SystemClock.uptimeMillis()
        send(downTime, MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY())
        SystemClock.sleep(40)
        send(downTime, MotionEvent.ACTION_UP, bounds.exactCenterX(), bounds.exactCenterY())
    }

    private fun visibleBounds(view: View): Rect = onMain {
        Rect().also {
            assertTrue("View must have visible touch bounds", view.getLocalVisibleRect(it) && !it.isEmpty)
            val location = IntArray(2)
            view.getLocationOnScreen(location)
            it.offset(location[0], location[1])
        }
    }

    private fun send(downTime: Long, action: Int, x: Float, y: Float) {
        val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val coordinates = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f }
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1,
            arrayOf(properties), arrayOf(coordinates), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
        finally { event.recycle() }
    }

    private fun screenshot(name: String) {
        instrumentation.waitForIdleSync()
        val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(requireNotNull(context.getExternalFilesDir(null)), name).outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }

    private fun withEditor(block: (EditText, FcitxInputMethodService, NumberKeyboard) -> Unit) {
        val autoCloseBrackets = AppPrefs.getInstance().keyboard.autoCloseBrackets
        val oldAutoCloseBrackets = onMain { autoCloseBrackets.getValue() }
        val activity = instrumentation.startActivitySync(
            Intent(context, GestureEditingTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as GestureEditingTestActivity
        lateinit var editor: EditText
        try {
            onMain {
                // Verify each symbol's commit independently of the user's pairing preference.
                autoCloseBrackets.setValue(false)
                editor = EditText(activity).apply {
                    id = View.generateViewId()
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    textSize = 18f
                }
                activity.setContentView(editor)
                editor.requestFocus()
            }
            await { editor.isShown && editor.hasWindowFocus() }
            var nextShow = 0L
            await(timeoutMs = 25_000) {
                val service = runningService()
                val shown = isImeVisibleForEditor(service, editor)
                if (!shown && SystemClock.uptimeMillis() >= nextShow) {
                    activity.getSystemService(InputMethodManager::class.java)
                        .showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
                    nextShow = SystemClock.uptimeMillis() + 500
                }
                shown
            }
            val service = onMain { requireNotNull(runningService()) }
            onMain {
                service.postFcitxJob { reset() }
                val inputView = requireNotNull(service.inputView)
                val field = inputView.javaClass.getDeclaredField("keyboardWindow").apply { isAccessible = true }
                (field.get(inputView) as KeyboardWindow).switchLayout(NumberKeyboard.Name)
            }
            var keyboard: NumberKeyboard? = null
            await(failureMessage = { "Number keyboard did not finish layout for editor ${editor.id}" }) {
                if (!isImeVisibleForEditor(service, editor)) return@await false
                keyboard = service.inputView?.allViews?.filterIsInstance<NumberKeyboard>()?.singleOrNull { it.isShown }
                keyboard?.let { it.isLaidOut && !it.isLayoutRequested && it.width > 0 && it.height > 0 } == true
            }
            block(editor, service, requireNotNull(keyboard))
        } finally {
            onMain {
                try { autoCloseBrackets.setValue(oldAutoCloseBrackets) }
                finally { activity.finish() }
            }
        }
    }

    private fun runningService(): FcitxInputMethodService? {
        val threadClass = Class.forName("android.app.ActivityThread")
        val thread = threadClass.getDeclaredMethod("currentActivityThread").invoke(null)
        val services = threadClass.getDeclaredField("mServices").apply { isAccessible = true }.get(thread) as Map<*, *>
        return services.values.filterIsInstance<FcitxInputMethodService>().firstOrNull()
    }

    private fun awaitEditorText(editor: EditText, expected: String) =
        await(failureMessage = { "Expected '$expected', actual '${onMain { editor.text.toString() }}'" }) {
            editor.text.toString() == expected
        }

    private fun await(timeoutMs: Long = 8000, failureMessage: () -> String = { "Timed out waiting for editor / IME state" }, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(condition)) return
            SystemClock.sleep(50)
        }
        assertTrue(failureMessage(), onMain(condition))
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }
}
