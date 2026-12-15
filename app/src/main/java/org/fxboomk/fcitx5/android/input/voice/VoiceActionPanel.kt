/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.voice

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.allViews
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.fxboomk.fcitx5.android.R
import org.fxboomk.fcitx5.android.data.InputFeedbacks
import org.fxboomk.fcitx5.android.input.InputView
import org.fxboomk.fcitx5.android.input.keyboard.radiusDrawable
import org.fxboomk.fcitx5.android.input.predict.AiCandidateAction
import splitties.dimensions.dp

@SuppressLint("ViewConstructor")
internal class VoiceActionPanel(
    private val input: InputView,
    private val keyboard: View,
) : FrameLayout(input.context) {
    private val manager = VoiceInputProviderManager
    private val gesture = VoiceActionGesture()
    private val origin = IntArray(2)
    private val position = IntArray(2)
    private var collection: Job? = null
    private var trigger: VoiceInputTrigger? = null
    private var keyboardAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO

    private val translate = button(R.string.gesture_action_translate, R.drawable.ic_baseline_translate_24)
    private val pause = button(R.string.voice_action_pause, R.drawable.ic_voice_action_pause, accent = true)
    private val polish = button(R.string.gesture_action_polish, R.drawable.ic_baseline_auto_awesome_24)
    private val finish = button(R.string.voice_action_finish, R.drawable.ic_voice_action_finish)
    private val actions = listOf(translate, pause, polish)

    init {
        visibility = GONE
        isClickable = true // Blank space consumes touches instead of typing on the covered keys.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setBackgroundColor(input.theme.keyboardColor or 0xff000000.toInt())
    }

    private fun button(label: Int, icon: Int, accent: Boolean = false) = Button(context).apply {
        val colors = input.theme
        val fill = if (accent) colors.accentKeyBackgroundColor else colors.keyBackgroundColor
        background = RippleDrawable(ColorStateList.valueOf(colors.keyPressHighlightColor),
            radiusDrawable(dp(16).toFloat(), fill), null)
        setTextColor(if (accent) colors.accentKeyTextColor else colors.keyTextColor)
        isAllCaps = false
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        gravity = Gravity.CENTER
        setPadding(dp(3), 0, dp(3), 0)
        setLabel(label, icon)
        setOnClickListener {
            if (manager.actionState.value?.trigger == VoiceInputTrigger.ToolbarTap && isEnabled && isShown) {
                activate(this)
            }
        }
        addView(this, LayoutParams(0, 0, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
    }

    private fun Button.setLabel(label: Int, icon: Int) {
        text = context.getString(label)
        contentDescription = text
        val drawable = requireNotNull(AppCompatResources.getDrawable(context, icon)).mutate()
        drawable.setTint(currentTextColor)
        setCompoundDrawablesWithIntrinsicBounds(null, drawable, null, null)
    }

    private fun activate(button: Button) {
        InputFeedbacks.hapticFeedback(button)
        when (button) {
            translate -> requestVoiceAiAction(input, AiCandidateAction.Translate)
            polish -> requestVoiceAiAction(input, AiCandidateAction.Polish)
            pause -> manager.togglePause(input.service)
            finish -> manager.finish(input.service)
        }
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
        if (state == null) {
            if (trigger != null) {
                keyboard.importantForAccessibility = keyboardAccessibility
                gesture.reset()
            }
            trigger = null
            visibility = GONE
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
        finish.visibility = if (state.paused) VISIBLE else GONE
        val aiEnabled = state.hasText && canUseVoiceAi(input.service)
        for (button in actions) {
            button.isEnabled = button === pause || aiEnabled
            button.alpha = if (button.isEnabled) 1f else 0.4f
            button.isClickable = trigger == VoiceInputTrigger.ToolbarTap
        }
        visibility = VISIBLE
    }

    private fun View.hit(x: Float, y: Float): Boolean {
        getLocationInWindow(position)
        val localX = x + origin[0] - position[0]
        val localY = y + origin[1] - position[1]
        return localX >= 0 && localX < width && localY >= 0 && localY < height
    }

    // The space key owns the existing stream. Observe MOVE without stealing its UP/CANCEL.
    fun observeInputTouch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) gesture.reset()
                val i = event.actionIndex
                gesture.down(event.getPointerId(i), event.getX(i), event.getY(i))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> gesture.reset()
            MotionEvent.ACTION_POINTER_UP -> gesture.up(event.getPointerId(event.actionIndex))
            MotionEvent.ACTION_MOVE -> {
                val id = gesture.owner
                if (id < 0 || manager.actionState.value?.trigger != VoiceInputTrigger.SpaceHold) return
                val i = event.findPointerIndex(id)
                if (i < 0) return
                input.getLocationInWindow(origin)
                val button = actions.firstOrNull { it.hit(event.getX(i), event.getY(i)) } ?: return
                if (gesture.enter(id, button.isEnabled)) {
                    button.isPressed = true
                    button.postDelayed({ button.isPressed = false }, 120L)
                    activate(button)
                }
            }
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = trigger == VoiceInputTrigger.SpaceHold

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val gap = minOf(dp(10), w / 30, h / 18)
        val step = minOf(dp(142), (w - gap) / 3)
        val rowHeight = minOf(dp(100), (h - 3 * gap).coerceAtLeast(0) / 2)
        val top = (h - 2 * rowHeight - gap) / 2
        val labelSp = if (step < dp(100) || rowHeight < dp(68)) 12f else 15f
        val labelPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, labelSp, resources.displayMetrics)
            .coerceAtMost(rowHeight * 0.36f)
        for ((index, button) in (actions + finish).withIndex()) {
            val params = button.layoutParams as LayoutParams
            params.width = if (button === finish) minOf(w, dp(156)) else step - gap
            params.height = rowHeight
            params.topMargin = if (button === finish) top + rowHeight + gap else top
            button.translationX = if (button === finish) 0f else ((index - 1) * step).toFloat()
            // A top compound drawable sits at paddingTop. Center the icon and label together.
            if (button.textSize != labelPx) button.setTextSize(TypedValue.COMPLEX_UNIT_PX, labelPx)
            val available = (rowHeight - button.lineHeight).coerceAtLeast(0)
            val spacing = minOf(dp(4), available / 10)
            val size = minOf(dp(42), rowHeight / 2, available - spacing, params.width)
            val inset = (available - spacing - size) / 2
            val icon = button.compoundDrawables[1]
            if (icon.bounds.width() != size) {
                icon.setBounds(0, 0, size, size)
                button.setCompoundDrawables(null, icon, null, null)
            }
            if (button.compoundDrawablePadding != spacing) button.compoundDrawablePadding = spacing
            if (button.paddingTop != inset) button.setPadding(button.paddingLeft, inset, button.paddingRight, inset)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
