/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fxboomk.fcitx5.android.input.keyboard

import android.content.Context
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.SparseIntArray
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import android.widget.TextView
import androidx.annotation.CallSuper
import androidx.annotation.Keep
import androidx.annotation.DrawableRes
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.Guideline
import androidx.core.view.allViews
import androidx.core.view.children
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.fxboomk.fcitx5.android.core.FcitxKeyMapping
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.InputMethodEntry
import org.fxboomk.fcitx5.android.core.KeyState
import org.fxboomk.fcitx5.android.core.KeyStates
import org.fxboomk.fcitx5.android.core.KeySym
import org.fxboomk.fcitx5.android.core.ScancodeMapping
import org.fxboomk.fcitx5.android.data.InputFeedbacks
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.data.prefs.ManagedPreference
import org.fxboomk.fcitx5.android.data.prefs.SplitKeyboardStateManager
import org.fxboomk.fcitx5.android.data.theme.Theme
import org.fxboomk.fcitx5.android.input.keyboard.CustomGestureView.GestureType
import org.fxboomk.fcitx5.android.input.keyboard.CustomGestureView.OnGestureListener
import org.fxboomk.fcitx5.android.input.keyboard.CustomGestureView.SwipeAxis
import org.fxboomk.fcitx5.android.input.popup.PopupAction
import org.fxboomk.fcitx5.android.input.popup.PopupActionListener
import org.fxboomk.fcitx5.android.input.config.KeyIconIds
import org.fxboomk.fcitx5.android.input.config.KeyIconThemeStore
import org.fxboomk.fcitx5.android.utils.DeviceInfoCollector

// Import Macro types
import org.fxboomk.fcitx5.android.input.keyboard.MacroAction
import org.fxboomk.fcitx5.android.input.keyboard.MacroStep
import org.fxboomk.fcitx5.android.input.keyboard.KeyRef
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.above
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.leftOfParent
import splitties.views.dsl.constraintlayout.leftToRightOf
import splitties.views.dsl.constraintlayout.rightOfParent
import splitties.views.dsl.constraintlayout.rightToLeftOf
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.add
import splitties.views.imageResource
import splitties.views.dsl.core.matchParent
import timber.log.Timber
import kotlin.math.absoluteValue
import kotlin.math.roundToInt

