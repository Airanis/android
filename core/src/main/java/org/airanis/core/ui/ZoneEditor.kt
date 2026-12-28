package org.airanis.core.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.media.ExifInterface
import android.util.Base64
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.R
import org.airanis.core.Zone
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A picture and the part of it that was highlighted, as they are sent: [image] in base64, [thumb] shows both. */
class Highlighted(val image: String, val zone: Zone, val thumb: Bitmap)

/**
 * A part of a picture, highlighted with a finger: what a tool may change, and nothing else of the picture. Brush, eraser,
 * undo, redo, clear, size; two fingers zoom. A stroke that closes on itself takes what it goes around.
 */
object ZoneEditor {
    private const val PICTURE = 2048
    private const val MASK = 1024
    private const val VIEW = 768
    /** The larger side of a picture, in the units of the strokes. */
    internal const val UNITS = 1000f

    /** [picture] gives the file (blocking). [done]: on the main thread, once the part is highlighted. */
    fun open(a: Activity, picture: () -> ByteArray?, done: (Highlighted) -> Unit) {
        if (a.isFinishing || a.isDestroyed) return
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val dialog = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val paper = ZoneView(a)
        lateinit var ok: View
        val brush = tool(a, R.drawable.airanis_ic_brush, R.string.airanis_zone_brush) { }
        val eraser = tool(a, R.drawable.airanis_ic_eraser, R.string.airanis_zone_eraser) { }
        fun choose(erase: Boolean) {
            paper.erase = erase
            for ((v, on) in listOf(brush to !erase, eraser to erase)) { v.isSelected = on; v.background = Ui.pressable(a, Ui.oval(if (on) Ui.accent(a) else Color.TRANSPARENT)) }
        }
        brush.setOnClickListener { choose(false) }; eraser.setOnClickListener { choose(true) }
        val undo = tool(a, R.drawable.airanis_ic_undo, R.string.airanis_zone_undo) { paper.undo() }
        val redo = tool(a, R.drawable.airanis_ic_redo, R.string.airanis_zone_redo) { paper.redo() }
        val clear = tool(a, R.drawable.airanis_ic_delete, R.string.airanis_zone_clear) { paper.clear() }
        val dot = View(a).apply { background = Ui.oval(Color.WHITE) }
        val size = SeekBar(a).apply {
            max = 84; setPadding(Ui.dp(a, 9), 0, Ui.dp(a, 9), 0); contentDescription = a.getString(R.string.airanis_zone_size)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, value: Int, byPerson: Boolean) {
                    paper.radius = value + 6f
                    val d = Ui.dp(a, 6 + value / 4)
                    dot.layoutParams = FrameLayout.LayoutParams(d, d, Gravity.CENTER)
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
            progress = 26
        }
        fun enable(v: View, on: Boolean) { v.isEnabled = on; v.alpha = if (on) 1f else 0.35f }
        ok = Ui.button(a, a.getString(android.R.string.ok)) {
            val source = paper.picture ?: return@button
            val strokes = paper.strokes.toList()
            enable(ok, false)
            scope.launch {
                val made = withContext(Dispatchers.Default) { runCatching { export(source, strokes) }.getOrNull() }
                dialog.dismiss()
                if (made == null) Notice.makeText(a, R.string.airanis_unavailable, android.widget.Toast.LENGTH_SHORT).show() else done(made)
            }
        }
        paper.changed = {
            enable(undo, paper.strokes.isNotEmpty()); enable(redo, paper.undone.isNotEmpty()); enable(clear, paper.strokes.isNotEmpty())
            enable(ok, paper.strokes.any { !it.erase })
        }
        choose(false); paper.changed()
        val s42 = Ui.dp(a, 42)
        dialog.setContentView(Ui.column(a).apply {
            setBackgroundColor(0xFF0B0B0D.toInt())
            addView(Ui.row(a).apply {
                setPadding(Ui.dp(a, 12), Ui.dp(a, 12), Ui.dp(a, 12), Ui.dp(a, 10))
                addView(tool(a, R.drawable.airanis_ic_close, R.string.airanis_close) { dialog.dismiss() }, LinearLayout.LayoutParams(s42, s42))
                addView(Ui.text(a, a.getString(R.string.airanis_zone_help), Ui.T.SMALL, 0xFFD4D4D8.toInt()).apply { setPadding(Ui.dp(a, 8), 0, Ui.dp(a, 8), 0) }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(ok, LinearLayout.LayoutParams(-2, -2))
            }, LinearLayout.LayoutParams(-1, -2))
            addView(paper, LinearLayout.LayoutParams(-1, 0, 1f).apply { marginStart = Ui.dp(a, 8); marginEnd = Ui.dp(a, 8) })
            addView(Ui.row(a).apply {
                background = Ui.round(0xFF1F1F24.toInt(), 28f, a); setPadding(Ui.dp(a, 8), Ui.dp(a, 6), Ui.dp(a, 8), Ui.dp(a, 6))
                for (v in listOf(brush, eraser)) addView(v, LinearLayout.LayoutParams(s42, s42))
                addView(FrameLayout(a).apply { addView(dot, FrameLayout.LayoutParams(Ui.dp(a, 12), Ui.dp(a, 12), Gravity.CENTER)) }, LinearLayout.LayoutParams(Ui.dp(a, 30), s42))
                addView(size, LinearLayout.LayoutParams(0, -2, 1f))
                for (v in listOf(undo, redo, clear)) addView(v, LinearLayout.LayoutParams(s42, s42))
            }, LinearLayout.LayoutParams(-1, -2).apply { setMargins(Ui.dp(a, 12), Ui.dp(a, 10), Ui.dp(a, 12), Ui.dp(a, 28)) })
        })
        dialog.setOnDismissListener { scope.cancel() }
        dialog.show()
        scope.launch {
            val b = withContext(Dispatchers.IO) { runCatching { picture()?.let(::decode) }.getOrNull() }
            if (b == null) { Notice.makeText(a, R.string.airanis_unavailable, android.widget.Toast.LENGTH_SHORT).show(); dialog.dismiss() } else paper.picture = b
        }
    }

    private fun tool(c: Context, icon: Int, label: Int, run: () -> Unit): View = Ui.iconButton(c, icon, c.getString(label), onClick = run).apply {
        background = Ui.pressable(c, Ui.oval(Color.TRANSPARENT))
        ((this as ViewGroup).getChildAt(0) as ImageView).setColorFilter(Color.WHITE)
    }

    /** The picture the right way up, at most [PICTURE] on its larger side. */
    fun decode(bytes: ByteArray): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        val side = max(o.outWidth, o.outHeight)
        if (side <= 0) return null
        var step = 1
        while (side / (step * 2) >= PICTURE) step *= 2
        val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = step }) ?: return null
        val turn = runCatching { ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)
        val degrees = when (turn) { ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f; ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> 0f }
        val f = min(1f, PICTURE.toFloat() / max(b.width, b.height))
        if (degrees == 0f && f == 1f) return b
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postScale(f, f); postRotate(degrees) }, true)
    }

    internal fun export(source: Bitmap, strokes: List<Stroke>): Highlighted {
        fun sized(most: Int): Bitmap {
            val f = min(1f, most.toFloat() / max(source.width, source.height))
            return Bitmap.createBitmap(max(1, (source.width * f).roundToInt()), max(1, (source.height * f).roundToInt()), Bitmap.Config.ARGB_8888)
        }
        fun units(b: Bitmap) = max(b.width, b.height) / UNITS
        val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
        val mask = sized(MASK).also { m ->
            val c = Canvas(m); c.drawColor(Color.BLACK)
            c.saveLayer(null, null); c.scale(units(m), units(m)); strokes.forEach { it.draw(c, Color.WHITE) }; c.restore()
        }
        val view = sized(VIEW).also { v ->
            val c = Canvas(v); c.drawColor(Color.WHITE)
            c.drawBitmap(source, null, android.graphics.Rect(0, 0, v.width, v.height), smooth)
            c.saveLayer(null, Paint().apply { alpha = 128 }); c.scale(units(v), units(v)); strokes.forEach { it.draw(c, INK) }; c.restore()
        }
        val whole = if (!source.hasAlpha()) source else Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(source, 0f, 0f, null) } }
        fun data(b: Bitmap, kind: Bitmap.CompressFormat) = ByteArrayOutputStream().use { b.compress(kind, 95, it); Base64.encodeToString(it.toByteArray(), Base64.NO_WRAP) }
        return Highlighted(data(whole, Bitmap.CompressFormat.JPEG), Zone(data(mask, Bitmap.CompressFormat.PNG), data(view, Bitmap.CompressFormat.JPEG)), view)
    }

    internal const val INK = 0xFFA855F7.toInt()
}

