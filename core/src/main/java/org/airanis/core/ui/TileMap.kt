package org.airanis.core.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.LruCache
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import okhttp3.OkHttpClient
import okhttp3.Request
import org.airanis.core.Airanis
import org.airanis.core.Gateway
import org.airanis.core.R
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.tan

/**
 * A map to move and zoom (the "map" widget with "tiles": a URL template with {z} {x} {y}, a path of the gateway or
 * https): tiles in Web Mercator, the points as dots with their names where they fit, touched to show their detail
 * (or open their page), the line between them when asked. A button shows it full screen.
 */
object TileMap {
    class Point(val lat: Double, val lon: Double, val label: String, val detail: String, val open: JSONObject?)

    fun view(c: Context, d: JSONObject, onOpen: (JSONObject) -> Unit, heightDp: Int = 300): View {
        val pts = points(d)
        val map = MapView(c, pts, d.optString("tiles"), d.optBoolean("line"), d.optString("attribution"), onOpen)
        return FrameLayout(c).apply {
            background = Ui.round(Ui.surface2(c), 12f, c); clipToOutline = true
            addView(map, FrameLayout.LayoutParams(-1, Ui.dp(c, heightDp)))
            addView(ImageView(c).apply {
                setImageResource(R.drawable.airanis_ic_fullscreen); setColorFilter(Ui.fg(c))
                background = Ui.round(Ui.surface(c), 18f, c, Ui.line(c))
                val p = Ui.dp(c, 7); setPadding(p, p, p, p)
                contentDescription = c.getString(R.string.airanis_full_screen)
                setOnClickListener { fullScreen(c, d, onOpen, map) }
            }, FrameLayout.LayoutParams(Ui.dp(c, 36), Ui.dp(c, 36), android.view.Gravity.TOP or android.view.Gravity.END).apply {
                topMargin = Ui.dp(c, 8); marginEnd = Ui.dp(c, 8)
            })
        }
    }

    private fun fullScreen(c: Context, d: JSONObject, onOpen: (JSONObject) -> Unit, from: MapView) {
        val dialog = Dialog(c, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val map = MapView(c, points(d), d.optString("tiles"), d.optBoolean("line"), d.optString("attribution")) { spec ->
            dialog.dismiss(); onOpen(spec)
        }.apply { copyView(from) }
        dialog.setContentView(FrameLayout(c).apply {
            setBackgroundColor(Ui.bg(c))
            addView(map, FrameLayout.LayoutParams(-1, -1))
            addView(ImageView(c).apply {
                setImageResource(R.drawable.airanis_ic_back); setColorFilter(Ui.fg(c))
                background = Ui.round(Ui.surface(c), 22f, c, Ui.line(c))
                val p = Ui.dp(c, 10); setPadding(p, p, p, p)
                setOnClickListener { dialog.dismiss() }
            }, FrameLayout.LayoutParams(Ui.dp(c, 44), Ui.dp(c, 44)).apply { topMargin = Ui.dp(c, 16); marginStart = Ui.dp(c, 16) })
        })
        dialog.show()
    }

    private fun points(d: JSONObject): List<Point> {
        val a = d.optJSONArray("points") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.has("lat") && it.has("lon") }.map {
            Point(it.optDouble("lat"), it.optDouble("lon"), it.optString("label"), it.optString("detail"), it.optJSONObject("open"))
        }.filter { !it.lat.isNaN() && !it.lon.isNaN() }
    }

    // Web Mercator, as a fraction of the world (0..1).
    private fun wx(lon: Double) = (lon + 180.0) / 360.0
    private fun wy(lat: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        return (1 - ln(tan(r) + 1 / kotlin.math.cos(r)) / PI) / 2
    }

    /** Tiles kept in memory, fetched a few at a time (gateway paths with the person's sign-in). */
    private object Tiles {
        val cache = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
        private val pending = HashSet<String>()
        private val failed = HashSet<String>()
        private val pool = Executors.newFixedThreadPool(4)
        private val plain by lazy { OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build() }