abstract class BaseKeyboard(
    context: Context,
    protected var theme: Theme,
    private val layoutProvider: (Theme) -> List<List<KeyDef>>
) : ConstraintLayout(context) {

    private val keyLayout: List<List<KeyDef>>
        get() = layoutProvider(theme)
    var keyActionListener: KeyActionListener? = null

    private val prefs = AppPrefs.getInstance()
    private val splitKeyboardManager = SplitKeyboardStateManager.getInstance()
    private val cachedMacroScancodes = SparseIntArray(64)
    private val shiftKeyCode = KeyEvent.KEYCODE_SHIFT_LEFT
    private val shiftScanCode by lazy { mapFcitxToScanCode("Shift_L", shiftKeyCode) }

    private val popupOnKeyPress by prefs.keyboard.popupOnKeyPress
    private val expandKeypressArea by prefs.keyboard.expandKeypressArea
    private val swipeSymbolDirection by prefs.keyboard.swipeSymbolDirection

    private val spaceKeys = mutableListOf<KeyView>()

    private val vivoKeypressWorkaround by prefs.advanced.vivoKeypressWorkaround

    private val hapticOnRepeat by prefs.keyboard.hapticOnRepeat

    var popupActionListener: PopupActionListener? = null

    private val selectionSwipeThreshold = dp(10f)
    private val inputSwipeThreshold = dp(36f)

    // a rather large threshold effectively disables swipe of the direction
    private val disabledSwipeThreshold = dp(800f)

    private val bounds = Rect()
    private lateinit var keyRows: List<ConstraintLayout>
    protected var horizontalGapScale = 1f
        private set
    private var composing = false
    private var useFloatingGboardSideKeyStyle = false

    private var backspaceClearPopup: PopupWindow? = null
    private var backspaceClearTriggered = false

    private data class GestureBaseline(
        val swipeEnabled: Boolean,
        val swipeRepeatEnabled: Boolean,
        val swipeThresholdX: Float,
        val swipeThresholdY: Float,
        val onGestureListener: OnGestureListener?
    )

    private data class ComposeAwareKey(
        val baseDef: KeyDef,
        var keyView: KeyView,
        var baseline: GestureBaseline
    )

    private val composeAwareKeys = mutableListOf<ComposeAwareKey>()

    private var lastSplitLandscapeState = false

    @Keep
    private val splitStateChangeListener = SplitKeyboardStateManager.OnSplitStateChangeListener { shouldSplit ->
        // Only reload if split state actually changed
        if (shouldSplit != lastSplitLandscapeState) {
            lastSplitLandscapeState = shouldSplit
            reloadLayout()
            reapplyTextScale()
            requestLayout()
            updateBounds()
        }
    }

    private class TouchTarget(val view: KeyView, val hitRect: Rect)

    /**
     * HashMap of [PointerId (Int)][MotionEvent.getPointerId] to [TouchTarget]
     * for custom touch event dispatching.
     */
    private val touchTargets = hashMapOf<Int, TouchTarget>()

    private fun releaseAllTouchTargets() {
        // Framework-dispatched space presses never enter the Vivo target map.
        spaceKeys.forEach { it.cancelGestures() }
        touchTargets.forEach {
            val keyView = it.value.view
            if (keyView !in spaceKeys) keyView.cancelGestures()
            onPopupAction(PopupAction.DismissAction(keyView.id))
        }
        touchTargets.clear()
    }

    /**
     * Find a key view by its type tag. Returns the first matching view or null if not found.
     */
    protected inline fun <reified T : View> findKeyViewById(tagId: Int): T? {
        return allViews.firstOrNull { it.tag == tagId && it is T } as? T
    }

    // reloadLayout creates keys during initialization and reads this value.
    protected var currentTextScale = 1.0f
        private set

    init {
        isMotionEventSplittingEnabled = true
        reloadLayout()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        splitKeyboardManager.registerListener(splitStateChangeListener)
        splitStateChangeListener.onSplitStateChanged(splitKeyboardManager.shouldUseSplitKeyboard(width))
    }

    override fun onDetachedFromWindow() {
        releaseAllTouchTargets()
        splitKeyboardManager.unregisterListener(splitStateChangeListener)
        super.onDetachedFromWindow()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (!::keyRows.isInitialized) return
        alignMainLabels()
    }

    private fun alignMainLabels() {
        AltTextKeyView.alignRemainingSpaceMainLabels(
            keyRows.flatMap { row -> row.children.filterIsInstance<AltTextKeyView>() }
        )
    }

    protected open fun reloadLayout() {
        dismissBackspaceClearPopup()
        releaseAllTouchTargets()
        removeAllViews()
        spaceKeys.clear()
        composeAwareKeys.clear()

        val splitKeyboard = splitKeyboardManager.shouldUseSplitKeyboard(width)
        lastSplitLandscapeState = splitKeyboard
        val rowHeightFractions = resolveRowHeightFractions(keyLayout)
        keyRows = keyLayout.map { row ->
            val keyViews = row.map(::createKeyView).apply {
                // Batch set fonts for all key views in this row using setFontTypeFace()
                // to properly apply custom fonts from FontProviders
                // Note: Check AltTextKeyView before TextKeyView since AltTextKeyView is a subclass of TextKeyView
                forEach { keyView ->
                    when (keyView) {
                        is AltTextKeyView -> {
                            keyView.mainText.setFontTypeFace("key_main_font")
                            keyView.altText.setFontTypeFace("key_alt_font")
                            keyView.altText1.setFontTypeFace("key_alt_font")
                        }
                        is TextKeyView -> keyView.mainText.setFontTypeFace("key_main_font")
                    }
                }
            }
            val rowView = if (splitKeyboard) {
                buildSplitRow(row, keyViews)
            } else {
                buildRegularRow(row, keyViews)
            }
            rowView.isMotionEventSplittingEnabled = true
            rowView
        }
        keyRows.forEachIndexed { index, row ->
            add(row, lParams(matchParent, 0) {
                if (index == 0) topOfParent()
                else below(keyRows[index - 1])
                if (index == keyRows.size - 1) bottomOfParent()
                else above(keyRows[index + 1])
                centerHorizontally()
                matchConstraintPercentHeight = rowHeightFractions.getOrElse(index) { 1f / keyRows.size.coerceAtLeast(1) }
            })
        }
    }

    private fun resolveRowHeightFractions(layout: List<List<KeyDef>>): List<Float> {
        if (layout.isEmpty()) return emptyList()
        val multipliers = layout.map { row ->
            row.maxOfOrNull { it.appearance.rowHeightMultiplier.coerceAtLeast(0.1f) } ?: 1f
        }
        val total = multipliers.sum().takeIf { it > 0f } ?: return List(layout.size) { 1f / layout.size }
        return multipliers.map { it / total }
    }

    private fun splitGapPercent(): Float {
        return splitKeyboardManager.getSplitGapPercent()
    }

    private fun resolveRowWidths(row: List<KeyDef>): List<Float> {
        if (row.isEmpty()) return emptyList()
        val fixedSum = row.sumOf { def ->
            val width = def.appearance.percentWidth
            if (width > 0f) width.toDouble() else 0.0
        }.toFloat()
        val flexCount = row.count { it.appearance.percentWidth <= 0f }
        val remaining = (1f - fixedSum).coerceAtLeast(0f)
        val flexWidth = if (flexCount > 0) remaining / flexCount else 0f
        val widths = row.map { def ->
            val width = def.appearance.percentWidth
            if (width > 0f) width else flexWidth
        }
        val sum = widths.sum()
        return if (sum > 0f) {
            widths.map { it / sum }
        } else {
            val equal = 1f / widths.size
            widths.map { equal }
        }
    }

    private fun chooseSplitIndex(row: List<KeyDef>, normalizedWidths: List<Float>): Int {
        if (row.size <= 1) return 0
        val candidates = (0 until row.lastIndex)
        var prefix = 0f
        var bestIndex = 0
        var bestDistance = Float.MAX_VALUE
        candidates.forEach { i ->
            prefix += normalizedWidths[i]
            val distance = kotlin.math.abs(prefix - 0.5f)
            if (distance < bestDistance) {
                bestDistance = distance
                bestIndex = i
            }
        }

        val spaceIndex = row.indexOfFirst { it is SpaceKey || it is MiniSpaceKey }
        if (spaceIndex in 1 until row.lastIndex) {
            val aroundSpaceCandidates = listOf(spaceIndex - 1, spaceIndex)
                .filter { it in 0 until row.lastIndex }
            var running = 0f
            val prefixByBoundary = HashMap<Int, Float>(row.size)
            for (i in 0 until row.lastIndex) {
                running += normalizedWidths[i]
                prefixByBoundary[i] = running
            }
            aroundSpaceCandidates.forEach { index ->
                val p = prefixByBoundary[index] ?: return@forEach
                val d = kotlin.math.abs(p - 0.5f)
                if (d <= bestDistance + 0.06f) {
                    bestDistance = d
                    bestIndex = index
                }
            }
        }
        return bestIndex
    }

    private fun buildSplitRow(row: List<KeyDef>, keyViews: List<KeyView>): ConstraintLayout = constraintLayout {
        if (row.isEmpty()) return@constraintLayout
        val gap = splitGapPercent()
        val normalizedWidths = resolveRowWidths(row)

        val bridgeIndex = row.indexOfFirst { it is SpaceKey || it is MiniSpaceKey }
            .takeIf { it in 1 until row.lastIndex }
        if (bridgeIndex != null) {
            val minSideReach = 0.06f
            val bridgeMinWidth = (gap + minSideReach * 2f).coerceAtMost(0.75f)
            val bridgeMaxWidth = 0.75f
            val splitScale = (1f - gap).coerceIn(0.40f, 0.95f)

            val leftIndices = 0 until bridgeIndex
            val rightIndices = (bridgeIndex + 1)..keyViews.lastIndex

            val nonBridgeIndices = row.indices.filter { it != bridgeIndex }
            val preferredNormalWidths = nonBridgeIndices.mapNotNull { index ->
                val width = row[index].appearance.percentWidth
                if (width > 0f && row[index] !is SpaceKey && row[index] !is MiniSpaceKey) width else null
            }
            val fallbackWidths = nonBridgeIndices.mapNotNull { index ->
                val width = row[index].appearance.percentWidth
                if (width > 0f) width else null
            }
            val referenceNormalWidth = when {
                preferredNormalWidths.isNotEmpty() -> preferredNormalWidths.sum() / preferredNormalWidths.size
                fallbackWidths.isNotEmpty() -> fallbackWidths.sum() / fallbackWidths.size
                else -> 1f / row.size.coerceAtLeast(1)
            }

            val desiredNonBridgeWidths = mutableMapOf<Int, Float>()
            nonBridgeIndices.forEach { index ->
                val width = row[index].appearance.percentWidth
                val baseWidth = if (width > 0f) width else referenceNormalWidth
                desiredNonBridgeWidths[index] = baseWidth * splitScale
            }

            val assignedNonBridgeWidths = desiredNonBridgeWidths.toMutableMap()
            fun sumAssigned(): Float = assignedNonBridgeWidths.values.sum().coerceIn(0f, 1f)

            val flexIndices = nonBridgeIndices.filter { row[it].appearance.percentWidth <= 0f }
            val fixedIndices = nonBridgeIndices.filter { row[it].appearance.percentWidth > 0f }

            var overflowForMinBridge = (sumAssigned() + bridgeMinWidth - 1f).coerceAtLeast(0f)
            if (overflowForMinBridge > 0f && flexIndices.isNotEmpty()) {
                val flexSum = flexIndices.sumOf { (assignedNonBridgeWidths[it] ?: 0f).toDouble() }.toFloat()
                if (flexSum > 0f) {
                    val reduce = overflowForMinBridge.coerceAtMost(flexSum)
                    flexIndices.forEach { index ->
                        val current = assignedNonBridgeWidths[index] ?: 0f
                        assignedNonBridgeWidths[index] = current - reduce * (current / flexSum)
                    }
                    overflowForMinBridge = (sumAssigned() + bridgeMinWidth - 1f).coerceAtLeast(0f)
                }
            }
            if (overflowForMinBridge > 0f && fixedIndices.isNotEmpty()) {
                val fixedSum = fixedIndices.sumOf { (assignedNonBridgeWidths[it] ?: 0f).toDouble() }.toFloat()
                if (fixedSum > 0f) {
                    fixedIndices.forEach { index ->
                        val current = assignedNonBridgeWidths[index] ?: 0f
                        assignedNonBridgeWidths[index] = current - overflowForMinBridge * (current / fixedSum)
                    }
                }
            }

            var bridgeWidth = (1f - sumAssigned()).coerceAtLeast(bridgeMinWidth)
            if (bridgeWidth > bridgeMaxWidth) {
                val extra = bridgeWidth - bridgeMaxWidth
                val growTargets = if (flexIndices.isNotEmpty()) flexIndices else fixedIndices
                val targetSum = growTargets.sumOf { (assignedNonBridgeWidths[it] ?: 0f).toDouble() }.toFloat()
                if (targetSum > 0f) {
                    growTargets.forEach { index ->
                        val current = assignedNonBridgeWidths[index] ?: 0f
                        assignedNonBridgeWidths[index] = current + extra * (current / targetSum)
                    }
                }
                bridgeWidth = bridgeMaxWidth
            }

            keyViews.forEachIndexed { index, view ->
                add(view, lParams {
                    centerVertically()
                    matchConstraintPercentWidth = if (index == bridgeIndex) {
                        bridgeWidth
                    } else {
                        assignedNonBridgeWidths[index] ?: 0f
                    }
                    if (index == 0) {
                        leftOfParent()
                    } else {
                        leftToRightOf(keyViews[index - 1])
                    }
                    if (index == keyViews.lastIndex) {
                        rightOfParent()
                    } else {
                        rightToLeftOf(keyViews[index + 1])
                    }
                })
            }
            return@constraintLayout
        }

        val splitIndex = chooseSplitIndex(row, normalizedWidths)
        val sideCapacity = ((1f - gap) / 2f).coerceAtLeast(0.05f)

        val leftIndices = 0..splitIndex
        val rightIndices = (splitIndex + 1)..keyViews.lastIndex

        fun adjustedSideWidths(indices: IntRange): Map<Int, Float> {
            if (indices.isEmpty()) return emptyMap()
            val base = indices.associateWith { normalizedWidths[it] }
            val flexible = indices.filter { row[it].appearance.percentWidth <= 0f }
            val fixed = indices.filter { row[it].appearance.percentWidth > 0f }

            val fixedSum = fixed.sumOf { (base[it] ?: 0f).toDouble() }.toFloat()
            val flexSum = flexible.sumOf { (base[it] ?: 0f).toDouble() }.toFloat()
            val total = (fixedSum + flexSum).coerceAtLeast(0.0001f)

            // Side without flexible keys: just scale proportionally to side capacity.
            if (flexible.isEmpty()) {
                val ratio = sideCapacity / total
                return base.mapValues { (_, w) -> w * ratio }
            }

            // Keep at least part of side capacity for flexible keys (e.g. Space)
            // to avoid "space key too tiny" when gap is large.
            val minFlexShare = (0.30f + (gap - 0.20f) * 0.80f).coerceIn(0.30f, 0.55f)
            val targetFlex = maxOf(
                sideCapacity * minFlexShare,
                (sideCapacity - fixedSum).coerceAtLeast(0f)
            ).coerceAtMost(sideCapacity)
            val targetFixed = (sideCapacity - targetFlex).coerceAtLeast(0f)

            val fixedScale = if (fixedSum > 0f) targetFixed / fixedSum else 0f
            val result = mutableMapOf<Int, Float>()
            fixed.forEach { idx ->
                result[idx] = (base[idx] ?: 0f) * fixedScale
            }
            val flexScale = if (flexSum > 0f) targetFlex / flexSum else 0f
            flexible.forEach { idx ->
                result[idx] = (base[idx] ?: 0f) * flexScale
            }
            return result
        }

        val leftAdjusted = adjustedSideWidths(leftIndices)
        val rightAdjusted = adjustedSideWidths(rightIndices)

        val leftGuide = Guideline(context).apply {
            id = View.generateViewId()
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                orientation = LayoutParams.VERTICAL
                guidePercent = (0.5f - gap / 2f).coerceIn(0.2f, 0.8f)
            }
        }
        val rightGuide = Guideline(context).apply {
            id = View.generateViewId()
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                orientation = LayoutParams.VERTICAL
                guidePercent = (0.5f + gap / 2f).coerceIn(0.2f, 0.8f)
            }
        }
        addView(leftGuide)
        addView(rightGuide)

        keyViews.forEachIndexed { index, view ->
            add(view, lParams {
                centerVertically()
                val isLeftGroup = index <= splitIndex
                matchConstraintPercentWidth = if (isLeftGroup) {
                    leftAdjusted[index] ?: 0f
                } else {
                    rightAdjusted[index] ?: 0f
                }
                if (isLeftGroup) {
                    if (index == 0) {
                        leftOfParent()
                    } else {
                        leftToRightOf(keyViews[index - 1])
                    }
                    if (index == splitIndex) {
                        rightToLeft = leftGuide.id
                    } else {
                        rightToLeftOf(keyViews[index + 1])
                    }
                } else {
                    if (index == splitIndex + 1) {
                        leftToRight = rightGuide.id
                    } else {
                        leftToRightOf(keyViews[index - 1])
                    }
                    if (index == keyViews.lastIndex) {
                        rightOfParent()
                    } else {
                        rightToLeftOf(keyViews[index + 1])
                    }
                }
            })
        }
    }

    private fun buildRegularRow(row: List<KeyDef>, keyViews: List<KeyView>): ConstraintLayout = constraintLayout Row@{
        var totalWidth = 0f
        keyViews.forEachIndexed { index, view ->
            add(view, lParams {
                centerVertically()
                if (index == 0) {
                    leftOfParent()
                    horizontalChainStyle = LayoutParams.CHAIN_PACKED
                } else {
                    leftToRightOf(keyViews[index - 1])
                }
                if (index == keyViews.size - 1) {
                    rightOfParent()
                    // for RTL
                    horizontalChainStyle = LayoutParams.CHAIN_PACKED
                } else {
                    rightToLeftOf(keyViews[index + 1])
                }
                val def = row[index]
                matchConstraintPercentWidth = def.appearance.percentWidth
            })
            row[index].appearance.percentWidth.let {
                // 0f means fill remaining space, thus does not need expanding
                totalWidth += if (it != 0f) it else 1f
            }
        }
        if (expandKeypressArea && totalWidth < 1f) {
            val free = (1f - totalWidth) / 2f
            keyViews.first().apply {
                updateLayoutParams<LayoutParams> {
                    matchConstraintPercentWidth += free
                }
                layoutMarginLeft = free / (row.first().appearance.percentWidth + free)
            }
            keyViews.last().apply {
                updateLayoutParams<LayoutParams> {
                    matchConstraintPercentWidth += free
                }
                layoutMarginRight = free / (row.last().appearance.percentWidth + free)
            }
        }
    }

    open fun setTextScale(scale: Float) {
        val scaleChanged = currentTextScale != scale
        currentTextScale = scale
        keyRows.forEach { row ->
            row.children.forEach { child ->
                (child as? KeyView)?.let { keyView ->
                    keyView.setTextScale(scale)
                    if (!scaleChanged) {
                        keyView.requestLayout()
                        keyView.invalidate()
                    }
                }
            }
        }
    }

    fun reapplyTextScale() {
        setTextScale(currentTextScale)
    }

    fun refreshStyle() {
        reloadLayout()
        reapplyTextScale()
        onStyleRefreshFinished()
        updateGboardStyleIcons()
        requestLayout()
        updateBounds()
    }

    /**
     * Lightweight style refresh, updates colors without rebuilding layout
     */
    fun refreshStyleLight() {
        onStyleRefreshFinished()
        invalidate()
    }

    fun setHorizontalGapScale(scale: Float) {
        val target = scale.coerceIn(0.5f, 1f)
        if (kotlin.math.abs(horizontalGapScale - target) < 0.01f) return
        horizontalGapScale = target
        refreshStyle()
    }

    fun setFloatingGboardSideKeyStyle(enabled: Boolean) {
        if (useFloatingGboardSideKeyStyle == enabled) return
        useFloatingGboardSideKeyStyle = enabled
        if (!::keyRows.isInitialized) return
        keyRows.forEach { row ->
            row.children.forEach { child ->
                (child as? KeyView)?.useFloatingGboardSideKeyStyle = enabled
            }
        }
    }

    protected open fun onStyleRefreshFinished() {
        // do nothing by default
    }

    /**
     * Update theme without rebuilding views.
     * Iterates all KeyViews and updates their theme properties.
     */
    fun updateTheme(newTheme: Theme) {
        val themeChanged = theme != newTheme
        theme = newTheme

        if (::keyRows.isInitialized && themeChanged) {
            // Some key colors (row gradient token references) are resolved from the
            // theme while parsing the layout into KeyDefs, so a theme change needs a
            // full rebuild instead of an in-place recolor.
            refreshStyle()
        } else if (::keyRows.isInitialized) {
            keyRows.forEach { row ->
                row.children.forEach { child ->
                    (child as? KeyView)?.updateTheme(newTheme)
                }
            }
        }

        onThemeUpdate(newTheme)
    }

    /**
     * Called after theme update for keyboard-specific updates
     */
    protected open fun onThemeUpdate(newTheme: Theme) {
        // default: no-op
    }

    /**
     * Refresh text labels with current final heights.
     * Should be called after keyboard size is fully applied and stable.
     */
    fun refreshAltTextLayouts() {
        if (::keyRows.isInitialized) {
            keyRows.forEach { row ->
                row.children.forEach { child ->
                    if (child is AltTextKeyView) child.refreshLayout()
                }
            }
            // A stable-height global-layout callback runs after onLayout's
            // alignment. Restore keyboard-wide letter scaling before drawing.
            alignMainLabels()
        }
    }

    private fun createKeyView(
        def: KeyDef,
        registerComposeAware: Boolean = true,
        appearanceOverride: KeyDef.Appearance? = null
    ): KeyView {
        val (activeDef, resolvedAppearance) = resolveComposeActiveDef(def)
        // Keep the source appearance intact so the icon ID can still be resolved when
        // a theme supplies an inline SVG rather than a drawable resource.
        val activeAppearance = appearanceOverride ?: resolvedAppearance
        return when (activeAppearance) {
            is KeyDef.Appearance.AltText -> AltTextKeyView(context, theme, activeAppearance, horizontalGapScale)
            is KeyDef.Appearance.ImageAltText -> ImageAltTextKeyView(context, theme, activeAppearance, horizontalGapScale)
            is KeyDef.Appearance.ImageText -> ImageTextKeyView(context, theme, activeAppearance, horizontalGapScale)
            is KeyDef.Appearance.Text -> TextKeyView(context, theme, activeAppearance, horizontalGapScale)
            is KeyDef.Appearance.Image -> ImageKeyView(context, theme, activeAppearance, horizontalGapScale)
        }.apply {
            useFloatingGboardSideKeyStyle = this@BaseKeyboard.useFloatingGboardSideKeyStyle
            setTextScale(currentTextScale)
            soundEffect = when (def) {
                is SpaceKey -> InputFeedbacks.SoundEffect.SpaceBar
                is MiniSpaceKey -> InputFeedbacks.SoundEffect.SpaceBar
                is BackspaceKey -> InputFeedbacks.SoundEffect.Delete
                is ReturnKey -> InputFeedbacks.SoundEffect.Return
                else -> InputFeedbacks.SoundEffect.Standard
            }
            if (def is SpaceKey) {
                spaceKeys.add(this)
                swipeEnabled = true
                swipeRepeatEnabled = true
                swipeThresholdX = selectionSwipeThreshold
                // Use a larger threshold for Y axis to avoid accidental up/down triggers
                // when user intends to swipe left/right
                swipeThresholdY = selectionSwipeThreshold * 1.5f
                // Track the locked swipe direction to avoid conflicting gestures
                var swipeDirectionLocked: SwipeAxis? = null
                var verticalSwipeTriggered = false
                onPressEnd = {
                    swipeDirectionLocked = null
                    verticalSwipeTriggered = false
                    onAction(KeyAction.VoiceInputHoldEnd)
                }
                onGestureListener = OnGestureListener { view, event ->
                    when (event.type) {
                        GestureType.Move -> {
                            val countX = event.countX
                            val countY = event.countY

                            // Lock direction on first swipe
                            if (swipeDirectionLocked == null && (countX != 0 || countY != 0)) {
                                swipeDirectionLocked = if (kotlin.math.abs(countX) >= kotlin.math.abs(countY)) {
                                    SwipeAxis.X
                                } else {
                                    SwipeAxis.Y
                                }
                            }

                            val handled = when (swipeDirectionLocked) {
                                SwipeAxis.X -> {
                                    if (countX != 0) {
                                        val sym =
                                            if (countX > 0) FcitxKeyMapping.FcitxKey_Right else FcitxKeyMapping.FcitxKey_Left
                                        val action = KeyAction.SymAction(KeySym(sym), KeyStates.Virtual)
                                        repeat(countX.absoluteValue) {
                                            onAction(action)
                                            if (hapticOnRepeat) InputFeedbacks.hapticFeedback(view)
                                        }
                                        true
                                    } else {
                                        false
                                    }
                                }
                                SwipeAxis.Y -> {
                                    if (countY != 0 && !verticalSwipeTriggered) {
                                        verticalSwipeTriggered = true
                                        val action =
                                            KeyAction.SpaceSwipeVerticalAction(if (countY > 0) 1 else -1)
                                        onAction(action)
                                        if (hapticOnRepeat) InputFeedbacks.hapticFeedback(view)
                                        true
                                    } else {
                                        false
                                    }
                                }
                                null -> false
                            }
                            handled
                        }
                        else -> false
                    }
                }
            } else if (def is BackspaceKey) {
                swipeEnabled = true
                swipeRepeatEnabled = true
                swipeThresholdX = selectionSwipeThreshold
                swipeThresholdY = disabledSwipeThreshold
                onGestureListener = OnGestureListener { view, event ->
                    when (event.type) {
                        GestureType.Down -> {
                            backspaceClearTriggered = false
                            false
                        }
                        GestureType.Move -> {
                            val count = event.countX
                            if (count != 0) {
                                onAction(KeyAction.MoveSelectionAction(count))
                                if (hapticOnRepeat) InputFeedbacks.hapticFeedback(view)
                                true
                            } else false
                        }
                        GestureType.Up -> {
                            dismissBackspaceClearPopup()
                            if (!backspaceClearTriggered) {
                                onAction(KeyAction.DeleteSelectionAction(event.totalX))
                            }
                            false
                        }
                    }
                }
            }
            val baseline = GestureBaseline(
                swipeEnabled = swipeEnabled,
                swipeRepeatEnabled = swipeRepeatEnabled,
                swipeThresholdX = swipeThresholdX,
                swipeThresholdY = swipeThresholdY,
                onGestureListener = onGestureListener
            )
            applyAppearance(this, activeAppearance)
            applyBehaviorPopupBindings(this, baseline, activeDef)
            if (def is BackspaceKey) {
                this.onRepeatStartListener = { v ->
                    showBackspaceClearPopup(v)
                }
                this.onRepeatMoveListener = { v, x, y ->
                    if (!backspaceClearTriggered && checkBackspaceClearPopupHit(v, x, y)) {
                        backspaceClearTriggered = true
                        InputFeedbacks.hapticFeedback(v, true)
                        executeClearAll()
                        dismissBackspaceClearPopup()
                    }
                }
            }
            if (registerComposeAware && def.composeOverride != null) {
                composeAwareKeys += ComposeAwareKey(def, this, baseline)
            }
        }
    }

    open fun onCompositionStateChanged(composing: Boolean, hasPreedit: Boolean = composing) {
        if (this.composing == composing) return
        this.composing = composing
        data class PendingUpdate(
            val item: ComposeAwareKey,
            val activeDef: KeyDef,
            val activeAppearance: KeyDef.Appearance,
            val needsRecreate: Boolean
        )

        val updates = composeAwareKeys.map { item ->
            val (activeDef, activeAppearance) = resolveComposeActiveDef(item.baseDef)
            val needsRecreate = shouldRecreateComposeAwareView(item.keyView.def, item.keyView, activeAppearance)
            PendingUpdate(item, activeDef, activeAppearance, needsRecreate)
        }

        // First, rebind behaviors on existing views so taps during transition already use new actions.
        updates.forEach { u ->
                applyBehaviorPopupBindings(u.item.keyView, u.item.baseline, u.activeDef)
        }

        val recreateList = updates.filter { it.needsRecreate }
        if (recreateList.isNotEmpty()) {
            val parents = recreateList
                .mapNotNull { it.item.keyView.parent as? ViewGroup }
                .distinct()
            suppressLayouts(parents, true)
            try {
                recreateList.forEach { u ->
                    recreateComposeAwareKeyView(u.item, u.activeDef, u.activeAppearance)
                }
            } finally {
                suppressLayouts(parents, false)
            }
        }

        updates.forEach { u ->
            applyAppearance(u.item.keyView, u.activeAppearance)
                applyBehaviorPopupBindings(u.item.keyView, u.item.baseline, u.activeDef)
        }
    }

    private fun shouldRecreateComposeAwareView(
        oldAppearance: KeyDef.Appearance,
        currentView: KeyView,
        newAppearance: KeyDef.Appearance
    ): Boolean {
        if (!isAppearanceCompatible(currentView, newAppearance)) return true

        val textMetricsChanged = when {
            oldAppearance is KeyDef.Appearance.Text && newAppearance is KeyDef.Appearance.Text -> {
                oldAppearance.textStyle != newAppearance.textStyle ||
                    oldAppearance.textSize != newAppearance.textSize
            }
            oldAppearance is KeyDef.Appearance.Text || newAppearance is KeyDef.Appearance.Text -> true
            else -> false
        }

        // Recreate only when style-affecting attributes changed. For text/action-only changes,
        // keep the same view instance to avoid touch race and expensive hierarchy churn.
        return oldAppearance.variant != newAppearance.variant ||
            oldAppearance.border != newAppearance.border ||
            oldAppearance.margin != newAppearance.margin ||
            oldAppearance.percentWidth != newAppearance.percentWidth ||
            oldAppearance.viewId != newAppearance.viewId ||
            oldAppearance.directionalSwipeLabels != newAppearance.directionalSwipeLabels ||
            textMetricsChanged ||
            oldAppearance.textColor != newAppearance.textColor ||
            oldAppearance.textColorMonet != newAppearance.textColorMonet ||
            oldAppearance.altTextColor != newAppearance.altTextColor ||
            oldAppearance.altTextColorMonet != newAppearance.altTextColorMonet ||
            oldAppearance.backgroundColor != newAppearance.backgroundColor ||
            oldAppearance.backgroundColorMonet != newAppearance.backgroundColorMonet ||
            oldAppearance.shadowColor != newAppearance.shadowColor ||
            oldAppearance.shadowColorMonet != newAppearance.shadowColorMonet
    }

    private fun suppressLayouts(parents: List<ViewGroup>, suppress: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        parents.forEach { it.suppressLayout(suppress) }
    }

    private fun isAppearanceCompatible(view: KeyView, appearance: KeyDef.Appearance): Boolean {
        return when (view) {
            is AltTextKeyView -> appearance is KeyDef.Appearance.AltText
            is ImageAltTextKeyView -> appearance is KeyDef.Appearance.ImageAltText
            is ImageTextKeyView -> appearance is KeyDef.Appearance.ImageText
            is ImageKeyView -> appearance is KeyDef.Appearance.Image
            is TextKeyView -> appearance is KeyDef.Appearance.Text &&
                    appearance !is KeyDef.Appearance.AltText &&
                    appearance !is KeyDef.Appearance.ImageText
            else -> false
        }
    }

    private fun recreateComposeAwareKeyView(
        item: ComposeAwareKey,
        def: KeyDef,
        appearance: KeyDef.Appearance
    ) {
        val oldView = item.keyView
        val parent = oldView.parent as? ConstraintLayout ?: return
        val index = parent.indexOfChild(oldView)
        if (index < 0) return
        val oldLayoutParams = oldView.layoutParams
        val copiedLayoutParams = when (oldLayoutParams) {
            is ConstraintLayout.LayoutParams -> ConstraintLayout.LayoutParams(oldLayoutParams)
            is ViewGroup.LayoutParams -> ViewGroup.LayoutParams(oldLayoutParams)
            else -> oldLayoutParams
        }
        val newView = createKeyView(def, registerComposeAware = false, appearanceOverride = appearance)
        when (newView) {
            is AltTextKeyView -> {
                newView.mainText.setFontTypeFace("key_main_font")
                newView.altText.setFontTypeFace("key_alt_font")
                newView.altText1.setFontTypeFace("key_alt_font")
            }
            is TextKeyView -> newView.mainText.setFontTypeFace("key_main_font")
        }
        // Keep the same identity so sibling constraints (leftToRight/rightToLeft) remain valid.
        newView.id = oldView.id
        newView.tag = oldView.tag
        parent.removeViewAt(index)
        if (copiedLayoutParams != null) {
            parent.addView(newView, index, copiedLayoutParams)
        } else {
            parent.addView(newView, index)
        }
        item.keyView = newView
        item.baseline = GestureBaseline(
            swipeEnabled = newView.swipeEnabled,
            swipeRepeatEnabled = newView.swipeRepeatEnabled,
            swipeThresholdX = newView.swipeThresholdX,
            swipeThresholdY = newView.swipeThresholdY,
            onGestureListener = newView.onGestureListener
        )
        applyAppearance(newView, appearance)
    }

    private fun resolveComposeActiveDef(baseDef: KeyDef): Pair<KeyDef, KeyDef.Appearance> {
        if (!composing) return baseDef to baseDef.appearance
        val overrideDef = baseDef.composeOverride ?: return baseDef to baseDef.appearance
        val appearance = if (overrideDef.independentColor) {
            overrideDef.appearance
        } else {
            overrideDef.appearance.withColorsFrom(baseDef.appearance)
        }.withTextMetricsFrom(baseDef.appearance)
        return overrideDef to appearance
    }

    private fun KeyDef.Appearance.withTextMetricsFrom(source: KeyDef.Appearance): KeyDef.Appearance {
        val sourceText = source as? KeyDef.Appearance.Text ?: return this
        return when (this) {
            is KeyDef.Appearance.AltText -> KeyDef.Appearance.AltText(
                displayText = displayText,
                altText = altText,
                altText1 = altText1,
                character = character,
                supportsUppercaseHint = supportsUppercaseHint,
                followsCapsState = followsCapsState,
                caseAwareCapsState = caseAwareCapsState,
                preserveConfiguredDisplayCase = preserveConfiguredDisplayCase,
                isLetterGroup = isLetterGroup,
                textSize = sourceText.textSize,
                textStyle = sourceText.textStyle,
                percentWidth = percentWidth,
                variant = variant,
                border = border,
                margin = margin,
                viewId = sourceText.viewId,
                textColor = textColor,
                textColorMonet = textColorMonet,
                altTextColor = altTextColor,
                altTextColorMonet = altTextColorMonet,
                backgroundColor = backgroundColor,
                backgroundColorMonet = backgroundColorMonet,
                shadowColor = shadowColor,
                shadowColorMonet = shadowColorMonet
            )
            is KeyDef.Appearance.ImageText -> KeyDef.Appearance.ImageText(
                displayText = displayText,
                textSize = sourceText.textSize,
                textStyle = sourceText.textStyle,
                src = src,
                percentWidth = percentWidth,
                variant = variant,
                border = border,
                margin = margin,
                viewId = sourceText.viewId,
                textColor = textColor,
                textColorMonet = textColorMonet,
                altTextColor = altTextColor,
                altTextColorMonet = altTextColorMonet,
                backgroundColor = backgroundColor,
                backgroundColorMonet = backgroundColorMonet,
                shadowColor = shadowColor,
                shadowColorMonet = shadowColorMonet
            )
            is KeyDef.Appearance.Text -> KeyDef.Appearance.Text(
                displayText = displayText,
                textSize = sourceText.textSize,
                textStyle = sourceText.textStyle,
                percentWidth = percentWidth,
                variant = variant,
                border = border,
                margin = margin,
                viewId = sourceText.viewId,
                soundEffect = soundEffect,
                textColor = textColor,
                textColorMonet = textColorMonet,
                altTextColor = altTextColor,
                altTextColorMonet = altTextColorMonet,
                backgroundColor = backgroundColor,
                backgroundColorMonet = backgroundColorMonet,
                shadowColor = shadowColor,
                shadowColorMonet = shadowColorMonet
            )
            else -> this
        }.also {
            it.directionalSwipeLabels = directionalSwipeLabels
        }
    }

    private fun KeyDef.Appearance.withColorsFrom(source: KeyDef.Appearance): KeyDef.Appearance = when (this) {
        is KeyDef.Appearance.AltText -> KeyDef.Appearance.AltText(
            displayText = displayText,
            altText = altText,
            altText1 = altText1,
            character = character,
            supportsUppercaseHint = supportsUppercaseHint,
            followsCapsState = followsCapsState,
            caseAwareCapsState = caseAwareCapsState,
            preserveConfiguredDisplayCase = preserveConfiguredDisplayCase,
            isLetterGroup = isLetterGroup,
            textSize = textSize,
            textStyle = textStyle,
            percentWidth = percentWidth,
            variant = source.variant,
            border = source.border,
            margin = margin,
            viewId = viewId,
            textColor = source.textColor,
            textColorMonet = source.textColorMonet,
            altTextColor = source.altTextColor,
            altTextColorMonet = source.altTextColorMonet,
            backgroundColor = source.backgroundColor,
            backgroundColorMonet = source.backgroundColorMonet,
            shadowColor = source.shadowColor,
            shadowColorMonet = source.shadowColorMonet
        )
        is KeyDef.Appearance.ImageAltText -> KeyDef.Appearance.ImageAltText(
            src = src,
            altText = altText,
            altText1 = altText1,
            percentWidth = percentWidth,
            variant = source.variant,
            border = source.border,
            margin = margin,
            viewId = viewId,
            soundEffect = soundEffect,
            textColor = source.textColor,
            textColorMonet = source.textColorMonet,
            altTextColor = source.altTextColor,
            altTextColorMonet = source.altTextColorMonet,
            backgroundColor = source.backgroundColor,
            backgroundColorMonet = source.backgroundColorMonet,
            shadowColor = source.shadowColor,
            shadowColorMonet = source.shadowColorMonet
        )
        is KeyDef.Appearance.ImageText -> KeyDef.Appearance.ImageText(
            displayText = displayText,
            textSize = textSize,
            textStyle = textStyle,
            src = src,
            percentWidth = percentWidth,
            variant = source.variant,
            border = source.border,
            margin = margin,
            viewId = viewId,
            textColor = source.textColor,
            textColorMonet = source.textColorMonet,
            altTextColor = source.altTextColor,
            altTextColorMonet = source.altTextColorMonet,
            backgroundColor = source.backgroundColor,
            backgroundColorMonet = source.backgroundColorMonet,
            shadowColor = source.shadowColor,
            shadowColorMonet = source.shadowColorMonet
        )
        is KeyDef.Appearance.Text -> KeyDef.Appearance.Text(
            displayText = displayText,
            textSize = textSize,
            textStyle = textStyle,
            percentWidth = percentWidth,
            variant = source.variant,
            border = source.border,
            margin = margin,
            viewId = viewId,
            soundEffect = soundEffect,
            textColor = source.textColor,
            textColorMonet = source.textColorMonet,
            altTextColor = source.altTextColor,
            altTextColorMonet = source.altTextColorMonet,
            backgroundColor = source.backgroundColor,
            backgroundColorMonet = source.backgroundColorMonet,
            shadowColor = source.shadowColor,
            shadowColorMonet = source.shadowColorMonet
        )
        is KeyDef.Appearance.Image -> KeyDef.Appearance.Image(
            src = src,
            percentWidth = percentWidth,
            variant = source.variant,
            border = source.border,
            margin = margin,
            viewId = viewId,
            soundEffect = soundEffect,
            textColor = source.textColor,
            textColorMonet = source.textColorMonet,
            altTextColor = source.altTextColor,
            altTextColorMonet = source.altTextColorMonet,
            backgroundColor = source.backgroundColor,
            backgroundColorMonet = source.backgroundColorMonet,
            shadowColor = source.shadowColor,
            shadowColorMonet = source.shadowColorMonet
        )
    }.also {
        it.directionalSwipeLabels = directionalSwipeLabels
    }

    private fun applyAppearance(view: KeyView, appearance: KeyDef.Appearance) {
        when (view) {
            is AltTextKeyView -> if (appearance is KeyDef.Appearance.AltText) {
                view.mainText.text = appearance.displayText
                view.altText.text = appearance.altText
                view.altText1.text = appearance.altText1.orEmpty()
            }
            is ImageAltTextKeyView -> if (appearance is KeyDef.Appearance.ImageAltText) {
                applyKeyIcon(view.img, appearance)
                view.altText.text = appearance.altText
                view.altText1.text = appearance.altText1.orEmpty()
            }
            is ImageTextKeyView -> if (appearance is KeyDef.Appearance.ImageText) {
                view.mainText.text = appearance.displayText
                applyKeyIcon(view.img, appearance)
            }
            is TextKeyView -> if (appearance is KeyDef.Appearance.Text) {
                view.mainText.text = appearance.displayText
            }
            is ImageKeyView -> if (appearance is KeyDef.Appearance.Image) {
                applyKeyIcon(view.img, appearance)
            }
        }
    }

    private fun applyKeyIcon(view: android.widget.ImageView, appearance: KeyDef.Appearance) {
        val id = keyIconId(appearance)
        if (id == null) {
            view.setImageResource((appearance as? KeyDef.Appearance.Image)?.src
                ?: (appearance as? KeyDef.Appearance.ImageAltText)?.src
                ?: (appearance as? KeyDef.Appearance.ImageText)?.src
                ?: return)
            return
        }
        val fallback = when (appearance) {
            is KeyDef.Appearance.Image -> appearance.src
            is KeyDef.Appearance.ImageAltText -> appearance.src
            is KeyDef.Appearance.ImageText -> appearance.src
            else -> return
        }
        KeyIconThemeStore.resolveDrawableObject(context, id, fallback)?.let(view::setImageDrawable)
    }

    private fun keyIconId(appearance: KeyDef.Appearance): String? {
        val src = when (appearance) {
            is KeyDef.Appearance.Image -> appearance.src
            is KeyDef.Appearance.ImageAltText -> appearance.src
            is KeyDef.Appearance.ImageText -> appearance.src
            else -> null
        }
        return when {
            appearance.viewId == R.id.button_caps -> when (src) {
                R.drawable.ic_capslock_once -> KeyIconIds.CAPS_ONCE
                R.drawable.ic_capslock_lock -> KeyIconIds.CAPS_LOCK
                else -> KeyIconIds.CAPS_NONE
            }
            appearance.viewId == R.id.button_backspace -> KeyIconIds.BACKSPACE
            appearance.viewId == R.id.button_return -> when (src) {
                R.drawable.ic_baseline_arrow_forward_24 -> KeyIconIds.RETURN_GO
                R.drawable.ic_baseline_search_24 -> KeyIconIds.RETURN_SEARCH
                R.drawable.ic_baseline_send_24 -> KeyIconIds.RETURN_SEND
                R.drawable.ic_baseline_keyboard_tab_24 -> KeyIconIds.RETURN_NEXT
                R.drawable.ic_baseline_keyboard_tab_reverse_24 -> KeyIconIds.RETURN_PREVIOUS
                R.drawable.ic_baseline_done_24 -> KeyIconIds.RETURN_DONE
                else -> KeyIconIds.RETURN
            }
            appearance.viewId == R.id.button_lang -> KeyIconIds.LANGUAGE
            appearance.viewId == R.id.button_space || appearance.viewId == R.id.button_mini_space -> KeyIconIds.SPACE
            appearance.viewId == R.id.button_quickphrase -> KeyIconIds.QUICKPHRASE
            else -> when (src) {
                R.drawable.ic_number_pad -> KeyIconIds.NUMPAD
                R.drawable.ic_baseline_tag_faces_24 -> KeyIconIds.EMOJI
                R.drawable.ic_baseline_emoji_symbols_24 -> KeyIconIds.SYMBOLS
                R.drawable.ic_logo_unicode -> KeyIconIds.UNICODE
                R.drawable.ic_baseline_arrow_upward_24 -> KeyIconIds.PAGEUP
                R.drawable.ic_baseline_arrow_downward_24 -> KeyIconIds.PAGEDOWN
                R.drawable.ic_baseline_keyboard_arrow_up_24 -> KeyIconIds.CURSOR_UP
                R.drawable.ic_baseline_keyboard_arrow_down_24 -> KeyIconIds.CURSOR_DOWN
                R.drawable.ic_baseline_keyboard_arrow_left_24 -> KeyIconIds.CURSOR_LEFT
                R.drawable.ic_baseline_keyboard_arrow_right_24 -> KeyIconIds.CURSOR_RIGHT
                R.drawable.ic_baseline_first_page_24 -> KeyIconIds.HOME
                R.drawable.ic_baseline_last_page_24 -> KeyIconIds.END
                R.drawable.ic_baseline_format_quote_24 -> KeyIconIds.QUICKPHRASE
                else -> null
            }
        }
    }

    private fun resolveKeyIconAppearance(appearance: KeyDef.Appearance): KeyDef.Appearance {
        val id = keyIconId(appearance) ?: return appearance
        val fallback = when (appearance) {
            is KeyDef.Appearance.Image -> appearance.src
            is KeyDef.Appearance.ImageAltText -> appearance.src
            is KeyDef.Appearance.ImageText -> appearance.src
            else -> return appearance
        }
        val resolved = KeyIconThemeStore.resolveDrawable(context, id, fallback)
        if (resolved == fallback) return appearance
        return when (appearance) {
            is KeyDef.Appearance.Image -> KeyDef.Appearance.Image(
                src = resolved, percentWidth = appearance.percentWidth, variant = appearance.variant,
                border = appearance.border, margin = appearance.margin, viewId = appearance.viewId,
                soundEffect = appearance.soundEffect, textColor = appearance.textColor,
                textColorMonet = appearance.textColorMonet, altTextColor = appearance.altTextColor,
                altTextColorMonet = appearance.altTextColorMonet, backgroundColor = appearance.backgroundColor,
                backgroundColorMonet = appearance.backgroundColorMonet, shadowColor = appearance.shadowColor,
                shadowColorMonet = appearance.shadowColorMonet
            )
            is KeyDef.Appearance.ImageAltText -> KeyDef.Appearance.ImageAltText(
                src = resolved, altText = appearance.altText, altText1 = appearance.altText1,
                percentWidth = appearance.percentWidth, variant = appearance.variant, border = appearance.border,
                margin = appearance.margin, viewId = appearance.viewId, soundEffect = appearance.soundEffect,
                textColor = appearance.textColor, textColorMonet = appearance.textColorMonet,
                altTextColor = appearance.altTextColor, altTextColorMonet = appearance.altTextColorMonet,
                backgroundColor = appearance.backgroundColor, backgroundColorMonet = appearance.backgroundColorMonet,
                shadowColor = appearance.shadowColor, shadowColorMonet = appearance.shadowColorMonet
            )
            is KeyDef.Appearance.ImageText -> KeyDef.Appearance.ImageText(
                displayText = appearance.displayText, textSize = appearance.textSize, textStyle = appearance.textStyle,
                src = resolved, percentWidth = appearance.percentWidth, variant = appearance.variant,
                border = appearance.border, margin = appearance.margin, viewId = appearance.viewId,
                textColor = appearance.textColor, textColorMonet = appearance.textColorMonet,
                altTextColor = appearance.altTextColor, altTextColorMonet = appearance.altTextColorMonet,
                backgroundColor = appearance.backgroundColor, backgroundColorMonet = appearance.backgroundColorMonet,
                shadowColor = appearance.shadowColor, shadowColorMonet = appearance.shadowColorMonet
            )
            else -> appearance
        }.also {
            it.rowHeightMultiplier = appearance.rowHeightMultiplier
            it.altTextPositionOverride = appearance.altTextPositionOverride
            it.altText1PositionOverride = appearance.altText1PositionOverride
            it.directionalSwipeLabels = appearance.directionalSwipeLabels
        }
    }

    private fun onGestureAction(action: KeyAction) {
        // Preserve the normal handling of macros and non-letter actions.
        if (action is KeyAction.FcitxKeyAction) {
            onAction(action, KeyActionListener.Source.Gesture)
        } else {
            onAction(action)
        }
    }

    private fun applyBehaviorPopupBindings(
        view: KeyView,
        baseline: GestureBaseline,
        definition: KeyDef
    ) {
        val behaviors = definition.behaviors
        val popup = definition.popup
        view.setOnClickListener(null)
        view.setOnLongClickListener(null)
        view.repeatEnabled = false
        view.onRepeatListener = null
        view.onRepeatStartListener = null
        view.onRepeatMoveListener = null
        view.doubleTapEnabled = false
        view.onDoubleTapListener = null
        view.swipeEnabled = baseline.swipeEnabled
        view.swipeRepeatEnabled = baseline.swipeRepeatEnabled
        view.swipeThresholdX = baseline.swipeThresholdX
        view.swipeThresholdY = baseline.swipeThresholdY
        view.onGestureListener = baseline.onGestureListener

        val effectiveBehaviors =
            if (view.def.viewId == R.id.button_space &&
                prefs.keyboard.spaceKeyLongPressBehavior.getValue() ==
                SpaceLongPressBehavior.RepeatSpace
            ) {
                // Holding the space key repeatedly outputs spaces instead of
                // dispatching the configured long-press action.
                behaviors.filterNot { it is KeyDef.Behavior.LongPress } +
                        KeyDef.Behavior.Repeat(
                            KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_space))
                        )
            } else {
                behaviors
            }

        var hasLongPressBehavior = false
        effectiveBehaviors.forEach {
            when (it) {
                is KeyDef.Behavior.Press -> {
                    view.setOnClickListener { _ ->
                        onAction(it.action)
                    }
                }
                is KeyDef.Behavior.LongPress -> {
                    hasLongPressBehavior = true
                    view.setOnLongClickListener { _ ->
                        onGestureAction(it.action)
                        true
                    }
                }
                is KeyDef.Behavior.Repeat -> {
                    view.repeatEnabled = true
                    view.onRepeatListener = { currentView ->
                        onGestureAction(it.action)
                        if (hapticOnRepeat) InputFeedbacks.hapticFeedback(currentView)
                    }
                }
                is KeyDef.Behavior.Swipe -> {
                    view.swipeEnabled = true
                    val isBackspace = view.def.viewId == R.id.button_backspace
                    val isSpace = view.def.viewId == R.id.button_space
                    if (!isBackspace) view.swipeThresholdX = disabledSwipeThreshold
                    view.swipeThresholdY = inputSwipeThreshold
                    val oldOnGestureListener = view.onGestureListener ?: OnGestureListener.Empty
                    var backspaceSwipeAxis: SwipeAxis? = null
                    var swipeStartX = 0f
                    var swipeStartY = 0f
                    view.onGestureListener = OnGestureListener { currentView, event ->
                        if (isBackspace) {
                            when (event.type) {
                                GestureType.Down -> {
                                    backspaceSwipeAxis = null
                                    swipeStartX = event.x
                                    swipeStartY = event.y
                                }
                                GestureType.Move -> {
                                    if (backspaceSwipeAxis == null &&
                                        (event.countX != 0 || event.countY != 0)
                                    ) {
                                        // Compare pixels, not counts: selection and input
                                        // swipes have different thresholds.
                                        backspaceSwipeAxis = if (
                                            kotlin.math.abs(event.y - swipeStartY) >
                                            kotlin.math.abs(event.x - swipeStartX)
                                        ) SwipeAxis.Y else SwipeAxis.X
                                    }
                                    if (backspaceSwipeAxis == SwipeAxis.Y) {
                                        return@OnGestureListener false
                                    }
                                }
                                GestureType.Up -> {
                                    dismissBackspaceClearPopup()
                                    if (backspaceClearTriggered) return@OnGestureListener true
                                    if (backspaceSwipeAxis == SwipeAxis.Y) {
                                        val selection = selectSwipeSymbolAction(currentView, event.totalY, it)
                                        if (!event.consumed) selection?.action?.let(::onGestureAction)
                                        // A vertical swipe must never delete a horizontal
                                        // selection, even when this direction has no macro.
                                        return@OnGestureListener true
                                    }
                                    return@OnGestureListener oldOnGestureListener.onGesture(currentView, event)
                                }
                            }
                        }
                        // Space navigation normally runs on Move. A configured vertical
                        // action must instead wait for Up, including a timing mismatch.
                        if (isSpace && event.type == GestureType.Move &&
                            (selectPhysicalSwipeMacro(event.totalY, it)
                                ?: selectSwipeAltAction(currentView, event.totalY, it)) != null
                        ) {
                            return@OnGestureListener false
                        }
                        when (event.type) {
                            GestureType.Up -> {
                                val selection = selectSwipeSymbolAction(currentView, event.totalY, it)
                                if (selection != null) {
                                    if (!event.consumed) selection.action?.let(::onGestureAction)
                                    true
                                } else {
                                    false
                                }
                            }
                            else -> false
                        } || oldOnGestureListener.onGesture(currentView, event)
                    }
                }
                is KeyDef.Behavior.DoubleTap -> {
                    view.doubleTapEnabled = true
                    view.onDoubleTapListener = { _ ->
                        onAction(it.action)
                    }
                }
            }
        }
        val letters = (definition as? ShuangpinGroupKey)?.groupId
            ?.takeIf { it.length == 2 && it.all { letter -> letter in 'a'..'z' } }
        if (letters != null) {
            view.swipeEnabled = true
            view.swipeThresholdX = inputSwipeThreshold
            val oldOnGestureListener = view.onGestureListener ?: OnGestureListener.Empty
            var startX = 0f
            var startY = 0f
            var axis: SwipeAxis? = null
            view.onGestureListener = OnGestureListener { currentView, event ->
                when (event.type) {
                    GestureType.Down -> {
                        startX = event.x
                        startY = event.y
                        axis = null
                    }
                    GestureType.Move -> if (axis == null && (event.countX != 0 || event.countY != 0)) {
                        axis = if ((event.x - startX).absoluteValue > (event.y - startY).absoluteValue) {
                            SwipeAxis.X
                        } else SwipeAxis.Y
                    }
                    GestureType.Up -> Unit
                }
                if (axis == SwipeAxis.X) {
                    val letter = letters[if (event.totalX < 0) 0 else 1].toString()
                    when (event.type) {
                        GestureType.Move -> if (popupOnKeyPress && event.totalX != 0) {
                            onPopupAction(PopupAction.PreviewUpdateAction(view.id, letter))
                        }
                        GestureType.Up -> {
                            onPopupAction(PopupAction.DismissAction(view.id))
                            if (!event.consumed && event.totalX != 0) {
                                Shuangpin18Keys.exactAction(letter)?.let { onAction(it) }
                            }
                            return@OnGestureListener true
                        }
                        else -> Unit
                    }
                    false
                } else oldOnGestureListener.onGesture(currentView, event)
            }
        }
        val hasLongPressKeyboard = popup?.any { it is KeyDef.Popup.LongPressKeyboard } == true
        popup?.forEach {
            when (it) {
                is KeyDef.Popup.Menu -> {
                    if (!hasLongPressKeyboard && !hasLongPressBehavior) {
                        view.setOnLongClickListener { currentView ->
                            currentView as KeyView
                            onPopupAction(PopupAction.ShowMenuAction(currentView.id, it, currentView.bounds))
                            false
                        }
                        val oldOnGestureListener = view.onGestureListener ?: OnGestureListener.Empty
                        view.swipeEnabled = true
                        view.onGestureListener = OnGestureListener { currentView, event ->
                            currentView as KeyView
                            when (event.type) {
                                GestureType.Move -> {
                                    onPopupChangeFocus(currentView.id, event.x, event.y)
                                }
                                GestureType.Up -> {
                                    onPopupTrigger(currentView.id)
                                }
                                else -> false
                            } || oldOnGestureListener.onGesture(currentView, event)
                        }
                    }
                }
                is KeyDef.Popup.LongPressKeyboard -> {
                    view.setOnLongClickListener { currentView ->
                        currentView as KeyView
                        onPopupAction(PopupAction.ShowLongPressKeyboardAction(currentView.id, it, currentView.bounds))
                        false
                    }
                    val oldOnGestureListener = view.onGestureListener ?: OnGestureListener.Empty
                    view.swipeEnabled = true
                    view.onGestureListener = OnGestureListener { currentView, event ->
                        currentView as KeyView
                        when (event.type) {
                            GestureType.Move -> {
                                onPopupChangeFocus(currentView.id, event.x, event.y)
                            }
                            GestureType.Up -> {
                                onPopupTrigger(currentView.id)
                            }
                            else -> false
                        } || oldOnGestureListener.onGesture(currentView, event)
                    }
                }
                is KeyDef.Popup.Keyboard -> {
                    if (!hasLongPressKeyboard && !hasLongPressBehavior) {
                        view.setOnLongClickListener { currentView ->
                            currentView as KeyView
                            onPopupAction(PopupAction.ShowKeyboardAction(currentView.id, it, currentView.bounds))
                            false
                        }
                        val oldOnGestureListener = view.onGestureListener ?: OnGestureListener.Empty
                        view.swipeEnabled = true
                        view.onGestureListener = OnGestureListener { currentView, event ->
                            currentView as KeyView
                            when (event.type) {
                                GestureType.Move -> {
                                    onPopupChangeFocus(currentView.id, event.x, event.y)
                                }
                                GestureType.Up -> {
                                    onPopupTrigger(currentView.id)
                                }
                                else -> false
                            } || oldOnGestureListener.onGesture(currentView, event)
                        }
                    }
                }
                is KeyDef.Popup.AltPreview -> {
                    val oldOnGestureListener = view.onGestureListener ?: OnGestureListener.Empty
                    view.onGestureListener = OnGestureListener { currentView, event ->
                        currentView as KeyView
                        if (popupOnKeyPress) {
                            when (event.type) {
                                GestureType.Down -> onPopupAction(
                                    PopupAction.PreviewAction(currentView.id, it.content, currentView.bounds)
                                )
                                GestureType.Move -> {
                                    val text = selectAltPreviewText(
                                        currentView, event.totalY, it,
                                        behaviors.filterIsInstance<KeyDef.Behavior.Swipe>().firstOrNull()
                                    )
                                    onPopupAction(
                                        PopupAction.PreviewUpdateAction(currentView.id, text)
                                    )
                                }
                                GestureType.Up -> {
                                    onPopupAction(PopupAction.DismissAction(currentView.id))
                                }
                            }
                        }
                        oldOnGestureListener.onGesture(currentView, event)
                    }
                }
                is KeyDef.Popup.Preview -> {
                    val oldOnGestureListener = view.onGestureListener ?: OnGestureListener.Empty
                    view.onGestureListener = OnGestureListener { currentView, event ->
                        currentView as KeyView
                        if (popupOnKeyPress) {
                            when (event.type) {
                                GestureType.Down -> onPopupAction(
                                    PopupAction.PreviewAction(currentView.id, it.content, currentView.bounds)
                                )
                                GestureType.Up -> {
                                    onPopupAction(PopupAction.DismissAction(currentView.id))
                                }
                                else -> {}
                            }
                        }
                        oldOnGestureListener.onGesture(currentView, event)
                    }
                }
            }
        }

    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)

        // Re-evaluate split keyboard when view width changes
        if (w != oldw) {
            val shouldSplit = splitKeyboardManager.shouldUseSplitKeyboard(w)
            if (shouldSplit != lastSplitLandscapeState) {
                reloadLayout()
                reapplyTextScale()
                onStyleRefreshFinished()
                requestLayout()
            }
        }

        val (x, y) = intArrayOf(0, 0).also { getLocationInWindow(it) }
        bounds.set(x, y, x + width, y + height)
    }

    fun updateBounds() {
        val (x, y) = intArrayOf(0, 0).also { getLocationInWindow(it) }
        bounds.set(x, y, x + width, y + height)
        if (::keyRows.isInitialized) {
            keyRows.forEach { row ->
                row.children.forEach {
                    (it as? KeyView)?.invalidateCachedBounds()
                }
            }
        }
    }

    fun keyBoundsInKeyboard(): List<Rect> {
        if (!::keyRows.isInitialized) return emptyList()
        updateBounds()
        val result = ArrayList<Rect>(48)
        keyRows.forEach { row ->
            row.children.forEach { child ->
                val key = child as? KeyView ?: return@forEach
                key.updateBounds()
                val rect = Rect(key.bounds)
                rect.offset(-bounds.left, -bounds.top)
                // Exclude key outer margins so only actual key area gets blur
                // and keep inter-key gaps/side-bottom paddings unblurred.
                if (key.hMargin > 0 || key.vMargin > 0) {
                    rect.inset(key.hMargin, key.vMargin)
                }
                if (rect.width() <= 0 || rect.height() <= 0) return@forEach
                result.add(rect)
            }
        }
        return result
    }

    private fun findTouchTarget(event: MotionEvent, pointerIndex: Int): TouchTarget? {
        val x = event.getX(pointerIndex).roundToInt()
        val y = event.getY(pointerIndex).roundToInt()
        val rowHitRect = Rect()
        val row = keyRows.find {
            it.getHitRect(rowHitRect)
            rowHitRect.contains(x, y)
        } ?: return null
        val keyX = x - rowHitRect.left
        val keyY = y - rowHitRect.top
        val keyHitRect = Rect()
        val key = row.children.filterIsInstance<KeyView>().find {
            it.getHitRect(keyHitRect)
            keyHitRect.contains(keyX, keyY)
        } ?: return null
        keyHitRect.offset(rowHitRect.left, rowHitRect.top)
        return TouchTarget(key, keyHitRect)
    }

    private fun dispatchMotionEventToTarget(
        event: MotionEvent,
        action: Int,
        pointerIndex: Int,
        target: TouchTarget
    ) {
        val childX = event.getX(pointerIndex) - target.hitRect.left
        val childY = event.getY(pointerIndex) - target.hitRect.top
        val childEvent = MotionEvent.obtain(
            event.downTime, event.eventTime, action,
            childX, childY, event.getPressure(pointerIndex), event.getSize(pointerIndex),
            event.metaState, event.xPrecision, event.yPrecision,
            event.deviceId, event.edgeFlags
        )
        try {
            target.view.dispatchTouchEvent(childEvent)
        } finally {
            childEvent.recycle()
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        // intercept ACTION_DOWN and all following events will go to parent's onTouchEvent
        return if (vivoKeypressWorkaround && ev.actionMasked == MotionEvent.ACTION_DOWN) true
        else super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (vivoKeypressWorkaround) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    releaseAllTouchTargets()
                    val pid = event.getPointerId(0)
                    val target = findTouchTarget(event, 0) ?: return false
                    touchTargets[pid] = target
                    dispatchMotionEventToTarget(event, MotionEvent.ACTION_DOWN, 0, target)
                    return true
                }
                MotionEvent.ACTION_POINTER_DOWN -> {
                    val i = event.actionIndex
                    val pid = event.getPointerId(i)
                    val target = findTouchTarget(event, i) ?: return true
                    touchTargets[pid] = target
                    dispatchMotionEventToTarget(event, MotionEvent.ACTION_DOWN, i, target)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    for (i in 0 until event.pointerCount) {
                        val target = touchTargets[event.getPointerId(i)] ?: continue
                        dispatchMotionEventToTarget(event, MotionEvent.ACTION_MOVE, i, target)
                    }
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val i = event.actionIndex
                    val pid = event.getPointerId(i)
                    val target = touchTargets[pid] ?: return true
                    dispatchMotionEventToTarget(event, MotionEvent.ACTION_UP, i, target)
                    touchTargets.remove(pid)
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val pid = event.getPointerId(0)
                    val target = touchTargets[pid]
                    if (target == null) {
                        releaseAllTouchTargets()
                        return true
                    }
                    dispatchMotionEventToTarget(event, MotionEvent.ACTION_UP, 0, target)
                    touchTargets.remove(pid)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    releaseAllTouchTargets()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    @CallSuper
    protected open fun onAction(
        action: KeyAction,
        source: KeyActionListener.Source = KeyActionListener.Source.Keyboard
    ) {
        when (action) {
            is MacroAction -> executeMacro(preprocessMacroAction(action, source))
            else -> keyActionListener?.onKeyAction(action, source)
        }
    }

    private fun selectSwipeAltTarget(view: View, totalY: Int): AltTextSwipeTarget? {
        if (totalY == 0) return null
        return when (swipeSymbolDirection) {
            SwipeSymbolDirection.Up ->
                AltTextSwipeTarget.Primary.takeIf { totalY < 0 }
            SwipeSymbolDirection.Down ->
                ((view as? SwipeHintAwareKeyView)?.secondarySwipeTarget()
                    ?: AltTextSwipeTarget.Secondary).takeIf { totalY > 0 }
            SwipeSymbolDirection.Disabled -> null
            SwipeSymbolDirection.Auto ->
                (view as? SwipeHintAwareKeyView)?.selectAltTextSwipeTarget(totalY)
        }
    }

    // null selection means unconfigured; a selection with no action consumes the swipe.
    private data class SwipeActionSelection(val action: KeyAction?)

    private fun selectSwipeSymbolAction(
        view: View,
        totalY: Int,
        behavior: KeyDef.Behavior.Swipe
    ): SwipeActionSelection? {
        // Keep a configured physical direction ahead of labels even when its timing
        // does not match. Only an unconfigured direction may use the alt fallback.
        selectPhysicalSwipeMacro(totalY, behavior)?.let { return resolveSwipeSelection(it) }
        return selectSwipeAltAction(view, totalY, behavior)?.let {
            resolveSwipeSelection(handleDigitSwipeAction(it))
        }
    }

    private fun resolveSwipeSelection(action: KeyAction): SwipeActionSelection =
        SwipeActionSelection(
            if (action is MacroAction) action.resolveSwipeAction(currentSwipeActionState()) else action
        )

    protected open fun currentSwipeActionState(): SwipeActionState {
        val svc = getService() ?: return SwipeActionState(hasCode = false, hasCandidates = false)
        val hasCode = svc.fcitx.runImmediately {
            clientPreeditCached.isNotEmpty() || inputPanelCached.preedit.isNotEmpty()
        }
        return SwipeActionState(hasCode = hasCode, hasCandidates = svc.hasVisibleCandidates())
    }

    private fun selectSwipeAltAction(
        view: View,
        totalY: Int,
        behavior: KeyDef.Behavior.Swipe
    ): KeyAction? = when (selectSwipeAltTarget(view, totalY)) {
            AltTextSwipeTarget.Primary -> behavior.action ?: behavior.legacyMacro
            AltTextSwipeTarget.Secondary ->
                behavior.downAction ?: behavior.action ?: behavior.legacyMacro
            AltTextSwipeTarget.Uppercase ->
                (view as? AltTextKeyView)?.uppercaseSwipeAction()
            null -> null
        }

    /**
     * 处理数字副字符划动的智能逻辑：
     * - 有候选时：通过特殊标记告知 CommonKeyActionListener 选择对应序号的候选
     * - 没有候选时：直接输出数字字符
     */
    private fun handleDigitSwipeAction(action: KeyAction): KeyAction {
        // 只处理 CommitAction
        if (action !is KeyAction.CommitAction) {
            return punctuationSwipeAction(action, prefs.keyboard.punctuationSwipeStrategy.getValue())
        }

        // 检查是否是数字字符（'0'-'9'）
        val digitChar = action.text.singleOrNull()
        if (digitChar == null || !digitChar.isDigit()) {
            return punctuationSwipeAction(action, prefs.keyboard.punctuationSwipeStrategy.getValue())
        }

        // 如果没有候选，直接输出数字字符
        val svc = getService()
        if (svc == null || !svc.hasVisibleCandidates()) {
            return punctuationSwipeAction(action, prefs.keyboard.punctuationSwipeStrategy.getValue())
        }

        // 有候选时，使用特殊标记来告知 CommonKeyActionListener 这是一个数字选择候选的操作
        // CommonKeyActionListener 会识别这个特殊格式并调用 select(candidateIndex)
        val marker = 0.toChar().toString()
        return KeyAction.CommitAction(marker + action.text, action.followPunctuationMode)
    }

    /**
     * 解析按物理方向（[totalY] 正负）触发的自定义划动宏。上划取 [Behavior.Swipe.upMacro]，
     * 下划取 [Behavior.Swipe.downMacro]。明确配置的功能键事件优先于全局方向设置。
     */
    private fun selectPhysicalSwipeMacro(
        totalY: Int,
        behavior: KeyDef.Behavior.Swipe
    ): KeyAction? {
        if (totalY == 0) return null
        if (behavior.overrideDefaults) {
            return if (totalY < 0) behavior.upMacro else behavior.downMacro
        }
        return when (swipeSymbolDirection) {
            SwipeSymbolDirection.Disabled -> null
            SwipeSymbolDirection.Up -> behavior.upMacro?.takeIf { totalY < 0 }
            SwipeSymbolDirection.Down -> behavior.downMacro?.takeIf { totalY > 0 }
            SwipeSymbolDirection.Auto ->
                if (totalY < 0) behavior.upMacro else behavior.downMacro
        }
    }

    private fun selectAltPreviewText(
        view: View,
        totalY: Int,
        popup: KeyDef.Popup.AltPreview,
        behavior: KeyDef.Behavior.Swipe?
    ): String {
        val action = behavior?.let {
            selectPhysicalSwipeMacro(totalY, it) ?: selectSwipeAltAction(view, totalY, it)
        }
        if (action is MacroAction && action.timingActions.isNotEmpty() &&
            action.resolveSwipeAction(currentSwipeActionState()) == null
        ) {
            return popup.content
        }
        return when (selectSwipeAltTarget(view, totalY)) {
            AltTextSwipeTarget.Primary -> popup.alternative
            AltTextSwipeTarget.Secondary -> popup.alternative1 ?: popup.alternative
            AltTextSwipeTarget.Uppercase ->
                (view as? AltTextKeyView)?.uppercaseSwipeAction()?.text
                    ?: popup.content.uppercase()
            null -> popup.content
        }
    }

    protected open fun preprocessMacroAction(
        action: MacroAction,
        source: KeyActionListener.Source
    ): MacroAction = action

    /**
     * Execute a Macro action
     * @param macroAction the MacroAction to execute
     */
    private fun executeMacro(macroAction: MacroAction) {
        findViewTreeLifecycleOwner()?.lifecycleScope?.launch {
            // Finish dispatching the key gesture before any macro action detaches its keyboard.
            yield()
            Timber.v("executeMacro: steps=%d", macroAction.steps.size)

            // General macro execution
            for ((index, step) in macroAction.steps.withIndex()) {
                Timber.v("executeMacro: executing step %d type=%s", index, step::class.java.simpleName)
                when (step) {
                    is MacroStep.Down -> {
                        step.keys.forEach { keyRef ->
                            when (keyRef) {
                                is KeyRef.Fcitx -> {
                                    // Fcitx keys follow the Fcitx path:
                                    // - Mappable keys are sent by simulating physical keyboard events
                                    // - Unmappable keys fall back to Fcitx sendKey to avoid silent drops
                                    Timber.v("executeMacro: Down Fcitx key=%s", keyRef.code)
                                    sendFcitxKeyDown(keyRef.code)
                                }
                                is KeyRef.Android -> sendAndroidKeyDown(keyRef.code)
                            }
                        }
                        delay(50) // key interval
                    }
                    is MacroStep.Up -> {
                        step.keys.forEach { keyRef ->
                            when (keyRef) {
                                is KeyRef.Fcitx -> {
                                    Timber.v("executeMacro: Up Fcitx key=%s", keyRef.code)
                                    sendFcitxKeyUp(keyRef.code)
                                }
                                is KeyRef.Android -> sendAndroidKeyUp(keyRef.code)
                            }
                        }
                        delay(50) // key interval
                    }
                    is MacroStep.Tap -> {
                        step.keys.forEach { keyRef ->
                            when (keyRef) {
                                is KeyRef.Fcitx -> {
                                    Timber.v("executeMacro: Tap Fcitx key=%s", keyRef.code)
                                    sendFcitxKeyTap(keyRef.code)
                                }
                                is KeyRef.Android -> sendAndroidKeyTap(keyRef.code)
                            }
                        }
                        delay(50) // key interval
                    }
                    is MacroStep.Text -> {
                        Timber.v("executeMacro: Text length=%d", step.text.length)
                        commitText(step.text)
                    }
                    is MacroStep.Edit -> {
                        Timber.v("executeMacro: Edit action=%s", step.action)
                        executeEditAction(step.action)
                    }
                    is MacroStep.AppAction -> {
                        Timber.v("executeMacro: App action id=%s", step.id)
                        executeAppAction(step.id)
                    }
                    is MacroStep.Shortcut -> {
                        Timber.v("executeMacro: Shortcut modifiers=%d key=%s", step.modifiers.size, step.key)
                        executeShortcut(step.modifiers, step.key)
                    }
                }
            }
        }
    }

    /**
     * Execute shortcut as syntactic sugar:
     * modifiers down + key tap + modifiers up.
     */
    private suspend fun executeShortcut(modifiers: List<KeyRef>, key: KeyRef) {
        val modifierDownSteps = mutableListOf<KeyRef>()
        val modifierUpSteps = mutableListOf<KeyRef>()
        val normalizedKey = when (key) {
            is KeyRef.Fcitx -> {
                if (key.code.length == 1 && key.code[0].isLetter()) {
                    key.copy(code = key.code.lowercase())
                } else {
                    key
                }
            }
            is KeyRef.Android -> key
        }
        
        for (mod in modifiers) {
            val isSupportedModifier = when ((mod as? KeyRef.Fcitx)?.code) {
                "Ctrl_L", "Ctrl_R",
                "Alt_L", "Alt_R",
                "Shift_L", "Shift_R",
                "Meta_L", "Meta_R",
                "Super_L", "Super_R",
                "Hyper_L", "Hyper_R",
                "Mode_switch",
                "ISO_Level3_Shift",
                "ISO_Level5_Shift" -> true
                else -> false
            }
            if (isSupportedModifier || mod is KeyRef.Android) {
                modifierDownSteps.add(mod)
                modifierUpSteps.add(mod)
            }
        }

        // Generic down/tap/up flow
        // Press all modifiers down
        for (mod in modifierDownSteps) {
            when (mod) {
                is KeyRef.Fcitx -> sendFcitxKeyDown(mod.code)
                is KeyRef.Android -> sendAndroidKeyDown(mod.code)
            }
            delay(50)
        }
        
        // key tap
        when (normalizedKey) {
            is KeyRef.Fcitx -> sendFcitxKeyTap(normalizedKey.code)
            is KeyRef.Android -> sendAndroidKeyTap(normalizedKey.code)
        }
        delay(50)
        
        // Release all modifiers (reverse order)
        for (mod in modifierUpSteps.asReversed()) {
            when (mod) {
                is KeyRef.Fcitx -> sendFcitxKeyUp(mod.code)
                is KeyRef.Android -> sendAndroidKeyUp(mod.code)
            }
            delay(50)
        }
    }

    /**
     * Execute edit actions (copy/cut/paste/selectAll/undo/redo)
     */
    private suspend fun executeEditAction(action: String) {
        val service = getService() ?: return
        val ic = service.currentInputConnection ?: return

        when (action.lowercase()) {
            "copy" -> ic.performContextMenuAction(android.R.id.copy)
            "cut" -> ic.performContextMenuAction(android.R.id.cut)
            "paste" -> ic.performContextMenuAction(android.R.id.paste)
            "selectall", "select_all" -> ic.performContextMenuAction(android.R.id.selectAll)
            "undo" -> ic.performContextMenuAction(android.R.id.undo)
            "redo" -> ic.performContextMenuAction(android.R.id.redo)
        }
    }

    private fun executeAppAction(actionId: String) {
        getService()?.inputView?.executeButtonAction(actionId)
    }

    private fun showBackspaceClearPopup(anchorView: View) {
        dismissBackspaceClearPopup()
        backspaceClearTriggered = false
        val popupWidth = anchorView.width * 2
        val popupHeight = dp(40)
        val textView = TextView(context).apply {
            text = "上滑清空🆑"
            gravity = Gravity.CENTER
            setTextColor(theme.keyTextColor)
            textSize = 14f
            val bg = GradientDrawable().apply {
                setColor(theme.altKeyBackgroundColor)
                cornerRadius = dp(8f)
            }
            background = bg
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val popup = PopupWindow(textView, popupWidth, popupHeight, false).apply {
            isTouchable = false
            isOutsideTouchable = false
            animationStyle = 0
        }
        val xOffset = -(anchorView.width / 2)
        val yOffset = -(popupHeight + anchorView.height)
        popup.showAsDropDown(anchorView, xOffset, yOffset)
        backspaceClearPopup = popup
    }

    private fun dismissBackspaceClearPopup() {
        backspaceClearPopup?.dismiss()
        backspaceClearPopup = null
    }

    private fun checkBackspaceClearPopupHit(anchorView: View, touchX: Float, touchY: Float): Boolean {
        backspaceClearPopup ?: return false
        val popupWidth = anchorView.width * 2
        val popupHeight = dp(40)
        val popupLeft = -(anchorView.width / 2).toFloat()
        val popupRight = popupLeft + popupWidth
        return touchX in popupLeft..popupRight && touchY in -(popupHeight.toFloat())..0f
    }

    private fun executeClearAll() {
        val service = getService() ?: return
        val ic = service.currentInputConnection ?: return
        ic.beginBatchEdit()
        ic.performContextMenuAction(android.R.id.selectAll)
        ic.commitText("", 1)
        ic.endBatchEdit()
    }

    /**
     * Check whether it is a function key (F1-F12)
     */
    private fun isFunctionKey(code: String): Boolean {
        return code.matches(Regex("^F(1[0-2]|[1-9])$"))
    }

    /**
     * Check whether it is a modifier key
     * Includes Ctrl, Alt, Shift, Meta, Super, Hyper, and Mode_switch
     */
    private fun isModifierKey(code: String): Boolean {
        return code in arrayOf(
            "Ctrl_L", "Ctrl_R",
            "Alt_L", "Alt_R",
            "Shift_L", "Shift_R",
            "Meta_L", "Meta_R",
            "Super_L", "Super_R",
            "Hyper_L", "Hyper_R",
            "Mode_switch",
            "ISO_Level3_Shift",
            "ISO_Level5_Shift"
        )
    }

    /**
     * Map Fcitx key name to Android key code
     */
    private fun mapFcitxToAndroidKey(code: String): Int {
        return when (code) {
            "Ctrl_L" -> android.view.KeyEvent.KEYCODE_CTRL_LEFT
            "Ctrl_R" -> android.view.KeyEvent.KEYCODE_CTRL_RIGHT
            "Shift_L" -> android.view.KeyEvent.KEYCODE_SHIFT_LEFT
            "Shift_R" -> android.view.KeyEvent.KEYCODE_SHIFT_RIGHT
            "Alt_L" -> android.view.KeyEvent.KEYCODE_ALT_LEFT
            "Alt_R" -> android.view.KeyEvent.KEYCODE_ALT_RIGHT
            "Meta_L" -> android.view.KeyEvent.KEYCODE_META_LEFT
            "Meta_R" -> android.view.KeyEvent.KEYCODE_META_RIGHT
            "Enter" -> android.view.KeyEvent.KEYCODE_ENTER
            "Tab" -> android.view.KeyEvent.KEYCODE_TAB
            "Escape" -> android.view.KeyEvent.KEYCODE_ESCAPE
            "Space" -> android.view.KeyEvent.KEYCODE_SPACE
            "Delete" -> android.view.KeyEvent.KEYCODE_FORWARD_DEL
            "BackSpace" -> android.view.KeyEvent.KEYCODE_DEL
            "Home" -> android.view.KeyEvent.KEYCODE_MOVE_HOME
            "End" -> android.view.KeyEvent.KEYCODE_MOVE_END
            "Page_Up" -> android.view.KeyEvent.KEYCODE_PAGE_UP
            "Page_Down" -> android.view.KeyEvent.KEYCODE_PAGE_DOWN
            "Left" -> android.view.KeyEvent.KEYCODE_DPAD_LEFT
            "Right" -> android.view.KeyEvent.KEYCODE_DPAD_RIGHT
            "Up" -> android.view.KeyEvent.KEYCODE_DPAD_UP
            "Down" -> android.view.KeyEvent.KEYCODE_DPAD_DOWN
            "F1" -> android.view.KeyEvent.KEYCODE_F1
            "F2" -> android.view.KeyEvent.KEYCODE_F2
            "F3" -> android.view.KeyEvent.KEYCODE_F3
            "F4" -> android.view.KeyEvent.KEYCODE_F4
            "F5" -> android.view.KeyEvent.KEYCODE_F5
            "F6" -> android.view.KeyEvent.KEYCODE_F6
            "F7" -> android.view.KeyEvent.KEYCODE_F7
            "F8" -> android.view.KeyEvent.KEYCODE_F8
            "F9" -> android.view.KeyEvent.KEYCODE_F9
            "F10" -> android.view.KeyEvent.KEYCODE_F10
            "F11" -> android.view.KeyEvent.KEYCODE_F11
            "F12" -> android.view.KeyEvent.KEYCODE_F12
            "A" -> android.view.KeyEvent.KEYCODE_A
            "B" -> android.view.KeyEvent.KEYCODE_B
            "C" -> android.view.KeyEvent.KEYCODE_C
            "D" -> android.view.KeyEvent.KEYCODE_D
            "E" -> android.view.KeyEvent.KEYCODE_E
            "F" -> android.view.KeyEvent.KEYCODE_F
            "G" -> android.view.KeyEvent.KEYCODE_G
            "H" -> android.view.KeyEvent.KEYCODE_H
            "I" -> android.view.KeyEvent.KEYCODE_I
            "J" -> android.view.KeyEvent.KEYCODE_J
            "K" -> android.view.KeyEvent.KEYCODE_K
            "L" -> android.view.KeyEvent.KEYCODE_L
            "M" -> android.view.KeyEvent.KEYCODE_M
            "N" -> android.view.KeyEvent.KEYCODE_N
            "O" -> android.view.KeyEvent.KEYCODE_O
            "P" -> android.view.KeyEvent.KEYCODE_P
            "Q" -> android.view.KeyEvent.KEYCODE_Q
            "R" -> android.view.KeyEvent.KEYCODE_R
            "S" -> android.view.KeyEvent.KEYCODE_S
            "T" -> android.view.KeyEvent.KEYCODE_T
            "U" -> android.view.KeyEvent.KEYCODE_U
            "V" -> android.view.KeyEvent.KEYCODE_V
            "W" -> android.view.KeyEvent.KEYCODE_W
            "X" -> android.view.KeyEvent.KEYCODE_X
            "Y" -> android.view.KeyEvent.KEYCODE_Y
            "Z" -> android.view.KeyEvent.KEYCODE_Z
            "0" -> android.view.KeyEvent.KEYCODE_0
            "1" -> android.view.KeyEvent.KEYCODE_1
            "2" -> android.view.KeyEvent.KEYCODE_2
            "3" -> android.view.KeyEvent.KEYCODE_3
            "4" -> android.view.KeyEvent.KEYCODE_4
            "5" -> android.view.KeyEvent.KEYCODE_5
            "6" -> android.view.KeyEvent.KEYCODE_6
            "7" -> android.view.KeyEvent.KEYCODE_7
            "8" -> android.view.KeyEvent.KEYCODE_8
            "9" -> android.view.KeyEvent.KEYCODE_9
            // Shift+number symbols on standard layouts.
            "exclam", "Exclam" -> android.view.KeyEvent.KEYCODE_1
            "at", "At" -> android.view.KeyEvent.KEYCODE_2
            "numbersign", "Numbersign" -> android.view.KeyEvent.KEYCODE_3
            "dollar", "Dollar" -> android.view.KeyEvent.KEYCODE_4
            "percent", "Percent" -> android.view.KeyEvent.KEYCODE_5
            "asciicircum", "Asciicircum" -> android.view.KeyEvent.KEYCODE_6
            "ampersand", "Ampersand" -> android.view.KeyEvent.KEYCODE_7
            "asterisk", "Asterisk", "multiply", "Multiply" -> android.view.KeyEvent.KEYCODE_8
            // Parentheses are produced from Shift+9/Shift+0 on standard layouts.
            "parenleft", "Parenleft" -> android.view.KeyEvent.KEYCODE_9
            "parenright", "Parenright" -> android.view.KeyEvent.KEYCODE_0
            // Symbol keys (only Android-supported keycodes)
            "minus", "Minus" -> android.view.KeyEvent.KEYCODE_MINUS
            "underscore", "Underscore" -> android.view.KeyEvent.KEYCODE_MINUS
            "equal", "Equal" -> android.view.KeyEvent.KEYCODE_EQUALS
            "plus", "Plus", "Add" -> android.view.KeyEvent.KEYCODE_EQUALS
            "bracketleft", "Bracketleft", "Bracket_L" -> android.view.KeyEvent.KEYCODE_LEFT_BRACKET
            "braceleft", "Braceleft" -> android.view.KeyEvent.KEYCODE_LEFT_BRACKET
            "bracketright", "Bracketright", "Bracket_R" -> android.view.KeyEvent.KEYCODE_RIGHT_BRACKET
            "braceright", "Braceright" -> android.view.KeyEvent.KEYCODE_RIGHT_BRACKET
            "backslash", "Backslash" -> android.view.KeyEvent.KEYCODE_BACKSLASH
            "bar", "Bar" -> android.view.KeyEvent.KEYCODE_BACKSLASH
            "semicolon", "Semicolon" -> android.view.KeyEvent.KEYCODE_SEMICOLON
            "colon", "Colon" -> android.view.KeyEvent.KEYCODE_SEMICOLON
            "apostrophe", "Apostrophe" -> android.view.KeyEvent.KEYCODE_APOSTROPHE
            "quotedbl", "Quotedbl" -> android.view.KeyEvent.KEYCODE_APOSTROPHE
            "comma", "Comma", "less", "Less", "Separator" -> android.view.KeyEvent.KEYCODE_COMMA
            "period", "Period", "greater", "Greater" -> android.view.KeyEvent.KEYCODE_PERIOD
            "slash", "Slash", "question", "Question", "Divide" -> android.view.KeyEvent.KEYCODE_SLASH
            "grave", "Grave" -> android.view.KeyEvent.KEYCODE_GRAVE
            // KEYCODE_GRAVE + Shift can produce '~', so map asciitilde aliases here too.
            "asciitilde", "Asciitilde", "tilde", "Tilde" -> android.view.KeyEvent.KEYCODE_GRAVE
            // Special keys
            "Print" -> android.view.KeyEvent.KEYCODE_SYSRQ
            "Menu" -> android.view.KeyEvent.KEYCODE_MENU
            "Scroll_Lock" -> android.view.KeyEvent.KEYCODE_SCROLL_LOCK
            "Pause" -> android.view.KeyEvent.KEYCODE_BREAK
            "Break" -> android.view.KeyEvent.KEYCODE_BREAK
            "Insert" -> android.view.KeyEvent.KEYCODE_INSERT
            "Caps_Lock" -> android.view.KeyEvent.KEYCODE_CAPS_LOCK
            "Num_Lock" -> android.view.KeyEvent.KEYCODE_NUM_LOCK
            "Super_L" -> android.view.KeyEvent.KEYCODE_META_LEFT
            "Super_R" -> android.view.KeyEvent.KEYCODE_META_RIGHT
            // Numpad keys
            "KP_Space" -> android.view.KeyEvent.KEYCODE_SPACE
            "KP_Tab" -> android.view.KeyEvent.KEYCODE_TAB
            "KP_0" -> android.view.KeyEvent.KEYCODE_NUMPAD_0
            "KP_1" -> android.view.KeyEvent.KEYCODE_NUMPAD_1
            "KP_2" -> android.view.KeyEvent.KEYCODE_NUMPAD_2
            "KP_3" -> android.view.KeyEvent.KEYCODE_NUMPAD_3
            "KP_4" -> android.view.KeyEvent.KEYCODE_NUMPAD_4
            "KP_5" -> android.view.KeyEvent.KEYCODE_NUMPAD_5
            "KP_6" -> android.view.KeyEvent.KEYCODE_NUMPAD_6
            "KP_7" -> android.view.KeyEvent.KEYCODE_NUMPAD_7
            "KP_8" -> android.view.KeyEvent.KEYCODE_NUMPAD_8
            "KP_9" -> android.view.KeyEvent.KEYCODE_NUMPAD_9
            "KP_Enter" -> android.view.KeyEvent.KEYCODE_NUMPAD_ENTER
            "KP_Add" -> android.view.KeyEvent.KEYCODE_NUMPAD_ADD
            "KP_Subtract" -> android.view.KeyEvent.KEYCODE_NUMPAD_SUBTRACT
            "KP_Multiply" -> android.view.KeyEvent.KEYCODE_NUMPAD_MULTIPLY
            "KP_Divide" -> android.view.KeyEvent.KEYCODE_NUMPAD_DIVIDE
            "KP_Decimal" -> android.view.KeyEvent.KEYCODE_NUMPAD_DOT
            "KP_Equal" -> android.view.KeyEvent.KEYCODE_NUMPAD_EQUALS
            "KP_Separator" -> android.view.KeyEvent.KEYCODE_NUMPAD_COMMA
            else -> {
                // For other keys, try converting to lowercase letters
                val lower = code.lowercase()
                if (lower.length == 1 && lower[0] in 'a'..'z') {
                    android.view.KeyEvent.KEYCODE_A + (lower[0] - 'a')
                } else {
                    // Unknown key: default to Fcitx
                    -1
                }
            }
        }
    }

    private fun mapSpecialFcitxToAndroidKey(code: String): Int? {
        return when (code) {
            "Shift_L" -> KeyEvent.KEYCODE_SHIFT_LEFT
            "Shift_R" -> KeyEvent.KEYCODE_SHIFT_RIGHT
            "Ctrl_L" -> KeyEvent.KEYCODE_CTRL_LEFT
            "Ctrl_R" -> KeyEvent.KEYCODE_CTRL_RIGHT
            "Alt_L" -> KeyEvent.KEYCODE_ALT_LEFT
            "Alt_R" -> KeyEvent.KEYCODE_ALT_RIGHT
            "Meta_L" -> KeyEvent.KEYCODE_META_LEFT
            "Meta_R" -> KeyEvent.KEYCODE_META_RIGHT
            "Super_L" -> KeyEvent.KEYCODE_META_LEFT
            "Super_R" -> KeyEvent.KEYCODE_META_RIGHT
            "Hyper_L" -> KeyEvent.KEYCODE_FUNCTION
            "Hyper_R" -> KeyEvent.KEYCODE_FUNCTION
            "Mode_switch" -> KeyEvent.KEYCODE_ALT_RIGHT
            "ISO_Level3_Shift" -> KeyEvent.KEYCODE_ALT_RIGHT
            "ISO_Level5_Shift" -> KeyEvent.KEYCODE_ALT_RIGHT
            else -> null
        }
    }

    private fun shouldShiftSymbol(code: String): Boolean {
        return when (code.lowercase()) {
            "underscore", "plus", "braceleft", "braceright", "bar",
            "colon", "quotedbl", "less", "greater", "question",
            "exclam", "at", "numbersign", "dollar", "percent",
            "asciicircum", "ampersand", "asterisk", "multiply", "parenleft", "parenright",
            "add",
            "asciitilde", "tilde" -> true
            else -> false
        }
    }

    private fun mapFcitxToScanCode(code: String, keyCode: Int): Int {
        val known = when (code) {
            "Shift_L" -> 42
            "Shift_R" -> 54
            "Ctrl_L" -> 29
            "Ctrl_R" -> 97
            "Alt_L" -> 56
            "Alt_R" -> 100
            "Meta_L" -> 125
            "Meta_R" -> 126
            "F1" -> 59
            "F2" -> 60
            "F3" -> 61
            "F4" -> 62
            "F5" -> 63
            "F6" -> 64
            "F7" -> 65
            "F8" -> 66
            "F9" -> 67
            "F10" -> 68
            "F11" -> 87
            "F12" -> 88
            else -> null
        }
        if (known != null) {
            return known
        }
        return if (keyCode >= 0) {
            // Use try-catch to handle potential exceptions from generated code
            try {
                val uncached = Int.MIN_VALUE
                val cached = cachedMacroScancodes.get(keyCode, uncached)
                val scanCode = if (cached != uncached) cached else {
                    ScancodeMapping.keyCodeToScancode(keyCode).also {
                        cachedMacroScancodes.put(keyCode, it)
                    }
                }
                if (scanCode != 0) scanCode else 0
            } catch (e: Exception) {
                Timber.w("keyCodeToScancode failed for keyCode=$keyCode: ${e.message}")
                0
            }
        } else 0
    }

    /**
     * Send Fcitx key tap event (down + up)
     */
    private suspend fun sendFcitxKeyTap(code: String) {
        val isLetter = code.length == 1 && code[0].isLetter()
        val isUppercaseLetter = isLetter && code[0].isUpperCase()
        val capsOn = isSimulatedCapsLockOn()
        val shouldPressShift = if (isLetter) {
            isUppercaseLetter.xor(capsOn)
        } else {
            shouldShiftSymbol(code)
        }
        val fallbackAct = if (isLetter) code.lowercase() else code
        // For modifier keys (e.g. Shift), keep press time longer so Rime can recognize standalone Shift
        val isMod = isModifierKey(code)
        val keyHoldDelayMs = if (isMod) 150L else 50L

        val keyCode = mapSpecialFcitxToAndroidKey(code) ?: mapFcitxToAndroidKey(code)
        val scanCode = mapFcitxToScanCode(code, keyCode)

        // Send through the physical keyboard path so Rime can recognize correctly
        val service = getService()
        if (service != null && keyCode >= 0) {
            if (shouldPressShift) {
                service.sendSimulatedKeyEvent(shiftKeyCode, shiftScanCode, KeyEvent.ACTION_DOWN, fromMacro = true)
            }
            // Key down
            service.sendSimulatedKeyEvent(keyCode, scanCode, KeyEvent.ACTION_DOWN, fromMacro = true)
            delay(keyHoldDelayMs)
            // Key up
            service.sendSimulatedKeyEvent(keyCode, scanCode, KeyEvent.ACTION_UP, fromMacro = true)
            if (shouldPressShift) {
                service.sendSimulatedKeyEvent(shiftKeyCode, shiftScanCode, KeyEvent.ACTION_UP, fromMacro = true)
            }
        } else {
            val states = if (shouldPressShift) KeyStates(KeyState.Virtual, KeyState.Shift) else KeyStates.Empty
            // Fall back to original method
            onAction(
                KeyAction.FcitxKeyAction(act = fallbackAct, code = scanCode, states = states, up = false),
                KeyActionListener.Source.Keyboard
            )
            delay(keyHoldDelayMs)
            onAction(
                KeyAction.FcitxKeyAction(act = fallbackAct, code = scanCode, states = states, up = true),
                KeyActionListener.Source.Keyboard
            )
        }
    }

    /**
     * Send Fcitx key down event
     */
    private fun sendFcitxKeyDown(code: String) {
        val isLetter = code.length == 1 && code[0].isLetter()
        val isUppercaseLetter = isLetter && code[0].isUpperCase()
        val capsOn = isSimulatedCapsLockOn()
        val shouldPressShift = if (isLetter) {
            isUppercaseLetter.xor(capsOn)
        } else {
            shouldShiftSymbol(code)
        }
        val fallbackAct = if (isLetter) code.lowercase() else code
        val keyCode = mapSpecialFcitxToAndroidKey(code) ?: mapFcitxToAndroidKey(code)
        val scanCode = mapFcitxToScanCode(code, keyCode)

        // Send through the physical keyboard path so Rime can recognize correctly
        val service = getService()
        if (service != null && keyCode >= 0) {
            if (shouldPressShift) {
                service.sendSimulatedKeyEvent(shiftKeyCode, shiftScanCode, KeyEvent.ACTION_DOWN, fromMacro = true)
            }
            service.sendSimulatedKeyEvent(keyCode, scanCode, KeyEvent.ACTION_DOWN, fromMacro = true)
        } else {
            val states = if (shouldPressShift) KeyStates(KeyState.Virtual, KeyState.Shift) else KeyStates.Empty
            // Fall back to original method
            onAction(
                KeyAction.FcitxKeyAction(act = fallbackAct, code = scanCode, states = states, up = false),
                KeyActionListener.Source.Keyboard
            )
        }
    }

    /**
     * Send Fcitx key up event
     */
    private fun sendFcitxKeyUp(code: String) {
        val isLetter = code.length == 1 && code[0].isLetter()
        val isUppercaseLetter = isLetter && code[0].isUpperCase()
        val capsOn = isSimulatedCapsLockOn()
        val shouldPressShift = if (isLetter) {
            isUppercaseLetter.xor(capsOn)
        } else {
            shouldShiftSymbol(code)
        }
        val fallbackAct = if (isLetter) code.lowercase() else code
        val keyCode = mapSpecialFcitxToAndroidKey(code) ?: mapFcitxToAndroidKey(code)
        val scanCode = mapFcitxToScanCode(code, keyCode)

        // Send through the physical keyboard path so Rime can recognize correctly
        val service = getService()
        if (service != null && keyCode >= 0) {
            service.sendSimulatedKeyEvent(keyCode, scanCode, KeyEvent.ACTION_UP, fromMacro = true)
            if (shouldPressShift) {
                service.sendSimulatedKeyEvent(shiftKeyCode, shiftScanCode, KeyEvent.ACTION_UP, fromMacro = true)
            }
        } else {
            val states = if (shouldPressShift) KeyStates(KeyState.Virtual, KeyState.Shift) else KeyStates.Empty
            // Fall back to original method
            onAction(
                KeyAction.FcitxKeyAction(act = fallbackAct, code = scanCode, states = states, up = true),
                KeyActionListener.Source.Keyboard
            )
        }
    }

    /**
     * Get FcitxInputMethodService instance
     */
    private fun getService(): org.fxboomk.fcitx5.android.input.FcitxInputMethodService? {
        // Try obtaining directly from context
        var ctx = context
        while (ctx is android.content.ContextWrapper) {
            if (ctx is org.fxboomk.fcitx5.android.input.FcitxInputMethodService) {
                return ctx
            }
            ctx = ctx.baseContext
        }
        return context as? org.fxboomk.fcitx5.android.input.FcitxInputMethodService
    }

    protected fun isSimulatedCapsLockOn(): Boolean {
        return getService()?.isSimulatedCapsLockOn() == true
    }

    /**
     * Send Android key down event
     */
    private fun sendAndroidKeyDown(keyCode: Int) {
        if (keyCode < 0) return
        val service = getService() ?: return
        val event = android.view.KeyEvent(
            android.view.KeyEvent.ACTION_DOWN,
            keyCode
        )
        service.currentInputConnection?.sendKeyEvent(event)
    }

    /**
     * Send Android key up event
     */
    private fun sendAndroidKeyUp(keyCode: Int) {
        if (keyCode < 0) return
        val service = getService() ?: return
        val event = android.view.KeyEvent(
            android.view.KeyEvent.ACTION_UP,
            keyCode
        )
        service.currentInputConnection?.sendKeyEvent(event)
    }

    /**
     * Send Android key tap event (down + up)
     */
    private fun sendAndroidKeyTap(keyCode: Int) {
        if (keyCode < 0) return
        val service = getService() ?: return
        val downEvent = android.view.KeyEvent(
            android.view.KeyEvent.ACTION_DOWN,
            keyCode
        )
        val upEvent = android.view.KeyEvent(
            android.view.KeyEvent.ACTION_UP,
            keyCode
        )
        service.currentInputConnection?.sendKeyEvent(downEvent)
        service.currentInputConnection?.sendKeyEvent(upEvent)
    }

    /**
     * Commit text
     */
    private fun commitText(text: String) {
        keyActionListener?.onKeyAction(KeyAction.CommitAction(text), KeyActionListener.Source.Keyboard)
    }

    @CallSuper
    protected open fun onPopupAction(action: PopupAction) {
        popupActionListener?.onPopupAction(action)
    }

    private fun onPopupChangeFocus(viewId: Int, x: Float, y: Float): Boolean {
        val changeFocusAction = PopupAction.ChangeFocusAction(viewId, x, y)
        popupActionListener?.onPopupAction(changeFocusAction)
        return changeFocusAction.outResult
    }

    private fun onPopupTrigger(viewId: Int): Boolean {
        val triggerAction = PopupAction.TriggerAction(viewId)
        // ask popup keyboard whether there's a pending KeyAction
        onPopupAction(triggerAction)
        val action = triggerAction.outAction ?: return false
        onAction(action, KeyActionListener.Source.Popup)
        onPopupAction(PopupAction.DismissAction(viewId))
        return true
    }

    open fun onAttach() {
        updateGboardStyleIcons()
    }

    open fun onReturnDrawableUpdate(@DrawableRes returnDrawable: Int) {
        val resolvedReturnId = when (returnDrawable) {
            R.drawable.ic_baseline_arrow_forward_24 -> KeyIconIds.RETURN_GO
            R.drawable.ic_baseline_search_24 -> KeyIconIds.RETURN_SEARCH
            R.drawable.ic_baseline_send_24 -> KeyIconIds.RETURN_SEND
            R.drawable.ic_baseline_keyboard_tab_24 -> KeyIconIds.RETURN_NEXT
            R.drawable.ic_baseline_keyboard_tab_reverse_24 -> KeyIconIds.RETURN_PREVIOUS
            R.drawable.ic_baseline_done_24 -> KeyIconIds.RETURN_DONE
            else -> KeyIconIds.RETURN
        }
        val fallback = resolveGboardReturnDrawable(returnDrawable)
        val drawable = KeyIconThemeStore.resolveDrawableObject(context, resolvedReturnId, fallback)
        allViews.forEach { view ->
            if (view.tag == R.id.button_return) {
                when (view) {
                    is ImageKeyView -> drawable?.let(view.img::setImageDrawable)
                    is ImageAltTextKeyView -> drawable?.let(view.img::setImageDrawable)
                }
            }
        }
    }

    protected fun resolveGboardReturnDrawable(@DrawableRes returnDrawable: Int): Int {
        return if (
            returnDrawable == R.drawable.ic_baseline_keyboard_return_24 &&
            org.fxboomk.fcitx5.android.data.theme.ThemeManager.prefs.gboardStyleSideKeys.getValue()
        ) {
            R.drawable.ic_rounded_keyboard_return_24
        } else {
            returnDrawable
        }
    }

    protected fun updateGboardStyleIcons() {
        val gboardStyle = org.fxboomk.fcitx5.android.data.theme.ThemeManager.prefs.gboardStyleSideKeys.getValue()
        val bsDrawable = KeyIconThemeStore.resolveDrawableObject(context,
            KeyIconIds.BACKSPACE,
            if (gboardStyle) R.drawable.ic_outline_backspace_24 else R.drawable.ic_baseline_backspace_24
        )
        val retDrawable = KeyIconThemeStore.resolveDrawableObject(context,
            KeyIconIds.RETURN,
            if (gboardStyle) R.drawable.ic_rounded_keyboard_return_24 else R.drawable.ic_baseline_keyboard_return_24
        )
        allViews.forEach { view ->
            when (view.tag) {
                R.id.button_backspace -> when (view) {
                    is ImageKeyView -> bsDrawable?.let(view.img::setImageDrawable)
                    is ImageAltTextKeyView -> bsDrawable?.let(view.img::setImageDrawable)
                }
                R.id.button_return -> when (view) {
                    is ImageKeyView -> retDrawable?.let(view.img::setImageDrawable)
                    is ImageAltTextKeyView -> retDrawable?.let(view.img::setImageDrawable)
                }
            }
        }
    }

    open fun onPunctuationUpdate(mapping: Map<String, String>) {
        // do nothing by default
    }

    open fun onInputMethodUpdate(ime: InputMethodEntry) {
        // do nothing by default
    }

    open fun onDetach() {
        releaseAllTouchTargets()
    }

}
