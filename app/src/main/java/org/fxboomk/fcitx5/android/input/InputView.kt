/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */

@file:Suppress("ClickableViewAccessibility")
package org.fxboomk.fcitx5.android.input

import android.annotation.SuppressLint
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.Point
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.Shader
import androidx.core.content.ContextCompat
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.SystemClock
import android.view.GestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestionsResponse
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.ListPopupWindow
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import androidx.preference.PreferenceManager
import androidx.core.graphics.ColorUtils
import androidx.core.view.doOnNextLayout
import androidx.core.view.updateLayoutParams
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.core.CapabilityFlags
import org.fxboomk.fcitx5.android.core.CapabilityFlag
import org.fxboomk.fcitx5.android.core.FcitxEvent
import org.fxboomk.fcitx5.android.core.FcitxKeyMapping
import org.fxboomk.fcitx5.android.daemon.FcitxConnection
import org.fxboomk.fcitx5.android.daemon.launchOnReady
import org.fxboomk.fcitx5.android.data.clipboard.ClipboardManager
import org.fxboomk.fcitx5.android.data.clipboard.ClipboardSearchCategory
import org.fxboomk.fcitx5.android.data.clipboard.clipboardSearchCommitText
import org.fxboomk.fcitx5.android.data.prefs.AppPrefs
import org.fxboomk.fcitx5.android.data.prefs.CandidateBarHeightSettings
import org.fxboomk.fcitx5.android.data.prefs.SplitKeyboardStateManager
import org.fxboomk.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fxboomk.fcitx5.android.data.theme.Theme
import org.fxboomk.fcitx5.android.data.theme.ThemeManager
import org.fxboomk.fcitx5.android.input.bar.KawaiiBarComponent
import org.fxboomk.fcitx5.android.ui.main.settings.PreeditStyleResolver
import org.fxboomk.fcitx5.android.utils.DarkenColorFilter
import org.fxboomk.fcitx5.android.input.clipboard.ClipboardSearchOverlay
import org.fxboomk.fcitx5.android.input.config.ConfigChangeListener
import org.fxboomk.fcitx5.android.input.config.ConfigProviders
import org.fxboomk.fcitx5.android.input.config.UserJsonConfigStore
import org.fxboomk.fcitx5.android.input.broadcast.InputBroadcaster
import org.fxboomk.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fxboomk.fcitx5.android.input.broadcast.PreeditEmptyStateComponent
import org.fxboomk.fcitx5.android.input.broadcast.PunctuationComponent
import org.fxboomk.fcitx5.android.input.broadcast.ReturnKeyDrawableComponent
import org.fxboomk.fcitx5.android.input.candidates.expanded.ExpandedCandidateStyle
import org.fxboomk.fcitx5.android.input.candidates.horizontal.HorizontalCandidateComponent
import org.fxboomk.fcitx5.android.input.candidates.expanded.window.BaseExpandedCandidateWindow
import org.fxboomk.fcitx5.android.input.candidates.expanded.window.FlexboxExpandedCandidateWindow
import org.fxboomk.fcitx5.android.input.candidates.expanded.window.GridExpandedCandidateWindow
import org.fxboomk.fcitx5.android.input.predict.AiSuggestionOverlay
import org.fxboomk.fcitx5.android.input.candidates.isCandidateVisibleToUser
import org.fxboomk.fcitx5.android.input.predict.AiSuggestionStripComponent
import org.fxboomk.fcitx5.android.input.predict.AiCandidateAction
import org.fxboomk.fcitx5.android.input.bar.ui.ToolButton
import org.fxboomk.fcitx5.android.input.dialog.LlmQuickSettingsDialog
import org.fxboomk.fcitx5.android.input.predict.hasInteractiveAiContent
import org.fxboomk.fcitx5.android.input.predict.LlmPrefs
import org.fxboomk.fcitx5.android.input.keyboard.CommonKeyActionListener
import org.fxboomk.fcitx5.android.input.action.ButtonAction
import org.fxboomk.fcitx5.android.input.keyboard.BaseKeyboard
import org.fxboomk.fcitx5.android.input.keyboard.KeyView
import org.fxboomk.fcitx5.android.input.keyboard.KeyAction
import org.fxboomk.fcitx5.android.input.keyboard.KeyboardWindow
import org.fxboomk.fcitx5.android.input.editing.GestureEditingWindow
import org.fxboomk.fcitx5.android.input.editing.SelectedTextAiAction
import org.fxboomk.fcitx5.android.input.assistant.AiAssistant
import org.fxboomk.fcitx5.android.input.keyboard.KeyboardHeightOverrideTarget
import org.fxboomk.fcitx5.android.input.keyboard.ShuangpinKeyboardLayout
import org.fxboomk.fcitx5.android.input.keyboard.TextKeyboard
import org.fxboomk.fcitx5.android.input.keyboard.fileLevelKeyboardHeightPercentOverride
import org.fxboomk.fcitx5.android.input.keyboard.keyboardHeightOverrideTarget
import org.fxboomk.fcitx5.android.input.keyboard.keyboardHeightPercentOverride
import org.fxboomk.fcitx5.android.input.keyboard.resolveTextKeyboardLayout
import org.fxboomk.fcitx5.android.input.keyboard.withKeyboardHeightPercentOverride
import org.fxboomk.fcitx5.android.input.picker.PickerWindow
import org.fxboomk.fcitx5.android.input.picker.EmojiPanelUi
import org.fxboomk.fcitx5.android.input.picker.EMOJI_SEARCH_GRID_WEIGHT
import org.fxboomk.fcitx5.android.input.picker.emojiPicker
import org.fxboomk.fcitx5.android.input.picker.kaomojiPicker
import org.fxboomk.fcitx5.android.input.picker.symbolPicker
import org.fxboomk.fcitx5.android.input.popup.PopupComponent
import org.fxboomk.fcitx5.android.input.preedit.PreeditComponent
import org.fxboomk.fcitx5.android.input.status.ButtonsAdjustingWindow
import org.fxboomk.fcitx5.android.input.status.KeyboardLayoutProfileWindow
import org.fxboomk.fcitx5.android.input.status.StatusAreaWindow
import org.fxboomk.fcitx5.android.input.voice.VoiceActionPanel
import android.graphics.Rect
import android.graphics.Region
import android.view.MotionEvent
import androidx.constraintlayout.widget.ConstraintLayout
import java.io.File
import kotlin.math.roundToInt
import org.fxboomk.fcitx5.android.input.wm.InputWindowManager
import org.fxboomk.fcitx5.android.utils.unset
import org.fxboomk.fcitx5.android.utils.windowManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import timber.log.Timber
import org.mechdancer.dependency.DynamicScope
import org.mechdancer.dependency.manager.wrapToUniqueComponent
import org.mechdancer.dependency.plusAssign
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.above
import splitties.views.dsl.constraintlayout.below
import splitties.views.dsl.constraintlayout.bottomOfParent
import splitties.views.dsl.constraintlayout.centerHorizontally
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.endToStartOf
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.constraintlayout.startToEndOf
import splitties.views.dsl.constraintlayout.topOfParent
import splitties.views.dsl.core.add
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.backgroundColor
import splitties.views.imageDrawable

internal fun shouldCollapsePhysicalKeyboardWindow(
    isKeyboardWindow: Boolean,
    isAdjustingMode: Boolean,
    isButtonsAdjustingOverlayVisible: Boolean,
    isVoiceActionPanelVisible: Boolean,
): Boolean = isKeyboardWindow && !isAdjustingMode && !isButtonsAdjustingOverlayVisible && !isVoiceActionPanelVisible

