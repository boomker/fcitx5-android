/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input

import org.junit.Assert.assertEquals
import org.junit.Test

class LandscapeKeyboardLayoutPolicyTest {
    @Test
    fun landscapeInitialDimensionsReusePortraitSizeUnlessASeparateValueExists() {
        assertEquals(480, LandscapeKeyboardLayoutPolicy.initialFloatingDimension(
            orientationSpecificDimension = 0,
            portraitDimension = 480,
            minDimension = 100,
            maxDimension = 850,
        ))
        assertEquals(320, LandscapeKeyboardLayoutPolicy.initialFloatingDimension(
            orientationSpecificDimension = 0,
            portraitDimension = 320,
            minDimension = 100,
            maxDimension = 850,
        ))
        assertEquals(620, LandscapeKeyboardLayoutPolicy.initialFloatingDimension(
            orientationSpecificDimension = 620,
            portraitDimension = 480,
            minDimension = 100,
            maxDimension = 850,
        ))
        assertEquals(850, LandscapeKeyboardLayoutPolicy.initialFloatingDimension(
            orientationSpecificDimension = 920,
            portraitDimension = 480,
            minDimension = 100,
            maxDimension = 850,
        ))
    }

    @Test
    fun manualLandscapeResizeCanUseTheAvailableHeightBeyondTheCompactDefault() {
        assertEquals(850, LandscapeKeyboardLayoutPolicy.maxFloatingHeight(
            screenHeight = 1_000,
            minHeight = 100,
            isLandscape = true,
            portraitBottomMargin = 80,
            landscapeTopBarHeight = 100,
            landscapeBottomPadding = 50,
        ))
    }

    @Test
    fun portraitDefaultDimensionsAreClampedOnlyToTheAvailableRange() {
        assertEquals(250, LandscapeKeyboardLayoutPolicy.initialFloatingDimension(
            orientationSpecificDimension = 0,
            portraitDimension = 250,
            minDimension = 100,
            maxDimension = 920,
        ))
    }

    @Test
    fun keepsTheMinimumFloatingHeightOnShortDisplays() {
        assertEquals(100, LandscapeKeyboardLayoutPolicy.maxFloatingHeight(
            screenHeight = 150,
            minHeight = 100,
            isLandscape = true,
            portraitBottomMargin = 80,
            landscapeTopBarHeight = 100,
            landscapeBottomPadding = 50,
        ))
    }

    @Test
    fun halvesOnlyTheRequestedSystemInsetAndPreservesTheNavigationBar() {
        assertEquals(24, LandscapeKeyboardLayoutPolicy.bottomInset(
            reportedBottomInset = 48,
            navigationBarInset = 0,
            shorten = true,
        ))
        assertEquals(124, LandscapeKeyboardLayoutPolicy.bottomInset(
            reportedBottomInset = 124,
            navigationBarInset = 72,
            shorten = false,
        ))
        assertEquals(62, LandscapeKeyboardLayoutPolicy.bottomInset(
            reportedBottomInset = 124,
            navigationBarInset = 0,
            shorten = true,
        ))
        assertEquals(80, LandscapeKeyboardLayoutPolicy.bottomInset(
            reportedBottomInset = 124,
            navigationBarInset = 80,
            shorten = true,
        ))
    }

    @Test
    fun portraitFloatingKeyboardCanShortenItsSystemInsetWithoutAffectingDockedKeyboard() {
        assertEquals(40, LandscapeKeyboardLayoutPolicy.bottomInset(
            reportedBottomInset = 80,
            navigationBarInset = 0,
            shorten = true,
        ))
        assertEquals(80, LandscapeKeyboardLayoutPolicy.bottomInset(
            reportedBottomInset = 80,
            navigationBarInset = 0,
            shorten = false,
        ))
    }

    @Test
    fun enforcesLandscapeCornerRadiusWithoutChangingPortraitSettings() {
        assertEquals(10f, LandscapeKeyboardLayoutPolicy.topCornerRadius(0f, 10f, true), 0f)
        assertEquals(18f, LandscapeKeyboardLayoutPolicy.topCornerRadius(18f, 10f, true), 0f)
        assertEquals(0f, LandscapeKeyboardLayoutPolicy.topCornerRadius(0f, 10f, false), 0f)
    }
}
