/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.clipboard

import android.content.Intent
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.core.view.allViews
import androidx.core.widget.doOnTextChanged
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.input.FcitxInputMethodService
import org.fxboomk.fcitx5.android.input.InputView
import org.fxboomk.fcitx5.android.input.bar.ui.ToolButton
import org.fxboomk.fcitx5.android.input.editing.GestureEditingTestActivity
import org.fxboomk.fcitx5.android.input.keyboard.KeyboardWindow
import org.fxboomk.fcitx5.android.input.wm.InputWindowManager
import org.fxboomk.fcitx5.android.testing.RequireDefaultImeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.ClassRule
import org.junit.Test

class TokenizedClipboardImeTest {
    companion object {
        @ClassRule @JvmField val ime = RequireDefaultImeRule()
        private const val PREFIX = "Before "
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var editor: EditText
    private lateinit var inputView: InputView
    private lateinit var windows: InputWindowManager
    private lateinit var list: RecyclerView
    private val words = List(80) { "word$it" }
    private val paragraph = words.joinToString(" ")

    @Test
    fun sendCommitsOnceAndSwitchingWindowsDiscardsOnlyTheNextPreview() =
        withWindow("one two three") {
            selectionEnabled(false)
            tapFirst()
            expectEditor(preview = "one")
            selectionEnabled(true)
            tapFirst()
            expectEditor()
            selectionEnabled(false)

            tapFirst()
            expectEditor(preview = "one")
            click(R.string.tokenized_clipboard_invert_selection)
            expectEditor(preview = "two three")
            click(R.string.tokenized_clipboard_select_all)
            expectEditor(preview = "one two three")
            click(R.string.tokenized_clipboard_clear_selection)
            expectEditor()
            selectionEnabled(false)

            tapFirst()
            expectEditor(preview = "one")
            click(R.string.tokenized_clipboard_send)
            expectEditor(committed = "one")
            selectionEnabled(false)
            tapFirst()
            expectEditor(committed = "one", preview = "one")
            onMain { windows.attachWindow(KeyboardWindow) }
            expectEditor(committed = "one")
        }

    @Test
    fun rapidSelectionChangesKeepOnlyTheCurrentPreviewWithoutAccumulatingText() =
        withWindow("one two three four five") {
            repeat(20) { index ->
                onMain { tapWord(index % 5) }
            }
            onMain { tapWord(0) }
            expectEditor(preview = "one")

            repeat(40) { index ->
                onMain { tapWord(index % 5) }
                val selected = onMain {
                    (list.adapter as TokenizedClipboardAdapter).selectedTokens()
                        .joinToString(" ") { it.text }
                }
                expectEditor(preview = selected)
            }
        }

    @Test
    fun repeatedDragSelectionKeepsPreviewSynchronizedWithTheCurrentRange() =
        withWindow("one two three four five") {
            val sourceWords = listOf("one", "two", "three", "four", "five")
            val downTime = SystemClock.uptimeMillis()
            val first = onMain {
                firstWord().let { it.x + it.width / 2f to it.y + it.height / 2f }
            }
            onMain { touch(downTime, MotionEvent.ACTION_DOWN, first.first, first.second) }
            try {
                for (index in 1 until 5) {
                    val expected = sourceWords.take(index + 1).joinToString(" ")
                    onMain { touchWord(downTime, MotionEvent.ACTION_MOVE, index) }
                    expectEditor(preview = expected)
                }
                for (index in 3 downTo 0) {
                    val expected = sourceWords.take(index + 1).joinToString(" ")
                    onMain { touchWord(downTime, MotionEvent.ACTION_MOVE, index) }
                    expectEditor(preview = expected)
                }
                repeat(5) {
                    onMain { touchWord(downTime, MotionEvent.ACTION_MOVE, 4) }
                    expectEditor(preview = sourceWords.joinToString(" "))
                    onMain { touchWord(downTime, MotionEvent.ACTION_MOVE, 0) }
                    expectEditor(preview = sourceWords.first())
                }
            } finally {
                onMain {
                    touchWord(downTime, MotionEvent.ACTION_UP, 0)
                }
            }
        }

    @Test
    fun webEditorVerticalDragKeepsLineBreaksOutOfCompositionUntilSubmit() {
        val lines = words.take(16)
        val source = lines.joinToString("\n")
        withWindow(source, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT) {
            val down = SystemClock.uptimeMillis()
            val target = onMain {
                val middle = list.getChildAt(list.childCount / 2)
                val first = firstWord()
                assertTrue(middle.top > first.top)
                touchWord(down, MotionEvent.ACTION_DOWN, 0)
                first.x + first.width / 2f to middle.y + middle.height / 2f
            }
            try {
                repeat(4) {
                    val count = onMain {
                        touch(down, MotionEvent.ACTION_MOVE, target.first, target.second)
                        selectedCount()
                    }
                    assertTrue(count > 1)
                    expectEditor(preview = lines.take(count).joinToString("\u2028"))
                    onMain { touchWord(down, MotionEvent.ACTION_MOVE, 0) }
                    expectEditor(preview = lines.first())
                }
            } finally {
                onMain { touchWord(down, MotionEvent.ACTION_UP, 0) }
            }
            click(R.string.tokenized_clipboard_select_all)
            expectEditor(preview = lines.joinToString("\u2028"))
            click(R.string.tokenized_clipboard_clear_selection)
            expectEditor()
            click(R.string.tokenized_clipboard_select_all)
            expectEditor(preview = lines.joinToString("\u2028"))
            click(R.string.tokenized_clipboard_send)
            expectEditor(committed = source)
            selectionEnabled(false)
        }
    }

    @Test
    fun webEditorKeepsBothSidesOfAMultilineSelectionOnCancelAndSubmit() {
        val suffix = " after\nlast line"
        val source = "one two\r\nthree four\r\nfive"
        val preview = "one two\u2028three four\u2028five"
        val committed = "one two\nthree four\nfive"
        withWindow(source, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT, suffix, EditorInfo.IME_ACTION_NONE) {
            click(R.string.tokenized_clipboard_select_all)
            expectEditor(preview = preview, suffix = suffix)
            click(R.string.tokenized_clipboard_clear_selection)
            expectEditor(suffix = suffix)
            onMain { assertEquals(PREFIX.length, editor.selectionStart) }

            click(R.string.tokenized_clipboard_select_all)
            expectEditor(preview = preview, suffix = suffix)
            val writes = recordInsertions()
            click(R.string.tokenized_clipboard_send)
            expectEditor(committed = committed, suffix = suffix)
            onMain {
                assertEquals(PREFIX.length + committed.length, editor.selectionStart)
                // ColorOS Notes starts an extra paragraph if a single write mixes text and LF.
                assertEquals(listOf("one two", "\n", "three four", "\n", "five"), writes)
            }
        }
    }

    @Test
    fun webEditorWithSendActionDoesNotReceiveAStandaloneNewline() {
        val source = "first\nsecond"
        withWindow(source, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT, imeOptions = EditorInfo.IME_ACTION_SEND) {
            click(R.string.tokenized_clipboard_select_all)
            expectEditor(preview = "first\u2028second")
            val writes = recordInsertions()
            click(R.string.tokenized_clipboard_send)
            expectEditor(committed = source)
            onMain { assertEquals(listOf(source), writes) }
        }
    }

    @Test
    fun rejectedPreviewCannotTurnFollowingTextIntoAComposition() {
        val suffix = "untouched"
        withWindow("one two", suffix = suffix) {
            onMain { editor.filters = arrayOf(InputFilter.LengthFilter(editor.length())) }
            tapFirst()
            selectionEnabled(true)
            instrumentation.waitForIdleSync()
            onMain {
                val caret = editor.selectionStart
                assertEquals(PREFIX.length, caret)
                assertEquals(PREFIX + suffix, editor.text.toString())
                // An editor may report the unchanged caret without a composing region.
                requireNotNull(runningService()).onUpdateSelection(caret, caret, caret, caret, -1, -1)
            }
            instrumentation.waitForIdleSync()
            click(R.string.tokenized_clipboard_clear_selection)
            instrumentation.waitForIdleSync()
            onMain { assertEquals(PREFIX + suffix, editor.text.toString()) }
            expectEditor(suffix = suffix)
        }
    }

    @Test
    fun losingThePreviewRangeStopsFurtherWritesUntilSelectionIsCleared() = withWindow("one two") {
        // Keep the panel open when EditText.setText restarts input.
        val resetOnFocus = AppPrefs.getInstance().keyboard.focusChangeResetKeyboard
        val original = onMain { resetOnFocus.sharedPreferences.all[resetOnFocus.key] as Boolean? }
        try {
            onMain { resetOnFocus.setValue(false) }
            tapFirst()
            expectEditor(preview = "one")
            onMain {
                editor.setText(PREFIX + "host")
                editor.setSelection(editor.length())
            }
            await("IME must see the host edit") {
                runningService()?.currentInputSelection?.start == PREFIX.length + 4
            }
            onMain {
                assertTrue(list.isShown && windows.currentWindowOrNull() is TokenizedClipboardWindow)
                tapWord(1)
            }
            instrumentation.waitForIdleSync()
            expectEditor(committed = "host")
            click(R.string.tokenized_clipboard_clear_selection)
            tapFirst()
            expectEditor(committed = "host", preview = "one")
            click(R.string.tokenized_clipboard_clear_selection)
            expectEditor(committed = "host")
        } finally {
            onMain {
                if (original == null) resetOnFocus.sharedPreferences.edit().remove(resetOnFocus.key).apply()
                else resetOnFocus.setValue(original)
            }
        }
    }

    @Test
    fun nativeEditorKeepsLineBreaksInPreviewAndCommit() {
        val source = "first line\n第二行\nthird"
        withWindow(source) {
            click(R.string.tokenized_clipboard_select_all)
            expectEditor(preview = source)
            click(R.string.tokenized_clipboard_send)
            expectEditor(committed = source)
        }
    }

    @Test
    fun holdingBottomRightWithoutMoreMovesSelectsThroughTheLastRow() = withWindow(paragraph) {
        dragToEdge(MotionEvent.ACTION_UP) {
            await("Stationary drag must reach the last word", 30_000) {
                selectedCount() == words.size && list.findViewHolderForAdapterPosition(words.lastIndex) != null
            }
            expectEditor(preview = paragraph)
        }
        expectEditor(preview = paragraph)
        click(R.string.tokenized_clipboard_send)
        expectEditor(committed = paragraph)
        selectionEnabled(false)
    }

    @Test
    fun returningToTopShrinksSelectionAndPreviewToTheFirstWord() = withWindow(paragraph) {
        dragToEdge(MotionEvent.ACTION_UP) { downTime ->
            onMain { touch(downTime, MotionEvent.ACTION_MOVE, 1f, 1f) }
            await("Holding at the top must reverse the scroll") { selectedCount() == 1 }
            expectEditor(preview = words.first())
        }
        expectEditor(preview = words.first())
    }

    @Test
    fun cancellationPreservesExistingEditorSelection() = withWindow("one two") {
        onMain { editor.setSelection(0, 3) }
        await("IME must see the host selection") {
            runningService()?.currentInputSelection?.rangeEquals(0, 3) == true
        }
        tapFirst()
        selectionEnabled(true)
        click(R.string.tokenized_clipboard_clear_selection)
        instrumentation.waitForIdleSync()
        expectEditor()
        onMain {
            assertEquals(0, editor.selectionStart)
            assertEquals(3, editor.selectionEnd)
        }
    }

    @Test
    fun movingCaretOutsidePreviewDoesNotCommitIt() = withWindow("one two") {
        tapFirst()
        expectEditor(preview = "one")
        onMain { editor.setSelection(0) }
        await("IME must see the new cursor") {
            runningService()?.currentInputSelection?.start == 0
        }
        click(R.string.tokenized_clipboard_clear_selection)
        expectEditor()
        onMain { assertEquals(0, editor.selectionStart) }
    }

    @Test
    fun leavingTheEdgeStopsScrollingAndKeepsTheWordUnderTheFinger() = withWindow(paragraph) {
        dragToEdge(MotionEvent.ACTION_UP) { downTime ->
            val count = onMain {
                val middle = list.getChildAt(list.childCount / 2)
                touch(downTime, MotionEvent.ACTION_MOVE, middle.x + middle.width / 2f, middle.y + middle.height / 2f)
                list.getChildAdapterPosition(middle) + 1
            }
            SystemClock.sleep(750)
            onMain { assertEquals(count, selectedCount()) }
            expectEditor(preview = words.take(count).joinToString(" "))
        }
    }

    @Test
    fun splittingDoesNotOverwriteOtherPreedit() = withWindow("one two") {
        val service = onMain { requireNotNull(runningService()) }
        onMain { service.updateVoiceComposingText("语音") }
        expectEditor(preview = "语音")
        tapFirst()
        click(R.string.tokenized_clipboard_clear_selection)
        onMain { windows.attachWindow(KeyboardWindow) }
        instrumentation.waitForIdleSync()
        expectEditor(preview = "语音")
        onMain { service.clearVoiceComposingText() }
        expectEditor()
    }

    @Test
    fun hidingKeyboardDiscardsMixedTextPreview() {
        val source = "当前运行已通过所有检查，工具链和签名校验步骤，唯一进行中的 Build Release APK 已持续约 8 分钟。"
        withWindow(source) {
            click(R.string.tokenized_clipboard_select_all)
            expectEditor(preview = source)
            click(R.string.tokenized_clipboard_invert_selection)
            expectEditor()
            val down = SystemClock.uptimeMillis()
            val preview = onMain {
                val first = firstWord()
                touch(down, MotionEvent.ACTION_DOWN, first.x + first.width / 2f, first.y + first.height / 2f)
                touch(down, MotionEvent.ACTION_MOVE, list.width * 0.75f, list.height / 2f)
                touch(down, MotionEvent.ACTION_UP, list.width * 0.75f, list.height / 2f)
                val last = (list.adapter as TokenizedClipboardAdapter).selectedTokens().last()
                assertTrue(last.end in 1 until source.length)
                source.take(last.end)
            }
            expectEditor(preview = preview)
            instrumentation.waitForIdleSync()
            onMain {
                editor.context.getSystemService(InputMethodManager::class.java)
                    .hideSoftInputFromWindow(editor.windowToken, 0)
            }
            await("IME did not close") { !inputView.isShown }
            expectEditor()
        }
    }

    @Test
    fun liftingMidScrollStopsSelection() = checkInterruptedDrag(MotionEvent.ACTION_UP)

    @Test
    fun cancellingMidScrollStopsSelection() = checkInterruptedDrag(MotionEvent.ACTION_CANCEL)

    private fun checkInterruptedDrag(action: Int) = withWindow(paragraph) {
        val count = dragToEdge(action) {}
        assertTrue("Gesture must end before the last row", count < words.size)
        val firstVisible = onMain { list.getChildAdapterPosition(list.getChildAt(0)) }
        val preview = words.take(count).joinToString(" ")
        expectEditor(preview = preview)
        // Allow more than two scheduled row advances to fire if the gesture leaked.
        SystemClock.sleep(750)
        onMain {
            assertEquals(count, selectedCount())
            assertEquals(firstVisible, list.getChildAdapterPosition(list.getChildAt(0)))
        }
        expectEditor(preview = preview)
        click(R.string.tokenized_clipboard_clear_selection)
        expectEditor()
    }

    private fun dragToEdge(endAction: Int, whileHeld: (Long) -> Unit): Int {
        val downTime = SystemClock.uptimeMillis()
        val initial = onMain {
            val first = firstWord()
            touch(downTime, MotionEvent.ACTION_DOWN, first.x + first.width / 2f, first.y + first.height / 2f)
            touch(downTime, MotionEvent.ACTION_MOVE)
            selectedCount()
        }
        val count: Int
        try {
            assertTrue("Need multiple rows below the viewport", initial in 2 until words.size)
            var previous = initial
            var advances = 0
            await("Selection must advance repeatedly without another MOVE") {
                val current = selectedCount()
                if (current > previous) advances++
                previous = current
                advances >= 2
            }
            whileHeld(downTime)
        } finally {
            count = onMain { selectedCount().also { touch(downTime, endAction) } }
        }
        return count
    }

    private fun touch(downTime: Long, action: Int, x: Float = list.width - 1f, y: Float = list.height - 1f) {
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
        try {
            list.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    private fun touchWord(downTime: Long, action: Int, index: Int) {
        val word = requireNotNull(list.findViewHolderForAdapterPosition(index)).itemView
        touch(
            downTime,
            action,
            word.x + word.width / 2f,
            word.y + word.height / 2f,
        )
    }

    private fun selectedCount() = (list.adapter as TokenizedClipboardAdapter).selectedTokens().size

    private fun firstWord() = requireNotNull(list.findViewHolderForAdapterPosition(0)).itemView

    private fun tapFirst() = onMain { assertTrue(firstWord().performClick()) }

    private fun tapWord(index: Int) {
        val word = requireNotNull(list.findViewHolderForAdapterPosition(index)).itemView
        assertTrue(word.performClick())
    }

    private fun button(label: Int) = inputView.allViews.filterIsInstance<ToolButton>().single {
        it.isShown && it.contentDescription == inputView.context.getString(label)
    }

    private fun click(label: Int) = onMain {
        val button = button(label)
        assertTrue(button.isEnabled && button.performClick())
    }

    private fun selectionEnabled(enabled: Boolean) = onMain {
        listOf(R.string.copy, R.string.tokenized_clipboard_clear_selection, R.string.tokenized_clipboard_send)
            .map(::button).forEach { assertEquals(it.contentDescription.toString(), enabled, it.isEnabled) }
    }

    private fun recordInsertions() = onMain {
        val writes = mutableListOf<String>()
        editor.doOnTextChanged { text, start, _, count ->
            if (count > 0) writes += requireNotNull(text).substring(start, start + count)
        }
        writes
    }

    private fun expectEditor(committed: String = "", preview: String = "", suffix: String = "") {
        val base = PREFIX + committed
        val expected = base + preview + suffix
        await("Expected '$expected' with composing text '$preview'") {
            val text = editor.text
            text.toString() == expected &&
                BaseInputConnection.getComposingSpanStart(text) == (if (preview.isEmpty()) -1 else base.length) &&
                BaseInputConnection.getComposingSpanEnd(text) == (if (preview.isEmpty()) -1 else base.length + preview.length)
        }
    }

    private fun withWindow(
        text: String,
        variation: Int = InputType.TYPE_TEXT_VARIATION_NORMAL,
        suffix: String = "",
        imeOptions: Int = EditorInfo.IME_ACTION_UNSPECIFIED,
        test: () -> Unit,
    ) {
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, GestureEditingTestActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ) as GestureEditingTestActivity
        val imm = activity.getSystemService(InputMethodManager::class.java)
        try {
            onMain {
                editor = EditText(activity).apply {
                    id = View.generateViewId()
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or variation
                    this.imeOptions = imeOptions
                    setText(PREFIX + suffix)
                    setSelection(PREFIX.length)
                }
                activity.setContentView(editor)
                editor.requestFocus()
            }
            var nextShow = 0L
            await("Real IME must bind to the editor", 25_000) {
                val service = runningService()
                if (service?.currentInputEditorInfo?.fieldId == editor.id && service.inputView?.isShown == true) {
                    inputView = requireNotNull(service.inputView)
                    true
                } else {
                    if (editor.hasWindowFocus() && SystemClock.uptimeMillis() >= nextShow) {
                        imm.showSoftInput(editor, 0)
                        nextShow = SystemClock.uptimeMillis() + 500
                    }
                    false
                }
            }
            onMain {
                windows = InputView::class.java.getDeclaredField("windowManager").apply { isAccessible = true }
                    .get(inputView) as InputWindowManager
                windows.attachWindow(TokenizedClipboardWindow(text))
            }
            await("Tokenized clipboard must lay out its first word") {
                list = inputView.allViews.filterIsInstance<RecyclerView>()
                    .singleOrNull { it.adapter is TokenizedClipboardAdapter } ?: return@await false
                list.isShown && list.findViewHolderForAdapterPosition(0)?.itemView?.isLaidOut == true
            }
            test()
        } finally {
            onMain {
                if (::windows.isInitialized && windows.currentWindowOrNull() is TokenizedClipboardWindow) {
                    windows.attachWindow(KeyboardWindow)
                }
                imm.hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
                activity.finish()
            }
        }
    }

    private fun runningService(): FcitxInputMethodService? {
        val type = Class.forName("android.app.ActivityThread")
        val thread = type.getDeclaredMethod("currentActivityThread").invoke(null)
        val services = type.getDeclaredField("mServices").apply { isAccessible = true }.get(thread) as Map<*, *>
        return services.values.filterIsInstance<FcitxInputMethodService>().firstOrNull()
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return requireNotNull(result).getOrThrow()
    }

    private fun await(message: String, timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        do {
            if (onMain(predicate)) return
            SystemClock.sleep(50)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError(message)
    }
}
