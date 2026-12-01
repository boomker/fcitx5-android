/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.data.prefs

import org.fxboomk.fcitx5.android.utils.DeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitKeyboardPolicyTest {
    @Test
    fun phonesDoNotAutomaticallySplitEvenWhenLandscapeWidthExceedsTheThreshold() {
        for (deviceType in listOf(DeviceType.SMALL_PHONE, DeviceType.PHONE, DeviceType.LARGE_PHONE)) {
            assertFalse(
                shouldUseSplitKeyboardAutomatically(
                    enabled = true,
                    deviceType = deviceType,
                    keyboardWidthDp = 900,
                    thresholdDp = 500,
                )
            )
        }
    }

    @Test
    fun largeScreensSplitOnlyWhenEnabledAndTheKeyboardWidthReachesTheThreshold() {
        assertFalse(
            shouldUseSplitKeyboardAutomatically(
                enabled = true,
                deviceType = DeviceType.TABLET,
                keyboardWidthDp = 599,
                thresholdDp = 600,
            )
        )
        assertTrue(
            shouldUseSplitKeyboardAutomatically(
                enabled = true,
                deviceType = DeviceType.TABLET,
                keyboardWidthDp = 600,
                thresholdDp = 600,
            )
        )
        assertTrue(
            shouldUseSplitKeyboardAutomatically(
                enabled = true,
                deviceType = DeviceType.FOLDABLE,
                keyboardWidthDp = 800,
                thresholdDp = 600,
            )
        )
        assertFalse(
            shouldUseSplitKeyboardAutomatically(
                enabled = false,
                deviceType = DeviceType.TABLET,
                keyboardWidthDp = 800,
                thresholdDp = 600,
            )
        )
    }

    @Test
    fun recommendationsKeepPhoneThresholdAboveTypicalLandscapeWidth() {
        assertEquals(600, recommendedSplitKeyboardThresholdDp(DeviceType.TABLET))
        assertEquals(600, recommendedSplitKeyboardThresholdDp(DeviceType.FOLDABLE))
        assertEquals(900, recommendedSplitKeyboardThresholdDp(DeviceType.LARGE_PHONE))
        assertEquals(900, recommendedSplitKeyboardThresholdDp(DeviceType.SMALL_PHONE))
        assertEquals(900, recommendedSplitKeyboardThresholdDp(DeviceType.PHONE))
    }

    @Test
    fun legacyDeviceDefaultsUpgradeWhileCustomizedThresholdsStayUntouched() {
        assertEquals(600, resolveSplitKeyboardThresholdDp(DeviceType.TABLET, 420))
        assertEquals(600, resolveSplitKeyboardThresholdDp(DeviceType.FOLDABLE, 440))
        assertEquals(900, resolveSplitKeyboardThresholdDp(DeviceType.LARGE_PHONE, 520))
        assertEquals(900, resolveSplitKeyboardThresholdDp(DeviceType.SMALL_PHONE, 500))
        assertEquals(900, resolveSplitKeyboardThresholdDp(DeviceType.PHONE, 470))
        assertEquals(475, resolveSplitKeyboardThresholdDp(DeviceType.PHONE, 475))
    }

    @Test
    fun smartDefaultsUseTheRecommendedThreshold() {
        DeviceType.entries.forEach { deviceType ->
            val (enabled, threshold) = SmartDefaultInitializer.getSmartDefaults(deviceType)
            assertTrue("Split setting remains user-controlled for $deviceType", enabled)
            assertEquals(recommendedSplitKeyboardThresholdDp(deviceType), threshold)
        }
    }
}
