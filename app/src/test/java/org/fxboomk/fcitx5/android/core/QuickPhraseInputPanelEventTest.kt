/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickPhraseInputPanelEventTest {
    @Test
    fun legacyPanelsRemainOrdinaryWithAndWithoutSyllables() {
        val legacy = arrayOf<Any>(
            FormattedText.Empty, FormattedText.Empty, FormattedText.Empty,
            emptyArray<CandidateAction>()
        )
        val withSyllables = arrayOf<Any>(*legacy, emptyArray<CandidateAction>())
        for (params in listOf(legacy, withSyllables)) {
            val panel = FcitxEvent.create(FcitxEvent.EventType.InputPanel.ordinal, params)
                as FcitxEvent.InputPanelEvent
            assertFalse(panel.data.quickPhraseActive)
        }
    }

    @Test
    fun quickPhraseModeTransitionIsPartOfPanelIdentity() {
        val payload = arrayOf<Any>(
            FormattedText.Empty, FormattedText.Empty, FormattedText.Empty,
            emptyArray<CandidateAction>(), emptyArray<CandidateAction>(), true
        )
        val active = (FcitxEvent.create(FcitxEvent.EventType.InputPanel.ordinal, payload)
            as FcitxEvent.InputPanelEvent).data
        val ordinary = active.copy(quickPhraseActive = false)
        assertTrue(active.quickPhraseActive)
        assertNotEquals(active, ordinary)
        assertNotEquals(active.hashCode(), ordinary.hashCode())
        assertEquals(active, active.copy())
    }
}