/** A stroke, in the picture's own units ([ZoneEditor.UNITS]); [radius]: half its width. */
internal class Stroke(val erase: Boolean, val radius: Float, x: Float, y: Float) {
    private val points = mutableListOf(x to y)
    private val path = Path().apply { moveTo(x, y); lineTo(x + 0.01f, y) }
    private var closed = false

    fun to(x: Float, y: Float) { points += x to y; path.lineTo(x, y) }

    /** The finger is up: a stroke that comes back to where it began, around something, takes its inside too. */
    fun end() {
        if (erase || points.size < 8) return
        val w = points.maxOf { it.first } - points.minOf { it.first }
        val h = points.maxOf { it.second } - points.minOf { it.second }
        val long = points.zipWithNext { a, b -> hypot(a.first - b.first, a.second - b.second) }.sum()
        val gap = hypot(points.first().first - points.last().first, points.first().second - points.last().second)
        val across = hypot(w, h)
        if (min(w, h) > 3 * radius && long > 1.8f * across && gap < max(2 * radius, across / 4)) { closed = true; path.close() }
    }

    fun draw(c: Canvas, color: Int) = c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = if (closed) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE
        strokeWidth = 2 * radius; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        if (erase) xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    })
}

/** The picture and the strokes over it: one finger draws, two zoom and move. */
internal class ZoneView(c: Context) : View(c) {
    var picture: Bitmap? = null
        set(v) { field = v; zoom = 1f; dx = 0f; dy = 0f; invalidate() }
    val strokes = mutableListOf<Stroke>()
    val undone = mutableListOf<Stroke>()
    var erase = false
    var radius = 32f
    var changed: () -> Unit = {}
    private var now: Stroke? = null
    private var zooming = false
    private var zoom = 1f
    private var dx = 0f
    private var dy = 0f
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    private val veil = Paint().apply { alpha = 140 }

