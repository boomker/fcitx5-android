/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhysicalCandidateBarLayoutTest {
    private fun collapsed(
        keyboardWindow: Boolean = true,
        adjusting: Boolean = false,
        buttonsOverlay: Boolean = false,
        voicePanel: Boolean = false,
    ) = shouldCollapsePhysicalKeyboardWindow(
        isKeyboardWindow = keyboardWindow,
        isAdjustingMode = adjusting,
        isButtonsAdjustingOverlayVisible = buttonsOverlay,
        isVoiceActionPanelVisible = voicePanel,
    )

    @Test
    fun voicePanelKeepsItsTouchAreaUntilHidden() {
        assertFalse(collapsed(voicePanel = true))
        assertTrue(collapsed(voicePanel = false))
    }

    @Test
    fun hidingVoicePanelPreservesOtherWindowsAndAdjustmentModes() {
        assertFalse(collapsed(keyboardWindow = false))
        assertFalse(collapsed(adjusting = true))
        assertFalse(collapsed(buttonsOverlay = true))
    }
}