@SuppressLint("ViewConstructor")
class InputView(
    service: FcitxInputMethodService,
    fcitx: FcitxConnection,
    theme: Theme
) : BaseInputView(service, fcitx, theme) {
    private companion object {
        const val AI_CANDIDATE_EXPAND_DELAY_MS = 160L
        const val FLOATING_MOVE_HANDLE_AUTO_HIDE_DELAY_MS = 3_000L
    }

    private val keyBorder by ThemeManager.prefs.keyBorder

    private val customBackground = imageView {
        scaleType = ImageView.ScaleType.CENTER_CROP
    }
    private val keyBlurMaskView = KeyBlurMaskView().apply {
        visibility = GONE
    }

    private inner class KeyBlurMaskView : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val srcRect = Rect()
        private val dstRect = Rect()
        private val clipRect = Rect()
        private val clipRectF = RectF()
        private val clipPath = Path()
        private val containerLoc = IntArray(2)
        private val keyLoc = IntArray(2)
        private val blurTargetViews = ArrayList<View>(128)
        private val keyClipRects = ArrayList<Rect>(96)
        private val keyClipRadii = ArrayList<Float>(96)
        private val keyClipOval = ArrayList<Boolean>(96)
        private var blurBitmap: Bitmap? = null
        private var redrawRetryCount = 0
        private var keyRegionsDirty = true
        private var keyHierarchyDirty = true
        private var hasVisibleKey = false

        fun setBlurBitmap(
            bitmap: Bitmap?,
            brightness: Int = 70,
            blurRadius: Float = 0f,
            useRenderEffect: Boolean = false
        ) {
            blurBitmap = bitmap
            paint.colorFilter = bitmap?.let { DarkenColorFilter(100 - brightness) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRenderEffect(
                    if (useRenderEffect && bitmap != null && blurRadius > 0f) {
                        RenderEffect.createBlurEffect(blurRadius, blurRadius, Shader.TileMode.CLAMP)
                    } else {
                        null
                    }
                )
            }
            visibility = if (bitmap == null) GONE else VISIBLE
            keyRegionsDirty = true
            keyHierarchyDirty = true
            invalidate()
        }

        fun markKeyRegionsDirty(hierarchyChanged: Boolean = false) {
            keyRegionsDirty = true
            if (hierarchyChanged) {
                keyHierarchyDirty = true
            }
        }

        fun hasBlurBitmap() = blurBitmap != null

        override fun onDraw(canvas: Canvas) {
            val bitmap = blurBitmap ?: return
            if (width <= 0 || height <= 0) return
            calculateCenterCropSource(bitmap.width, bitmap.height, width, height, srcRect)
            dstRect.set(0, 0, width, height)

            // No key border => keys have no visible gaps, so use full-layer blur.
            if (!keyBorder) {
                canvas.drawBitmap(bitmap, srcRect, dstRect, paint)
                redrawRetryCount = 0
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRenderEffect(null)
            }

            val currentWindow = windowManager.currentWindowOrNull()
            if (currentWindow is PickerWindow) {
                // Picker panels contain large non-key areas; use full-layer blur to avoid transparent gaps.
                canvas.drawBitmap(bitmap, srcRect, dstRect, paint)
                redrawRetryCount = 0
                return
            }

            if (keyRegionsDirty) {
                rebuildKeyRegions()
            }

            var drewKeyRegion = false
            keyClipRects.forEachIndexed { index, rect ->
                val saveId = canvas.save()
                val isOval = keyClipOval.getOrElse(index) { false }
                val radius = keyClipRadii.getOrElse(index) { 0f }
                if (isOval) {
                    clipRectF.set(rect)
                    clipPath.reset()
                    clipPath.addOval(clipRectF, Path.Direction.CW)
                    canvas.clipPath(clipPath)
                } else if (radius > 0f) {
                    clipRectF.set(rect)
                    clipPath.reset()
                    clipPath.addRoundRect(clipRectF, radius, radius, Path.Direction.CW)
                    canvas.clipPath(clipPath)
                } else {
                    canvas.clipRect(rect)
                }
                canvas.drawBitmap(bitmap, srcRect, dstRect, paint)
                canvas.restoreToCount(saveId)
                drewKeyRegion = true
            }

            // Keyboard window should normally provide KeyView regions.
            // If none are available in this frame, fall back to window region to avoid transparent holes.
            if (keyClipRects.isEmpty() && currentWindow !is StatusAreaWindow && windowManager.view.isShown &&
                windowManager.view.width > 0 && windowManager.view.height > 0) {
                clipRect.set(
                    windowManager.view.left,
                    windowManager.view.top,
                    windowManager.view.right,
                    windowManager.view.bottom
                )
                if (clipRect.intersect(0, 0, width, height)) {
                    val saveId = canvas.save()
                    canvas.clipRect(clipRect)
                    canvas.drawBitmap(bitmap, srcRect, dstRect, paint)
                    canvas.restoreToCount(saveId)
                }
            }

            if (kawaiiBar.view.isShown && kawaiiBar.view.width > 0 && kawaiiBar.view.height > 0) {
                clipRect.set(
                    kawaiiBar.view.left,
                    kawaiiBar.view.top,
                    kawaiiBar.view.right,
                    kawaiiBar.view.bottom
                )
                if (clipRect.intersect(0, 0, width, height)) {
                    val saveId = canvas.save()
                    canvas.clipRect(clipRect)
                    canvas.drawBitmap(bitmap, srcRect, dstRect, paint)
                    canvas.restoreToCount(saveId)
                }
            }

            if (hasVisibleKey && !drewKeyRegion) {
                if (redrawRetryCount < 8) {
                    redrawRetryCount++
                    keyRegionsDirty = true
                    postInvalidateOnAnimation()
                }
            } else {
                redrawRetryCount = 0
            }
        }

        private fun rebuildKeyRegions() {
            keyRegionsDirty = false
            hasVisibleKey = false
            keyClipRects.clear()
            keyClipRadii.clear()
            keyClipOval.clear()
            if (keyHierarchyDirty) {
                blurTargetViews.clear()
                collectBlurTargets(windowManager.view, blurTargetViews)
                keyHierarchyDirty = false
            }
            windowManager.view.getLocationInWindow(containerLoc)
            val offsetX = windowManager.view.left
            val offsetY = windowManager.view.top
            fun buildClipRects() {
                hasVisibleKey = false
                keyClipRects.clear()
                keyClipRadii.clear()
                keyClipOval.clear()
                blurTargetViews.forEach { target ->
                    if (!target.isShown) return@forEach
                    hasVisibleKey = true
                    if (target.width <= 0 || target.height <= 0) return@forEach
                    target.getLocationInWindow(keyLoc)
                    val hMargin: Int
                    val vMargin: Int
                    val radius: Float
                    val isOval: Boolean
                    if (target is KeyView) {
                        if (target.isCircularSideKey) {
                            val (circleH, circleV) = target.resolveBlurClipInsets(target.width, target.height)
                            hMargin = circleH
                            vMargin = circleV
                            radius = 0f
                            isOval = true
                        } else {
                            hMargin = target.hMargin
                            vMargin = target.vMargin
                            radius = target.radius
                            isOval = false
                        }
                    } else {
                        hMargin = 0
                        vMargin = 0
                        radius = (target.getTag(R.id.blur_mask_clip_radius) as? Number)?.toFloat() ?: 0f
                        isOval = false
                    }
                    val relativeLeft = keyLoc[0] - containerLoc[0]
                    val relativeTop = keyLoc[1] - containerLoc[1]
                    clipRect.set(
                        relativeLeft + hMargin,
                        relativeTop + vMargin,
                        relativeLeft + target.width - hMargin,
                        relativeTop + target.height - vMargin
                    )
                    clipRect.offset(offsetX, offsetY)
                    if (!clipRect.intersect(0, 0, width, height)) return@forEach
                    val maxRadius = minOf(clipRect.width(), clipRect.height()) * 0.5f
                    keyClipRects.add(Rect(clipRect))
                    keyClipRadii.add(radius.coerceIn(0f, maxRadius))
                    keyClipOval.add(isOval)
                }
            }
            buildClipRects()
            if (!hasVisibleKey && blurTargetViews.isNotEmpty()) {
                blurTargetViews.clear()
                collectBlurTargets(windowManager.view, blurTargetViews)
                buildClipRects()
            }
        }

        private fun collectBlurTargets(view: View, out: MutableList<View>) {
            if (view is KeyView || view.getTag(R.id.blur_mask_clip_radius) is Number) {
                out.add(view)
                return
            }
            val group = view as? ViewGroup ?: return
            for (i in 0 until group.childCount) {
                collectBlurTargets(group.getChildAt(i), out)
            }
        }
    }

    private val placeholderOnClickListener = OnClickListener { }

    // use clickable view as padding, so MotionEvent can be split to padding view and keyboard view
    private val leftPaddingSpace = view(::View) {
        setOnClickListener(placeholderOnClickListener)
    }
    private val rightPaddingSpace = view(::View) {
        setOnClickListener(placeholderOnClickListener)
    }
    private val bottomPaddingSpace = view(::View) {
        // height as keyboardBottomPadding
        // bottomMargin as WindowInsets (Navigation Bar) offset
        setOnClickListener(placeholderOnClickListener)
    }

    private fun createHandleDrawable(radius: Float = dp(5).toFloat()) = GradientDrawable().apply {
        setColor(theme.accentKeyBackgroundColor)
        cornerRadius = radius
    }

    private fun calculateCenterCropSource(
        bitmapWidth: Int,
        bitmapHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        outRect: Rect
    ) {
        if (bitmapWidth <= 0 || bitmapHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) {
            outRect.set(0, 0, bitmapWidth.coerceAtLeast(0), bitmapHeight.coerceAtLeast(0))
            return
        }

        val bitmapRatio = bitmapWidth.toFloat() / bitmapHeight.toFloat()
        val targetRatio = targetWidth.toFloat() / targetHeight.toFloat()
        if (bitmapRatio > targetRatio) {
            val cropWidth = (bitmapHeight * targetRatio).toInt().coerceAtLeast(1)
            val left = (bitmapWidth - cropWidth) / 2
            outRect.set(left, 0, left + cropWidth, bitmapHeight)
        } else {
            val cropHeight = (bitmapWidth / targetRatio).toInt().coerceAtLeast(1)
            val top = (bitmapHeight - cropHeight) / 2
            outRect.set(0, top, bitmapWidth, top + cropHeight)
        }
    }

    private val blurUpdateScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var blurUpdateJob: Job? = null
    private var candidateHeightRefreshJob: Job? = null
    private var blurUpdateGeneration = 0

    private fun updateBlurMaskThemeData() {
        blurUpdateGeneration++
        val generation = blurUpdateGeneration
        blurUpdateJob?.cancel()
        if (!theme.shouldApplyBlur()) {
            keyBlurMaskView.setBlurBitmap(null)
            return
        }
        val useGpuBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !keyBorder
        blurUpdateJob = blurUpdateScope.launch {
            val bitmap = withContext(Dispatchers.Default) {
                if (useGpuBlur) theme.loadBackgroundBitmap() else theme.loadBlurredBackgroundBitmap()
            }
            if (generation != blurUpdateGeneration) return@launch
            if (useGpuBlur) {
                keyBlurMaskView.setBlurBitmap(
                    bitmap = bitmap,
                    brightness = theme.backgroundBrightness,
                    blurRadius = theme.backgroundBlurRadius,
                    useRenderEffect = true
                )
            } else {
                keyBlurMaskView.setBlurBitmap(bitmap, theme.backgroundBrightness)
            }
            refreshKeyboardBounds()
        }
    }

    private fun refreshKeyboardBounds(hierarchyChanged: Boolean = false) {
        if (!keyBlurMaskView.hasBlurBitmap()) return
        keyboardWindow.updateBounds()
        keyBlurMaskView.markKeyRegionsDirty(hierarchyChanged = hierarchyChanged)
        keyBlurMaskView.invalidate()
    }

    private var blurRefreshScheduled = false
    private var blurRefreshRemainingFrames = 0

    fun requestBlurRefresh(retryFrames: Int = 1, hierarchyChanged: Boolean = false) {
        if (!keyBlurMaskView.hasBlurBitmap()) return
        blurRefreshRemainingFrames = maxOf(blurRefreshRemainingFrames, retryFrames)
        if (blurRefreshScheduled) return
        blurRefreshScheduled = true
        postOnAnimation {
            blurRefreshScheduled = false
            if (!keyBlurMaskView.hasBlurBitmap()) {
                blurRefreshRemainingFrames = 0
                return@postOnAnimation
            }
            refreshKeyboardBounds(hierarchyChanged = hierarchyChanged)
            val remaining = blurRefreshRemainingFrames
            if (remaining > 0) {
                blurRefreshRemainingFrames = remaining - 1
                requestBlurRefresh(0, hierarchyChanged = hierarchyChanged)
            } else {
                blurRefreshRemainingFrames = 0
            }
        }
    }

    private fun updateHandlePosition() {
        if (!isFloating) return
        if (
            floatingRightHandle.layoutParams == null ||
            floatingBottomHandle.layoutParams == null ||
            adjustableHandle.layoutParams == null
        ) {
            return
        }

        val kX = keyboardView.translationX
        val kY = keyboardView.translationY
        // Use layout dimensions if available, otherwise estimate
        val kWidth = if (keyboardView.width > 0) keyboardView.width else resolveFloatingWidth()
        val kHeight = if (keyboardView.height > 0) keyboardView.height else {
            // Default components height estimate
            resolveFloatingHeight() + dp(kawaiiBar.barHeight) + keyboardBottomPaddingPx
        }
        // Visual dimensions
        val handleThickness = dp(6)
        val handleLength = dp(48)
        // Total view size including touch padding (24dp total padding, 12dp each side)
        val touchPadding = dp(12)
        val viewThickness = handleThickness + touchPadding * 2
        val viewLength = handleLength + touchPadding * 2

        // Right handle (centered vertically on right edge)
        floatingRightHandle.translationX = kX + kWidth - viewThickness / 2
        floatingRightHandle.translationY = kY + (kHeight - viewLength) / 2
        // Update drawable with insets so the visible part is small but touch area is large
        val rightDrawable = createHandleDrawable()
        floatingRightHandle.background = android.graphics.drawable.InsetDrawable(
            rightDrawable,
            touchPadding, // left
            touchPadding, // top
            touchPadding, // right
            touchPadding  // bottom
        )
        floatingRightHandle.updateLayoutParams {
            width = viewThickness
            height = viewLength
        }
        // Bottom handle (centered horizontally on bottom edge)
        floatingBottomHandle.translationX = kX + (kWidth - viewLength) / 2
        val containerHeight =
            if (height > 0) height.toFloat() else resources.displayMetrics.heightPixels.toFloat()
        floatingBottomHandle.translationY = FloatingMoveHandlePlacement.clampHandleTop(
            preferredTop = kY + kHeight - viewThickness / 2,
            containerHeight = containerHeight,
            handleHeight = viewThickness.toFloat(),
        )

        val bottomDrawable = createHandleDrawable()
        floatingBottomHandle.background = android.graphics.drawable.InsetDrawable(
            bottomDrawable,
            touchPadding, // left
            touchPadding, // top
            touchPadding, // right
            touchPadding  // bottom
        )
        floatingBottomHandle.updateLayoutParams {
            width = viewLength
            height = viewThickness
        }

        // Move handle: centered horizontally; above the keyboard by default, but flipped
        // below it when there is no room on top. See FloatingMoveHandlePlacement.
        val moveHandleSize = dp(24)
        val moveGapAbove = dp(8)
        // Keep extra clearance below to avoid the bottom resize handle's touch area.
        val moveGapBelow = dp(20)
        floatingMoveHandleAbove = FloatingMoveHandlePlacement.placement(
            keyboardTop = kY,
            keyboardHeight = kHeight.toFloat(),
            containerHeight = containerHeight,
            needAbove = (moveHandleSize + moveGapAbove).toFloat(),
            needBelow = (moveHandleSize + moveGapBelow).toFloat(),
            currentlyAbove = floatingMoveHandleAbove
        ) == FloatingMoveHandlePlacement.ABOVE
        val preferredMoveHandleX = kX + (kWidth - moveHandleSize) / 2
        val preferredMoveHandleTop = if (floatingMoveHandleAbove != false) {
            kY - moveHandleSize - moveGapAbove
        } else {
            kY + kHeight + moveGapBelow
        }
        adjustableHandle.translationX = FloatingMoveHandlePlacement.clampHandleWithinKeyboard(
            preferredStart = preferredMoveHandleX,
            keyboardStart = kX,
            keyboardExtent = kWidth.toFloat(),
            handleExtent = moveHandleSize.toFloat(),
        )
        adjustableHandle.translationY = FloatingMoveHandlePlacement.clampHandleWithinKeyboard(
            preferredStart = preferredMoveHandleTop,
            keyboardStart = kY,
            keyboardExtent = kHeight.toFloat(),
            handleExtent = moveHandleSize.toFloat(),
        )

        val moveBgDrawable = createHandleDrawable(moveHandleSize / 2f)
        val moveIconDrawable = ContextCompat.getDrawable(context, R.drawable.ic_move_handle_cross)?.mutate()
        val finalDrawable = if (moveIconDrawable != null) {
            moveIconDrawable.setTint(theme.keyTextColor)
            val inset = dp(4)
            val ld = LayerDrawable(arrayOf(moveBgDrawable, moveIconDrawable))
            ld.setLayerInset(1, inset, inset, inset, inset)
            ld
        } else {
            moveBgDrawable
        }
        adjustableHandle.background = finalDrawable
        adjustableHandle.updateLayoutParams {
            width = moveHandleSize
            height = moveHandleSize
        }
    }

    private fun clampFloatingPosition() {
        if (!isEffectiveFloating) return
        val containerWidth = if (width > 0) width else resources.displayMetrics.widthPixels
        val containerHeight = if (height > 0) height else resources.displayMetrics.heightPixels
        val keyboardWidth = if (keyboardView.width > 0) keyboardView.width else resolveFloatingWidth()
        val keyboardHeight = if (keyboardView.height > 0) {
            keyboardView.height
        } else {
            resolveFloatingHeight() + dp(kawaiiBar.barHeight) + keyboardBottomPaddingPx
        }

        val maxX = (containerWidth - keyboardWidth).coerceAtLeast(0)
        val maxY = (containerHeight - keyboardHeight).coerceAtLeast(0)
        val clampedX = keyboardView.translationX.coerceIn(0f, maxX.toFloat())
        val clampedY = keyboardView.translationY.coerceIn(0f, maxY.toFloat())

        if (clampedX != keyboardView.translationX || clampedY != keyboardView.translationY) {
            keyboardView.translationX = clampedX
            keyboardView.translationY = clampedY
        }
        preedit.ui.root.translationX = keyboardView.translationX
        preedit.ui.root.translationY = keyboardView.translationY
    }

    private fun createFloatingResizeHandleGestureDetector() =
        GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onDoubleTap(e: MotionEvent): Boolean {
                showFloatingMoveHandle()
                return true
            }
        })

    private val floatingRightHandleGestureDetector by lazy(LazyThreadSafetyMode.NONE) {
        createFloatingResizeHandleGestureDetector()
    }

    private val floatingBottomHandleGestureDetector by lazy(LazyThreadSafetyMode.NONE) {
        createFloatingResizeHandleGestureDetector()
    }

    private val floatingRightHandle = view(::View) {
        // background set in updateHandlePosition
        visibility = GONE
        // No initial translation needed, controlled by updateHandlePosition
        setOnTouchListener { v, event ->
            floatingRightHandleGestureDetector.onTouchEvent(event)
            if (!isFloating) return@setOnTouchListener false
            // Expand touch area check if needed, but since we're using padding,
            // the view itself is larger.
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    flushPendingSizeCommit()
                    floatingResizeStartWidth = resolveFloatingWidth()
                    lastResizeTouchX = event.rawX
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    v.isPressed = true
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val delta = (event.rawX - lastResizeTouchX).toInt()
                    floatingWidthPx =
                        (floatingResizeStartWidth + delta).coerceIn(minFloatingWidthPx, maxFloatingWidthPx)
                    pendingFloatingWidthCommit = true
                    schedulePendingSizeCommit()
                    // Handle position update happens in applyFloatingWidth on the next frame
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    v.isPressed = false
                    // The final adjustment must land before persisting.
                    flushPendingSizeCommit()
                    persistFloatingWidth()
                    // Also save position as resizing might have moved handlers
                    saveFloatingPosition(
                        keyboardView.translationX.toInt(),
                        keyboardView.translationY.toInt()
                    )
                    true
                }

                else -> false
            }
        }
    }

    private val floatingBottomHandle = view(::View) {
        // background set in updateHandlePosition
        visibility = GONE
        // No initial translation needed
        setOnTouchListener { v, event ->
            floatingBottomHandleGestureDetector.onTouchEvent(event)
            if (!isEffectiveFloating) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    flushPendingSizeCommit()
                    floatingResizeStartHeight = resolveFloatingHeight()
                    lastResizeTouchY = event.rawY
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    v.isPressed = true
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val delta = (event.rawY - lastResizeTouchY).toInt()
                    floatingHeightPx =
                        (floatingResizeStartHeight + delta).coerceIn(minFloatingHeightPx, maxFloatingHeightPx)
                    pendingFloatingHeightCommit = true
                    schedulePendingSizeCommit()
                    // Handle position update happens in applyFloatingHeight on the next frame
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    v.isPressed = false
                    // The final adjustment must land before persisting.
                    flushPendingSizeCommit()
                    persistFloatingHeight()
                    // Also save position as resizing might have moved handlers
                    saveFloatingPosition(
                        keyboardView.translationX.toInt(),
                        keyboardView.translationY.toInt()
                    )
                    true
                }

                else -> false
            }
        }
    }

    private val adjustableHandle = view(::View) {
        visibility = GONE
        isClickable = true
        isFocusable = true
        contentDescription = context.getString(R.string.keyboard_bottom_padding_adjustment_handle)
        setOnTouchListener { v, event ->
            // Check if we're in adjusting mode for bottom padding adjustment
            if (isAdjustingMode) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        adjustingResizeStartBottomPadding = resolveKeyboardBottomPadding()
                        lastAdjustingTouchY = event.rawY
                        v.parent?.requestDisallowInterceptTouchEvent(true)
                        v.isPressed = true
                        true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        // The setting is stored in dp, so convert the physical drag distance before
                        // applying it. Dragging up grows the bottom spacer; dragging down shrinks it.
                        val density = resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
                        val deltaPadding = ((lastAdjustingTouchY - event.rawY) / density).toInt()
                        val newPadding = (adjustingResizeStartBottomPadding + deltaPadding).coerceIn(0, 100)
                        val currentPadding = resolveKeyboardBottomPadding()
                        if (newPadding != currentPadding) {
                            if (isLayoutLandscape) {
                                keyboardPrefs.keyboardBottomPaddingLandscape.setValue(newPadding)
                            } else {
                                keyboardPrefs.keyboardBottomPadding.setValue(newPadding)
                            }
                            updateKeyboardSize()
                            keyboardView.post {
                                updateAdjustingHandlePosition()
                            }
                        }
                        true
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        updateKeyboardSize()
                        keyboardView.post { updateAdjustingHandlePosition() }
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                        v.isPressed = false
                        true
                    }

                    else -> false
                }
            } else if (isFloating) {
                // Handle floating move functionality
                v.parent?.requestDisallowInterceptTouchEvent(true)
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        lastTouchX = event.rawX
                        lastTouchY = event.rawY
                        v.isPressed = true
                        true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - lastTouchX
                        val dy = event.rawY - lastTouchY
                        keyboardView.translationX += dx
                        keyboardView.translationY += dy
                        clampFloatingPosition()
                        refreshKeyboardBounds()

                        preedit.ui.root.translationX = keyboardView.translationX
                        preedit.ui.root.translationY = keyboardView.translationY

                        updateHandlePosition()

                        lastTouchX = event.rawX
                        lastTouchY = event.rawY
                        true
                    }

                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                        v.isPressed = false
                        refreshKeyboardBounds()
                        saveFloatingPosition(
                            keyboardView.translationX.toInt(),
                            keyboardView.translationY.toInt()
                        )
                        true
                    }

                    else -> false
                }
            } else {
                // Neither in adjusting mode nor floating mode, return false
                false
            }
        }
    }

    // Adjusting mode handles
    private val adjustingHeightHandle = view(::View) {
        visibility = GONE
        contentDescription = context.getString(R.string.keyboard_height_adjustment_handle)
        // Background set via updateAdjustingHandleAppearance
        // Larger touch area, visual handle is smaller and centered
        isClickable = true
        isFocusable = true
        setOnTouchListener { v, event ->
            if (!isAdjustingMode) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Store the effective height and touch position for this drag.
                    val landscape = isLayoutLandscape
                    if (landscape != adjustingKeyboardHeightLandscape) {
                        adjustingKeyboardHeightPercent = resolveKeyboardHeightPercent()
                    }
                    adjustingKeyboardHeightLandscape = landscape
                    adjustingResizeStartHeight = resolveKeyboardHeightPercent()
                    adjustingKeyboardHeightTarget = if (onlyCurrentLayoutAdjustment) {
                        resolveCurrentLayoutSpecificHeightTarget()
                    } else {
                        null
                    }
                    adjustingKeyboardHeightFile = adjustingKeyboardHeightTarget?.let {
                        ConfigProviders.provider.textKeyboardLayoutFile()?.absoluteFile
                    }
                    lastAdjustingTouchY = event.rawY
                    // Also store the keyboard height at touch start for accurate calculation
                    adjustingStartKeyboardTop = keyboardView.top
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    v.isPressed = true
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val delta = event.rawY - lastAdjustingTouchY
                    // Calculate percent change based on touch movement
                    // Moving up (negative delta) should increase height
                    // Moving down (positive delta) should decrease height
                    val screenHeight = resources.displayMetrics.heightPixels.toFloat()
                    // Scale factor: 100px drag = 10% keyboard height change (more responsive)
                    val deltaPercent = (delta / screenHeight) * 100f
                    // Match the preference range: 10% to 90%
                    val newPercent = (adjustingResizeStartHeight - deltaPercent).toInt()
                        .coerceIn(10, 90)
                    val currentPercent = resolveKeyboardHeightPercent()
                    // Only update if value changed significantly
                    if (kotlin.math.abs(newPercent - currentPercent) >= 1) {
                        // Keep the current value transient until Done so Cancel can discard it.
                        adjustingKeyboardHeightPercent = newPercent
                        adjustingHeightValueChanged = true
                        updateKeyboardSize()
                        keyboardView.post {
                            updateAdjustingHandlePosition()
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    v.isPressed = false
                    true
                }

                else -> false
            }
        }
    }

    private val adjustingLeftMarginHandle = view(::View) {
        visibility = GONE
        setOnTouchListener { v, event ->
            if (!isAdjustingMode) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    adjustingResizeStartSidePadding = resolveKeyboardSidePadding()
                    lastAdjustingTouchX = event.rawX
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    v.isPressed = true
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val delta = (event.rawX - lastAdjustingTouchX).toInt()
                    // Scale: 100px drag = 20dp padding change
                    val deltaPadding = (delta * 0.2f).toInt()
                    val newPadding = (adjustingResizeStartSidePadding + deltaPadding).coerceIn(0, 200)
                    val currentPadding = resolveKeyboardSidePadding()
                    if (newPadding != currentPadding) {
                        if (isLayoutLandscape) {
                            keyboardPrefs.keyboardSidePaddingLandscape.setValue(newPadding)
                        } else {
                            keyboardPrefs.keyboardSidePadding.setValue(newPadding)
                        }
                        updateKeyboardSize()
                        keyboardView.post {
                            updateAdjustingHandlePosition()
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    v.isPressed = false
                    true
                }

                else -> false
            }
        }
    }

    private val adjustingRightMarginHandle = view(::View) {
        visibility = GONE
        setOnTouchListener { v, event ->
            if (!isAdjustingMode) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    adjustingResizeStartSidePadding = resolveKeyboardSidePadding()
                    lastAdjustingTouchX = event.rawX
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    v.isPressed = true
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val delta = (lastAdjustingTouchX - event.rawX).toInt()
                    // Scale: 100px drag = 20dp padding change
                    val deltaPadding = (delta * 0.2f).toInt()
                    val newPadding = (adjustingResizeStartSidePadding + deltaPadding).coerceIn(0, 200)
                    val currentPadding = resolveKeyboardSidePadding()
                    if (newPadding != currentPadding) {
                        if (isLayoutLandscape) {
                            keyboardPrefs.keyboardSidePaddingLandscape.setValue(newPadding)
                        } else {
                            keyboardPrefs.keyboardSidePadding.setValue(newPadding)
                        }
                        updateKeyboardSize()
                        keyboardView.post {
                            updateAdjustingHandlePosition()
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    v.isPressed = false
                    true
                }

                else -> false
            }
        }
    }


    // Overlay to disable keyboard input during adjusting mode
    private val adjustingOverlay = view(::View) {
        visibility = GONE
        backgroundColor = android.graphics.Color.parseColor("#60000000") // Semi-transparent black
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
        setOnTouchListener { _, _ -> true }
    }

    private val adjustingConfirmButton = view(::TextView) {
        visibility = GONE
        text = context.getString(R.string.adjusting_mode_confirm)
        gravity = Gravity.CENTER
        textSize = 13f
        minWidth = dp(76)
        minHeight = dp(48)
        setPadding(dp(12), dp(4), dp(12), dp(4))
        isSingleLine = true
        ellipsize = android.text.TextUtils.TruncateAt.END
        isClickable = true
        isFocusable = true
        setOnClickListener { exitAdjustingMode() }
    }

    private val adjustingCancelButton = view(::TextView) {
        visibility = GONE
        text = context.getString(R.string.keyboard_height_adjustment_cancel)
        gravity = Gravity.CENTER
        textSize = 13f
        minWidth = dp(76)
        minHeight = dp(48)
        setPadding(dp(12), dp(4), dp(12), dp(4))
        isSingleLine = true
        ellipsize = android.text.TextUtils.TruncateAt.END
        isClickable = true
        isFocusable = true
        setOnClickListener { cancelAdjustingMode() }
    }

    private val adjustingScopeButton = view(::TextView) {
        visibility = GONE
        gravity = Gravity.CENTER
        textSize = 13f
        minWidth = dp(76)
        minHeight = dp(48)
        isSingleLine = true
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(dp(12), dp(4), dp(12), dp(4))
        isClickable = true
        isFocusable = true
        setOnClickListener { setOnlyCurrentLayoutAdjustment(!onlyCurrentLayoutAdjustment) }
    }

    // Adjusting mode state variables
    private var adjustingResizeStartHeight = 0
    private var adjustingResizeStartSidePadding = 0
    private var adjustingResizeStartBottomPadding = 0
    private var adjustingKeyboardHeightPercent: Int? = null
    private var adjustingKeyboardHeightTarget: KeyboardHeightOverrideTarget? = null
    private var adjustingKeyboardHeightFile: File? = null
    private var adjustingKeyboardHeightLandscape = false
    private var adjustingHeightValueChanged = false
    private var onlyCurrentLayoutAdjustment = false
    private var adjustingOriginalSidePaddingPortrait = 0
    private var adjustingOriginalSidePaddingLandscape = 0
    private var adjustingOriginalBottomPaddingPortrait = 0
    private var adjustingOriginalBottomPaddingLandscape = 0
    private var lastAdjustingTouchX = 0f
    private var lastAdjustingTouchY = 0f
    private var adjustingStartKeyboardTop = 0

    private fun resolveKeyboardHeightPercent(landscape: Boolean = isLayoutLandscape): Int {
        adjustingKeyboardHeightPercent
            ?.takeIf { isAdjustingMode && landscape == adjustingKeyboardHeightLandscape }
            ?.let { return it }
        return resolveCurrentLayoutHeightPercentOverride(landscape) ?: if (landscape) {
            keyboardPrefs.keyboardHeightPercentLandscape.getValue()
        } else {
            keyboardPrefs.keyboardHeightPercent.getValue()
        }
    }

    private fun resolveCurrentLayoutHeightPercentOverride(landscape: Boolean = isLayoutLandscape): Int? {
        val ime = TextKeyboard.ime ?: return null
        val json = TextKeyboard.textLayoutJson ?: return null
        // 优先级：子模式覆写 > 父级输入法布局覆写 > 文件级覆写（全局默认由调用方兜底）
        return resolveTextKeyboardLayout(
            json = json,
            uniqueName = ime.uniqueName,
            displayName = ime.displayName,
            subModeLabel = TextKeyboard.layoutSubModeForIme(ime).label,
            subModeName = TextKeyboard.layoutSubModeForIme(ime).name,
            layoutVariant = TextKeyboard.layoutVariantForIme(ime),
        )?.keyboardHeightPercentOverride(landscape)
            ?: json.fileLevelKeyboardHeightPercentOverride(landscape)
    }

    private fun resolveCurrentLayoutHeightOverrideTarget(landscape: Boolean): KeyboardHeightOverrideTarget? {
        val ime = TextKeyboard.ime ?: return null
        val json = TextKeyboard.textLayoutJson ?: return null
        val resolution = resolveTextKeyboardLayout(
            json = json,
            uniqueName = ime.uniqueName,
            displayName = ime.displayName,
            subModeLabel = TextKeyboard.layoutSubModeForIme(ime).label,
            subModeName = TextKeyboard.layoutSubModeForIme(ime).name,
            layoutVariant = TextKeyboard.layoutVariantForIme(ime),
        )
        return resolution?.keyboardHeightOverrideTarget(landscape)
            ?: json.fileLevelKeyboardHeightPercentOverride(landscape)
                ?.let { KeyboardHeightOverrideTarget.Profile }
    }

    private fun persistAdjustingKeyboardHeightOverride(): Boolean {
        if (!adjustingHeightValueChanged) return true
        val percent = adjustingKeyboardHeightPercent ?: return true
        if (!onlyCurrentLayoutAdjustment) {
            if (adjustingKeyboardHeightLandscape) {
                keyboardPrefs.keyboardHeightPercentLandscape.setValue(percent)
            } else {
                keyboardPrefs.keyboardHeightPercent.setValue(percent)
            }
            return true
        }
        val target = adjustingKeyboardHeightTarget ?: return false
        val file = adjustingKeyboardHeightFile ?: return false
        return persistKeyboardHeightOverride(file, target, percent, adjustingKeyboardHeightLandscape)
    }

    private fun persistKeyboardHeightOverride(
        file: File,
        target: KeyboardHeightOverrideTarget,
        percent: Int,
        landscape: Boolean,
    ): Boolean {
        val json = UserJsonConfigStore.readJson<JsonObject>(file)?.value
            ?: return false
        val updatedJson = json.withKeyboardHeightPercentOverride(
            target = target,
            landscape = landscape,
            percent = percent,
        ) ?: return false
        if (updatedJson == json) return true

        return runCatching {
            file.parentFile?.mkdirs()
            file.writeText(updatedJson.toString() + "\n")
            // Refresh runtime state only if the captured profile is still active.
            if (ConfigProviders.provider.textKeyboardLayoutFile()?.absoluteFile == file) {
                TextKeyboard.cachedLayoutJsonMap = updatedJson
                TextKeyboard.clearCachedKeyDefLayouts()
            }
            ConfigProviders.ensureWatching()
            true
        }.onFailure { error ->
            Timber.tag("InputView").e(error, "Failed to save adjusted keyboard height")
        }.getOrDefault(false)
    }

    private fun resolveCurrentLayoutSpecificHeightTarget(): KeyboardHeightOverrideTarget? {
        val ime = TextKeyboard.ime ?: return null
        val json = TextKeyboard.textLayoutJson ?: return null
        val resolution = resolveTextKeyboardLayout(
            json = json,
            uniqueName = ime.uniqueName,
            displayName = ime.displayName,
            subModeLabel = TextKeyboard.layoutSubModeForIme(ime).label,
            subModeName = TextKeyboard.layoutSubModeForIme(ime).name,
            layoutVariant = TextKeyboard.layoutVariantForIme(ime),
        ) ?: return null
        // A built-in compact template has no editable variant node yet. Do not write
        // its height into the ordinary 26-key layout; the editor creates that node.
        if (TextKeyboard.layoutVariantForIme(ime) == ShuangpinKeyboardLayout.Compact18 && resolution.subMode == null) {
            return null
        }
        return if (resolution.subMode != null) {
            KeyboardHeightOverrideTarget.SubMode(
                resolution.layoutKey,
                resolution.subModeKey ?: resolution.subModeLabel,
            )
        } else {
            KeyboardHeightOverrideTarget.Layout(resolution.layoutKey)
        }
    }

    private fun setOnlyCurrentLayoutAdjustment(enabled: Boolean) {
        if (enabled == onlyCurrentLayoutAdjustment) return
        val landscape = isLayoutLandscape
        val layoutHeightOverride = resolveCurrentLayoutHeightPercentOverride()
        val globalHeight = if (landscape) {
            keyboardPrefs.keyboardHeightPercentLandscape.getValue()
        } else {
            keyboardPrefs.keyboardHeightPercent.getValue()
        }
        val height = if (enabled) layoutHeightOverride ?: globalHeight else globalHeight
        val target = if (enabled) resolveCurrentLayoutSpecificHeightTarget() else null
        val file = if (enabled) ConfigProviders.provider.textKeyboardLayoutFile()?.absoluteFile else null
        if (enabled && (target == null || file == null)) {
            Toast.makeText(context, R.string.keyboard_height_adjustment_layout_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        if (!enabled && resolveCurrentLayoutHeightPercentOverride() != null) {
            Toast.makeText(
                context,
                R.string.keyboard_height_adjustment_global_override_notice,
                Toast.LENGTH_LONG,
            ).show()
        }

        onlyCurrentLayoutAdjustment = enabled
        adjustingKeyboardHeightLandscape = landscape
        adjustingKeyboardHeightTarget = target
        adjustingKeyboardHeightFile = file
        adjustingKeyboardHeightPercent = height
        updateAdjustingScopeButton()
        updateKeyboardSize()
        keyboardView.post { updateAdjustingHandlePosition() }
    }

    private fun updateAdjustingScopeButton() {
        adjustingScopeButton.text = context.getString(
            if (onlyCurrentLayoutAdjustment) {
                R.string.keyboard_height_adjustment_only_layout_on
            } else {
                R.string.keyboard_height_adjustment_only_layout_off
            }
        )
        val backgroundColor = if (onlyCurrentLayoutAdjustment) {
            theme.accentKeyBackgroundColor
        } else {
            theme.altKeyBackgroundColor
        }
        val textColor = if (onlyCurrentLayoutAdjustment) theme.accentKeyTextColor else theme.altKeyTextColor
        adjustingScopeButton.background = GradientDrawable().apply {
            setColor(backgroundColor)
            cornerRadius = dp(24).toFloat()
        }
        adjustingScopeButton.setTextColor(textColor)
        adjustingScopeButton.contentDescription = adjustingScopeButton.text
    }

    private fun beginAdjustingModeSession() {
        val landscape = isLayoutLandscape
        val currentHeight = resolveKeyboardHeightPercent()
        adjustingOriginalSidePaddingPortrait = keyboardPrefs.keyboardSidePadding.getValue()
        adjustingOriginalSidePaddingLandscape = keyboardPrefs.keyboardSidePaddingLandscape.getValue()
        adjustingOriginalBottomPaddingPortrait = keyboardPrefs.keyboardBottomPadding.getValue()
        adjustingOriginalBottomPaddingLandscape = keyboardPrefs.keyboardBottomPaddingLandscape.getValue()

        val layoutTarget = resolveCurrentLayoutSpecificHeightTarget()
        val file = ConfigProviders.provider.textKeyboardLayoutFile()?.absoluteFile
        onlyCurrentLayoutAdjustment = layoutTarget != null && file != null
        adjustingKeyboardHeightLandscape = landscape
        adjustingKeyboardHeightTarget = layoutTarget.takeIf { onlyCurrentLayoutAdjustment }
        adjustingKeyboardHeightFile = file.takeIf { onlyCurrentLayoutAdjustment }
        adjustingKeyboardHeightPercent = currentHeight
        adjustingHeightValueChanged = false
        updateAdjustingScopeButton()
    }

    internal fun cancelAdjustingMode() {
        if (!isAdjustingMode) return
        keyboardPrefs.keyboardSidePadding.setValue(adjustingOriginalSidePaddingPortrait)
        keyboardPrefs.keyboardSidePaddingLandscape.setValue(adjustingOriginalSidePaddingLandscape)
        keyboardPrefs.keyboardBottomPadding.setValue(adjustingOriginalBottomPaddingPortrait)
        keyboardPrefs.keyboardBottomPaddingLandscape.setValue(adjustingOriginalBottomPaddingLandscape)
        toggleAdjustingMode(persistAdjustments = false)
    }

    private fun resolveKeyboardSidePadding(): Int {
        return if (isLayoutLandscape) {
            keyboardPrefs.keyboardSidePaddingLandscape.getValue()
        } else {
            keyboardPrefs.keyboardSidePadding.getValue()
        }
    }

    private fun resolveKeyboardBottomPadding(): Int {
        return if (isLayoutLandscape) {
            keyboardPrefs.keyboardBottomPaddingLandscape.getValue()
        } else {
            keyboardPrefs.keyboardBottomPadding.getValue()
        }
    }

    private fun updateOneHandHandleAppearance() {
        val background = createHandleDrawable(dp(10).toFloat())
        val iconRes = if (oneHandOnRight) {
            R.drawable.ic_baseline_keyboard_arrow_left_24
        } else {
            R.drawable.ic_baseline_keyboard_arrow_right_24
        }
        val icon = ContextCompat.getDrawable(context, iconRes)?.mutate()
        if (icon == null) {
            oneHandHandle.background = background
            return
        }
        icon.setTint(theme.keyTextColor)
        val inset = dp(4)
        val drawable = LayerDrawable(arrayOf(background, icon)).apply {
            setLayerInset(1, inset, inset, inset, inset)
        }
        oneHandHandle.background = drawable
    }

    private fun updateOneHandHandlePosition() {
        val safeGap = dp(6)
        oneHandHandle.updateLayoutParams<ConstraintLayout.LayoutParams> {
            topToTop = windowManager.view.id
            bottomToBottom = windowManager.view.id
            if (oneHandOnRight) {
                startToStart = unset
                endToEnd = unset
                startToEnd = unset
                endToStartOf(windowManager.view)
                marginStart = 0
                marginEnd = safeGap
            } else {
                startToStart = unset
                endToEnd = unset
                endToStart = unset
                startToEndOf(windowManager.view)
                marginStart = safeGap
                marginEnd = 0
            }
        }
    }

    private fun updateOneHandHandleVisibility() {
        oneHandHandle.visibility = if (isOneHanded && !isFloating) VISIBLE else GONE
    }

    private fun syncOneHandHandleUi(bringToFront: Boolean = false) {
        updateOneHandHandleAppearance()
        updateOneHandHandlePosition()
        updateOneHandHandleVisibility()
        if (bringToFront) {
            oneHandHandle.bringToFront()
        }
    }

    private fun syncKeyboardBoundsAfterLayout() {
        requestBlurRefresh(retryFrames = 2)
    }

    private fun syncFloatingGboardSideKeyStyle() {
        (windowManager.getEssentialWindow(KeyboardWindow) as? KeyboardWindow)
            ?.setFloatingGboardSideKeyStyle(isEffectiveFloating)
    }

    private fun switchOneHandSide() {
        oneHandOnRight = !oneHandOnRight
        saveOneHandSide(oneHandOnRight)
        if (!isDockedOneHandMode) return
        updateKeyboardSize()
        syncOneHandHandleUi(bringToFront = true)
        syncKeyboardBoundsAfterLayout()
        requestLayout()
    }

    private fun applyOneHandWidth() {
        if (!isDockedOneHandMode) return
        updateKeyboardSize()
        updateOneHandHandlePosition()
        syncKeyboardBoundsAfterLayout()
        updateKeyboardCorners()
        requestLayout()
    }

    private fun updateOneHandGapScale(force: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastOneHandGapRefreshAt < oneHandGapRefreshIntervalMs) {
            return
        }
        lastOneHandGapRefreshAt = now
        val keyboard = windowManager.getEssentialWindow(KeyboardWindow) as? KeyboardWindow ?: return
        if (!isDockedOneHandMode) {
            keyboard.setHorizontalGapScale(1f)
            return
        }
        val containerWidth = keyboardView.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val scale = resolveOneHandWidth().toFloat() / containerWidth.toFloat()
        keyboard.setHorizontalGapScale(scale)
    }

    private val oneHandHandle = view(::View) {
        visibility = GONE
        setOnClickListener {
            if (!isDockedOneHandMode) return@setOnClickListener
            switchOneHandSide()
        }
        setOnTouchListener { v, event ->
            if (!isDockedOneHandMode) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    oneHandResizeStartWidth = resolveOneHandWidth()
                    lastOneHandTouchX = event.rawX
                    oneHandDragging = false
                    lastOneHandGapRefreshAt = 0L
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    v.isPressed = true
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val delta = event.rawX - lastOneHandTouchX
                    if (!oneHandDragging && kotlin.math.abs(delta) > oneHandTouchSlop) {
                        oneHandDragging = true
                    }
                    if (oneHandDragging) {
                        val target = if (oneHandOnRight) {
                            oneHandResizeStartWidth - delta.toInt()
                        } else {
                            oneHandResizeStartWidth + delta.toInt()
                        }
                        oneHandWidthPx = target.coerceIn(minOneHandWidthPx, maxOneHandWidthPx)
                        applyOneHandWidth()
                        updateOneHandGapScale()
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    v.isPressed = false
                    if (!oneHandDragging && event.actionMasked == MotionEvent.ACTION_UP) {
                        v.performClick()
                    } else if (oneHandDragging) {
                        updateOneHandGapScale(force = true)
                    }
                    oneHandDragging = false
                    true
                }

                else -> false
            }
        }
    }

    private val scope = DynamicScope()
    private val broadcaster = InputBroadcaster()
    private val popup = PopupComponent()
    private val punctuation = PunctuationComponent()
    private val returnKeyDrawable = ReturnKeyDrawableComponent()
    private val preeditEmptyState = PreeditEmptyStateComponent()
    private val preedit = PreeditComponent()
    private val commonKeyActionListener = CommonKeyActionListener()
    private val windowManager = InputWindowManager()
    private val kawaiiBar = KawaiiBarComponent()
    private val aiSuggestionStrip = AiSuggestionStripComponent(service, themedContext)
    private val aiSuggestionOverlay = AiSuggestionOverlay(themedContext, theme).apply {
        onBubbleClick = {
            if (aiSuggestionStrip.currentPresentationState().errorMessage != null) {
                aiSuggestionStrip.dismissPredictionError()
            } else {
                aiSuggestionStrip.openSuggestionTable()
            }
        }
        onDismissRequest = { aiSuggestionStrip.collapsePanel() }
        onCollapseClick = { aiSuggestionStrip.collapsePanel() }
        onQuestionAnswerClick = { aiSuggestionStrip.toggleQuestionAnswerMode() }
        onPersonaClick = { anchor -> showAiPersonaPicker(anchor) }
        onTranslateClick = { aiSuggestionStrip.toggleTranslateMode() }
        onLongFormClick = { aiSuggestionStrip.toggleLongFormMode() }
        onSuggestionClick = { suggestion -> aiSuggestionStrip.commitSuggestionFromUi(suggestion) }
    }
    private var latestAiSuggestionPresentationState = aiSuggestionStrip.currentPresentationState()
    private var aiSuggestionPresentationListener:
        ((AiSuggestionStripComponent.PresentationState) -> Unit)? = null
    private val horizontalCandidate = HorizontalCandidateComponent()
    private val keyboardWindow = KeyboardWindow(service.keyboardLayoutState)
    private val symbolPicker = symbolPicker()
    private val emojiPicker = emojiPicker()
    private val kaomojiPicker = kaomojiPicker()

    internal fun savePickerGroupSelections() =
        listOf(symbolPicker, emojiPicker, kaomojiPicker).mapNotNull { picker ->
            picker.groupSelection?.let { picker.key to it }
        }.toMap()

    internal fun saveStatusAreaPage() =
        (windowManager.currentWindowOrNull() as? StatusAreaWindow)?.currentPage

    internal fun restoreStatusAreaPage(page: StatusAreaWindow.Page) {
        windowManager.attachWindow(StatusAreaWindow(page))
    }

    private val buttonsAdjustingOverlayView by lazy {
        ButtonsAdjustingWindow.onCreateView().apply {
            visibility = GONE
        }
    }
    private val clipboardPrefs = AppPrefs.getInstance().clipboard
    private val clipboardMaskSensitive by clipboardPrefs.clipboardMaskSensitive
    private val clipboardEntryRadius by ThemeManager.prefs.clipboardEntryRadius
    private var restoreFloatingAfterClipboardSearch = false
    private val clipboardSearchOverlay by lazy {
        ClipboardSearchOverlay(
            context = themedContext,
            theme = theme,
            entryRadius = context.dp(clipboardEntryRadius.toFloat()),
            maskSensitive = clipboardMaskSensitive,
            scope = service.lifecycleScope,
            onClose = ::closeClipboardSearch,
            onCursorPositioned = { fcitx.runIfReady { reset() } },
            onEntryClick = { entry, pinned ->
                val committed = if (entry.isUriEntry()) {
                    service.pasteOrOpenClipboardContent(entry.text)
                } else {
                    service.commitClipboardEntry(clipboardSearchCommitText(entry, pinned))
                    true
                }
                if (committed) {
                    service.lifecycleScope.launch { ClipboardManager.markUsed(entry.id) }
                }
            }
        ).also { it.root.visibility = GONE }
    }

    val clipboardSearchActive: Boolean
        get() = clipboardSearchOverlay.root.visibility == VISIBLE

    private fun setupScope() {
        scope += this@InputView.wrapToUniqueComponent()
        scope += service.wrapToUniqueComponent()
        scope += fcitx.wrapToUniqueComponent()
        scope += theme.wrapToUniqueComponent()
        scope += themedContext.wrapToUniqueComponent()
        scope += broadcaster
        scope += popup
        scope += punctuation
        scope += returnKeyDrawable
        scope += preeditEmptyState
        scope += preedit
        scope += commonKeyActionListener
        scope += windowManager
        scope += kawaiiBar
        scope += aiSuggestionStrip
        scope += horizontalCandidate
        scope += ButtonsAdjustingWindow
        broadcaster.onScopeSetupFinished(scope)
    }

    private val keyboardPrefs = AppPrefs.getInstance().keyboard

    private val shouldDisplayStandalonePreedit: Boolean
        get() = kawaiiBar.shouldDisplayStandalonePreedit

    private val expandedCandidateStyle by keyboardPrefs.expandedCandidateStyle

    private val focusChangeResetKeyboard by keyboardPrefs.focusChangeResetKeyboard

    private val keyboardHeightPercent = keyboardPrefs.keyboardHeightPercent
    private val keyboardHeightPercentLandscape = keyboardPrefs.keyboardHeightPercentLandscape
    private val keyboardSidePadding = keyboardPrefs.keyboardSidePadding
    private val keyboardSidePaddingLandscape = keyboardPrefs.keyboardSidePaddingLandscape
    private val keyboardBottomPadding = keyboardPrefs.keyboardBottomPadding
    private val keyboardBottomPaddingLandscape = keyboardPrefs.keyboardBottomPaddingLandscape
    private val physicalKeyboardHorizontalCandidateBar =
        keyboardPrefs.physicalKeyboardHorizontalCandidateBar
    private val splitKeyboardUseLandscapeLayout = keyboardPrefs.splitKeyboardUseLandscapeLayout
    private val textKeyboardLayoutProfile = keyboardPrefs.textKeyboardLayoutProfile

    private val keyboardSizePrefs = listOf(
        keyboardHeightPercent,
        keyboardHeightPercentLandscape,
        keyboardSidePadding,
        keyboardSidePaddingLandscape,
        keyboardBottomPadding,
        keyboardBottomPaddingLandscape,
        keyboardPrefs.toolbarDynamicHeight,
        textKeyboardLayoutProfile,
        keyboardPrefs.splitKeyboardEnabled,
        keyboardPrefs.splitKeyboardThreshold,
        keyboardPrefs.splitKeyboardGapPercent,
        splitKeyboardUseLandscapeLayout,
        keyboardPrefs.compositionAreaStyle,
    )

    var isFloating = false
        private set
    var isOneHanded = false
        private set
    var isAdjustingMode = false
        private set
    internal var isPhysicalCandidateBarMode = false
        private set
    private var isVoiceActionPanelVisible = false

    fun hasHorizontalCandidates(): Boolean = horizontalCandidate.hasCandidates()

    fun hasHorizontalNativeCandidates(): Boolean = horizontalCandidate.hasNativeCandidates()

    internal fun highlightedNativeCandidateIndex(): Int? =
        horizontalCandidate.highlightedNativeCandidateIndex()

    internal fun wasCandidateOnFirstPage(nativeIndex: Int): Boolean? =
        horizontalCandidate.wasCandidateOnFirstPage(nativeIndex)

    internal fun highlightedCandidateText(): String? =
        horizontalCandidate.highlightedCandidateText()

    fun moveHorizontalCandidateHighlight(delta: Int, syncEngine: Boolean = false): Boolean =
        horizontalCandidate.moveActiveCandidate(delta, syncEngine)

    fun selectHorizontalCandidateHighlight(): Boolean =
        horizontalCandidate.selectActiveCandidate()

    fun selectHorizontalCandidateByDigit(digit: Int): Boolean =
        horizontalCandidate.selectByDigitKey(digit)

    fun hasDisplayedCandidates(): Boolean = horizontalCandidate.hasVisiblePredictionCandidate(1)

    internal fun hasVisiblePredictionCandidate(digit: Int): Boolean =
        horizontalCandidate.hasVisiblePredictionCandidate(digit)

    fun hasVisibleAiSuggestions(): Boolean {
        val state = latestAiSuggestionPresentationState
        if (state.isLoading || !aiSuggestionOverlay.isCandidateVisibleToUser() ||
            !aiSuggestionStrip.hasVisibleSuggestions()
        ) return false
        // A loading/streaming panel may retain an earlier suggestion internally.
        return state.mode != AiSuggestionStripComponent.PresentationMode.PanelVisible ||
            state.panelSuggestions.firstOrNull() == state.suggestions.firstOrNull()
    }

    internal fun selectVisiblePredictionCandidate(digit: Int? = null): Boolean =
        horizontalCandidate.selectVisiblePredictionCandidate(digit)

    internal fun cancelHardwarePrediction(): Boolean = aiSuggestionStrip.cancelHardwarePrediction()

    internal fun resumeHardwarePredictionAfterCommit() = aiSuggestionStrip.resumeHardwarePredictionAfterCommit()

    fun commitPrimaryAiSuggestion(): Boolean = aiSuggestionStrip.commitPrimarySuggestion()

    private var oneHandOnRight = true
    private var oneHandWidthPx = 0
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    private var oneHandResizeStartWidth = 0
    private var lastOneHandTouchX = 0f
    private var oneHandDragging = false
    private var lastOneHandGapRefreshAt = 0L
    private val oneHandGapRefreshIntervalMs = 80L
    private val oneHandTouchSlop by lazy { ViewConfiguration.get(context).scaledTouchSlop }

    private val floatingCornerRadiusPx: Int
        get() = dp(10)

    private var glassWindow: KeyboardGlassWindow? = null

    private fun updateKeyboardCorners() {
        val preference = ThemeManager.prefs.keyboardTopCornerRadius
        val configuredTopRadius = if (isEffectiveFloating && !preference.sharedPreferences.contains(preference.key)) {
            floatingCornerRadiusPx.toFloat()
        } else dp(preference.getValue().coerceIn(0, 48).toFloat())
        val topRadius = LandscapeKeyboardLayoutPolicy.topCornerRadius(
            configuredRadius = configuredTopRadius,
            minLandscapeRadius = floatingCornerRadiusPx.toFloat(),
            isLandscape = isLandscapeOrientation,
        )
        keyboardView.setCornerRadii(
            topRadius,
            when {
                isLandscapeOrientation -> topRadius
                isEffectiveFloating -> floatingCornerRadiusPx.toFloat()
                else -> 0f
            }
        )
    }

    private fun updateGlassBackground(blurAvailable: Boolean) {
        if (!ThemeManager.prefs.keyboardGlassEnabled.getValue() || theme.hasBackgroundImage) return
        val color = if (keyBorder) theme.backgroundColor else theme.keyboardColor
        val opacity = if (blurAvailable) {
            ThemeManager.prefs.keyboardGlassBackgroundOpacity.getValue().coerceIn(0, 100)
        } else 100
        customBackground.imageDrawable = ColorDrawable(
            ColorUtils.setAlphaComponent(color, (255 * opacity / 100f).roundToInt())
        )
    }

    // Persistent storage for floating state and one-handed mode
    private val internalPrefs = AppPrefs.getInstance().internal

    private var floatingWidthPortraitRatioPref by internalPrefs.floatingKeyboardWidthPortraitRatio
    private var floatingWidthLandscapeRatioPref by internalPrefs.floatingKeyboardWidthLandscapeRatio
    private var floatingHeightPortraitRatioPref by internalPrefs.floatingKeyboardHeightPortraitRatio
    private var floatingHeightLandscapeRatioPref by internalPrefs.floatingKeyboardHeightLandscapeRatio
    private var floatingWidthRatioLegacyPref by internalPrefs.floatingKeyboardWidthRatio
    private var floatingHeightRatioLegacyPref by internalPrefs.floatingKeyboardHeightRatio
    private var floatingWidthLegacyPref by internalPrefs.floatingKeyboardWidthLegacy
    private var floatingHeightLegacyPref by internalPrefs.floatingKeyboardHeightLegacy
    private var floatingWidthPx = 0
    private var floatingHeightPx = 0
    private var floatingSizeConfigurationKey: FloatingSizeConfigurationKey? = null
    private var floatingToggleRefreshPending = false
    private var lastSystemWindowInsets: WindowInsets? = null

    private data class FloatingSizeConfigurationKey(
        val orientation: Int,
        val widthPixels: Int,
        val heightPixels: Int,
        val densityDpi: Int,
    )

    private var floatingXPortraitRatio by internalPrefs.floatingKeyboardXPortraitRatio
    private var floatingYPortraitRatio by internalPrefs.floatingKeyboardYPortraitRatio
    private var floatingXLandscapeRatio by internalPrefs.floatingKeyboardXLandscapeRatio
    private var floatingYLandscapeRatio by internalPrefs.floatingKeyboardYLandscapeRatio
    private var floatingXPortrait by internalPrefs.floatingKeyboardXPortrait
    private var floatingYPortrait by internalPrefs.floatingKeyboardYPortrait
    private var floatingXLandscape by internalPrefs.floatingKeyboardXLandscape
    private var floatingYLandscape by internalPrefs.floatingKeyboardYLandscape
    private var oneHandOnRightPortrait by internalPrefs.oneHandOnRightPortrait
    private var oneHandOnRightLandscape by internalPrefs.oneHandOnRightLandscape
    private var floatingModeEnabledPref by internalPrefs.floatingModeEnabled
    private var autoHideFloatingMoveHandlePref by internalPrefs.autoHideFloatingMoveHandle
    private var lastAutoHideFloatingMoveHandlePref = false
    private var floatingHandlesWereEffective = false
    private val autoHideMoveHandlePreferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == internalPrefs.autoHideFloatingMoveHandle.key) {
                post {
                    if (isAttachedToWindow) updateFloatingHandlesVisibility()
                }
            }
        }
    private val autoFloatingLandscapePref = internalPrefs.autoFloatingLandscape
    private var autoFloatingActive = false

    private val isLandscapeOrientation: Boolean
        get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private var floatingWidthRatioPref: Float
        get() = if (isLandscapeOrientation) floatingWidthLandscapeRatioPref else floatingWidthPortraitRatioPref
        set(value) {
            if (isLandscapeOrientation) floatingWidthLandscapeRatioPref = value
            else floatingWidthPortraitRatioPref = value
        }

    private var floatingHeightRatioPref: Float
        get() = if (isLandscapeOrientation) floatingHeightLandscapeRatioPref else floatingHeightPortraitRatioPref
        set(value) {
            if (isLandscapeOrientation) floatingHeightLandscapeRatioPref = value
            else floatingHeightPortraitRatioPref = value
        }

    private fun invalidateSizeCachesIfConfigurationChanged() {
        val metrics = resources.displayMetrics
        val currentKey = FloatingSizeConfigurationKey(
            orientation = resources.configuration.orientation,
            widthPixels = metrics.widthPixels,
            heightPixels = metrics.heightPixels,
            densityDpi = metrics.densityDpi,
        )
        if (floatingSizeConfigurationKey != currentKey) {
            floatingWidthPx = 0
            floatingHeightPx = 0
            floatingSizeConfigurationKey = currentKey
        }
    }

    // Whether layout-related preferences should be treated as landscape.
    // Enabled when device is landscape OR when "use landscape layout when split" is enabled and split keyboard is active.
    // Prefer using the actual keyboard view width when available to decide if split is active.
    private var layoutLandscapeReevaluationPosted = false

    private val isLayoutLandscape: Boolean
        get() {
            if (isLandscapeOrientation) return true

            if (!splitKeyboardUseLandscapeLayout.getValue()) return false

            // If split keyboard switch is off, don't treat as split
            if (!keyboardPrefs.splitKeyboardEnabled.getValue()) return false

            // Require manager initialized
            if (!SplitKeyboardStateManager.isInitialized()) return false
            val manager = SplitKeyboardStateManager.getInstance()

            // Try to use actual keyboardView width when available
            val realWidthPx = keyboardView.width.takeIf { it > 0 }
                ?: windowManager.view.width.takeIf { it > 0 }
                ?: -1

            val shouldSplit = if (realWidthPx > 0) {
                // Use the width-based API for an accurate decision
                manager.shouldUseSplitKeyboard(realWidthPx)
            } else {
                // Fallback to manager heuristic (based on display metrics)
                manager.shouldUseSplitKeyboard()
            }

            if (realWidthPx <= 0 && !layoutLandscapeReevaluationPosted) {
                layoutLandscapeReevaluationPosted = true
                val fallbackShouldSplit = shouldSplit
                keyboardView.post {
                    layoutLandscapeReevaluationPosted = false
                    val measuredWidth = keyboardView.width.takeIf { it > 0 }
                        ?: windowManager.view.width.takeIf { it > 0 }
                    if (measuredWidth != null &&
                        manager.shouldUseSplitKeyboard(measuredWidth) != fallbackShouldSplit
                    ) {
                        (windowManager.getEssentialWindow(KeyboardWindow) as? KeyboardWindow)?.refreshAllKeyboards()
                        updateKeyboardSize()
                        requestLayout()
                    }
                }
            }

            return shouldSplit
        }

    private val isDockedOneHandMode: Boolean
        get() = isOneHanded && !isFloating

    private val isEffectiveFloating: Boolean
        get() = isFloating && !isPhysicalCandidateBarMode

    private fun getStoredFloatingPosition(): Pair<Int, Int> {
        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        val xRatio: Float
        val yRatio: Float
        val legacyX: Int
        val legacyY: Int
        if (isLandscapeOrientation) {
            xRatio = floatingXLandscapeRatio
            yRatio = floatingYLandscapeRatio
            legacyX = floatingXLandscape
            legacyY = floatingYLandscape
        } else {
            xRatio = floatingXPortraitRatio
            yRatio = floatingYPortraitRatio
            legacyX = floatingXPortrait
            legacyY = floatingYPortrait
        }
        if (xRatio >= 0f && yRatio >= 0f) {
            return (w * xRatio).toInt() to (h * yRatio).toInt()
        }
        // Migrate legacy pixel coordinates to ratios and clear them afterwards.
        if (legacyX != -1 && legacyY != -1 && w > 0 && h > 0) {
            saveFloatingPosition(legacyX, legacyY)
            if (isLandscapeOrientation) {
                floatingXLandscape = -1
                floatingYLandscape = -1
            } else {
                floatingXPortrait = -1
                floatingYPortrait = -1
            }
            return legacyX to legacyY
        }
        return -1 to -1
    }

    private fun saveFloatingPosition(x: Int, y: Int) {
        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        if (w <= 0 || h <= 0) return
        val xRatio = x.toFloat() / w
        val yRatio = y.toFloat() / h
        if (isLandscapeOrientation) {
            floatingXLandscapeRatio = xRatio
            floatingYLandscapeRatio = yRatio
        } else {
            floatingXPortraitRatio = xRatio
            floatingYPortraitRatio = yRatio
        }
    }

    private fun getStoredOneHandSide(): Boolean {
        return if (isLandscapeOrientation) {
            oneHandOnRightLandscape
        } else {
            oneHandOnRightPortrait
        }
    }

    private fun saveOneHandSide(onRight: Boolean) {
        if (isLandscapeOrientation) {
            oneHandOnRightLandscape = onRight
        } else {
            oneHandOnRightPortrait = onRight
        }
    }

    private fun applyStoredOneHandSideIfNeeded(forceRefresh: Boolean = false) {
        val stored = getStoredOneHandSide()
        if (!forceRefresh && stored == oneHandOnRight) return
        oneHandOnRight = stored
        if (isDockedOneHandMode) {
            updateKeyboardSize()
            syncOneHandHandleUi(bringToFront = true)
            syncKeyboardBoundsAfterLayout()
        } else {
            syncOneHandHandleUi()
        }
    }

    private var floatingResizeStartWidth = 0
    private var floatingResizeStartHeight = 0
    private var lastResizeTouchX = 0f
    private var lastResizeTouchY = 0f
    private var floatingMoveHandleAbove: Boolean? = null

    private val floatingMoveHandleAutoHideRunnable = Runnable {
        if (autoHideFloatingMoveHandlePref && isEffectiveFloating && !isAdjustingMode) {
            setFloatingMoveHandleVisibility(GONE)
        }
    }

    // Coalesce resize-handle ACTION_MOVE updates into at most one size commit per frame.
    private var pendingFloatingWidthCommit = false
    private var pendingFloatingHeightCommit = false
    private var sizeCommitScheduled = false
    private val sizeCommitRunnable = Runnable {
        sizeCommitScheduled = false
        commitPendingSize()
    }

    private fun schedulePendingSizeCommit() {
        if (sizeCommitScheduled) return
        sizeCommitScheduled = true
        postOnAnimation(sizeCommitRunnable)
    }

    private fun commitPendingSize() {
        val commitFloatingWidth = pendingFloatingWidthCommit
        val commitFloatingHeight = pendingFloatingHeightCommit
        pendingFloatingWidthCommit = false
        pendingFloatingHeightCommit = false
        if (commitFloatingWidth) applyFloatingWidth()
        if (commitFloatingHeight) applyFloatingHeight()
    }

    private fun flushPendingSizeCommit() {
        if (!pendingFloatingWidthCommit && !pendingFloatingHeightCommit) return
        removeCallbacks(sizeCommitRunnable)
        sizeCommitScheduled = false
        commitPendingSize()
    }

    private fun cancelPendingSizeCommit() {
        removeCallbacks(sizeCommitRunnable)
        sizeCommitScheduled = false
        pendingFloatingWidthCommit = false
        pendingFloatingHeightCommit = false
    }

    private val minFloatingWidthPx: Int
        get() = dp(180).coerceAtMost(resources.displayMetrics.widthPixels)

    private val maxFloatingWidthPx: Int
        get() = resources.displayMetrics.widthPixels.coerceAtLeast(minFloatingWidthPx)

    private val minFloatingHeightPx: Int
        get() = dp(100).coerceAtMost(resources.displayMetrics.heightPixels)

    private val floatingAvailableHeightPx: Int
        get() {
            val containerHeight = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
            val bottomInset = (bottomPaddingSpace.layoutParams as? LayoutParams)?.bottomMargin ?: 0
            return (containerHeight - bottomInset).coerceAtLeast(0)
        }

    private val maxFloatingHeightPx: Int
        get() = LandscapeKeyboardLayoutPolicy.maxFloatingHeight(
            screenHeight = floatingAvailableHeightPx,
            minHeight = minFloatingHeightPx,
            isLandscape = isLandscapeOrientation,
            portraitBottomMargin = dp(80),
            landscapeTopBarHeight = dp(kawaiiBar.barHeight),
            landscapeBottomPadding = keyboardBottomPaddingPx,
        )

    private val minOneHandWidthPx: Int
        get() = dp(180).coerceAtMost(resources.displayMetrics.widthPixels)

    private val maxOneHandWidthPx: Int
        get() = resources.displayMetrics.widthPixels.coerceAtLeast(minOneHandWidthPx)

    private fun resolveOneHandWidth(): Int {
        val stored = oneHandWidthPx.takeIf { it > 0 } ?: run {
            val default = (resources.displayMetrics.widthPixels * 0.8f).toInt()
            oneHandWidthPx = default.coerceIn(minOneHandWidthPx, maxOneHandWidthPx)
            oneHandWidthPx
        }
        oneHandWidthPx = stored.coerceIn(minOneHandWidthPx, maxOneHandWidthPx)
        return oneHandWidthPx
    }

    private fun resolveFloatingWidth(): Int {
        invalidateSizeCachesIfConfigurationChanged()
        if (floatingWidthPx <= 0) {
            val metrics = resources.displayMetrics
            val portraitWidth = if (isLandscapeOrientation) metrics.heightPixels else metrics.widthPixels
            val legacyRatio = floatingWidthRatioLegacyPref
            val legacyPx = floatingWidthLegacyPref
            val portraitDefault = if (floatingWidthPortraitRatioPref > 0f) {
                (portraitWidth * floatingWidthPortraitRatioPref).toInt()
            } else {
                (portraitWidth * 0.8f).toInt()
            }
            val orientationSpecific = when {
                floatingWidthRatioPref > 0f -> (metrics.widthPixels * floatingWidthRatioPref).toInt()
                isLandscapeOrientation && floatingWidthPortraitRatioPref > 0f -> portraitDefault
                legacyRatio > 0f -> (portraitWidth * legacyRatio).toInt()
                legacyPx > 0 -> legacyPx
                else -> 0
            }
            floatingWidthPx = LandscapeKeyboardLayoutPolicy.initialFloatingDimension(
                orientationSpecificDimension = orientationSpecific,
                portraitDimension = portraitDefault,
                minDimension = minFloatingWidthPx,
                maxDimension = maxFloatingWidthPx,
            )
            if (floatingWidthRatioPref <= 0f && (legacyRatio > 0f || legacyPx > 0)) {
                persistFloatingWidth()
            }
        }
        floatingWidthPx = floatingWidthPx.coerceIn(minFloatingWidthPx, maxFloatingWidthPx)
        return floatingWidthPx
    }

    private fun persistFloatingWidth() {
        val screenWidth = resources.displayMetrics.widthPixels
        if (screenWidth <= 0 || floatingWidthPx <= 0) return
        val ratio = floatingWidthPx.toFloat() / screenWidth
        if (ratio != floatingWidthRatioPref) {
            floatingWidthRatioPref = ratio
        }
    }

    private fun resolveFloatingHeight(): Int {
        invalidateSizeCachesIfConfigurationChanged()
        if (floatingHeightPx <= 0) {
            val metrics = resources.displayMetrics
            val portraitHeight = if (isLandscapeOrientation) metrics.widthPixels else metrics.heightPixels
            val legacyRatio = floatingHeightRatioLegacyPref
            val legacyPx = floatingHeightLegacyPref
            val portraitDefault = when {
                floatingHeightPortraitRatioPref > 0f ->
                    (portraitHeight * floatingHeightPortraitRatioPref).toInt()
                isLandscapeOrientation ->
                    (portraitHeight * resolveKeyboardHeightPercent(landscape = false) / 100f * 0.8f).toInt()
                else -> keyboardHeightPx
            }
            val orientationSpecific = when {
                floatingHeightRatioPref > 0f -> (metrics.heightPixels * floatingHeightRatioPref).toInt()
                isLandscapeOrientation && floatingHeightPortraitRatioPref > 0f -> portraitDefault
                legacyRatio > 0f -> (portraitHeight * legacyRatio).toInt()
                legacyPx > 0 -> legacyPx
                else -> 0
            }
            floatingHeightPx = LandscapeKeyboardLayoutPolicy.initialFloatingDimension(
                orientationSpecificDimension = orientationSpecific,
                portraitDimension = portraitDefault,
                minDimension = minFloatingHeightPx,
                maxDimension = maxFloatingHeightPx,
            )
            if (floatingHeightRatioPref <= 0f && (legacyRatio > 0f || legacyPx > 0)) {
                persistFloatingHeight()
            }
        }
        floatingHeightPx = floatingHeightPx.coerceIn(minFloatingHeightPx, maxFloatingHeightPx)
        return floatingHeightPx
    }

    private fun persistFloatingHeight() {
        val screenHeight = resources.displayMetrics.heightPixels
        if (screenHeight <= 0 || floatingHeightPx <= 0) return
        val ratio = floatingHeightPx.toFloat() / screenHeight
        if (ratio != floatingHeightRatioPref) {
            floatingHeightRatioPref = ratio
        }
    }

    private fun applyFloatingWidth() {
        keyboardView.updateLayoutParams<ConstraintLayout.LayoutParams> {
            width = resolveFloatingWidth()
        }
        refreshKeyboardBounds()
        updateKeyboardCorners()
        // Force layout pass to update positions
        requestLayout()

        // Sync handles position
        updateHandlePosition()
    }

    private fun applyFloatingHeight() {
        updateKeyboardSize()
        refreshKeyboardBounds()
        updateKeyboardCorners()
        // Force layout pass to update positions
        requestLayout()

        // Sync handles position (updateKeyboardSize already calls it, but no harm to ensure)
        updateHandlePosition()
    }

    private fun updateFloatingHandlesVisibility() {
        val autoHideEnabled = autoHideFloatingMoveHandlePref
        val autoHideChanged = autoHideEnabled != lastAutoHideFloatingMoveHandlePref
        lastAutoHideFloatingMoveHandlePref = autoHideEnabled
        if (isEffectiveFloating) {
            floatingRightHandle.visibility = VISIBLE
            floatingBottomHandle.visibility = VISIBLE
            if (!autoHideEnabled) {
                removeCallbacks(floatingMoveHandleAutoHideRunnable)
                setFloatingMoveHandleVisibility(VISIBLE)
            } else if (!floatingHandlesWereEffective || autoHideChanged) {
                showFloatingMoveHandle()
            }
            floatingHandlesWereEffective = true
            return
        }
        removeCallbacks(floatingMoveHandleAutoHideRunnable)
        floatingRightHandle.visibility = GONE
        floatingBottomHandle.visibility = GONE
        // In adjusting mode, floatingMoveHandle is used as bottom padding adjuster
        setFloatingMoveHandleVisibility(if (isAdjustingMode) VISIBLE else GONE)
        floatingHandlesWereEffective = false
    }

    private fun showFloatingMoveHandle() {
        if (!autoHideFloatingMoveHandlePref || !isEffectiveFloating) return
        setFloatingMoveHandleVisibility(VISIBLE)
        scheduleFloatingMoveHandleAutoHide()
    }

    private fun scheduleFloatingMoveHandleAutoHide() {
        removeCallbacks(floatingMoveHandleAutoHideRunnable)
        if (
            isAttachedToWindow && autoHideFloatingMoveHandlePref &&
            isEffectiveFloating && adjustableHandle.visibility == VISIBLE
        ) {
            postDelayed(floatingMoveHandleAutoHideRunnable, FLOATING_MOVE_HANDLE_AUTO_HIDE_DELAY_MS)
        }
    }

    private fun setFloatingMoveHandleVisibility(visibility: Int) {
        if (adjustableHandle.visibility == visibility) return
        adjustableHandle.visibility = visibility
        requestLayout()
        if (isAttachedToWindow) {
            service.updateFullscreenMode()
            service.window.window?.decorView?.requestLayout()
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (autoHideFloatingMoveHandlePref != lastAutoHideFloatingMoveHandlePref) {
            updateFloatingHandlesVisibility()
        }
        if (autoHideFloatingMoveHandlePref && isEffectiveFloating && adjustableHandle.visibility == VISIBLE) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN ->
                    removeCallbacks(floatingMoveHandleAutoHideRunnable)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    scheduleFloatingMoveHandleAutoHide()
            }
        }
        // The original space key must still receive the end of its long press.
        voiceActions.observeInputTouch(event)
        return super.dispatchTouchEvent(event)
    }

    private fun updateAdjustingHandlesVisibility() {
        if (isAdjustingMode) {
            adjustingHeightHandle.visibility = VISIBLE
            adjustingLeftMarginHandle.visibility = VISIBLE
            adjustingRightMarginHandle.visibility = VISIBLE
            adjustingOverlay.visibility = VISIBLE
            adjustingConfirmButton.visibility = VISIBLE
            adjustingCancelButton.visibility = VISIBLE
            adjustingScopeButton.visibility = VISIBLE
            return
        }
        adjustingHeightHandle.visibility = GONE
        adjustingLeftMarginHandle.visibility = GONE
        adjustingRightMarginHandle.visibility = GONE
        adjustingOverlay.visibility = GONE
        adjustingConfirmButton.visibility = GONE
        adjustingCancelButton.visibility = GONE
        adjustingScopeButton.visibility = GONE
    }

    private fun updateAdjustingHandlePosition() {
        if (!isAdjustingMode) return
        // Use keyboardView which is always available
        if (keyboardView.width <= 0 || keyboardView.height <= 0) return

        val touchAreaSize = dp(56)

        // Height handle - a downward arrow centered on the keyboard's top edge.
        adjustingHeightHandle.updateLayoutParams {
            width = touchAreaSize
            height = touchAreaSize
        }
        adjustingHeightHandle.translationX = (keyboardView.left + keyboardView.width / 2f - touchAreaSize / 2f)
        adjustingHeightHandle.translationY = (keyboardView.top - touchAreaSize / 2f)

        // Left/Right margin handles - positioned at the edges of visible keyboard content
        // The visible content is windowManager.view, constrained between padding spaces
        val marginHandleVisualHeight = dp(48)  // Changed from 80 to 48 to match height handle length
        val marginHandleVisualWidth = dp(6)
        val marginTouchAreaWidth = dp(30)
        val marginTouchAreaHeight = dp(60)  // Changed from 100 to 60 to match height handle touch area

        // Get the actual visible keyboard content bounds
        // windowManager.view is the actual keyboard content area
        // Use keyboardView.top for vertical positioning (same as height handle)
        val contentLeft = windowManager.view.left
        val contentRight = windowManager.view.left + windowManager.view.width

        adjustingLeftMarginHandle.updateLayoutParams {
            width = marginTouchAreaWidth
            height = marginTouchAreaHeight
        }
        // Position at the left edge of visible keyboard content
        adjustingLeftMarginHandle.translationX = (contentLeft - marginTouchAreaWidth / 2f)
        adjustingLeftMarginHandle.translationY =
            (keyboardView.top + keyboardView.height / 2f - marginTouchAreaHeight / 2f)

        adjustingRightMarginHandle.updateLayoutParams {
            width = marginTouchAreaWidth
            height = marginTouchAreaHeight
        }
        // Position at the right edge of visible keyboard content
        adjustingRightMarginHandle.translationX = (contentRight - marginTouchAreaWidth / 2f)
        adjustingRightMarginHandle.translationY =
            (keyboardView.top + keyboardView.height / 2f - marginTouchAreaHeight / 2f)

        // Position the four-way handle in the center of the key area. It adjusts bottom padding.
        if (isAdjustingMode) {
            val moveHandleSize = dp(48)
            val contentLeft = keyboardView.left + windowManager.view.left
            val contentTop = keyboardView.top + windowManager.view.top
            val contentWidth = windowManager.view.width.takeIf { it > 0 } ?: keyboardView.width
            val contentHeight = windowManager.view.height.takeIf { it > 0 } ?: keyboardView.height
            adjustableHandle.translationX = contentLeft + (contentWidth - moveHandleSize) / 2f
            adjustableHandle.translationY = contentTop + (contentHeight - moveHandleSize) / 2f

            // Update layout params for adjusting mode
            adjustableHandle.updateLayoutParams {
                width = moveHandleSize
                height = moveHandleSize
            }

            val buttonHeight = dp(48)
            val buttonGap = dp(8)
            val buttonAreaWidth = (contentWidth - dp(16)).coerceAtLeast(0)
            val buttonWidthBudget = (buttonAreaWidth - buttonGap * 2).coerceAtLeast(0)
            val sideButtonMaxWidth = buttonWidthBudget / 4
            val maxButtonWidths = listOf(
                sideButtonMaxWidth,
                buttonWidthBudget - sideButtonMaxWidth * 2,
                sideButtonMaxWidth,
            )
            val buttons = listOf(adjustingCancelButton, adjustingScopeButton, adjustingConfirmButton)
            val widthSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            val heightSpec = View.MeasureSpec.makeMeasureSpec(buttonHeight, View.MeasureSpec.EXACTLY)
            val buttonWidths = buttons.zip(maxButtonWidths).map { (button, maxWidth) ->
                button.maxWidth = maxWidth
                button.minWidth = minOf(dp(48), maxWidth)
                button.measure(widthSpec, heightSpec)
                button.measuredWidth.coerceIn(button.minWidth, maxWidth)
            }
            val buttonGroupWidth = buttonWidths.sum() + buttonGap * (buttons.size - 1)
            val buttonGroupStartX = contentLeft + (contentWidth - buttonGroupWidth) / 2f
            val buttonsY = (contentTop + contentHeight - buttonHeight - dp(8)).toFloat()
            var buttonX = buttonGroupStartX
            buttons.zip(buttonWidths).forEach { (button, buttonWidth) ->
                button.updateLayoutParams {
                    width = buttonWidth
                    height = buttonHeight
                }
                button.translationX = buttonX
                button.translationY = buttonsY
                buttonX += buttonWidth + buttonGap
            }
        } else if (isFloating) {
            // In floating mode, position according to original floating logic
            val kX = keyboardView.translationX
            val kY = keyboardView.translationY
            val kWidth = if (keyboardView.width > 0) keyboardView.width else resolveFloatingWidth()
            val moveHandleSize = dp(24)
            adjustableHandle.translationX = kX + (kWidth - moveHandleSize) / 2
            adjustableHandle.translationY = kY - moveHandleSize - dp(8)

            // Update layout params for floating mode
            adjustableHandle.updateLayoutParams {
                width = moveHandleSize
                height = moveHandleSize
            }
        }

        // Ensure all handles are brought to front to be above the overlay
        adjustingHeightHandle.bringToFront()
        adjustingLeftMarginHandle.bringToFront()
        adjustingRightMarginHandle.bringToFront()
        // floatingMoveHandle now also serves as the bottom padding adjuster in adjusting mode
        adjustableHandle.bringToFront()
        adjustingCancelButton.bringToFront()
        adjustingScopeButton.bringToFront()
        adjustingConfirmButton.bringToFront()
    }

    private fun updateAdjustingOverlayVisibility() {
        if (isAdjustingMode) {
            adjustingOverlay.visibility = VISIBLE
            // Disable keyboard input during adjusting mode
            keyboardView.isEnabled = false
            keyboardView.isClickable = false
            keyboardView.isFocusable = false
            // Keep overlay behind handles - don't call bringToFront on it
            // Handles are added after overlay, so they should be on top by default
        } else {
            adjustingOverlay.visibility = GONE
            keyboardView.isEnabled = true
            keyboardView.isClickable = true
            keyboardView.isFocusable = true
        }
        // Bring floating move handle to front to ensure it's visible above overlay when in adjusting mode
        if (isAdjustingMode) {
            adjustableHandle.bringToFront()
            adjustingHeightHandle.bringToFront()
            adjustingLeftMarginHandle.bringToFront()
            adjustingRightMarginHandle.bringToFront()
            adjustingCancelButton.bringToFront()
            adjustingScopeButton.bringToFront()
            adjustingConfirmButton.bringToFront()
        }
    }

    private fun updateSplitBackgroundVisibility() {
        customBackground.visibility = VISIBLE
    }

    private fun applyDockedKeyboardState() {
        val params = keyboardView.layoutParams as ConstraintLayout.LayoutParams
        params.matchConstraintMaxWidth = params.unset
        params.matchConstraintMinWidth = params.unset
        params.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
        params.topToTop = params.unset
        params.width = matchParent
        params.startToEnd = params.unset
        params.endToStart = params.unset
        params.startToStart = ConstraintLayout.LayoutParams.PARENT_ID
        params.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
        keyboardView.layoutParams = params
        keyboardView.translationX = 0f
        keyboardView.translationY = 0f

        preedit.ui.root.updateLayoutParams<ConstraintLayout.LayoutParams> {
            width = wrapContent
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            startToEnd = unset
            endToStart = unset
            endToEnd = unset
            bottomToTop = keyboardView.id
            topToBottom = unset
            topToTop = unset
            bottomToBottom = unset
        }
        preedit.ui.root.translationX = 0f
        preedit.ui.root.translationY = 0f

        syncOneHandHandleUi()
        syncKeyboardBoundsAfterLayout()
        updateKeyboardCorners()
        requestLayout()
    }

    internal fun toggleFloatingMode(persist: Boolean = true) {
        popup.dismissAll()
        flushPendingSizeCommit()
        if (persist) autoFloatingActive = false
        if (!isFloating && isPhysicalCandidateBarMode) {
            setPhysicalCandidateBarMode(false)
        }
        if (isFloating) {
            saveFloatingPosition(
                keyboardView.translationX.toInt(),
                keyboardView.translationY.toInt()
            )
        }
        if (!isFloating && isOneHanded) {
            isOneHanded = false
        }
        isFloating = !isFloating
        if (persist) floatingModeEnabledPref = isFloating
        kawaiiBar.setFloatingState(isEffectiveFloating)
        updateFloatingState()
        updateFloatingHandlesVisibility()
        updateOneHandHandleVisibility()
        updateKeyboardSize() // Add this to refresh padding/height based on new state
        updateOneHandGapScale(force = true)
        // Rebuild the current keyboard once the floating/docked layout pass has finished,
        // otherwise punctuation/alt-text labels can keep stale positions.
        if (!floatingToggleRefreshPending) {
            floatingToggleRefreshPending = true
            keyboardView.doOnNextLayout {
                floatingToggleRefreshPending = false
                (windowManager.getEssentialWindow(KeyboardWindow) as? KeyboardWindow)?.refreshCurrentKeyboard()
            }
        }
        service.updateFullscreenMode()
        // Force layout update
        requestLayout()
        // Trigger insets update
        service.window.window?.decorView?.requestLayout()
    }

    private fun restoreFloatingAndOneHandState() {
        if (floatingModeEnabledPref) {
            isFloating = true
            isOneHanded = false
        }
        if (autoFloatingLandscapePref.getValue() && isLandscapeOrientation &&
            !isFloating && !isOneHanded
        ) {
            isFloating = true
            autoFloatingActive = true
        }
    }

    private fun applyAutoFloatingForOrientation() {
        if (isAdjustingMode) return
        val enabled = autoFloatingLandscapePref.getValue()
        if (isLandscapeOrientation) {
            if (enabled && !isFloating && !isOneHanded) {
                autoFloatingActive = true
                toggleFloatingMode(persist = false)
            }
        } else {
            if (autoFloatingActive && isFloating) {
                autoFloatingActive = false
                toggleFloatingMode(persist = false)
            } else {
                autoFloatingActive = false
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        applyAutoFloatingForOrientation()
    }

    internal fun enterAdjustingMode() {
        if (!isAdjustingMode) {
            toggleAdjustingMode()
        }
    }

    internal fun exitAdjustingMode() {
        if (isAdjustingMode) {
            toggleAdjustingMode()
        }
    }

    fun toggleOneHandMode() {
        popup.dismissAll()
        flushPendingSizeCommit()
        if (isFloating) {
            saveFloatingPosition(
                keyboardView.translationX.toInt(),
                keyboardView.translationY.toInt()
            )
            isFloating = false
            floatingModeEnabledPref = false
            kawaiiBar.setFloatingState(false)
        }
        isOneHanded = !isOneHanded
        kawaiiBar.setOneHandKeyboardState(isOneHanded)
        if (isOneHanded) {
            resolveOneHandWidth()
        }
        updateFloatingState()
        updateFloatingHandlesVisibility()
        updateOneHandHandleVisibility()
        updateKeyboardSize()
        updateOneHandGapScale(force = true)
        if (isOneHanded) {
            syncKeyboardBoundsAfterLayout()
        }
        service.updateFullscreenMode()
        requestLayout()
        service.window.window?.decorView?.requestLayout()
    }

    private fun toggleAdjustingMode(persistAdjustments: Boolean = true) {
        popup.dismissAll()
        flushPendingSizeCommit()
        if (!isAdjustingMode) {
            beginAdjustingModeSession()
        } else if (persistAdjustments && !persistAdjustingKeyboardHeightOverride()) {
            android.widget.Toast.makeText(
                context,
                R.string.text_keyboard_layout_height_save_failed,
                android.widget.Toast.LENGTH_LONG,
            ).show()
            return
        }
        isAdjustingMode = !isAdjustingMode
        if (!isAdjustingMode) {
            adjustingKeyboardHeightPercent = null
            adjustingKeyboardHeightTarget = null
            adjustingKeyboardHeightFile = null
            adjustingHeightValueChanged = false
            onlyCurrentLayoutAdjustment = false
        }
        // In adjusting mode, force non-floating state for better UX
        val leftFloatingForAdjusting = isAdjustingMode && isFloating
        if (leftFloatingForAdjusting) {
            saveFloatingPosition(
                keyboardView.translationX.toInt(),
                keyboardView.translationY.toInt()
            )
            isFloating = false
            kawaiiBar.setFloatingState(false)
            floatingModeEnabledPref = false
            updateFloatingState()
        } else if (!isAdjustingMode && floatingModeEnabledPref && !isPhysicalCandidateBarMode && !isOneHanded) {
            isFloating = true
            kawaiiBar.setFloatingState(isEffectiveFloating)
            updateFloatingState()
        }
        updateKeyboardSize()
        if (leftFloatingForAdjusting && !floatingToggleRefreshPending) {
            floatingToggleRefreshPending = true
            keyboardView.doOnNextLayout {
                floatingToggleRefreshPending = false
                (windowManager.getEssentialWindow(KeyboardWindow) as? KeyboardWindow)?.refreshCurrentKeyboard()
            }
        }
        updateAdjustingModeUi()
        requestLayout()
    }

    private fun updateAdjustingModeUi() {
        updateAdjustingHandlesVisibility()
        updateAdjustingHandleAppearance()
        // Update floating handles visibility to ensure floatingMoveHandle visibility is correct
        updateFloatingHandlesVisibility()
        // Post to ensure layout is complete before positioning handles and overlay
        keyboardView.post {
            updateAdjustingHandlePosition()
            updateAdjustingOverlayVisibility()
        }
    }

    private fun updateAdjustingHandleAppearance() {
        val handleColor = theme.accentKeyBackgroundColor
        val handleIconColor = theme.accentKeyTextColor

        // The top handle is a circular down-arrow; the surrounding 56dp view is also its touch target.
        val topHandleBackground = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(handleColor)
        }
        val topHandleIcon = ContextCompat.getDrawable(context, R.drawable.ic_baseline_keyboard_arrow_down_24)
            ?.mutate()
            ?.apply { setTint(handleIconColor) }
        adjustingHeightHandle.background = if (topHandleIcon != null) {
            LayerDrawable(arrayOf(topHandleBackground, topHandleIcon)).apply {
                val inset = dp(14)
                setLayerInset(1, inset, inset, inset, inset)
            }
        } else {
            topHandleBackground
        }

        val marginVisualHeight = dp(48)  // Changed from 80 to 48 to match height handle length
        val marginVisualWidth = dp(6)

        // Margin handles - vertical bars with rounded corners
        val marginBg = GradientDrawable().apply {
            setColor(handleColor)
            cornerRadius = dp(3).toFloat()
            setSize(marginVisualWidth, marginVisualHeight)
        }
        val mHInset = (dp(30) - marginVisualWidth) / 2
        val mVInset = (dp(60) - marginVisualHeight) / 2  // Changed from 100 to 60 to match height handle touch area
        val marginInsetDrawable = android.graphics.drawable.InsetDrawable(
            marginBg,
            mHInset, mVInset, mHInset, mVInset
        )
        adjustingLeftMarginHandle.background = marginInsetDrawable
        adjustingRightMarginHandle.background = android.graphics.drawable.InsetDrawable(
            marginBg,
            mHInset, mVInset, mHInset, mVInset
        )

        adjustingCancelButton.background = GradientDrawable().apply {
            setColor(theme.altKeyBackgroundColor)
            cornerRadius = dp(24).toFloat()
        }
        adjustingCancelButton.setTextColor(theme.altKeyTextColor)
        adjustingConfirmButton.background = GradientDrawable().apply {
            setColor(theme.accentKeyBackgroundColor)
            cornerRadius = dp(24).toFloat()
        }
        adjustingConfirmButton.setTextColor(theme.accentKeyTextColor)

        // floatingMoveHandle serves as bottom padding adjuster in adjusting mode
        val moveHandleSize = dp(48)
        val moveBgDrawable = createHandleDrawable(moveHandleSize / 2f)
        val moveIconDrawable = ContextCompat.getDrawable(context, R.drawable.ic_move_handle_cross)?.mutate()
        val finalDrawable = if (moveIconDrawable != null) {
            moveIconDrawable.setTint(handleIconColor)
            val inset = dp(8)
            val ld = LayerDrawable(arrayOf(moveBgDrawable, moveIconDrawable))
            ld.setLayerInset(1, inset, inset, inset, inset)
            ld
        } else {
            moveBgDrawable
        }
        adjustableHandle.background = finalDrawable
    }

    fun getFloatingKeyboardRegion(outRegion: Region) {
        if (!isEffectiveFloating) return
        val rect = Rect()

        keyboardView.getHitRect(rect)

        if (preedit.ui.root.visibility == View.VISIBLE) {
            val preeditRect = Rect()
            preedit.ui.root.getHitRect(preeditRect)
            rect.union(preeditRect)
        }

        if (floatingRightHandle.visibility == View.VISIBLE) {
            val handleRect = Rect()
            floatingRightHandle.getHitRect(handleRect)
            rect.union(handleRect)
        }

        if (floatingBottomHandle.visibility == View.VISIBLE) {
            val handleRect = Rect()
            floatingBottomHandle.getHitRect(handleRect)
            rect.union(handleRect)
        }

        if (adjustableHandle.visibility == View.VISIBLE) {
            val handleRect = Rect()
            adjustableHandle.getHitRect(handleRect)
            rect.union(handleRect)
        }

        // Include adjusting mode handles if in adjusting mode (even in floating mode)
        if (isAdjustingMode) {
            if (adjustingHeightHandle.visibility == View.VISIBLE) {
                val handleRect = Rect()
                adjustingHeightHandle.getHitRect(handleRect)
                rect.union(handleRect)
            }

            if (adjustingLeftMarginHandle.visibility == View.VISIBLE) {
                val handleRect = Rect()
                adjustingLeftMarginHandle.getHitRect(handleRect)
                rect.union(handleRect)
            }

            if (adjustingRightMarginHandle.visibility == View.VISIBLE) {
                val handleRect = Rect()
                adjustingRightMarginHandle.getHitRect(handleRect)
                rect.union(handleRect)
            }

            // adjustingBottomHandle has been merged with floatingMoveHandle
            if (adjustableHandle.visibility == View.VISIBLE) {
                val handleRect = Rect()
                adjustableHandle.getHitRect(handleRect)
                rect.union(handleRect)
            }
            listOf(adjustingCancelButton, adjustingScopeButton, adjustingConfirmButton).forEach { button ->
                if (button.visibility == View.VISIBLE) {
                    val buttonRect = Rect()
                    button.getHitRect(buttonRect)
                    rect.union(buttonRect)
                }
            }
        }

        // No extra inset needed now as handles provide padding and coverage

        outRegion.set(rect)
        aiSuggestionOverlay.unionTouchableRegion(outRegion)
    }

    fun getDockedKeyboardRegion(outRegion: Region) {
        val keyboardLocation = IntArray(2)
        keyboardView.getLocationInWindow(keyboardLocation)
        val rect = Rect(
            keyboardLocation[0],
            keyboardLocation[1],
            keyboardLocation[0] + keyboardView.width,
            keyboardLocation[1] + keyboardView.height
        )

        if (oneHandHandle.visibility == View.VISIBLE) {
            val handleLocation = IntArray(2)
            oneHandHandle.getLocationInWindow(handleLocation)
            val handleRect = Rect(
                handleLocation[0],
                handleLocation[1],
                handleLocation[0] + oneHandHandle.width,
                handleLocation[1] + oneHandHandle.height
            )
            rect.union(handleRect)
        }

        if (clipboardSearchActive) {
            val searchLocation = IntArray(2)
            clipboardSearchOverlay.root.getLocationInWindow(searchLocation)
            rect.union(
                searchLocation[0],
                searchLocation[1],
                searchLocation[0] + clipboardSearchOverlay.root.width,
                searchLocation[1] + clipboardSearchOverlay.root.height
            )
        }

        // Include adjusting mode handles if in adjusting mode
        if (isAdjustingMode) {
            if (adjustingHeightHandle.visibility == View.VISIBLE) {
                val handleLocation = IntArray(2)
                adjustingHeightHandle.getLocationInWindow(handleLocation)
                val handleRect = Rect(
                    handleLocation[0],
                    handleLocation[1],
                    handleLocation[0] + adjustingHeightHandle.width,
                    handleLocation[1] + adjustingHeightHandle.height
                )
                rect.union(handleRect)
            }

            if (adjustingLeftMarginHandle.visibility == View.VISIBLE) {
                val handleLocation = IntArray(2)
                adjustingLeftMarginHandle.getLocationInWindow(handleLocation)
                val handleRect = Rect(
                    handleLocation[0],
                    handleLocation[1],
                    handleLocation[0] + adjustingLeftMarginHandle.width,
                    handleLocation[1] + adjustingLeftMarginHandle.height
                )
                rect.union(handleRect)
            }

            if (adjustingRightMarginHandle.visibility == View.VISIBLE) {
                val handleLocation = IntArray(2)
                adjustingRightMarginHandle.getLocationInWindow(handleLocation)
                val handleRect = Rect(
                    handleLocation[0],
                    handleLocation[1],
                    handleLocation[0] + adjustingRightMarginHandle.width,
                    handleLocation[1] + adjustingRightMarginHandle.height
                )
                rect.union(handleRect)
            }

            // adjustingBottomHandle has been merged with floatingMoveHandle
            if (adjustableHandle.visibility == View.VISIBLE) {
                val handleLocation = IntArray(2)
                adjustableHandle.getLocationInWindow(handleLocation)
                val handleRect = Rect(
                    handleLocation[0],
                    handleLocation[1],
                    handleLocation[0] + adjustableHandle.width,
                    handleLocation[1] + adjustableHandle.height
                )
                rect.union(handleRect)
            }
            listOf(adjustingCancelButton, adjustingScopeButton, adjustingConfirmButton).forEach { button ->
                if (button.visibility == View.VISIBLE) {
                    val buttonLocation = IntArray(2)
                    button.getLocationInWindow(buttonLocation)
                    rect.union(
                        buttonLocation[0],
                        buttonLocation[1],
                        buttonLocation[0] + button.width,
                        buttonLocation[1] + button.height
                    )
                }
            }
        }

        outRegion.set(rect)
        if (preedit.ui.root.visibility == View.VISIBLE && preedit.ui.hasInteractiveContent) {
            // Include the expand button and the separate syllable panel above
            // keyboardView so their touches are delivered to the IME.
            val location = IntArray(2)
            preedit.ui.root.getLocationInWindow(location)
            outRegion.op(
                Rect(location[0], location[1], location[0] + preedit.ui.root.width,
                    location[1] + preedit.ui.root.height),
                Region.Op.UNION,
            )
        }
        aiSuggestionOverlay.unionTouchableRegion(outRegion)
    }

    fun getDockedContentTop(): Int {
        val target = if (clipboardSearchActive) clipboardSearchOverlay.root else keyboardView
        val location = IntArray(2)
        target.getLocationInWindow(location)
        return location[1]
    }

    private fun updateAiSuggestionOverlayFallbackTop() {
        val keyboardLocation = IntArray(2)
        keyboardView.getLocationInWindow(keyboardLocation)
        aiSuggestionOverlay.updateKeyboardFrame(
            left = keyboardLocation[0].toFloat(),
            width = keyboardView.width.toFloat(),
        )
        aiSuggestionOverlay.updateFallbackTop(keyboardLocation[1] + kawaiiBar.view.bottom.toFloat())
    }

    private fun updateFloatingState() {
        val params = keyboardView.layoutParams as ConstraintLayout.LayoutParams
        if (isEffectiveFloating) {
            // Floating mode
            params.width = resolveFloatingWidth()
            params.bottomToBottom = params.unset
            params.topToTop = ConstraintLayout.LayoutParams.PARENT_ID
            params.startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            params.endToEnd = params.unset

            // Set InputView height to match parent (screen) to allow dragging anywhere
            layoutParams?.height = matchParent

            // In floating mode, we rely on translation.
            val (storedX, storedY) = getStoredFloatingPosition()
            if (storedX != -1 && storedY != -1) {
                keyboardView.translationX = storedX.toFloat()
                keyboardView.translationY = storedY.toFloat()
            } else if (keyboardView.translationX == 0f && keyboardView.translationY == 0f) {
                keyboardView.translationX = (resources.displayMetrics.widthPixels * 0.1).toFloat()
                // Start a bit lower than center to avoid covering input field immediately if possible
                keyboardView.translationY = (resources.displayMetrics.heightPixels * 0.6).toFloat()
            }

            // Sync handles position
            updateHandlePosition()
            // Post update to ensure layout has happened
            keyboardView.post {
                clampFloatingPosition()
                updateHandlePosition()
            }

            // Update preedit constraints for floating mode
            // It should be attached to top of keyboardView
            preedit.ui.root.updateLayoutParams<ConstraintLayout.LayoutParams> {
                width = wrapContent
                startToStart = keyboardView.id
                endToEnd = unset
                bottomToTop = keyboardView.id
                // Remove other vertical constraints
                topToBottom = unset
                topToTop = unset
                bottomToBottom = unset
            }
            preedit.ui.root.translationX = keyboardView.translationX
            preedit.ui.root.translationY = keyboardView.translationY

            // Apply text scale
            (windowManager.getEssentialWindow(KeyboardWindow) as? KeyboardWindow)?.setTextScale(0.8f)

        } else {
            // Docked mode
            layoutParams?.height = matchParent
            applyDockedKeyboardState()
            // Reset text scale
            (windowManager.getEssentialWindow(KeyboardWindow) as? KeyboardWindow)?.setTextScale(1.0f)
        }
        syncFloatingGboardSideKeyStyle()
        // Always update handle position to ensure appearance is set correctly
        updateHandlePosition()
        updateAiSuggestionOverlayFallbackTop()
        keyboardView.layoutParams = params
        updateOneHandHandleVisibility()
        updateSplitBackgroundVisibility()
        // Request layout to apply changes to self and children
        updateKeyboardCorners()
        requestLayout()
    }

    private val keyboardHeightPx: Int
        get() {
            val base = Point().also {
                @Suppress("DEPRECATION")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    context.display
                } else {
                    context.windowManager.defaultDisplay
                }.getRealSize(it)
            }.y
            val percent = resolveKeyboardHeightPercent()
            Timber.d("keyboardHeightPx get(): base=RealSize($base), percent=$percent")
            val baseHeight = base * percent / 100
            if (isEffectiveFloating) {
                return (baseHeight * 0.8).toInt()
            }
            return baseHeight
        }

    private val keyboardSidePaddingPx: Int
        get() {
            val value = (if (isLayoutLandscape) keyboardSidePaddingLandscape else keyboardSidePadding).getValue()
            val px = dp(value)
            if (isEffectiveFloating) {
                return (px * 0.8).toInt()
            }
            return px
        }

    private val keyboardBottomPaddingPx: Int
        get() {
            val value = (if (isLayoutLandscape) keyboardBottomPaddingLandscape else keyboardBottomPadding).getValue()
            val px = dp(value)
            if (isEffectiveFloating) {
                return (px * 0.8).toInt()
            }
            return px
        }

    @Keep
    private val onKeyboardSizeChangeListener = ManagedPreferenceProvider.OnChangeListener { key ->
        if (keyboardSizePrefs.any { it.key == key }) {
            if (key == textKeyboardLayoutProfile.key &&
                (windowManager.currentWindowOrNull() as? KeyboardLayoutProfileWindow)
                    ?.isSelectingProfile == true
            ) {
                // This selection synchronously refreshes the layout below and closes the panel.
                // Update the watched source before reading it, without scheduling a second refresh.
                ConfigProviders.ensureWatching(notifySourceChange = false)
            }
            if (key == keyboardPrefs.compositionAreaStyle.key ||
                key == keyboardPrefs.toolbarDynamicHeight.key
            ) {
                updateCompositionAreaStyle()
            }
            updateFloatingState()
            updateFloatingHandlesVisibility()
            updateOneHandHandleVisibility()
            kawaiiBar.setFloatingState(isEffectiveFloating)
            updateKeyboardSize()
            service.updateFullscreenMode()

            // Refresh keyboard layout when split keyboard settings change
            if (key == keyboardPrefs.splitKeyboardEnabled.key ||
                key == keyboardPrefs.splitKeyboardThreshold.key ||
                key == keyboardPrefs.splitKeyboardGapPercent.key ||
                key == textKeyboardLayoutProfile.key
            ) {
                (windowManager.getEssentialWindow(KeyboardWindow) as? KeyboardWindow)?.refreshAllKeyboards()
            }
        }
    }

    @Keep
    private val onCandidatePreferenceChangeListener = ManagedPreferenceProvider.OnChangeListener { key ->
        if (key == physicalKeyboardHorizontalCandidateBar.key) {
            service.inputDeviceManager.onPhysicalKeyboardHorizontalCandidateBarChanged()
        }
        if (key == keyboardPrefs.showPreeditSyllableStrip.key) {
            preedit.refreshSyllableStrip()
        }
    }

    // toolbar_height moved to ThemePrefs (theme appearance page)
    @Keep
    private val onToolbarHeightChangeListener = ManagedPreferenceProvider.OnChangeListener { key ->
        if (key == ThemeManager.prefs.toolbarHeight.key) {
            updateCompositionAreaStyle()
        }
    }

    val keyboardView: KeyboardSurfaceLayout
    private val voiceActions: VoiceActionPanel

    override fun onTouchEvent(event: MotionEvent?): Boolean {
        if (event?.actionMasked == MotionEvent.ACTION_UP) performClick()
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    init {
        oneHandOnRight = getStoredOneHandSide()

        // MUST call before any operation
        setupScope()

        // restore punctuation mapping in case of InputView recreation
        fcitx.launchOnReady {
            punctuation.updatePunctuationMapping(it.statusAreaActionsCached)
        }

        // make sure KeyboardWindow's view has been created before it receives any broadcast
        windowManager.addEssentialWindow(keyboardWindow, createView = true)
        windowManager.addEssentialWindow(symbolPicker)
        windowManager.addEssentialWindow(emojiPicker)
        windowManager.addEssentialWindow(kaomojiPicker)
        // show KeyboardWindow by default
        windowManager.attachWindow(KeyboardWindow)
        windowManager.onWindowChanged = { window ->
            // Queued actions from a replaced view must not overwrite the retained panel.
            if (service.inputView === this@InputView) {
                service.keyboardLayoutState.currentPicker = (window as? PickerWindow)?.key
            }
            if (isPhysicalCandidateBarMode) {
                syncPhysicalCandidateBarLayout()
            }
        }
        // Picker attachment uses the surrounding layout, so wait until construction
        // and service binding finish. startInput also restores it across editor reconnects.
        post {
            if (service.inputView !== this@InputView) return@post
            val picker = service.keyboardLayoutState.currentPicker ?: return@post
            if ((windowManager.currentWindowOrNull() as? PickerWindow)?.key != picker) {
                windowManager.attachWindow(picker)
            }
        }

        broadcaster.onImeUpdate(fcitx.runImmediately { inputMethodEntryCached })

        // Apply blur effect when theme has background image and blurRadius > 0
        val hasBlur = theme.shouldApplyBlur()
        Timber.d("InputView init: theme=${theme.name}, hasBackground=${theme.hasBackgroundImage}, enableBlur=$hasBlur")
        customBackground.imageDrawable = theme.backgroundDrawable(keyBorder)
        updateGlassBackground(blurAvailable = false)
        updateBlurMaskThemeData()

        if (windowManager.view.id == View.NO_ID) {
            windowManager.view.id = View.generateViewId()
        }

        voiceActions = VoiceActionPanel(this, windowManager.view)
        keyboardView = KeyboardSurfaceLayout(context).apply {
            id = View.generateViewId()
            // allow MotionEvent to be delivered to keyboard while pressing on padding views.
            // although it should be default for apps targeting Honeycomb (3.0, API 11) and higher,
            // but it's not the case on some devices ... just set it here
            isMotionEventSplittingEnabled = true
            add(customBackground, lParams(0, 0) {
                topOfParent()
                bottomOfParent()
                startOfParent()
                endOfParent()
            })
            add(keyBlurMaskView, lParams(0, 0) {
                topOfParent()
                bottomOfParent()
                startOfParent()
                endOfParent()
            })
            add(kawaiiBar.view, lParams(matchParent, dp(kawaiiBar.barHeight)) {
                topOfParent()
                centerHorizontally()
            })
            add(leftPaddingSpace, lParams {
                below(kawaiiBar.view)
                startOfParent()
                bottomOfParent()
            })
            add(rightPaddingSpace, lParams {
                below(kawaiiBar.view)
                endOfParent()
                bottomOfParent()
            })
            add(windowManager.view, lParams {
                below(kawaiiBar.view)
                above(bottomPaddingSpace)
                /**
                 * set start and end constrain in [updateKeyboardSize]
                 */
            })
            add(voiceActions, lParams(0, 0) {
                topToTop = windowManager.view.id
                bottomToBottom = windowManager.view.id
                startToStart = windowManager.view.id
                endToEnd = windowManager.view.id
            })
            add(oneHandHandle, lParams(dp(16), dp(44)) {
                topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            })
            add(bottomPaddingSpace, lParams {
                startToEndOf(leftPaddingSpace)
                endToStartOf(rightPaddingSpace)
                bottomOfParent()
            })
        }

        updateKeyboardCorners()
        keyboardView.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            updateKeyboardCorners()
            keyBlurMaskView.markKeyRegionsDirty()
            keyBlurMaskView.invalidate()
            if (right - left != oldRight - oldLeft) {
                // Re-measure after availableWidth can read the new keyboard bounds.
                val preeditRoot = preedit.ui.root
                preeditRoot.post { preeditRoot.requestLayout() }
            }
        }
        windowManager.view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            keyBlurMaskView.markKeyRegionsDirty()
            keyBlurMaskView.invalidate()
            updateAiSuggestionOverlayFallbackTop()
        }
        keyboardView.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateAiSuggestionOverlayFallbackTop()
        }
        aiSuggestionStrip.onPresentationChanged = { state ->
            latestAiSuggestionPresentationState = state
            aiSuggestionOverlay.render(state)
            syncAiSuggestionsToCandidateBar(state)
            aiSuggestionPresentationListener?.invoke(state)
            kawaiiBar.updateAiSuggestionAvailability(state)
            service.updateFullscreenMode()
        }
        keyboardView.post {
            updateAiSuggestionOverlayFallbackTop()
        }
        windowManager.view.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                keyBlurMaskView.markKeyRegionsDirty(hierarchyChanged = true)
                keyBlurMaskView.invalidate()
            }

            override fun onChildViewRemoved(parent: View?, child: View?) {
                keyBlurMaskView.markKeyRegionsDirty(hierarchyChanged = true)
                keyBlurMaskView.invalidate()
            }
        })

        updateKeyboardSize()

        add(preedit.ui.root, lParams(wrapContent, wrapContent) {
            bottomToTop = keyboardView.id
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
        })
        add(keyboardView, lParams(matchParent, wrapContent) {
            centerHorizontally()
            bottomOfParent()
        })
        add(clipboardSearchOverlay.root, lParams(matchParent, 0) {
            topOfParent()
            bottomToTop = keyboardView.id
            startOfParent()
            endOfParent()
        })
        add(floatingRightHandle, lParams(dp(10), dp(10)) {
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        })
        add(floatingBottomHandle, lParams(dp(10), dp(10)) {
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        })
        add(adjustableHandle, lParams(dp(24), dp(24)) {
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        })
        // Initialize adjustableHandle visibility based on current state
        updateFloatingHandlesVisibility()
        add(adjustingOverlay, lParams(matchParent, matchParent) {
            topToTop = keyboardView.id
            bottomToBottom = keyboardView.id
            startToStart = keyboardView.id
            endToEnd = keyboardView.id
        })
        // Add handles constrained to parent, positioned absolutely in updateAdjustingHandlePosition
        add(adjustingHeightHandle, lParams(dp(60), dp(30)) {
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        })
        add(adjustingLeftMarginHandle, lParams(dp(30), dp(100)) {
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        })
        add(adjustingRightMarginHandle, lParams(dp(30), dp(100)) {
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        })
        add(adjustingCancelButton, lParams(dp(76), dp(48)) {
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        })
        add(adjustingScopeButton, lParams(dp(128), dp(48)) {
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        })
        add(adjustingConfirmButton, lParams(dp(76), dp(48)) {
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
        })
        add(popup.root, lParams(matchParent, matchParent) {
            centerVertically()
            centerHorizontally()
        })
        add(buttonsAdjustingOverlayView, lParams(matchParent, matchParent) {
            topToTop = keyboardView.id
            bottomToBottom = keyboardView.id
            startToStart = keyboardView.id
            endToEnd = keyboardView.id
        })
        add(aiSuggestionOverlay, lParams(matchParent, matchParent) {
            topToTop = ConstraintLayout.LayoutParams.PARENT_ID
            bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
        })
        keyboardPrefs.registerOnChangeListener(onKeyboardSizeChangeListener)
        keyboardPrefs.registerOnChangeListener(onCandidatePreferenceChangeListener)
        ThemeManager.prefs.registerOnChangeListener(onToolbarHeightChangeListener)
        restoreFloatingAndOneHandState()
        updateFloatingState()
        updateFloatingHandlesVisibility()
        updateOneHandHandleVisibility()
        updateSplitBackgroundVisibility()
        kawaiiBar.setFloatingState(isEffectiveFloating)
        updateKeyboardSize()

        kawaiiBar.onFloatingToggleListener = {
            // If currently in adjusting mode, exit adjusting mode; otherwise toggle floating mode
            if (isAdjustingMode) {
                toggleAdjustingMode()
            } else {
                toggleFloatingMode()
            }
        }
        kawaiiBar.onBarHeightChanged = {
            // Toolbar height setting or dynamic candidate height changed
            updateCompositionAreaStyle()
        }

        kawaiiBar.view.setOnTouchListener { v, event ->
            if (!isFloating) return@setOnTouchListener false
            v.parent?.requestDisallowInterceptTouchEvent(true)
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    lastTouchX = event.rawX
                    lastTouchY = event.rawY
                    v.performClick()
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - lastTouchX
                    val dy = event.rawY - lastTouchY
                    keyboardView.translationX += dx
                    keyboardView.translationY += dy
                    clampFloatingPosition()
                    refreshKeyboardBounds()
                    // Sync preedit position
                    preedit.ui.root.translationX = keyboardView.translationX
                    preedit.ui.root.translationY = keyboardView.translationY

                    // Sync handles position
                    updateHandlePosition()
                    updateAiSuggestionOverlayFallbackTop()
                    lastTouchX = event.rawX
                    lastTouchY = event.rawY
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                    refreshKeyboardBounds() // Ensure bounds are correct after drag
                    updateAiSuggestionOverlayFallbackTop()
                    // Save position
                    saveFloatingPosition(
                        keyboardView.translationX.toInt(),
                        keyboardView.translationY.toInt()
                    )
                    true
                }

                else -> false
            }
        }
    }

    internal val isButtonsAdjustingOverlayVisible: Boolean
        get() = buttonsAdjustingOverlayView.visibility == VISIBLE

    internal fun showButtonsAdjustingOverlay() {
        if (isButtonsAdjustingOverlayVisible) return
        popup.dismissAll()
        ButtonsAdjustingWindow.updateOverlayInsets(
            keyboardSidePaddingPx,
            keyboardBottomPaddingPx,
            isPhysicalCandidateBarMode
        )
        ButtonsAdjustingWindow.onAttached()
        buttonsAdjustingOverlayView.bringToFront()
        buttonsAdjustingOverlayView.visibility = VISIBLE
        updateKeyboardSize()
    }

    internal fun hideButtonsAdjustingOverlay() {
        if (!isButtonsAdjustingOverlayVisible) return
        // Don't hide if drag is in progress to prevent interrupting user interaction
        if (ButtonsAdjustingWindow.isDragInProgress) return
        ButtonsAdjustingWindow.onDetached()
        buttonsAdjustingOverlayView.visibility = GONE
        updateKeyboardSize()
    }

    internal fun forceHideButtonsAdjustingOverlay() {
        if (!isButtonsAdjustingOverlayVisible) return
        ButtonsAdjustingWindow.onDetached()
        buttonsAdjustingOverlayView.visibility = GONE
        updateKeyboardSize()
    }

    // 最近一次写入窗口的键盘高度百分比，用于检测子模式专属布局高度在方案切换后的变化
    private var lastAppliedKeyboardHeightPercent: Int? = null

    // 子模式专属布局高度只体现在 resolveKeyboardHeightPercent() 的返回值里，
    // 只有结果与上次实际应用值不同才重建窗口尺寸，避免每次 IME 更新都全量刷新
    private fun updateKeyboardHeightIfChanged() {
        if (resolveKeyboardHeightPercent() != lastAppliedKeyboardHeightPercent) {
            updateKeyboardSize()
        }
    }

    private fun shouldCollapseKeyboardWindow(voicePanelVisible: Boolean): Boolean =
        isPhysicalCandidateBarMode && shouldCollapsePhysicalKeyboardWindow(
            isKeyboardWindow = windowManager.currentWindowOrNull() is KeyboardWindow,
            isAdjustingMode = isAdjustingMode,
            isButtonsAdjustingOverlayVisible = isButtonsAdjustingOverlayVisible,
            isVoiceActionPanelVisible = voicePanelVisible,
        )

    internal fun onVoiceActionPanelVisibilityChanged(visible: Boolean) {
        if (isVoiceActionPanelVisible == visible) return
        isVoiceActionPanelVisible = visible
        // The panel shares the window's bounds. Resize only if it would otherwise collapse.
        if (shouldCollapseKeyboardWindow(voicePanelVisible = false)) updateKeyboardSize()
    }

    private fun updateKeyboardSize() {
        lastSystemWindowInsets?.let(::updateBottomSystemInset)
        lastAppliedKeyboardHeightPercent = resolveKeyboardHeightPercent()
        applyStoredOneHandSideIfNeeded()

        ButtonsAdjustingWindow.updateOverlayInsets(
            keyboardSidePaddingPx,
            keyboardBottomPaddingPx,
            isPhysicalCandidateBarMode
        )
        updateKeyboardTopBarPosition()

        val collapseKeyboardWindow = shouldCollapseKeyboardWindow(isVoiceActionPanelVisible)
        val baseTargetHeight = when {
            collapseKeyboardWindow -> 1
            isEffectiveFloating -> resolveFloatingHeight()
            else -> keyboardHeightPx
        }
        val searchModeExtraHeight = emojiSearchHandler
            ?.takeIf { it.active && !collapseKeyboardWindow }
            ?.let { it.searchBarHeightPx + (baseTargetHeight * EMOJI_SEARCH_GRID_WEIGHT).toInt() }
            ?: 0
        // Search mode embeds a complete text keyboard below the picker grid.
        // The grid uses half the keyboard's layout weight, so reserving half a
        // base height keeps the text keyboard full-sized while halving the
        // empty space between the search bar and keyboard.
        val targetHeight = baseTargetHeight + searchModeExtraHeight
        windowManager.view.visibility = if (collapseKeyboardWindow) INVISIBLE else VISIBLE
        windowManager.view.updateLayoutParams {
            height = targetHeight
        }
        bottomPaddingSpace.updateLayoutParams {
            height = keyboardBottomPaddingPx
        }
        if (isDockedOneHandMode) {
            val containerWidth = keyboardView.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val oneHandWidth = resolveOneHandWidth().coerceAtMost(containerWidth)
            val remaining = (containerWidth - oneHandWidth).coerceAtLeast(0)

            leftPaddingSpace.visibility = VISIBLE
            rightPaddingSpace.visibility = VISIBLE
            if (oneHandOnRight) {
                leftPaddingSpace.updateLayoutParams {
                    width = remaining
                }
                rightPaddingSpace.updateLayoutParams {
                    width = 0
                }
            } else {
                leftPaddingSpace.updateLayoutParams {
                    width = 0
                }
                rightPaddingSpace.updateLayoutParams {
                    width = remaining
                }
            }

            windowManager.view.updateLayoutParams<LayoutParams> {
                startToStart = unset
                endToEnd = unset
                startToEndOf(leftPaddingSpace)
                endToStartOf(rightPaddingSpace)
            }
            preedit.ui.root.setPadding(0, 0, 0, 0)
            kawaiiBar.view.setPadding(0, 0, 0, 0)
            syncOneHandHandleUi()
            updateHandlePosition()
            syncKeyboardBoundsAfterLayout()
            return
        }
        val sidePadding = keyboardSidePaddingPx
        if (sidePadding == 0) {
            // hide side padding space views when unnecessary
            leftPaddingSpace.visibility = GONE
            rightPaddingSpace.visibility = GONE
            windowManager.view.updateLayoutParams<LayoutParams> {
                startToEnd = unset
                endToStart = unset
                startOfParent()
                endOfParent()
            }
        } else {
            leftPaddingSpace.visibility = VISIBLE
            rightPaddingSpace.visibility = VISIBLE
            leftPaddingSpace.updateLayoutParams {
                width = sidePadding
            }
            rightPaddingSpace.updateLayoutParams {
                width = sidePadding
            }
            windowManager.view.updateLayoutParams<LayoutParams> {
                startToStart = unset
                endToEnd = unset
                startToEndOf(leftPaddingSpace)
                endToStartOf(rightPaddingSpace)
            }
        }
        preedit.ui.root.setPadding(0, 0, 0, 0)
        kawaiiBar.view.setPadding(sidePadding, 0, sidePadding, 0)
        if (isFloating) {
            keyboardView.post {
                clampFloatingPosition()
                updateHandlePosition()
            }
        } else if (isOneHanded) {
            syncOneHandHandleUi()
        }
        // Sync handles when size changes
        updateHandlePosition()
        // 修复时序问题：监听 keyboardView 的 layout 完成，等待高度真正稳定后再刷新标点位置
        val expectedHeight = targetHeight
        var lastHeight = -1
        keyboardView.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                val currentHeight = keyboardView.height
                // 检查高度是否达到预期值（允许2dp误差）或连续两次相同（已稳定）
                if (kotlin.math.abs(currentHeight - expectedHeight) <= dp(2) || currentHeight == lastHeight) {
                    keyboardView.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    keyboardWindow.refreshAltTextLayouts()
                }
                lastHeight = currentHeight
            }
        })
    }

    private fun updateBottomSystemInset(insets: WindowInsets) {
        val compatInsets = WindowInsetsCompat.toWindowInsetsCompat(insets)
        bottomPaddingSpace.updateLayoutParams<LayoutParams> {
            bottomMargin = LandscapeKeyboardLayoutPolicy.bottomInset(
                reportedBottomInset = getNavBarBottomInset(insets),
                navigationBarInset = compatInsets
                    .getInsets(WindowInsetsCompat.Type.navigationBars()).bottom,
                shorten = isLandscapeOrientation || isEffectiveFloating,
            )
        }
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        lastSystemWindowInsets = insets
        updateBottomSystemInset(insets)
        return insets
    }

    /**
     * called when [InputView] is about to show, or restart
     */
    fun startInput(info: EditorInfo, capFlags: CapabilityFlags, restarting: Boolean = false) {
        CandidateBarHeightSettings.apply(fcitx.runImmediately { inputMethodEntryCached })
        refreshCandidateBarHeightSettings()
        if (clipboardSearchActive) closeClipboardSearch()
        // Don't hide the adjusting overlay if drag is in progress
        if (!ButtonsAdjustingWindow.isDragInProgress) {
            hideButtonsAdjustingOverlay()
        }
        keyboardWindow.checkAndApplyFontRefresh()
        // Apply the composition area style in case it changed while the input view was hidden
        if (kawaiiBar.view.layoutParams?.height != dp(kawaiiBar.barHeight)) {
            updateCompositionAreaStyle()
        }
        broadcaster.onStartInput(info, capFlags, restarting)
        returnKeyDrawable.updateDrawableOnEditorInfo(info)
        val picker = service.keyboardLayoutState.pickerOnStartInput(restarting, focusChangeResetKeyboard)
        if (picker != null) {
            if ((windowManager.currentWindowOrNull() as? PickerWindow)?.key != picker) {
                windowManager.attachWindow(picker)
            }
        } else if (focusChangeResetKeyboard || !restarting || windowManager.currentWindowOrNull() is GestureEditingWindow) {
            windowManager.attachWindow(KeyboardWindow)
        }
    }

    override fun onStartHandleFcitxEvent() {
        val inputPanelData = fcitx.runImmediately { inputPanelCached }
        val inputMethodEntry = fcitx.runImmediately { inputMethodEntryCached }
        val statusAreaActions = fcitx.runImmediately { statusAreaActionsCached }
        arrayOf(
            FcitxEvent.InputPanelEvent(inputPanelData),
            FcitxEvent.IMChangeEvent(inputMethodEntry),
            FcitxEvent.StatusAreaEvent(
                FcitxEvent.StatusAreaEvent.Data(statusAreaActions, inputMethodEntry)
            )
        ).forEach { handleFcitxEvent(it) }
    }

    override fun handleFcitxEvent(it: FcitxEvent<*>) {
        when (it) {
            is FcitxEvent.CandidateListEvent -> {
                val data = if (service.shouldSuppressHardwarePredictionCandidates()) {
                    FcitxEvent.CandidateListEvent.Data(total = 0)
                } else it.data
                broadcaster.onCandidateUpdate(data)
            }
            is FcitxEvent.PagedCandidateEvent -> {
                val data = if (service.shouldSuppressHardwarePredictionCandidates()) {
                    FcitxEvent.PagedCandidateEvent.Data.Empty
                } else it.data
                preeditEmptyState.updatePreeditEmptyState()
                broadcaster.onCandidateUpdate(
                    FcitxEvent.CandidateListEvent.Data(
                        total = -1,
                        candidates = data.candidates
                    )
                )
                broadcaster.onPagedCandidateUpdate(data)
            }
            is FcitxEvent.ClientPreeditEvent -> {
                if (clipboardSearchActive || emojiSearchHandler?.active == true) return
                preeditEmptyState.updatePreeditEmptyState(clientPreedit = it.data)
                broadcaster.onClientPreeditUpdate(it.data)
            }

            is FcitxEvent.InputPanelEvent -> {
                preeditEmptyState.updatePreeditEmptyState(preedit = it.data.preedit)
                setPreeditVisibility(shouldDisplayStandalonePreedit)
                broadcaster.onInputPanelUpdate(it.data)
            }

            is FcitxEvent.IMChangeEvent -> {
                PreeditStyleResolver.apply(it.data)
                CandidateBarHeightSettings.apply(it.data)
                broadcaster.onImeUpdate(it.data)
                refreshCandidateBarHeightSettings()
                // Rime 输入方案（子模式）切换会改变专属布局高度，
                // 广播只刷新键位行不重算窗口高度，这里按需补一次刷新
                updateKeyboardHeightIfChanged()
            }

            is FcitxEvent.StatusAreaEvent -> {
                punctuation.updatePunctuationMapping(it.data.actions)
                broadcaster.onStatusAreaUpdate(it.data.actions)
            }

            else -> {}
        }
    }

    private fun refreshCandidateBarHeightSettings() {
        candidateHeightRefreshJob?.cancel()
        candidateHeightRefreshJob = service.lifecycleScope.launch {
            try {
                fcitx.runOnReady { CandidateBarHeightSettings.refresh(this) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.w(error, "Unable to refresh candidate bar height settings")
            }
        }
    }

    fun openClipboardSearch(initialCategory: ClipboardSearchCategory = ClipboardSearchCategory.Local) {
        if (clipboardSearchActive) return
        windowManager.attachWindow(KeyboardWindow)
        restoreFloatingAfterClipboardSearch = isFloating
        if (isFloating) toggleFloatingMode(persist = false)
        fcitx.runIfReady { reset() }
        clipboardSearchOverlay.open(initialCategory)
        clipboardSearchOverlay.root.visibility = VISIBLE
        clipboardSearchOverlay.root.bringToFront()
        service.window.window?.decorView?.requestLayout()
    }

    fun closeClipboardSearch() {
        if (!clipboardSearchActive) return
        clipboardSearchOverlay.close()
        clipboardSearchOverlay.root.visibility = GONE
        fcitx.runIfReady { reset() }
        if (restoreFloatingAfterClipboardSearch && !isFloating) toggleFloatingMode(persist = false)
        restoreFloatingAfterClipboardSearch = false
        service.window.window?.decorView?.requestLayout()
    }

    fun handleClipboardSearchEvent(event: FcitxEvent<*>): Boolean {
        if (!clipboardSearchActive) return false
        when (event) {
            is FcitxEvent.CommitStringEvent -> {
                clipboardSearchOverlay.commit(event.data.text, event.data.cursor)
                return true
            }
            is FcitxEvent.ClientPreeditEvent -> clipboardSearchOverlay.setPreedit(event.data)
            is FcitxEvent.DeleteSurroundingEvent -> {
                clipboardSearchOverlay.deleteSurrounding(event.data.before, event.data.after)
                return true
            }
            is FcitxEvent.KeyEvent -> {
                if (event.data.up) return true
                when (event.data.sym.sym) {
                    FcitxKeyMapping.FcitxKey_BackSpace -> clipboardSearchOverlay.backspace()
                    FcitxKeyMapping.FcitxKey_Delete -> clipboardSearchOverlay.delete()
                    FcitxKeyMapping.FcitxKey_Left -> clipboardSearchOverlay.moveCursor(-1)
                    FcitxKeyMapping.FcitxKey_Right -> clipboardSearchOverlay.moveCursor(1)
                    FcitxKeyMapping.FcitxKey_Return -> Unit
                    else -> if (event.data.unicode > 0) {
                        clipboardSearchOverlay.commit(Character.toString(event.data.unicode))
                    }
                }
                return true
            }
            else -> return false
        }
        return false
    }

    private var emojiSearchHandler: EmojiPanelUi.SearchHandler? = null

    internal fun setEmojiSearchHandler(handler: EmojiPanelUi.SearchHandler?) {
        val wasActive = emojiSearchHandler?.active == true
        emojiSearchHandler = handler
        if (wasActive || handler?.active == true) updateEmojiSearchLayout()
    }

    internal fun updateEmojiSearchLayout() {
        updateKeyboardSize()
        requestLayout()
        service.window.window?.decorView?.requestLayout()
        requestBlurRefresh(retryFrames = 2, hierarchyChanged = true)
    }

    internal fun handleEmojiSearchEvent(event: FcitxEvent<*>): Boolean {
        val handled = emojiSearchHandler?.handleEvent(event) == true
        if (handled && event is FcitxEvent.ClientPreeditEvent) {
            // Keep the shared keyboard composition state in sync while search owns the text.
            preeditEmptyState.updatePreeditEmptyState(clientPreedit = event.data)
        }
        return handled
    }

    fun handleClipboardSearchKeyAction(action: KeyAction): Boolean {
        if (!clipboardSearchActive) return false
        return when (action) {
            is KeyAction.CommitAction -> {
                clipboardSearchOverlay.commit(action.text)
                true
            }
            is KeyAction.FcitxKeyAction,
            is KeyAction.SymAction,
            is KeyAction.LayoutSwitchAction -> false
            else -> true
        }
    }

    fun updateSelection(start: Int, end: Int) {
        broadcaster.onSelectionUpdate(start, end)
    }

    /**
     * Update the calculator suggestion shown in the horizontal candidate bar. The service
     * computes the suggestion once (see [FcitxInputMethodService.refreshCalculatorSuggestion])
     * and fans it out to every candidate surface, so the floating [CandidatesView] can show
     * the same result in "Floating window" mode.
     */
    fun updateCalculatorSuggestion(suggestion: String?) {
        horizontalCandidate.updateCalculatorSuggestion(suggestion)
    }

    internal fun updateAiSuggestionCursorAnchor(anchor: FloatArray?, parent: FloatArray) {
        aiSuggestionStrip.updateCursorAnchor(anchor, parent)
    }

    internal fun openAiSuggestionPanel(): Boolean {
        val opened = aiSuggestionStrip.openSuggestionTable()
        if (!opened) return false
        showAiResultPanel()
        return true
    }

    internal fun showAiCandidateActionMenu(anchor: View) {
        val button = anchor as? ToolButton ?: return
        popup.showActionMenu(button) { action ->
            if (action == AiCandidateAction.Settings) {
                service.showDialog(LlmQuickSettingsDialog(themedContext, service.lifecycleScope).build())
            } else if (aiSuggestionStrip.requestAction(action)) {
                showAiResultPanel()
            }
        }
    }

    internal fun requestSelectedTextAiAction(action: SelectedTextAiAction, selectedText: String): Boolean {
        val editorInfo = service.currentInputEditorInfo ?: return false
        if (selectedText.isBlank() || CapabilityFlags.fromEditorInfo(editorInfo).has(CapabilityFlag.PasswordOrSensitive) ||
            service.applicationInputConnection?.getSelectedText(0)?.toString() != selectedText
        ) return false
        if (LlmPrefs.read(service.applicationContext).enabled) {
            if (!aiSuggestionStrip.requestSelectionAction(action.candidateAction, selectedText)) {
                android.widget.Toast.makeText(service, R.string.ai_clip_error_generic, android.widget.Toast.LENGTH_SHORT).show()
                return false
            }
            showAiResultPanel()
            return true
        }
        return AiAssistant.openSelectedText(service, action.assistantPurpose, selectedText)
    }

    internal fun canRequestVoiceTextAiAction(action: AiCandidateAction, text: String): Boolean = aiSuggestionStrip.canRequestVoiceTextAction(action, text)

    internal fun requestVoiceTextAiAction(action: AiCandidateAction, text: String): Boolean {
        if (!aiSuggestionStrip.requestVoiceTextAction(action, text)) return false
        showAiResultPanel()
        return true
    }

    private fun showAiResultPanel() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        if (LlmPrefs.currentPredictionDisplayMode(prefs) ==
            LlmPrefs.PredictionDisplayMode.CandidateExpanded
        ) {
            postDelayed({
                if (!aiSuggestionStrip.isPanelVisible() ||
                    windowManager.currentWindowOrNull() is BaseExpandedCandidateWindow<*>
                ) {
                    return@postDelayed
                }
                service.restoreVirtualKeyboardForKawaiiBarAction()
                windowManager.attachWindow(
                    when (expandedCandidateStyle) {
                        ExpandedCandidateStyle.Grid -> GridExpandedCandidateWindow()
                        ExpandedCandidateStyle.Flexbox -> FlexboxExpandedCandidateWindow()
                    }
                )
            }, AI_CANDIDATE_EXPAND_DELAY_MS)
        }
    }

    internal fun isAiSuggestionPanelVisible(): Boolean = aiSuggestionStrip.isPanelVisible()

    internal fun isAiSuggestionExpandedWindowVisible(): Boolean {
        val state = aiSuggestionStrip.currentPresentationState()
        return windowManager.currentWindowOrNull() is BaseExpandedCandidateWindow<*> &&
            hasInteractiveAiContent(state)
    }

    internal fun currentAiSuggestionPresentationState(): AiSuggestionStripComponent.PresentationState =
        latestAiSuggestionPresentationState

    internal fun setAiSuggestionPresentationListener(
        listener: ((AiSuggestionStripComponent.PresentationState) -> Unit)?,
    ) {
        aiSuggestionPresentationListener = listener
        listener?.invoke(latestAiSuggestionPresentationState)
    }

    internal fun commitAiSuggestionFromUi(suggestion: String, fromExpandedArea: Boolean = false) {
        aiSuggestionStrip.commitSuggestionFromUi(suggestion, fromExpandedArea)
        post {
            aiSuggestionStrip.collapsePanel()
            (windowManager.currentWindowOrNull() as? BaseExpandedCandidateWindow<*>)
                ?.dismissExpandedCandidateToToolbar()
            kawaiiBar.restoreToolbarAfterPredictionCancelled()
        }
    }

    internal fun commitPrimaryExpandedAiSuggestion(): Boolean {
        if (!isAiSuggestionExpandedWindowVisible()) return false
        val suggestion = aiSuggestionStrip.currentExpandedCommitText()
        if (suggestion != null) {
            commitAiSuggestionFromUi(suggestion, fromExpandedArea = true)
        }
        // Consume Return while the expanded area is interactive even before content arrives,
        // so it never falls through to a newline commit that leaves the area blank.
        return true
    }

    internal fun commitCalculatorSuggestionFromUi(suggestion: String) {
        service.commitText(suggestion)
        horizontalCandidate.updateCalculatorSuggestion(null)
    }

    internal fun showAiPersonaPicker(anchor: View) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(service.applicationContext)
        val options = LlmPrefs.builtInPersonaOptions(themedContext) +
            LlmPrefs.readCustomPersonaNames(prefs).map { name ->
                LlmPrefs.PersonaOption(
                    value = name,
                    title = name,
                    description = "",
                )
            }
        if (options.isEmpty()) return
        val currentValue = LlmPrefs.currentPersonaValue(prefs)
        val popup = ListPopupWindow(themedContext).apply {
            setAdapter(
                ArrayAdapter(
                    themedContext,
                    android.R.layout.simple_list_item_single_choice,
                    options.map { it.title },
                )
            )
            anchorView = anchor
            isModal = true
            width = themedContext.dp(180)
            setOnItemClickListener { _, _, position, _ ->
                aiSuggestionStrip.selectPersona(options[position].value)
                dismiss()
            }
        }
        popup.show()
        popup.listView?.apply {
            choiceMode = ListView.CHOICE_MODE_SINGLE
            val selected = options.indexOfFirst { it.value == currentValue }
            if (selected >= 0) {
                setItemChecked(selected, true)
                smoothScrollToPosition(selected)
            }
        }
    }

    internal fun toggleAiQuestionAnswerMode(): Boolean = aiSuggestionStrip.toggleQuestionAnswerMode()

    internal fun toggleAiTranslateMode(): Boolean = aiSuggestionStrip.toggleTranslateMode()

    internal fun toggleAiLongFormMode(): Boolean = aiSuggestionStrip.toggleLongFormMode()

    internal fun handleAiBackspaceUiExit() {
        val hasAiExpandedContent =
            horizontalCandidate.currentExpandedAiSuggestions().isNotEmpty() ||
                aiSuggestionStrip.hasVisibleSuggestions() ||
                aiSuggestionStrip.isPanelVisible()
        if (!hasAiExpandedContent) return

        post {
            aiSuggestionStrip.collapsePanel()
            restoreToolbarAfterPredictionCancelled()
        }
    }

    internal fun restoreToolbarAfterPredictionCancelled() {
        (windowManager.currentWindowOrNull() as? BaseExpandedCandidateWindow<*>)
            ?.dismissExpandedCandidateToToolbar()
        horizontalCandidate.clearPredictionCandidates()
        kawaiiBar.restoreToolbarAfterPredictionCancelled()
    }

    private fun syncAiSuggestionsToCandidateBar(state: AiSuggestionStripComponent.PresentationState) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val displayMode = LlmPrefs.currentPredictionDisplayMode(prefs)
        if (displayMode == LlmPrefs.PredictionDisplayMode.FloatingWindow) {
            horizontalCandidate.updateAiSuggestions(displayMode, emptyList())
            return
        }

        val suggestions = when {
            state.isSingleTextMode -> state.suggestions
            state.panelSuggestions.isNotEmpty() -> state.panelSuggestions
            state.suggestions.isNotEmpty() -> state.suggestions
            else -> emptyList()
        }
        horizontalCandidate.updateAiSuggestions(displayMode, suggestions)
    }

    /**
     * Control whether the preedit component should display preedit text.
     * Set to false when preedit is displayed elsewhere (e.g., in floating CandidatesView).
     */
    fun setPreeditVisibility(shouldDisplay: Boolean) {
        preedit.shouldDisplay = shouldDisplay
        preedit.ui.root.visibility =
            if (shouldDisplay && preedit.ui.visible) View.VISIBLE else View.INVISIBLE
    }

    internal fun updateCompositionAreaStyle() {
        // The bar height was fixed at construction time; re-apply it so switching to/from
        // the inline candidate bar takes effect without recreating InputView
        kawaiiBar.updateCompositionAreaStyle()
        kawaiiBar.view.updateLayoutParams<LayoutParams> {
            height = dp(kawaiiBar.barHeight)
        }
        setPreeditVisibility(shouldDisplayStandalonePreedit)
        updateKeyboardSize()
        requestLayout()
    }

    private fun updateKeyboardTopBarPosition() {
        val placeAtBottom = isPhysicalCandidateBarMode
        if (placeAtBottom) {
            kawaiiBar.view.updateLayoutParams<LayoutParams> {
                topToTop = unset
                topToBottom = unset
                bottomToTop = bottomPaddingSpace.id
                bottomToBottom = unset
            }
            windowManager.view.updateLayoutParams<LayoutParams> {
                topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                topToBottom = unset
                bottomToTop = kawaiiBar.view.id
                bottomToBottom = unset
            }
            leftPaddingSpace.updateLayoutParams<LayoutParams> {
                topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                topToBottom = unset
                bottomToTop = kawaiiBar.view.id
                bottomToBottom = unset
            }
            rightPaddingSpace.updateLayoutParams<LayoutParams> {
                topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                topToBottom = unset
                bottomToTop = kawaiiBar.view.id
                bottomToBottom = unset
            }
        } else {
            kawaiiBar.view.updateLayoutParams<LayoutParams> {
                topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                topToBottom = unset
                bottomToTop = unset
                bottomToBottom = unset
            }
            windowManager.view.updateLayoutParams<LayoutParams> {
                topToTop = unset
                topToBottom = kawaiiBar.view.id
                bottomToTop = bottomPaddingSpace.id
                bottomToBottom = unset
            }
            leftPaddingSpace.updateLayoutParams<LayoutParams> {
                topToTop = unset
                topToBottom = kawaiiBar.view.id
                bottomToTop = unset
                bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
            }
            rightPaddingSpace.updateLayoutParams<LayoutParams> {
                topToTop = unset
                topToBottom = kawaiiBar.view.id
                bottomToTop = unset
                bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
            }
        }
    }

    internal fun setPhysicalCandidateBarMode(enabled: Boolean) {
        if (isPhysicalCandidateBarMode == enabled) return
        flushPendingSizeCommit()
        if (enabled && isFloating) {
            saveFloatingPosition(
                keyboardView.translationX.toInt(),
                keyboardView.translationY.toInt()
            )
            isFloating = false
        }
        isPhysicalCandidateBarMode = enabled
        horizontalCandidate.setIndexLabelsEnabled(enabled)
        syncPhysicalCandidateBarLayout()
    }

    private fun syncPhysicalCandidateBarLayout() {
        updateFloatingState()
        updateFloatingHandlesVisibility()
        updateOneHandHandleVisibility()
        kawaiiBar.setFloatingState(isEffectiveFloating)
        updateKeyboardSize()
        service.updateFullscreenMode()
        requestLayout()
        service.window.window?.decorView?.requestLayout()
    }

    /**
     * Get the Y position of the input field top (where text appears)
     * This is used for positioning floating candidates window
     */
    internal fun getInputFieldTopY(): Float {
        // The input field top is approximately at the top of the keyboard view
        // In virtual keyboard mode, the text appears in the app's input field above the keyboard
        // We use the keyboard top as a reference point for the cursor Y position
        val kv = keyboardView
        val location = IntArray(2)
        kv.getLocationInWindow(location)
        return location[1].toFloat()
    }

    /**
     * Update space key label in "Always" floating mode
     * Called when InputView doesn't handle Fcitx events but still needs to update space key
     */
    internal fun updateSpaceLabelOnFloatingMode() {
        val ime = fcitx.runImmediately { inputMethodEntryCached }

        // Try to notify KeyboardWindow to update space label
        val keyboardWindow = windowManager.getEssentialWindow(KeyboardWindow) as? InputBroadcastReceiver
        if (keyboardWindow != null) {
            keyboardWindow.onImeUpdate(ime)
        } else {
            // Fallback: directly update TextKeyboard if KeyboardWindow is not ready
            // This can happen during initial view setup
            TextKeyboard.ime = ime
            val kv = keyboardView
            val viewGroup = kv as? ViewGroup
            val childCount = viewGroup?.childCount ?: 0
            for (i in 0 until childCount) {
                val child = viewGroup?.getChildAt(i)
                (child as? BaseKeyboard)?.onInputMethodUpdate(ime)
            }
        }
    }

    internal fun executeButtonAction(actionId: String) {
        ButtonAction.fromId(actionId)?.execute(
            context = context,
            service = service,
            fcitx = fcitx,
            windowManager = windowManager,
            view = null,
            onActionComplete = null
        )
    }

    /**
     * Re-broadcast current IME state from fcitx cache.
     * Useful after InputView recreation (e.g. theme switch) to avoid waiting for next async IM event.
     */
    internal fun syncImeFromCache() {
        broadcaster.onImeUpdate(fcitx.runImmediately { inputMethodEntryCached })
    }

    @RequiresApi(Build.VERSION_CODES.R)
    fun handleInlineSuggestions(response: InlineSuggestionsResponse): Boolean {
        return kawaiiBar.handleInlineSuggestions(response)
    }

    private val onButtonsLayoutChangeListener: ConfigChangeListener = {
        kawaiiBar.reloadButtonsConfig()
    }

    init {
        // Register listener for buttons layout config changes
        ConfigProviders.addButtonsLayoutListener(onButtonsLayoutChangeListener)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        glassWindow?.refresh()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (ThemeManager.prefs.keyboardGlassEnabled.getValue() && !theme.hasBackgroundImage) {
            glassWindow = KeyboardGlassWindow(
                anchor = keyboardView,
                cornerRadii = keyboardView::cornerRadii,
                blurRadiusPx = { dp(ThemeManager.prefs.keyboardGlassBlurRadius.getValue().coerceIn(0, 80)) },
                onBlurAvailabilityChanged = ::updateGlassBackground
            ).also { it.attach() }
        }
        internalPrefs.autoHideFloatingMoveHandle.sharedPreferences
            .registerOnSharedPreferenceChangeListener(autoHideMoveHandlePreferenceListener)
        if (autoHideFloatingMoveHandlePref && isEffectiveFloating) {
            showFloatingMoveHandle()
        } else {
            updateFloatingHandlesVisibility()
        }
    }

    override fun onDetachedFromWindow() {
        candidateHeightRefreshJob?.cancel()
        glassWindow?.dispose()
        glassWindow = null
        removeCallbacks(floatingMoveHandleAutoHideRunnable)
        floatingHandlesWereEffective = false
        internalPrefs.autoHideFloatingMoveHandle.sharedPreferences
            .unregisterOnSharedPreferenceChangeListener(autoHideMoveHandlePreferenceListener)
        cancelPendingSizeCommit()
        windowManager.onWindowChanged = null
        keyboardPrefs.unregisterOnChangeListener(onKeyboardSizeChangeListener)
        keyboardPrefs.unregisterOnChangeListener(onCandidatePreferenceChangeListener)
        ThemeManager.prefs.unregisterOnChangeListener(onToolbarHeightChangeListener)
        ConfigProviders.removeButtonsLayoutListener(onButtonsLayoutChangeListener)
        blurUpdateJob?.cancel()
        blurUpdateScope.cancel()
        aiSuggestionStrip.close()
        clipboardSearchOverlay.close()
        kawaiiBar.dispose()
        // clear DynamicScope, implies that InputView should not be attached again after detached.
        scope.clear()
        super.onDetachedFromWindow()
    }

}
