package org.airanis.core.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import androidx.core.graphics.ColorUtils
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The voice assistant's circle (as drawn on airanis.org): a sphere in the app's color with two halos, and seven bars
 * at its center. Listening, the bars follow the voice heard ([level]); speaking, they move on their own; thinking,
 * they breathe; at rest they are short and pale.
 */
class VoiceOrb(c: Context, private val color: Int) : View(c) {
    enum class Mode { IDLE, LISTENING, THINKING, SPEAKING }

    var mode = Mode.IDLE
        set(v) { field = v; invalidate() }

    /** The sound heard, 0..1 (listening). */
    var level = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }

    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val sphere = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = 0xFFF4F4F5.toInt() }
    private val rect = RectF()
    private var smooth = 0f
    private val shape = floatArrayOf(10f, 22f, 34f, 22f, 14f, 28f, 18f)     // the bars of the drawing, out of 34

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val r = min(w, h) / 2f * RATIO
        sphere.shader = RadialGradient(w / 2f - r * 0.2f, h / 2f - r * 0.3f, r * 1.4f,
            intArrayOf(ColorUtils.blendARGB(color, Color.WHITE, 0.55f), color, ColorUtils.blendARGB(color, Color.BLACK, 0.55f)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val outer = min(width, height) / 2f
        val r = outer * RATIO
        val t = System.currentTimeMillis() / 1000.0
        smooth += (level - smooth) * 0.35f
        val pulse = when (mode) {
            Mode.LISTENING -> smooth
            Mode.SPEAKING -> 0.35f + 0.2f * sin(t * 5).toFloat()
            Mode.THINKING -> 0.15f + 0.15f * sin(t * 2.2).toFloat()
            Mode.IDLE -> 0f
        }
        halo.alpha = (255 * (0.08f + 0.06f * pulse)).toInt()
        canvas.drawCircle(cx, cy, r + (outer - r) * (0.85f + 0.15f * pulse), halo)
        halo.alpha = (255 * (0.14f + 0.08f * pulse)).toInt()
        canvas.drawCircle(cx, cy, r + (outer - r) * (0.45f + 0.2f * pulse), halo)
        canvas.drawCircle(cx, cy, r, sphere)

        val unit = r / 56f                        // the drawing's sphere has a radius of 56
        val w = 4f * unit
        val gap = 8f * unit
        val left = cx - 3 * gap - w / 2
        bar.alpha = if (mode == Mode.IDLE) 140 else 230
        for (i in shape.indices) {
            val base = shape[i] / 34f
            val f = when (mode) {
                Mode.IDLE -> 0.25f + 0.1f * base
                Mode.LISTENING -> 0.2f + base * (0.25f + 0.75f * smooth) * (0.85f + 0.15f * sin(t * 9 + i).toFloat())
                Mode.SPEAKING -> 0.25f + base * (0.5f + 0.5f * sin(t * 7 + i * 1.3).toFloat().let { it * it })
                Mode.THINKING -> 0.3f + 0.25f * (0.5f + 0.5f * sin(t * 3 - i * PI / 4).toFloat())
            }
            val h = max(w, 34f * unit * f)
            val x = left + i * gap
            rect.set(x, cy - h / 2, x + w, cy + h / 2)
            canvas.drawRoundRect(rect, w / 2, w / 2, bar)
        }
        if (mode != Mode.IDLE) postInvalidateOnAnimation()
    }

    private companion object { const val RATIO = 56f / 92f }
}
