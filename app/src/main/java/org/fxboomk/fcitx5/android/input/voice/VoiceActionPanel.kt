/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Region
import android.graphics.drawable.Drawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.Shape
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.allViews
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.InputFeedbacks
import org.fxboomk.fcitx5.android.input.InputView
import org.fxboomk.fcitx5.android.input.predict.AiCandidateAction
import splitties.dimensions.dp

@SuppressLint("ViewConstructor")
internal class VoiceActionPanel(
    private val input: InputView,
    private val keyboard: View,
) : FrameLayout(input.context) {
    private val manager = VoiceInputProviderManager
    private val gesture = VoiceActionGesture<ActionButton>()
    private val origin = IntArray(2)
    private val position = IntArray(2)
    private var collection: Job? = null
    private var trigger: VoiceInputTrigger? = null
    private var selectedAction: ActionButton? = null
    private var selectedPointerId = -1
    private var voiceAiAvailable = false
    private var keyboardAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO

    private val translate = button(R.string.gesture_action_translate, R.drawable.ic_baseline_translate_24, Edge.Left)
    private val pause = button(R.string.voice_action_pause, R.drawable.ic_voice_action_pause, accent = true)
    private val polish = button(R.string.gesture_action_polish, R.drawable.ic_baseline_auto_awesome_24, Edge.Right)
    private val finish = button(R.string.voice_action_finish, R.drawable.ic_voice_action_finish)
    private val actions = arrayOf(translate, pause, polish)
    private val releaseHint = TextView(context).apply {
        setText(R.string.voice_action_release_to_end)
        contentDescription = text
        setTextColor(input.theme.keyTextColor)
        textSize = 16f
        gravity = Gravity.CENTER
        maxLines = 1
        includeFontPadding = false
        visibility = GONE
        addView(this, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    init {
        visibility = GONE
        isClickable = true // Blank space consumes touches instead of typing on the covered keys.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setBackgroundColor(input.theme.keyboardColor or 0xff000000.toInt())
    }

    @SuppressLint("RtlHardcoded") // Keep both actions on their physical edges in every locale.
    private fun button(label: Int, icon: Int, edge: Edge = Edge.Center, accent: Boolean = false): ActionButton =
        ActionButton(context, edge, stacked = accent).apply {
            val colors = input.theme
            val fill = if (accent) colors.accentKeyBackgroundColor else colors.keyBackgroundColor
            surface.paint.color = fill
            background = RippleDrawable(ColorStateList.valueOf(colors.keyPressHighlightColor), surface, null)
            setTextColor(if (accent) colors.accentKeyTextColor else colors.keyTextColor)
            isAllCaps = false
            maxLines = 1
            ellipsize = null
            includeFontPadding = false
            gravity = Gravity.CENTER
            setLabel(label, icon)
            setOnClickListener {
                val state = manager.actionState.value ?: return@setOnClickListener
                if (state.trigger != VoiceInputTrigger.ToolbarTap || !isEnabled || !isShown) return@setOnClickListener
                if (!state.finishOnly || this === finish) activate(this)
            }
            addView(this, LayoutParams(0, 0, Gravity.TOP or Gravity.LEFT))
        }

    private fun activate(button: Button): Boolean {
        InputFeedbacks.hapticFeedback(button)
        if (button === translate && !voiceAiAvailable) {
            if (!manager.retractTextForAction(input.service)) {
                input.service.clearVoiceComposingText()
                manager.stop(input.service)
            }
            return true
        }
        if (button === polish && !voiceAiAvailable) {
            manager.finish(input.service)
            return true
        }
        val action = when (button) {
            translate -> AiCandidateAction.Translate
            polish -> AiCandidateAction.Polish
            pause -> return manager.togglePause(input.service)
            finish -> {
                manager.finish(input.service)
                return true
            }
            else -> return false
        }
        val requested = requestVoiceAiAction(input, action)
        if (!requested && input.service.inputView === input) {
            Toast.makeText(context, R.string.ai_clip_error_generic, Toast.LENGTH_SHORT).show()
        }
        return requested
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        collection = input.service.lifecycleScope.launch { manager.actionState.collect(::render) }
    }

    override fun onDetachedFromWindow() {
        collection?.cancel()
        collection = null
        render(null)
        gesture.reset()
        super.onDetachedFromWindow()
    }

    private fun render(state: VoiceActionState?) {
        val wasVisible = visibility == VISIBLE
        if (state == null) {
            if (trigger != null) {
                keyboard.importantForAccessibility = keyboardAccessibility
                gesture.reset()
            }
            trigger = null
            clearSelection()
            releaseHint.visibility = GONE
            visibility = GONE
            if (wasVisible) input.onVoiceActionPanelVisibilityChanged(false)
            return
        }
        if (trigger == null) {
            keyboardAccessibility = keyboard.importantForAccessibility
            keyboard.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        if (trigger != state.trigger && state.trigger == VoiceInputTrigger.SpaceHold) {
            input.getLocationInWindow(origin)
            gesture.startHold { x, y ->
                keyboard.allViews.any { it.tag == R.id.button_space && it.isPressed && it.hit(x, y) }
            }
        }
        trigger = state.trigger
        if (state.paused) pause.setLabel(R.string.voice_action_resume, R.drawable.ic_voice_action_resume)
        else pause.setLabel(R.string.voice_action_pause, R.drawable.ic_voice_action_pause)
        val handsFree = state.trigger == VoiceInputTrigger.ToolbarTap
        finish.visibility = if (handsFree) VISIBLE else GONE
        releaseHint.visibility = if (handsFree) GONE else VISIBLE
        val finishOnly = handsFree && state.finishOnly
        voiceAiAvailable = canUseVoiceAi(input.service)
        if (voiceAiAvailable) {
            translate.setLabel(R.string.gesture_action_translate, R.drawable.ic_baseline_translate_24)
            polish.setLabel(R.string.gesture_action_polish, R.drawable.ic_baseline_auto_awesome_24)
        } else {
            translate.setLabel(R.string.voice_action_retract, R.drawable.ic_baseline_undo_24)
            polish.setLabel(R.string.voice_action_send, R.drawable.ic_baseline_send_24)
        }
        val actionsEnabled = !finishOnly && state.hasText
        for (button in actions) {
            button.isEnabled = if (button === pause) !finishOnly else actionsEnabled
            button.alpha = if (button.isEnabled) 1f else 0.4f
            button.isClickable = handsFree && button.isEnabled
        }
        if (handsFree) clearSelection() else selectAction(selectedAction)
        visibility = VISIBLE
        if (!wasVisible) input.onVoiceActionPanelVisibilityChanged(true)
    }

    private fun clearSelection() {
        selectedPointerId = -1
        selectAction(null)
    }

    private fun selectAction(target: ActionButton?, pointerId: Int? = null) {
        if (pointerId != null) selectedPointerId = pointerId
        selectedAction = target?.takeIf { trigger == VoiceInputTrigger.SpaceHold && it.isEnabled }
        val colors = input.theme
        for (button in actions) {
            button.isSelected = button === selectedAction
            val accent = button.isSelected || (button === pause && trigger != VoiceInputTrigger.SpaceHold)
            button.setColors(
                if (accent) colors.accentKeyBackgroundColor else colors.keyBackgroundColor,
                if (accent) colors.accentKeyTextColor else colors.keyTextColor,
            )
        }
    }

    private fun View.hit(x: Float, y: Float): Boolean {
        getLocationInWindow(position)
        val localX = x + origin[0] - position[0]
        val localY = y + origin[1] - position[1]
        if (this is ActionButton) return containsPoint(localX, localY)
        return localX >= 0 && localX < width && localY >= 0 && localY < height
    }

    // The space key owns the existing stream. MOVE only selects; release activates the selection.
    fun observeInputTouch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    gesture.reset()
                    clearSelection()
                }
                val i = event.actionIndex
                gesture.down(event.getPointerId(i), event.getX(i), event.getY(i))
            }
            MotionEvent.ACTION_UP -> {
                releaseAction(event)
                gesture.reset()
                clearSelection()
                releaseHint.visibility = GONE
            }
            MotionEvent.ACTION_CANCEL -> {
                gesture.reset()
                clearSelection()
                releaseHint.visibility = GONE
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val id = event.getPointerId(event.actionIndex)
                if (id == gesture.owner || id == selectedPointerId) {
                    releaseAction(event)
                    clearSelection()
                    releaseHint.visibility = GONE
                }
                gesture.up(id)
            }
            MotionEvent.ACTION_MOVE -> {
                if (manager.actionState.value?.trigger != VoiceInputTrigger.SpaceHold) return
                val id = if (gesture.owner >= 0) gesture.owner else selectedPointerId
                if (id < 0) return
                val i = event.findPointerIndex(id)
                if (i < 0) return
                input.getLocationInWindow(origin)
                val target = actions.firstOrNull { it.hit(event.getX(i), event.getY(i)) }
                selectAction(target, id)
                gesture.select(id, target, target?.isEnabled == true)
            }
        }
    }

    private fun releaseAction(event: MotionEvent): Boolean {
        if (manager.actionState.value?.trigger != VoiceInputTrigger.SpaceHold) return false
        val id = event.getPointerId(event.actionIndex)
        if (id != gesture.owner && id != selectedPointerId) return false
        val index = event.actionIndex
        input.getLocationInWindow(origin)
        val target = actions.firstOrNull { it.hit(event.getX(index), event.getY(index)) }
        selectAction(target, id)
        return gesture.release(id, target, target?.isEnabled == true, ::activate)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = trigger == VoiceInputTrigger.SpaceHold

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (releaseHint.visibility == GONE) return
        val space = keyboard.allViews.firstOrNull { it.tag == R.id.button_space && it.isShown } ?: return
        getLocationInWindow(origin)
        space.getLocationInWindow(position)
        val x = position[0] - origin[0]
        val y = position[1] - origin[1]
        releaseHint.measure(
            MeasureSpec.makeMeasureSpec(space.width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(space.height, MeasureSpec.EXACTLY),
        )
        releaseHint.layout(x, y, x + space.width, y + space.height)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val gap = minOf(dp(10), w / 30, h / 18)
        val handsFree = finish.visibility == VISIBLE
        val rowHeight = minOf(dp(96), h * (if (handsFree) 42 else 48) / 100, w * 2 / 5)
        val diameter = minOf(dp(84), h * 2 / 5, (w - 2 * gap) / 3)
        val sideWidth = (w - diameter) / 2 - gap
        val finishHeight = minOf(dp(64), h * 23 / 100)
        val rowGap = minOf(gap, h / 32)
        // Keep the lower edge in short sliding range, clear of the original space press.
        val bottom = if (handsFree) h - finishHeight - 2 * rowGap else h - h / 4
        val sideTop = bottom - rowHeight + if (handsFree) rowGap else gap
        val labelPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics)
        translate.place(0, sideTop, sideWidth, rowHeight, labelPx)
        polish.place(w - sideWidth, sideTop, sideWidth, rowHeight, labelPx)
        pause.place((w - diameter) / 2, bottom - diameter, diameter, diameter, labelPx)
        if (handsFree) {
            val finishWidth = minOf(w, dp(156))
            finish.place((w - finishWidth) / 2, bottom + rowGap, finishWidth, finishHeight, labelPx)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // Fallback fonts can make the actual line taller than TextView.lineHeight.
        // Use the measured layout once, keeping vertical padding out of the input.
        val labelHeight = pause.layout?.height ?: return
        val iconHeight = pause.compoundPaddingTop - pause.paddingTop
        val inset = ((pause.measuredHeight - iconHeight - labelHeight) / 2).coerceAtLeast(0)
        if (pause.paddingTop != inset || pause.paddingBottom != inset) {
            pause.setPadding(0, inset, 0, inset)
        }
    }

    private enum class Edge { Left, Center, Right }

    @SuppressLint("AppCompatCustomView", "ViewConstructor")
    private class ActionButton(
        context: Context,
        private val edge: Edge,
        private val stacked: Boolean,
    ) : Button(context) {
        private val path = Path()
        private val region = Region()
        private val labelPaint = Paint(paint)
        val surface = ShapeDrawable(object : Shape() {
            override fun draw(canvas: Canvas, paint: Paint) = canvas.drawPath(path, paint)
        })

        fun setColors(fill: Int, foreground: Int) {
            if (surface.paint.color != fill) {
                surface.paint.color = fill
                surface.invalidateSelf()
            }
            if (currentTextColor != foreground) {
                setTextColor(foreground)
                compoundDrawables.filterNotNull().forEach { it.setTint(foreground) }
            }
        }

        fun setLabel(label: Int, icon: Int) {
            val title = context.getString(label)
            if (text == title) return
            text = title
            contentDescription = text
            val drawable = requireNotNull(AppCompatResources.getDrawable(context, icon)).mutate()
            drawable.setTint(currentTextColor)
            setIcon(drawable, drawable.intrinsicWidth)
        }

        private fun setIcon(icon: Drawable, size: Int) {
            icon.setBounds(0, 0, size, size)
            when {
                stacked -> setCompoundDrawables(null, icon, null, null)
                edge == Edge.Left -> setCompoundDrawables(null, null, icon, null)
                else -> setCompoundDrawables(icon, null, null, null)
            }
        }

        private fun rise(w: Int, h: Int) = if (edge == Edge.Center) 0 else minOf(h / 4, w / 6)

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            path.rewind()
            if (edge == Edge.Center) {
                val radius = minOf(w, h) / 2f
                path.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, Path.Direction.CW)
            } else {
                // Both quadratic curves meet the inner semicircle with a horizontal tangent.
                val lift = rise(w, h).toFloat()
                val radius = (h - lift) / 2f
                val left = edge == Edge.Left
                val outer = if (left) 0f else w.toFloat()
                val tip = if (left) w - radius else radius
                val control = (outer + tip) / 2f
                path.moveTo(outer, lift)
                path.quadTo(control, 0f, tip, 0f)
                path.arcTo(tip - radius, 0f, tip + radius, 2 * radius, -90f, if (left) 180f else -180f, false)
                path.quadTo(control, 2 * radius, outer, h.toFloat())
                path.close()
            }
            region.setPath(path, Region(0, 0, w, h))
        }

        fun containsPoint(x: Float, y: Float) = x >= 0 && y >= 0 && region.contains(x.toInt(), y.toInt())

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            val action = event.actionMasked
            if (!containsPoint(event.x, event.y)) {
                if (action == MotionEvent.ACTION_DOWN) return false // The panel consumes the blank area.
                if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
                    // Cancel even when the release is within Android's touch slop.
                    event.action = MotionEvent.ACTION_CANCEL
                    try {
                        return super.dispatchTouchEvent(event)
                    } finally {
                        event.action = action
                    }
                }
            }
            return super.dispatchTouchEvent(event)
        }

        fun place(x: Int, y: Int, w: Int, h: Int, labelPx: Float) {
            val params = layoutParams as FrameLayout.LayoutParams
            params.leftMargin = x
            params.topMargin = y
            params.width = w
            params.height = h
            val lift = rise(w, h)
            val body = h - lift
            // Measure at the requested size so repeated layout passes never feed back a scaled value.
            labelPaint.textSize = minOf(labelPx, body * if (stacked) 0.22f else 0.32f)
            val titleWidth = labelPaint.measureText(text, 0, text.length)
            val iconSize = minOf(dp(32), if (stacked) body / 3 else body * 2 / 5)
            val gap = minOf(dp(6), iconSize / 5)
            // Leave room for the curved sides at the bottom of the stacked label.
            val available = if (stacked) w * 3 / 4 else w - 2 * minOf(dp(8), w / 14)
            val needed = if (stacked) titleWidth else titleWidth + iconSize + gap
            val scale = minOf(1f, available / needed.coerceAtLeast(1f))
            val sizePx = labelPaint.textSize * scale
            if (textSize != sizePx) setTextSize(TypedValue.COMPLEX_UNIT_PX, sizePx)
            val spacing = if (stacked) gap else (gap * scale).toInt()
            val size = if (stacked) iconSize else (iconSize * scale).toInt()
            val icon = compoundDrawables.firstNotNullOf { it }
            if (icon.bounds.width() != size) setIcon(icon, size)
            if (compoundDrawablePadding != spacing) compoundDrawablePadding = spacing
            if (stacked) return
            // Gravity centers only the text. Inset the whole group using the final glyph advances.
            val used = size + spacing + paint.measureText(text, 0, text.length)
            val inset = ((w - used) / 2 - 1).toInt().coerceAtLeast(0) // Allow for layout rounding.
            setPadding(inset, lift / 6, inset, lift - lift / 6)
        }
    }
}
