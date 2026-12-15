/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

import org.fxboomk.fcitx5.android.input.EditorSessionTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceActionSessionTest {
    private fun session(trigger: VoiceInputTrigger = VoiceInputTrigger.ToolbarTap, start: Int = 2) =
        VoiceActionSession(EditorSessionTracker(), start, trigger)

    @Test
    fun onlyToolbarSessionsOfferFinishBeforeReady() {
        val toolbar = session()
        assertEquals(
            VoiceActionState(false, false, VoiceInputTrigger.ToolbarTap, finishOnly = true),
            toolbar.preReadyState,
        )
        assertFalse(toolbar.state.finishOnly)
        val hold = session(VoiceInputTrigger.SpaceHold)
        assertNull(hold.preReadyState)
        assertFalse(hold.state.finishOnly)
    }

    @Test
    fun onlyTheLatestHypothesisAndEachFinalSegmentAreIncluded() {
        val session = session()
        assertFalse(session.state.hasText)
        assertTrue(session.updatePartial("今", 0))
        assertTrue(session.updatePartial("今天", 0))
        assertFalse(session.updatePartial(" ", 0))
        assertEquals("今天", session.snapshot(4, 4) { "前文今天" })
        assertTrue(session.finishSegment("今天", 0))
        assertTrue(session.finishSegment("今天", 0))
        assertTrue(session.updatePartial("好", 0))
        assertEquals("今天今天好", session.snapshot(7, 7) { "前文今天今天好" })
        assertTrue(session.finishSegment("晴", 0))
        assertEquals("今天今天晴", session.snapshot(7, 7) { "今天今天晴" })
        assertNull(session.partial)
    }

    @Test
    fun blankFinalClearsOnlyTheOpenSegment() {
        val session = session()
        session.updatePartial("临时", 0)
        session.finishSegment("", 0)
        assertFalse(session.state.hasText)
        assertNull(session.snapshot(2, 2) { error("no readback for empty text") })
        session.finishSegment("完成", 0)
        session.updatePartial("临时", 0)
        session.finishSegment(" ", 0)
        assertTrue(session.state.hasText)
        assertEquals("完成", session.snapshot(4, 4) { "完成" })
    }

    @Test
    fun pauseConvertsHoldToHandsFreeAndRejectsQueuedResultsAcrossResume() {
        val session = session(VoiceInputTrigger.SpaceHold)
        assertEquals(VoiceInputTrigger.SpaceHold, session.state.trigger)
        session.updatePartial("原文", 0)
        session.pause()
        assertEquals(VoiceActionState(true, true, VoiceInputTrigger.ToolbarTap), session.state)
        val pausedEpoch = session.epoch
        assertFalse(session.updatePartial("迟到", pausedEpoch))
        assertFalse(session.finishSegment("", pausedEpoch))
        assertEquals("原文", session.partial)
        assertEquals("原文", session.snapshot(4, 4) { "前文原文" })
        session.resume()
        assertEquals(VoiceActionState(false, true, VoiceInputTrigger.ToolbarTap), session.state)
        assertFalse(session.finishSegment("迟到", 0))
        assertFalse(session.updatePartial("迟到", pausedEpoch))
        assertTrue(session.finishSegment("新文", session.epoch))
        assertEquals("新文", session.snapshot(4, 4) { "前文新文" })
    }

    @Test
    fun pausedFlashAcceptsOnlyOneFinalFromEndStream() {
        val session = session()
        session.pause()
        val pausedEpoch = session.epoch
        assertFalse(session.finishSegment("迟到", pausedEpoch))
        session.beginEndStream()
        assertTrue(session.paused)
        assertFalse(session.finishSegment("排队中", pausedEpoch))
        assertFalse(session.updatePartial("中间结果", session.epoch))
        assertFalse(session.finishSegment(" ", session.epoch))
        assertTrue(session.finishSegment("全文", session.epoch))
        assertFalse(session.finishSegment("全文", session.epoch))
        assertNull(session.partial)
        assertEquals("全文", session.snapshot(4, 4) { "前文全文" })
    }

    @Test
    fun pausedFinishFreezesOnceEvenIfEndStreamReturnsAnotherFinalThenFails() {
        val session = session()
        session.finishSegment("前段", 0)
        session.updatePartial("预览", 0)
        session.pause()
        assertTrue(session.freezePartial())
        SessionBoundVoiceFinish(
            isCurrent = { true },
            endStream = {
                session.beginEndStream()
                assertFalse(session.finishSegment("修订", session.epoch))
                error("endStream failed")
            },
            armWatchdog = { error("no watchdog after failure") },
            onFailure = {
                assertFalse(session.freezePartial())
                assertNull(session.partial)
                assertEquals("前段预览", session.snapshot(6, 6) { "前段预览" })
                session.clearText()
            },
        ).complete()
        assertFalse(session.state.hasText)
        assertFalse(session.finishSegment("过期", session.epoch))
    }

    @Test
    fun pausedFinalClosesTheFrozenPreviewOnlyOnResume() {
        val session = session()
        session.updatePartial("甲", 0)
        session.pause()
        val pausedEpoch = session.epoch
        assertFalse(session.finishSegment("甲", pausedEpoch))
        assertFalse(session.finishSegment("迟到的修订", pausedEpoch))
        assertEquals("甲", session.partial)
        assertEquals("甲", session.snapshot(3, 3) { "前文甲" })
        assertTrue(session.resume())
        assertNull(session.partial)
        assertTrue(session.updatePartial("乙", session.epoch))
        assertFalse(session.finishSegment("过期", pausedEpoch))
        assertEquals("甲乙", session.snapshot(4, 4) { "前文甲乙" })
        assertNull(session.snapshot(4, 4) { "前文丙乙" })
        assertTrue(session.finishSegment("乙", session.epoch))
        assertEquals("甲乙", session.snapshot(4, 4) { "甲乙" })
    }

    @Test
    fun aBoundaryAllowsRepeatedTextButAnOpenSegmentKeepsGrowing() {
        val session = session()
        session.updatePartial("今", 0)
        session.pause()
        assertFalse(session.finishSegment("过期", 0))
        assertFalse(session.resume())
        session.updatePartial("今天", session.epoch)
        assertEquals("今天", session.snapshot(4, 4) { "今天" })
        session.pause()
        assertFalse(session.finishSegment("今天", session.epoch))
        session.resume()
        assertTrue(session.finishSegment("今天", session.epoch))
        assertEquals("今天今天", session.snapshot(6, 6) { "今天今天" })
    }

    @Test
    fun toolbarPauseAndResumeKeepExistingSegmentsAndLatestPartial() {
        val session = session()
        session.finishSegment("已确认", 0)
        session.updatePartial("继续", 0)
        repeat(2) {
            session.pause()
            assertEquals("已确认继续", session.snapshot(7, 7) { "已确认继续" })
            assertEquals(VoiceInputTrigger.ToolbarTap, session.state.trigger)
            session.resume()
            assertFalse(session.state.paused)
        }
    }

    @Test
    fun warmConnectionDoesNotRetainTextAfterTeardown() {
        val session = session()
        session.finishSegment("完成", 0)
        session.updatePartial("临时", 0)
        session.clearText()
        assertNull(session.partial)
        assertFalse(session.state.hasText)
        assertNull(session.snapshot(6, 6) { error("no readback after teardown") })
    }

    @Test
    fun readbackMustMatchCursorAndSuffixAndDoesNotSupplyTheActionText() {
        val session = session()
        session.updatePartial("好🌱", 0)
        assertNull(session.snapshot(4, 4) { error("moved cursor") })
        assertNull(session.snapshot(5, 6) { error("text selected") })
        assertNull(session.snapshot(5, 5) { null })
        assertNull(session.snapshot(5, 5) { "🌱" })
        assertNull(session.snapshot(5, 5) { "好🌱后文" })
        assertEquals("好🌱", session.snapshot(5, 5) { length ->
            assertEquals(3, length)
            "其他私人内容好🌱"
        })
        val invalid = this.session(start = -1)
        invalid.updatePartial("好", 0)
        assertFalse(invalid.state.hasText)
        invalid.finishSegment("好", 0)
        assertFalse(invalid.state.hasText)
        assertNull(invalid.snapshot(0, 0) { error("invalid start cursor") })
    }
}