        fun get(url: String, done: () -> Unit): Bitmap? {
            cache.get(url)?.let { return it }
            synchronized(this) {
                if (url in pending || url in failed) return null
                pending.add(url)
            }
            pool.execute {
                val bmp = runCatching {
                    val ours = url.startsWith("/") || url.startsWith(Airanis.config.gatewayUrl + "/")
                    val full = if (url.startsWith("/")) Gateway.url(url) else url
                    if (!ours && !full.startsWith("https://")) null
                    else (if (ours) Gateway.http else plain).newCall(Request.Builder().url(full).header("User-Agent", "Airanis").build())
                        .execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
                            ?.let { BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }) }
                }.getOrNull()
                synchronized(this) { pending.remove(url); if (bmp == null) failed.add(url) }
                if (bmp != null) { cache.put(url, bmp); android.os.Handler(android.os.Looper.getMainLooper()).post(done) }
            }
            return null
        }
    }

    class MapView(c: Context, private val pts: List<Point>, private val template: String, private val line: Boolean,
                  private val attribution: String, private val onOpen: (JSONObject) -> Unit) : View(c) {
        private val tileSize = Ui.dpf(c, 256f) / 1.6f        // tiles a little smaller than their pixels: readable labels
        private var zoom = 2.0                               // fractional zoom level
        private var cx = 0.5; private var cy = 0.5           // centre, as a fraction of the world
        private var fitted = false
        private var selected: Point? = null

        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.accent(c) }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = Ui.dpf(c, 2f) }
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.accent(c); style = Paint.Style.STROKE; strokeWidth = Ui.dpf(c, 3f) }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1A1A1A.toInt(); textSize = Ui.dpf(c, 12f); typeface = android.graphics.Typeface.DEFAULT_BOLD }
        private val halo = Paint(label).apply { color = 0xEEFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = Ui.dpf(c, 3f) }
        private val bubble = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2FFFFFF.toInt() }
        private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF444444.toInt(); textSize = Ui.dpf(c, 12f) }
        private val credit = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF333333.toInt(); textSize = Ui.dpf(c, 10f) }
        private val creditBg = Paint().apply { color = 0xB3FFFFFF.toInt() }
        private val blank = Paint().apply { color = 0xFFE8E4DC.toInt() }

        fun copyView(o: MapView) { zoom = o.zoom; cx = o.cx; cy = o.cy; fitted = o.fitted; selected = o.selected }

        private fun scale() = tileSize * 2.0.pow(zoom)       // the world's width on screen
        private fun sx(x: Double) = ((x - cx) * scale() + width / 2.0).toFloat()
        private fun sy(y: Double) = ((y - cy) * scale() + height / 2.0).toFloat()

        private fun fit() {
            if (pts.isEmpty() || width == 0) return
            val xs = pts.map { wx(it.lon) }; val ys = pts.map { wy(it.lat) }
            cx = (xs.min() + xs.max()) / 2; cy = (ys.min() + ys.max()) / 2
            val span = max((xs.max() - xs.min()) / (width * 0.8), (ys.max() - ys.min()) / (height * 0.75))
            zoom = if (span <= 0) 12.0 else (ln(1 / (span * tileSize)) / ln(2.0)).coerceIn(1.0, 14.0)
            fitted = true
        }

        private val scaler = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(g: ScaleGestureDetector): Boolean {
                zoomAround(g.focusX, g.focusY, ln(g.scaleFactor.toDouble()) / ln(2.0)); return true
            }
        })
        private val gestures = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                cx = (cx + dx / scale()).coerceIn(0.0, 1.0); cy = (cy + dy / scale()).coerceIn(0.0, 1.0); invalidate(); return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean { zoomAround(e.x, e.y, 1.0); return true }
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                val sel = selected
                if (sel != null && bubbleRect?.contains(e.x, e.y) == true) { sel.open?.let(onOpen); return true }
                val r = Ui.dpf(context, 22f)
                selected = pts.minByOrNull { p -> hypot(sx(wx(p.lon)) - e.x, sy(wy(p.lat)) - e.y) }
                    ?.takeIf { p -> hypot(sx(wx(p.lon)) - e.x, sy(wy(p.lat)) - e.y) < r }
                invalidate(); return true
            }
        })

        private fun hypot(a: Float, b: Float) = kotlin.math.hypot(a.toDouble(), b.toDouble()).toFloat()

        private fun zoomAround(fx: Float, fy: Float, by: Double) {
            val before = scale()
            val wxAt = cx + (fx - width / 2.0) / before; val wyAt = cy + (fy - height / 2.0) / before
            zoom = (zoom + by).coerceIn(1.0, 19.0)
            val after = scale()
            cx = (wxAt - (fx - width / 2.0) / after).coerceIn(0.0, 1.0); cy = (wyAt - (fy - height / 2.0) / after).coerceIn(0.0, 1.0)
            invalidate()
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
            scaler.onTouchEvent(e)
            if (!scaler.isInProgress) gestures.onTouchEvent(e)
            return true
        }

        private var bubbleRect: RectF? = null

        override fun onDraw(canvas: Canvas) {
            if (!fitted) fit()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), blank)
            if (template.isNotBlank()) drawTiles(canvas)
            if (line && pts.size > 1) {
                val path = Path().apply { pts.forEachIndexed { i, p -> if (i == 0) moveTo(sx(wx(p.lon)), sy(wy(p.lat))) else lineTo(sx(wx(p.lon)), sy(wy(p.lat))) } }
                canvas.drawPath(path, pen)
            }
            val r = Ui.dpf(context, if (line) 4f else 6f)
            val taken = ArrayList<RectF>()
            pts.forEach { p ->
                val x = sx(wx(p.lon)); val y = sy(wy(p.lat))
                if (x < -r || y < -r || x > width + r || y > height + r) return@forEach
                canvas.drawCircle(x, y, r, dot); canvas.drawCircle(x, y, r, ring)
            }
            // Names where they fit, in the order given (the most important first).
            if (!line) pts.forEach { p ->
                if (p.label.isBlank() || p === selected) return@forEach
                val x = sx(wx(p.lon)) + r + Ui.dpf(context, 3f); val y = sy(wy(p.lat)) + label.textSize / 3
                val box = RectF(x, y - label.textSize, x + label.measureText(p.label), y + Ui.dpf(context, 2f))
                if (box.right < 0 || box.left > width || box.bottom < 0 || box.top > height) return@forEach
                if (taken.any { RectF.intersects(it, box) }) return@forEach
                taken.add(box)
                canvas.drawText(p.label, x, y, halo); canvas.drawText(p.label, x, y, label)
            }
            bubbleRect = selected?.let { drawBubble(canvas, it) }
            if (attribution.isNotBlank()) {
                val w = credit.measureText(attribution) + Ui.dpf(context, 8f)
                canvas.drawRect(width - w, height - credit.textSize - Ui.dpf(context, 6f), width.toFloat(), height.toFloat(), creditBg)
                canvas.drawText(attribution, width - w + Ui.dpf(context, 4f), height - Ui.dpf(context, 4f), credit)
            }
        }

        private fun drawBubble(canvas: Canvas, p: Point): RectF {
            val pad = Ui.dpf(context, 8f)
            val title = p.label.ifBlank { "%.5f, %.5f".format(p.lat, p.lon) }
            val w = max(label.measureText(title), small.measureText(p.detail)) + 2 * pad
            val h = label.textSize + (if (p.detail.isNotBlank()) small.textSize + Ui.dpf(context, 4f) else 0f) + 2 * pad
            val x = sx(wx(p.lon)); val y = sy(wy(p.lat))
            val left = (x - w / 2).coerceIn(Ui.dpf(context, 4f), max(Ui.dpf(context, 4f), width - w - Ui.dpf(context, 4f)))
            val top = if (y - h - Ui.dpf(context, 12f) > 0) y - h - Ui.dpf(context, 12f) else y + Ui.dpf(context, 12f)
            val box = RectF(left, top, left + w, top + h)
            canvas.drawRoundRect(box, pad, pad, bubble)
            canvas.drawText(title, left + pad, top + pad + label.textSize * 0.85f, label)
            if (p.detail.isNotBlank()) canvas.drawText(p.detail, left + pad, top + pad + label.textSize + Ui.dpf(context, 4f) + small.textSize * 0.85f, small)
            return box
        }

        private fun drawTiles(canvas: Canvas) {
            val z = floor(zoom).toInt().coerceIn(0, 19)
            val n = 1 shl z
            val size = scale() / n                                  // a tile's size on screen
            val x0 = floor((cx - width / 2.0 / scale()) * n).toInt(); val x1 = floor((cx + width / 2.0 / scale()) * n).toInt()
            val y0 = max(0, floor((cy - height / 2.0 / scale()) * n).toInt()); val y1 = min(n - 1, floor((cy + height / 2.0 / scale()) * n).toInt())
            val dst = RectF()
            for (ty in y0..y1) for (tx in x0..x1) {
                val wrapped = ((tx % n) + n) % n
                dst.set(sx(tx.toDouble() / n), sy(ty.toDouble() / n), sx(tx.toDouble() / n) + size.toFloat(), sy(ty.toDouble() / n) + size.toFloat())
                val bmp = Tiles.get(url(z, wrapped, ty)) { invalidate() }
                if (bmp != null) { canvas.drawBitmap(bmp, null, dst, null); continue }
                // Meanwhile, the part of a coarser tile already loaded.
                for (up in 1..4) {
                    val pz = z - up; if (pz < 0) break
                    val parent = Tiles.cache.get(url(pz, wrapped shr up, ty shr up)) ?: continue
                    val part = 256 shr up
                    val src = android.graphics.Rect((wrapped and ((1 shl up) - 1)) * part, (ty and ((1 shl up) - 1)) * part, 0, 0)
                    src.right = src.left + part; src.bottom = src.top + part
                    canvas.drawBitmap(parent, src, dst, null); break
                }
            }
        }

        private fun url(z: Int, x: Int, y: Int) = template.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")
    }
}
