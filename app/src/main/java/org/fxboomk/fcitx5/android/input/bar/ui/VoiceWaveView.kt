/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fxboomk.fcitx5.android.input.bar.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

internal class VoiceWaveView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val wave = VoiceWaveform()
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var visible = false
    private var scheduledAt = Long.MAX_VALUE
    private val redraw = Runnable {
        scheduledAt = Long.MAX_VALUE
        if (visible) invalidate()
    }

    var animateWave = true
        set(value) {
            if (field == value) return
            field = value
            cancelRedraw()
            invalidate()
        }

    fun updateLevel(rms: Int) {
        val now = SystemClock.uptimeMillis()
        wave.updateLevel(rms, now)
        scheduleRedraw(now)
    }

    private fun scheduleRedraw(now: Long) {
        if (!visible) return
        val next = wave.nextDrawAt(animateWave)
        if (next == scheduledAt) return
        cancelRedraw()
        if (next == Long.MAX_VALUE) return
        scheduledAt = next
        postDelayed(redraw, (next - now).coerceAtLeast(0L))
    }

    private fun cancelRedraw() {
        if (scheduledAt == Long.MAX_VALUE) return
        removeCallbacks(redraw)
        scheduledAt = Long.MAX_VALUE
    }

    fun reset() {
        cancelRedraw()
        wave.reset()
        invalidate()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visible = isVisible
        if (isVisible) invalidate() else cancelRedraw()
    }

    override fun onDetachedFromWindow() {
        visible = false
        cancelRedraw()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w == 0) return
        // Keep the toolbar icons legible where the three lines converge.
        val blue = 0xff4285f4.toInt()
        val edge = 0x554285f4
        paint.shader = LinearGradient(
            0f, 0f, w.toFloat(), 0f, intArrayOf(edge, blue, blue, edge),
            floatArrayOf(0f, 0.24f, 0.76f, 1f), Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val phase = if (animateWave) (now % 1000L) * (2 * PI / 1000) else 0.0
        val phaseSin = sin(phase).toFloat()
        val phaseCos = cos(phase).toFloat()
        val level = wave.levelAt(now, animateWave)
        val scale = minOf(density, height / 24f)
        val amplitude = (1.2f + 4.3f * level) * scale
        val center = height / 2f
        val inset = 3 * scale
        val span = width - 2 * inset
        if (span <= 0) return

        fun trace(line: WaveTrace, heightScale: Float) {
            path.rewind()
            path.moveTo(inset, center)
            for (i in 1..WaveTrace.SEGMENTS) {
                val x = i.toFloat() / WaveTrace.SEGMENTS
                val y = line.sample(i, phaseSin, phaseCos)
                path.lineTo(inset + x * span, center + amplitude * heightScale * y)
            }
        }
        fun stroke(thickness: Float, opacity: Int) {
            paint.strokeWidth = thickness * scale
            paint.alpha = opacity
            canvas.drawPath(path, paint)
        }

        trace(back, 0.8f)
        stroke(1.6f, 72)
        trace(middle, 0.65f)
        stroke(1.6f, 48)
        trace(front, 1f)
        stroke(12f, 38)
        stroke(2.4f, 145)
        scheduleRedraw(now)
    }

    private companion object {
        val back = WaveTrace(8.5, 2.1)
        val middle = WaveTrace(5.0, 4.2)
        val front = WaveTrace(6.25, 0.0)
    }
}

internal class WaveTrace(cycles: Double, offset: Double) {
    private val sine = FloatArray(SEGMENTS + 1)
    private val cosine = FloatArray(SEGMENTS + 1)

    init {
        for (i in 0..SEGMENTS) {
            val x = i.toFloat() / SEGMENTS
            val envelope = 4f * x * (1f - x)
            val angle = 2 * PI * cycles * x + offset
            sine[i] = envelope * envelope * sin(angle).toFloat()
            cosine[i] = envelope * envelope * cos(angle).toFloat()
        }
    }

    // sin(angle + phase), with the taper already folded into both coefficients.
    fun sample(i: Int, phaseSin: Float, phaseCos: Float) =
        sine[i] * phaseCos + cosine[i] * phaseSin

    companion object {
        const val SEGMENTS = 160
    }
}

internal class VoiceWaveform {
    private var lastLevelAt = 0L
    private var lastFrameAt = 0L
    private var target = 0f
    private var level = 0f

    fun reset() {
        lastLevelAt = 0L
        lastFrameAt = 0L
        target = 0f
        level = 0f
    }

    fun updateLevel(rms: Int, now: Long) {
        lastLevelAt = now
        target = sqrt((rms / 3500f).coerceIn(0f, 1f))
    }

    // Absolute deadlines keep incoming RMS samples from postponing the next frame.
    fun nextDrawAt(animate: Boolean): Long = when {
        target == 0f && level == 0f -> Long.MAX_VALUE
        !animate && target == level -> lastLevelAt + STALE_MS
        !animate || target >= 0.1f -> lastFrameAt + 34L
        else -> lastFrameAt + 150L
    }

    fun levelAt(now: Long, animate: Boolean = true): Float {
        if (now - lastLevelAt >= STALE_MS) target = 0f
        val elapsed = now - lastFrameAt
        lastFrameAt = now
        if (!animate) {
            level = target
            return level
        }
        // Smooth the 100 ms capture samples independently of the display refresh rate.
        val timeConstant = if (target > level) 55f else 150f
        level += (target - level) * (1f - exp(-elapsed / timeConstant))
        if (target == 0f && level < 0.01f) level = 0f
        return level
    }

    private companion object {
        const val STALE_MS = 500L
    }
}