    init { contentDescription = c.getString(R.string.airanis_zone_title) }

    fun undo() { strokes.removeLastOrNull()?.let { undone += it }; told() }
    fun redo() { undone.removeLastOrNull()?.let { strokes += it }; told() }
    fun clear() { strokes.clear(); undone.clear(); told() }
    private fun told() { invalidate(); changed() }

    /** Pixels of the screen for one pixel of the picture. */
    private fun scale(b: Bitmap) = min(width / b.width.toFloat(), height / b.height.toFloat()) * zoom
    private fun left(b: Bitmap) = (width - b.width * scale(b)) / 2 + dx
    private fun top(b: Bitmap) = (height - b.height * scale(b)) / 2 + dy
    private fun units(b: Bitmap) = scale(b) * max(b.width, b.height) / ZoneEditor.UNITS

    override fun onDraw(c: Canvas) {
        val b = picture ?: return
        if (width == 0 || height == 0) return
        c.save()
        c.translate(left(b), top(b))
        c.save(); c.scale(scale(b), scale(b)); c.drawBitmap(b, 0f, 0f, smooth); c.restore()
        c.clipRect(0f, 0f, b.width * scale(b), b.height * scale(b))
        c.saveLayer(null, veil)
        c.scale(units(b), units(b))
        strokes.forEach { it.draw(c, ZoneEditor.INK) }; now?.draw(c, ZoneEditor.INK)
        c.restore()
        c.restore()
    }

    private var lastX = 0f
    private var lastY = 0f
    private val scaler = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { lastX = d.focusX; lastY = d.focusY; return true }
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val next = (zoom * d.scaleFactor).coerceIn(1f, 6f); val f = next / zoom
            val px = d.focusX - width / 2f; val py = d.focusY - height / 2f
            dx = px - (px - (dx + d.focusX - lastX)) * f; dy = py - (py - (dy + d.focusY - lastY)) * f; zoom = next
            lastX = d.focusX; lastY = d.focusY
            settle()
            return true
        }
    })

    private fun settle() {
        val b = picture ?: return
        val edge = Ui.dp(context, 40)
        val mx = max(0f, (b.width * scale(b) - width) / 2 + edge); val my = max(0f, (b.height * scale(b) - height) / 2 + edge)
        dx = if (zoom == 1f) 0f else dx.coerceIn(-mx, mx); dy = if (zoom == 1f) 0f else dy.coerceIn(-my, my)
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val b = picture ?: return true
        scaler.onTouchEvent(e)
        fun x(v: Float) = (v - left(b)) / units(b)
        fun y(v: Float) = (v - top(b)) / units(b)
        when (e.actionMasked) {
            // The brush keeps its size on the screen: finer once zoomed.
            MotionEvent.ACTION_DOWN -> { zooming = false; now = Stroke(erase, radius / zoom, x(e.x), y(e.y)); invalidate() }
            MotionEvent.ACTION_POINTER_DOWN -> { zooming = true; now = null; invalidate() }          // a second finger: a zoom, not a stroke
            MotionEvent.ACTION_MOVE -> if (!zooming) now?.let { s ->
                for (i in 0 until e.historySize) s.to(x(e.getHistoricalX(i)), y(e.getHistoricalY(i)))
                s.to(x(e.x), y(e.y)); invalidate()
            }
            MotionEvent.ACTION_UP -> { now?.let { it.end(); strokes += it; undone.clear() }; now = null; told() }
            MotionEvent.ACTION_CANCEL -> { now = null; invalidate() }
        }
        return true
    }
}
