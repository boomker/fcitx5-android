/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.predict

import android.view.inputmethod.InputConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class VoiceTextTargetTest {
    private var before: String? = "12345678你好"
    private var selected: String? = null
    private var after: String? = "后文"
    private var reads = 0
    private val editor = Proxy.newProxyInstance(
        InputConnection::class.java.classLoader, arrayOf(InputConnection::class.java),
    ) { _, method, args ->
        reads++
        when (method.name) {
            "getSelectedText" -> selected
            "getTextBeforeCursor" -> before?.takeLast(minOf(8, args[0] as Int))
            "getTextAfterCursor" -> after?.take(minOf(8, args[0] as Int))
            else -> error("Unexpected editor call ${method.name}")
        }
    } as InputConnection

    private fun preview() = editor.readVoiceTextSnapshot("你好", 10, 10, 20_000)

    @Test
    fun preflightRequiresReadableContextAndExactDictation() {
        after = null
        assertNull(preview())
        after = ""
        selected = "你好"
        assertNull(preview())
        selected = null
        before = null
        assertNull(preview())
        before = "12345678其他"
        assertNull(preview())
    }

    @Test
    fun confirmationUsesOnlyThePrefixWindowCapturedAtTheCaret() {
        val target = requireNotNull(preview())
        assertEquals(SelectedAiText("你好", 8, 10, "345678", "后文"), target)
        before = "12345678"
        selected = "你好"
        fun confirm() = editor.readVoiceTextSnapshot("你好", 8, 10, 20_000, target)
        assertEquals(target, confirm())
        before = "12345679"
        assertNotEquals(target, confirm())
        before = "12345678"
        after = "后文变更"
        assertNotEquals(target, confirm())
        after = "后文"
        selected = "你们"
        assertNull(confirm())
    }

    @Test
    fun onlyVoicePartialsSkipEditorReadsAndStillRequireTheSameCaret() {
        val target = requireNotNull(preview())
        reads = 0
        repeat(100) {
            assertTrue(target.matchesSelectionTarget(10, 10, voice = true, partial = true) { preview() })
        }
        assertEquals(0, reads)
        assertFalse(target.matchesSelectionTarget(9, 9, voice = true, partial = true) { preview() })
        assertFalse(target.matchesSelectionTarget(8, 10, voice = true, partial = true) { preview() })
        assertEquals(0, reads)
        before = "12345679你好"
        assertFalse(target.matchesSelectionTarget(10, 10, voice = true, partial = false) { preview() })
        assertTrue(reads > 0)
        assertFalse(target.matchesSelectionTarget(8, 10, voice = false, partial = true) { target.copy(after = "改") })
    }
}
