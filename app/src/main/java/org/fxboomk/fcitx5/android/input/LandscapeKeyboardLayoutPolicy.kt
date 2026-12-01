/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input

import kotlin.math.max

internal object LandscapeKeyboardLayoutPolicy {
    fun initialFloatingDimension(
        orientationSpecificDimension: Int,
        portraitDimension: Int,
        minDimension: Int,
        maxDimension: Int,
    ): Int {
        val preferred = orientationSpecificDimension.takeIf { it > 0 } ?: portraitDimension
        val minimum = minDimension.coerceAtLeast(0)
        return preferred.coerceIn(minimum, maxOf(maxDimension, minimum))
    }

    fun maxFloatingHeight(
        screenHeight: Int,
        minHeight: Int,
        isLandscape: Boolean,
        portraitBottomMargin: Int,
        landscapeTopBarHeight: Int,
        landscapeBottomPadding: Int,
    ): Int {
        val maxHeight = if (isLandscape) {
            screenHeight.coerceAtLeast(0) -
                landscapeTopBarHeight.coerceAtLeast(0) - landscapeBottomPadding.coerceAtLeast(0)
        } else {
            screenHeight - portraitBottomMargin
        }
        return max(maxHeight, minHeight.coerceAtLeast(0))
    }

    fun bottomInset(
        reportedBottomInset: Int,
        navigationBarInset: Int,
        shorten: Boolean,
    ): Int {
        val navigation = navigationBarInset.coerceAtLeast(0)
        val reported = reportedBottomInset.coerceAtLeast(0)
        if (!shorten) return reported
        return max(navigation, reported / 2)
    }

    fun topCornerRadius(
        configuredRadius: Float,
        minLandscapeRadius: Float,
        isLandscape: Boolean,
    ): Float {
        val radius = configuredRadius.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
        if (!isLandscape) return radius
        val minRadius = minLandscapeRadius.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
        return max(radius, minRadius)
    }
}
