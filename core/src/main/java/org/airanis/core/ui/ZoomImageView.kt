package org.airanis.core.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.ImageView

/**
 * A picture that zooms: pinch (up to 5×), double tap (2.5× where touched, again to fit), drag when zoomed. It always
 * fits the screen first and never leaves an empty edge once zoomed. [onTap]: a single tap (closing the viewer).
 */
class ZoomImageView(c: Context, private val onTap: () -> Unit = {}) : ImageView(c) {
    private val m = Matrix()
    private var fit = 1f          // the scale that fits the picture in the view
    private val values = FloatArray(9)

    private val scaler = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val now = scale()
            val f = d.scaleFactor.coerceIn(fit / now, fit * MAX / now)
            m.postScale(f, f, d.focusX, d.focusY)
            settle()
            return true
        }
    })

    private val gestures = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { onTap(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (scale() > fit * 1.05f) reset()
            else { val f = DOUBLE; m.postScale(f, f, e.x, e.y); settle() }
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scale() <= fit * 1.01f) return false
            m.postTranslate(-dx, -dy)
            settle()
            return true
        }
    })

    init {
        scaleType = ScaleType.MATRIX
    }

    override fun setImageDrawable(drawable: Drawable?) {
        // A sharper copy replacing the first one keeps the zoom where it is (same picture, more pixels).
        val before = drawable?.let { d -> getDrawable()?.takeIf { it.intrinsicWidth > 0 }?.let { it.intrinsicWidth.toFloat() / d.intrinsicWidth } }
        super.setImageDrawable(drawable)
        if (before != null && before.isFinite() && before > 0f && scale() > fit * 1.01f) {
            m.preScale(before, before)
            fit = fitScale()
            settle()
        } else reset()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        reset()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        if (!scaler.isInProgress) gestures.onTouchEvent(e)
        parent?.requestDisallowInterceptTouchEvent(scale() > fit * 1.01f || e.pointerCount > 1)
        return true
    }

    override fun performClick(): Boolean { super.performClick(); onTap(); return true }

    private fun scale(): Float { m.getValues(values); return values[Matrix.MSCALE_X] }

    private fun fitScale(): Float {
        val d = drawable ?: return 1f
        if (width == 0 || height == 0 || d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0) return 1f
        return minOf(width.toFloat() / d.intrinsicWidth, height.toFloat() / d.intrinsicHeight)
    }

    private fun reset() {
        val d = drawable ?: return
        if (width == 0 || height == 0 || d.intrinsicWidth <= 0) return
        fit = fitScale()
        m.reset()
        m.postScale(fit, fit)
        m.postTranslate((width - d.intrinsicWidth * fit) / 2f, (height - d.intrinsicHeight * fit) / 2f)
        imageMatrix = m
    }

    /** Keeps the picture centred when smaller than the view, and its edges at the view's edges when larger. */
    private fun settle() {
        val d = drawable ?: return
        val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat()).also { m.mapRect(it) }
        val dx = when {
            r.width() <= width -> (width - r.width()) / 2f - r.left
            r.left > 0 -> -r.left
            r.right < width -> width - r.right
            else -> 0f
        }
        val dy = when {
            r.height() <= height -> (height - r.height()) / 2f - r.top
            r.top > 0 -> -r.top
            r.bottom < height -> height - r.bottom
            else -> 0f
        }
        m.postTranslate(dx, dy)
        imageMatrix = m
    }

    private companion object {
        const val MAX = 5f
        const val DOUBLE = 2.5f
    }
}
