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
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

internal class VoiceWaveView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val wave = VoiceWaveform()
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    var animateWave = true

    fun updateLevel(rms: Int) {
        wave.updateLevel(rms, SystemClock.uptimeMillis())
    }

    fun reset() = wave.reset()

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
        val level = if (animateWave) wave.levelAt(now) else 0f
        val scale = minOf(density, height / 24f)
        val amplitude = (1.2f + 4.3f * level) * scale
        val center = height / 2f
        val inset = 3 * scale
        val span = width - 2 * inset
        if (span <= 0) return

        fun trace(cycles: Double, offset: Double, heightScale: Float) {
            path.rewind()
            path.moveTo(inset, center)
            for (i in 1..160) {
                val x = i / 160f
                val y = VoiceWaveform.sample(x, cycles, phase + offset)
                path.lineTo(inset + x * span, center + amplitude * heightScale * y)
            }
        }
        fun stroke(thickness: Float, opacity: Int) {
            paint.strokeWidth = thickness * scale
            paint.alpha = opacity
            canvas.drawPath(path, paint)
        }

        trace(8.5, 2.1, 0.8f)
        stroke(1.6f, 72)
        trace(5.0, 4.2, 0.65f)
        stroke(1.6f, 48)
        trace(6.25, 0.0, 1f)
        stroke(12f, 38)
        stroke(2.4f, 145)
        if (animateWave) postInvalidateOnAnimation()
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

    fun levelAt(now: Long): Float {
        // Smooth the 100 ms capture samples independently of the display refresh rate.
        if (now - lastLevelAt >= 500L) target = 0f
        val elapsed = now - lastFrameAt
        lastFrameAt = now
        val timeConstant = if (target > level) 55f else 150f
        level += (target - level) * (1f - exp(-elapsed / timeConstant))
        return level
    }

    companion object {
        fun sample(x: Float, cycles: Double, phase: Double): Float {
            val envelope = 4f * x * (1f - x)
            return envelope * envelope * sin(2 * PI * cycles * x + phase).toFloat()
        }
    }
}
