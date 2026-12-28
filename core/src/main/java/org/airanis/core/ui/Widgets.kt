package org.airanis.core.ui

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.net.Uri
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TableRow
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import io.noties.markwon.Markwon
import org.airanis.core.R
import org.airanis.core.Widget
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Draws the widgets tools give (harness widgets.py): under an answer in the chat, or in a mini-app's screen. Each type
 * is drawn natively; a type this app does not know is shown as text, so a newer server never breaks it.
 * [onPrompt]: what to do when a list item carrying a "prompt" is touched (the chat puts it in the composer).
 * [onMenu]: what to do with an entry of a list or gallery item's "menu" ([{"label", "tool": "group.tool", "args",
 * "confirm"}], shown on a long press); without it (the chat), the menus are not offered.
 */
object Widgets {
    fun view(c: Context, w: Widget, onPrompt: (String) -> Unit = {}, onOpen: ((JSONObject) -> Unit)? = null,
             onMenu: ((JSONObject) -> Unit)? = null): View = Ui.column(c).apply {
        // An item that opens a page (a book, a dive, a chapter…): the mini-app's own page, else a page of its own.
        val open: (JSONObject) -> Unit = onOpen ?: { spec -> PanelMiniAppActivity.page(c, "", spec, null) }
        background = Ui.round(Ui.surface(c), 14f, c, Ui.line(c))
        setPadding(Ui.dp(c, 14), Ui.dp(c, 10), Ui.dp(c, 14), Ui.dp(c, 12))
        if (w.title.isNotBlank()) addView(Ui.text(c, w.title, Ui.T.LABEL).apply { setPadding(0, 0, 0, Ui.dp(c, 8)) }, Ui.lp())
        val body = runCatching {
            when (w.type) {
                "table" -> table(c, w.data)
                "chart" -> chart(c, w.data)
                "stats" -> stats(c, w.data)
                "list" -> list(c, w.data, onPrompt, open, onMenu)
                "map" -> if (w.data.optString("tiles").isNotBlank()) TileMap.view(c, w.data, open) else map(c, w.data)
                "tablature" -> tablature(c, w.data)
                "metronome" -> Metronome.view(c, w.data)
                "markdown" -> markdown(c, w.data, w.title)
                "gallery" -> pagedGallery(c, w.data, onPrompt, open, onMenu)
                "mosaic" -> mosaic(c, w.data, onPrompt)
                "file" -> FileItems.view(c, w.data)
                "artifact" -> ArtifactActivity.card(c, w.data)
                "dictation" -> Dictation.view(c, w.data)
                "tuner" -> Tuner.view(c, w.data)
                "recorder" -> Recorder.view(c, w.data)
                else -> raw(c, w.data)
            }
        }.getOrElse { raw(c, w.data) }
        addView(body, Ui.lp())
    }

    private val palette = intArrayOf(0xFF3B6FD8.toInt(), 0xFFD8743B.toInt(), 0xFF2E9E6B.toInt(), 0xFF9A55C9.toInt(), 0xFFC9455A.toInt(),
        0xFF2AA8B8.toInt(), 0xFFB8A22A.toInt(), 0xFF8A8A8A.toInt())

    private fun strings(a: JSONArray?): List<String> = a?.let { (0 until it.length()).map { i -> it.opt(i)?.let(::cell).orEmpty() } }.orEmpty()

    private fun cell(v: Any?): String = when (v) {
        null, JSONObject.NULL -> ""
        is Double -> if (v % 1.0 == 0.0 && kotlin.math.abs(v) < 1e15) v.toLong().toString() else "%.2f".format(v).trimEnd('0').trimEnd('.', ',')
        else -> v.toString()
    }

    private fun scroll(c: Context, child: View) = HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(child) }

    private fun table(c: Context, d: JSONObject): View {
        val t = TableLayout(c)
        val pad = Ui.dp(c, 6)
        fun row(cells: List<String>, head: Boolean) = TableRow(c).apply {
            cells.forEach { s ->
                addView(Ui.text(c, s, if (head) Ui.T.LABEL else Ui.T.SMALL, if (head) Ui.muted(c) else Ui.fg(c)).apply {
                    setPadding(0, pad / 2, pad * 3, pad / 2)
                })
            }
        }
        val columns = strings(d.optJSONArray("columns"))
        if (columns.isNotEmpty()) t.addView(row(columns, true))
        val rows = d.optJSONArray("rows") ?: JSONArray()
        for (i in 0 until min(rows.length(), 300)) t.addView(row(strings(rows.optJSONArray(i)), false))
        return scroll(c, t)
    }

    private fun stats(c: Context, d: JSONObject): View = FlowLayout(c).apply {
        val items = d.optJSONArray("items") ?: JSONArray()
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            addView(Ui.column(c).apply {
                background = Ui.round(Ui.bg(c), 12f, c)
                setPadding(Ui.dp(c, 12), Ui.dp(c, 8), Ui.dp(c, 12), Ui.dp(c, 8))
                val unit = it.optString("unit")
                addView(Ui.text(c, cell(it.opt("value")) + if (unit.isNotBlank()) " $unit" else "", Ui.T.HEADLINE))
                addView(Ui.text(c, it.optString("label"), Ui.T.CAPTION, Ui.muted(c)))
                it.optString("hint").takeIf { h -> h.isNotBlank() }?.let { h -> addView(Ui.text(c, h, Ui.T.CAPTION, Ui.muted(c))) }
            })
        }
    }

    /** An item's "menu" on a long press: its entries in a list, the one chosen given to [onMenu]. */
    private fun itemMenu(c: Context, v: View, item: JSONObject, onMenu: ((JSONObject) -> Unit)?) {
        val menu = item.optJSONArray("menu") ?: return
        val entries = (0 until menu.length()).mapNotNull { menu.optJSONObject(it) }.filter { it.optString("label").isNotBlank() }
        if (onMenu == null || entries.isEmpty()) return
        v.setOnLongClickListener {
            Popup(c).setTitle(item.optString("title"))
                .setItems(entries.map { it.optString("label") }.toTypedArray()) { _, i -> onMenu(entries[i]) }.show()
            true
        }
    }

    private fun list(c: Context, d: JSONObject, onPrompt: (String) -> Unit, onOpen: (JSONObject) -> Unit,
                     onMenu: ((JSONObject) -> Unit)? = null): View = Ui.column(c).apply {
        val items = d.optJSONArray("items") ?: JSONArray()
        for (i in 0 until min(items.length(), 200)) {
            val it = items.optJSONObject(i) ?: continue
            val url = it.optString("url")
            val prompt = it.optString("prompt")
            val opens = it.optJSONObject("open")
            val action: (() -> Unit)? = when {
                opens != null -> { -> onOpen(opens) }
                prompt.isNotBlank() -> { -> onPrompt(prompt) }
                url.startsWith("http") -> { -> runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
                else -> null
            }
            val row = Ui.listRow(c, it.optString("title"), it.optString("subtitle"), if (action != null) Ui.accent(c) else Ui.fg(c), action)
                .also { row -> itemMenu(c, row, it, onMenu) }
            // "check": something done, a green check at the end of its row; "todo": kept for later, an amber clock (the
            // subtitle says it in words).
            val marks = listOfNotNull((R.drawable.airanis_ic_schedule to Ui.busy(c)).takeIf { _ -> it.optBoolean("todo") },
                (R.drawable.airanis_ic_check to Ui.ok(c)).takeIf { _ -> it.optBoolean("check") })
            if (marks.isEmpty()) addView(row)
            else addView(Ui.row(c).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(row, LinearLayout.LayoutParams(0, -2, 1f))
                marks.forEach { (picture, color) ->
                    addView(android.widget.ImageView(c).apply {
                        setImageResource(picture)
                        setColorFilter(color)
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(Ui.dp(c, 22), Ui.dp(c, 22)).apply { marginEnd = Ui.dp(c, 8) })
                }
            }, Ui.lp())
        }
    }

    /**
     * A gallery whose tool gives pages ("pager": {"tool": "group.tool", "args", "param": "page", "page", "more"}):
     * swiped to the left, the next page; to the right, the previous one. The tool is called again with the page and
     * its first gallery takes this one's place (in the chat as in a mini-app). Without a pager, a plain gallery.
     */
    private fun pagedGallery(c: Context, d: JSONObject, onPrompt: (String) -> Unit, onOpen: (JSONObject) -> Unit,
                             onMenu: ((JSONObject) -> Unit)?): View {
        val pager = d.optJSONObject("pager")
        val scope = (c as? androidx.lifecycle.LifecycleOwner)?.lifecycleScope
        if (pager == null || scope == null || !pager.optString("tool").contains('.')) return gallery(c, d, onPrompt, onOpen, onMenu)
        val page = pager.optInt("page", 0)
        val more = pager.optBoolean("more")
        lateinit var frame: SwipeFrame
        frame = SwipeFrame(c) { step ->
            val next = page + step
            if (next < 0 || (step > 0 && !more) || frame.alpha < 1f) return@SwipeFrame
            frame.alpha = 0.4f
            val (group, tool) = pager.optString("tool").split(".", limit = 2).let { it[0] to it[1] }
            val args = JSONObject((pager.optJSONObject("args") ?: JSONObject()).toString()).put(pager.optString("param", "page"), next)
            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val got = runCatching { org.airanis.core.HarnessApi.toolCall(group, tool, args).second.firstOrNull { it.type == "gallery" } }.getOrNull()
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    frame.alpha = 1f
                    val parent = frame.parent as? android.view.ViewGroup ?: return@withContext
                    if (got == null) return@withContext
                    val i = parent.indexOfChild(frame)
                    parent.removeView(frame)
                    parent.addView(pagedGallery(c, got.data, onPrompt, onOpen, onMenu), i, Ui.lp())
                }
            }
        }
        frame.addView(Ui.column(c).apply {
            addView(gallery(c, d, onPrompt, onOpen, onMenu), Ui.lp())
            if (page > 0 || more) addView(Ui.text(c, c.getString(R.string.airanis_gallery_page, page + 1) +
                (if (more) "  ›" else ""), Ui.T.CAPTION, Ui.muted(c)).apply {
                gravity = android.view.Gravity.CENTER; setPadding(0, Ui.dp(c, 8), 0, 0)
            }, Ui.lp())
        }, android.widget.FrameLayout.LayoutParams(-1, -2))
        return frame
    }

    /** A frame that sees a horizontal swipe across it; its children keep their touches otherwise. */
    private class SwipeFrame(c: Context, val onSwipe: (Int) -> Unit) : android.widget.FrameLayout(c) {
        private var x0 = 0f
        private var y0 = 0f
        private var fired = false
        private val slop = android.view.ViewConfiguration.get(c).scaledTouchSlop * 3

        private fun track(e: android.view.MotionEvent): Boolean {
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; fired = false }
                android.view.MotionEvent.ACTION_MOVE -> {
                    val dx = e.x - x0
                    val dy = e.y - y0
                    if (!fired && kotlin.math.abs(dx) > slop && kotlin.math.abs(dx) > 2 * kotlin.math.abs(dy)) {
                        fired = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        onSwipe(if (dx < 0) 1 else -1)
                        return true
                    }
                }
            }
            return false
        }

        override fun onInterceptTouchEvent(e: android.view.MotionEvent): Boolean = track(e)

        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: android.view.MotionEvent): Boolean { track(e); return true }
    }

    /** Pictures (or videos, with their thumbnail) three to a row, title under each; touched: its page ("open"), the
     *  picture full screen (no url, url = image, or "picture": true with url its large copy), url, else prompt. */
    private fun gallery(c: Context, d: JSONObject, onPrompt: (String) -> Unit, onOpen: (JSONObject) -> Unit,
                        onMenu: ((JSONObject) -> Unit)? = null): View = Ui.column(c).apply {
        val items = d.optJSONArray("items") ?: JSONArray()
        val n = min(items.length(), 60)
        val side = (c.resources.displayMetrics.widthPixels - Ui.dp(c, 80)) / 3
        val picks = Picks.of(c, this)
        var line: LinearLayout? = null
        for (i in 0 until n) {
            val it = items.optJSONObject(i) ?: continue
            if (i % 3 == 0) line = Ui.row(c).apply { gravity = android.view.Gravity.TOP }.also { r ->
                addView(r, Ui.lp().apply { if (i > 0) topMargin = Ui.dp(c, 10) })
            }
            val url = it.optString("url")
            val prompt = it.optString("prompt")
            val cell = Ui.column(c).apply {
                val frame = android.widget.FrameLayout(c)
                addView(frame.apply {
                    background = Ui.round(Ui.surface2(c), 12f, c)
                    clipToOutline = true
                    addView(android.widget.ImageView(c).apply {
                        scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                        it.optString("image").takeIf { u -> u.isNotBlank() }?.let { u -> RemoteImages.load(this, u, side) }
                    }, android.widget.FrameLayout.LayoutParams(-1, -1))
                    if (it.optBoolean("video")) addView(android.widget.ImageView(c).apply {
                        setImageResource(R.drawable.airanis_ic_play); setColorFilter(0xFFFFFFFF.toInt())
                        background = Ui.round(0x66000000, 50f, c); setPadding(Ui.dp(c, 6), Ui.dp(c, 6), Ui.dp(c, 6), Ui.dp(c, 6))
                    }, android.widget.FrameLayout.LayoutParams(Ui.dp(c, 36), Ui.dp(c, 36), android.view.Gravity.CENTER))
                }, LinearLayout.LayoutParams(-1, side))
                it.optString("title").takeIf { t -> t.isNotBlank() }?.let { t ->
                    addView(Ui.text(c, t, Ui.T.CAPTION, Ui.fg(c), 2).apply { setPadding(0, Ui.dp(c, 4), 0, 0) })
                }
                it.optString("subtitle").takeIf { t -> t.isNotBlank() }?.let { t -> addView(Ui.text(c, t, Ui.T.CAPTION, Ui.muted(c), 1)) }
                val opens = it.optJSONObject("open")
                val image = it.optString("image")
                // The picture itself (no other file behind it): shown here, to zoom, the sharp copy if url is one.
                val picture = isPicture(it)
                val detail = it.optJSONObject("detail")
                when {
                    opens != null -> setOnClickListener { onOpen(opens) }
                    detail != null -> setOnClickListener { showDetail(c, image, detail) }
                    picture && prompt.isBlank() -> setOnClickListener { RemoteImages.show(c, url.ifBlank { image }, image) }
                    url.startsWith("/") -> { val name = it.optString("title"); setOnClickListener { openGatewayFile(c, url, name) } }
                    url.startsWith("http") -> setOnClickListener { runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
                    prompt.isNotBlank() -> setOnClickListener { onPrompt(prompt) }
                }
                // Its own menu, where there is one; else a long press chooses it, and others.
                if (onMenu != null && it.has("menu")) itemMenu(c, this, it, onMenu)
                else if (picture && opens == null && detail == null && prompt.isBlank())
                    picks?.add(this, frame, url.ifBlank { image }, it.optString("title")) { RemoteImages.show(c, url.ifBlank { image }, image) }
            }
            line?.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i % 3 > 0) marginStart = Ui.dp(c, 8) })
        }
        if (n % 3 != 0) repeat(3 - n % 3) { line?.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = Ui.dp(c, 8) }) }
    }

    /** Pictures of a video at their times (a contact sheet): a grid (2 to 6 a row, 3 by default, 4 past 24), the time
     *  on each. Touched: "url" (the video at that moment), else "prompt", else the picture full screen. */
    private fun mosaic(c: Context, d: JSONObject, onPrompt: (String) -> Unit): View = Ui.column(c).apply {
        val frames = d.optJSONArray("frames") ?: JSONArray()
        val n = min(frames.length(), 120)
        val cols = d.optInt("columns", if (n > 24) 4 else 3).coerceIn(2, 6)
        val gap = Ui.dp(c, 4)
        val side = (c.resources.displayMetrics.widthPixels - Ui.dp(c, 60)) / cols
        var line: LinearLayout? = null
        for (i in 0 until n) {
            val f = frames.optJSONObject(i) ?: continue
            if (i % cols == 0) line = Ui.row(c).also { r -> addView(r, Ui.lp().apply { if (i > 0) topMargin = gap }) }
            val image = f.optString("image")
            val url = f.optString("url")
            val prompt = f.optString("prompt")
            val label = f.optString("label").ifBlank { if (f.has("t")) clock(f.optDouble("t")) else "" }
            val cell = android.widget.FrameLayout(c).apply {
                background = Ui.round(Ui.surface2(c), 6f, c)
                clipToOutline = true
                addView(android.widget.ImageView(c).apply {
                    scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    if (image.isNotBlank()) RemoteImages.load(this, image, side)
                }, android.widget.FrameLayout.LayoutParams(-1, -1))
                if (label.isNotBlank()) addView(Ui.text(c, label, Ui.T.CAPTION, 0xFFFFFFFF.toInt(), 1).apply {
                    background = Ui.round(0x99000000.toInt(), 4f, c)
                    setPadding(Ui.dp(c, 4), 0, Ui.dp(c, 4), 0)
                }, android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM or android.view.Gravity.START).apply {
                    setMargins(Ui.dp(c, 3), 0, 0, Ui.dp(c, 3))
                })
                when {
                    url.startsWith("http") -> setOnClickListener { runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
                    url.startsWith("/") -> setOnClickListener { openGatewayFile(c, url, label) }
                    prompt.isNotBlank() -> setOnClickListener { onPrompt(prompt) }
                    image.isNotBlank() -> setOnClickListener { RemoteImages.show(c, image) }
                }
            }
            line?.addView(cell, LinearLayout.LayoutParams(0, side * 9 / 16, 1f).apply { if (i % cols > 0) marginStart = gap })
        }
        if (n % cols != 0) repeat(cols - n % cols) { line?.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = gap }) }
    }

    private fun isPicture(it: JSONObject): Boolean {
        val image = it.optString("image"); val url = it.optString("url")
        return image.isNotBlank() && !it.optBoolean("video") && (url.isBlank() || url == image || it.optBoolean("picture"))
    }

    /** The files a touch on this widget shows in the app, in their order (MediaViewer): the same choices as when drawn. */
    fun pages(w: org.airanis.core.Widget): List<MediaPage> {
        fun items(name: String) = (w.data.optJSONArray(name) ?: JSONArray()).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
        fun at(url: String, title: String, small: String = url) = MediaPage(url, title, "image/*", url, small)
        return when (w.type) {
            "gallery" -> items("items").take(60).filter { it.optJSONObject("open") == null && it.optJSONObject("detail") == null && it.optString("prompt").isBlank() && isPicture(it) }
                .map { at(it.optString("url").ifBlank { it.optString("image") }, it.optString("title"), it.optString("image")) }
            "mosaic" -> items("frames").take(120).filter { it.optString("image").isNotBlank() && it.optString("url").isBlank() && it.optString("prompt").isBlank() }
                .map { at(it.optString("image"), it.optString("label")) }
            "markdown" -> listOfNotNull(w.data.optString("image").takeIf { it.isNotBlank() }?.let { at(it, w.title) })
            "file" -> items("items").map { FileItems.page(it) }
            else -> emptyList()
        }
    }

    private fun clock(seconds: Double): String {
        val s = seconds.toInt()
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s % 3600 / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    /** The sheet of a gallery's item ("detail"): its picture big (full screen when touched), its text (markdown:
     *  actors, description…) and a button to its link (a video in its player…). */
    private fun showDetail(c: Context, image: String, d: JSONObject) {
        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(c)
        val link = d.optString("link")
        val body = Ui.column(c).apply {
            setPadding(Ui.dp(c, 20), Ui.dp(c, 16), Ui.dp(c, 20), Ui.dp(c, 24))
            if (image.isNotBlank()) addView(android.widget.ImageView(c).apply {
                adjustViewBounds = true; scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                background = Ui.round(Ui.surface2(c), 14f, c); clipToOutline = true
                RemoteImages.load(this, image, c.resources.displayMetrics.widthPixels)
                setOnClickListener { RemoteImages.show(c, image) }
            }, Ui.lp().apply { bottomMargin = Ui.dp(c, 14) })
            d.optString("text").takeIf { it.isNotBlank() }?.let { t ->
                addView(Ui.text(c, "").apply { setTextIsSelectable(true); Markwon.create(c).setMarkdown(this, t) }, Ui.lp())
            }
            if (link.isNotBlank()) addView(Ui.button(c, d.optString("link_label").ifBlank { c.getString(R.string.airanis_open) }) {
                dialog.dismiss()
                if (link.startsWith("/")) openGatewayFile(c, link, d.optString("link_label"))
                else runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
            }, Ui.lp().apply { topMargin = Ui.dp(c, 16) })
        }
        dialog.setContentView(android.widget.ScrollView(c).apply { addView(body) })
        dialog.show()
    }

    /** Markdown text; with "image" (a URL, or a path of the gateway), the picture above it (a book's cover…), opened
     *  full screen by the device's viewer when touched. "wide": true draws it across the width (a map…). */
    private fun markdown(c: Context, d: JSONObject, title: String = ""): View {
        val body = d.optString("text")
        val text = Ui.text(c, "").apply { setTextIsSelectable(true); Markwon.create(c).setMarkdown(this, body) }
        val image = d.optString("image").takeIf { it.isNotBlank() } ?: return text
        val wide = d.optBoolean("wide")
        return Ui.column(c).apply {
            addView(android.widget.ImageView(c).apply {
                adjustViewBounds = true; scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                background = Ui.round(Ui.surface2(c), 12f, c); clipToOutline = true
                RemoteImages.load(this, image, if (wide) c.resources.displayMetrics.widthPixels else Ui.dp(c, 220))
                if (image.startsWith("/") || image.startsWith("https://") || image.startsWith("data:image/")) setOnClickListener { RemoteImages.show(c, image) }
            }, (if (wide) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(-2, Ui.dp(c, 220)))
                .apply { gravity = android.view.Gravity.CENTER_HORIZONTAL; if (body.isNotBlank()) bottomMargin = Ui.dp(c, 10) })
            if (body.isNotBlank()) addView(text, Ui.lp())
        }
    }

    private fun raw(c: Context, d: JSONObject): View = scroll(c, Ui.text(c, d.toString(2).take(4000), Ui.T.CAPTION).apply {
        typeface = Typeface.MONOSPACE
    })

    /** Guitar (or any fretted instrument) tablature: one line per string, highest on top, as musicians write it. */
    private fun tablature(c: Context, d: JSONObject): View {
        val tuning = strings(d.optJSONArray("tuning")).ifEmpty { listOf("E", "A", "D", "G", "B", "E") }
        val notes = d.optJSONArray("notes") ?: JSONArray()
        val bars = (d.optJSONArray("bars") ?: JSONArray()).let { a -> (0 until a.length()).map { a.optInt(it) }.toSet() }
        val byColumn = sortedMapOf<Int, MutableMap<Int, String>>()
        for (i in 0 until notes.length()) {
            val n = notes.optJSONObject(i) ?: continue
            val s = n.optInt("s", -1)
            if (s !in tuning.indices) continue
            byColumn.getOrPut(n.optInt("t")) { mutableMapOf() }[s] = cell(n.opt("f"))
        }
        // Chord names over their column (chord shapes): {"t", "name"}.
        val chords = (d.optJSONArray("chords") ?: JSONArray()).let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.associate { it.optInt("t") to it.optString("name") }
        }
        val last = maxOf(byColumn.keys.maxOrNull() ?: 0, bars.maxOrNull() ?: 0, chords.keys.maxOrNull() ?: 0)
        val lines = tuning.indices.reversed().map { s -> StringBuilder(tuning[s].padEnd(2)).append('|') }
        val names = StringBuilder()
        for (t in 0..last) {
            if (t in bars && t > 0) lines.forEach { it.append('|') }
            val column = byColumn[t]
            val width = maxOf((column?.values?.maxOfOrNull { it.length } ?: 1) + 1, (chords[t]?.length ?: 0) + 1)
            chords[t]?.let { n -> names.append(" ".repeat(maxOf(0, lines[0].length + 1 - names.length))).append(n) }
            tuning.indices.reversed().forEachIndexed { k, s -> lines[k].append((column?.get(s) ?: "").padEnd(width, '-').let { "-$it".dropLast(1) }) }
        }
        lines.forEach { it.append('|') }
        val head = listOfNotNull(
            d.optDouble("tempo", 0.0).takeIf { it > 0 }?.let { c.getString(R.string.airanis_widget_tempo, it.toInt()) },
            d.optInt("capo", 0).takeIf { it > 0 }?.let { c.getString(R.string.airanis_widget_capo, it) },
        ).joinToString("  ·  ")
        val tab = scroll(c, Ui.text(c, (if (names.isNotEmpty()) "$names\n" else "") + lines.joinToString("\n"), Ui.T.SMALL).apply {
            typeface = Typeface.MONOSPACE
            setLineSpacing(0f, 1.1f)
        })
        val tempo = d.optDouble("tempo", 0.0).toInt()
        if (head.isEmpty() && tempo <= 0) return tab
        return Ui.column(c).apply {
            if (head.isNotEmpty()) addView(Ui.text(c, head, Ui.T.CAPTION, Ui.muted(c)).apply { setPadding(0, 0, 0, Ui.dp(c, 6)) }, Ui.lp())
            addView(tab, Ui.lp())
            // A tempo is known: a metronome under the tab, folded until asked for.
            if (tempo > 0) {
                val holder = Ui.column(c)
                addView(Ui.chip(c, c.getString(R.string.airanis_metronome_open), false) {
                    if (holder.childCount == 0) holder.addView(Metronome.view(c, JSONObject().put("bpm", tempo)
                        .put("beats", d.optInt("beats", 4))), Ui.lp()) else holder.removeAllViews()
                }, Ui.lp(w = android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(c, 8) })
                addView(holder, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
            }
        }
    }

    /** A line or bar chart. Touching a name of the legend shows only that series (several may be chosen), pinching
     *  narrows or widens the time window, a finger then moves it, a double tap shows everything again; "Show all"
     *  undoes both. The vertical scale follows what is shown. With "views" ([{"label", and any of "kind", "labels",
     *  "series", "unit"}]), chips above it switch between several views of the same data (by poll, by month…);
     *  "view" names the one shown first (default: the first). */
    private fun chart(c: Context, d: JSONObject): View {
        val views = d.optJSONArray("views")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
            .filter { it.optString("label").isNotBlank() }
        if (views.isEmpty()) return chartBody(c, d)
        val box = Ui.column(c)
        val holder = Ui.column(c)
        val chips = mutableListOf<android.widget.TextView>()
        fun show(k: Int) {
            val spec = JSONObject(d.toString()).apply { remove("views") }
            views[k].keys().forEach { key -> if (key != "label") spec.put(key, views[k].get(key)) }
            holder.removeAllViews()
            holder.addView(chartBody(c, spec), Ui.lp())
            chips.forEachIndexed { i, chip ->
                val on = i == k
                chip.setTextColor(if (on) Ui.fg(c) else Ui.muted(c))
                chip.background = Ui.pressable(c, Ui.round(if (on) Ui.surface2(c) else Ui.surface(c), 50f, c, if (on) Ui.accent(c) else Ui.line(c)))
            }
        }
        box.addView(FlowLayout(c).apply {
            views.forEachIndexed { i, v ->
                addView(Ui.chip(c, v.optString("label"), false) { show(i) }.also { chips += it })
            }
            setPadding(0, 0, 0, Ui.dp(c, 8))
        })
        box.addView(holder, Ui.lp())
        show(views.indexOfFirst { it.optString("label") == d.optString("view") }.coerceAtLeast(0))
        return box
    }

    private fun chartBody(c: Context, d: JSONObject): View {
        val labels = strings(d.optJSONArray("labels"))
        val raw = (d.optJSONArray("series") ?: JSONArray()).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
        val series = raw.map { s ->
            s.optString("name") to (s.optJSONArray("values") ?: JSONArray()).let { v -> (0 until v.length()).map { v.optDouble(it, Double.NaN) } }
        }
        val colors = raw.mapIndexed { i, s ->
            runCatching { android.graphics.Color.parseColor(s.optString("color")) }.getOrDefault(palette[i % palette.size])
        }
        val bar = d.optString("kind") == "bar"
        val unit = d.optString("unit")
        val box = Ui.column(c)
        val view = ChartView(c, labels, series, bar, unit, colors).apply { invert = d.optBoolean("invert") }
        box.addView(view, Ui.lp(-1, Ui.dp(c, if (series.size > 4) 220 else 180)))
        val names = mutableListOf<android.widget.TextView>()
        val reset = Ui.chip(c, c.getString(R.string.airanis_chart_show_all), false) { view.reset() }.apply { visibility = View.GONE }
        fun update() {
            names.forEachIndexed { i, t ->
                val last = view.lastShown(i)
                t.text = "■ ${series[i].first}" + (last?.let { "  " + cell(it) + unit } ?: "")
                t.alpha = if (view.shown(i)) 1f else 0.35f
            }
            reset.visibility = if (view.changed) View.VISIBLE else View.GONE
        }
        view.onChange = ::update
        if (series.size > 1 || series.firstOrNull()?.first?.isNotBlank() == true) box.addView(FlowLayout(c).apply {
            series.forEachIndexed { i, _ ->
                addView(Ui.text(c, "", Ui.T.CAPTION, colors[i]).apply {
                    setPadding(0, Ui.dp(c, 4), Ui.dp(c, 12), Ui.dp(c, 4))
                    if (series.size > 1) setOnClickListener { view.toggle(i) }
                }.also { names += it })
            }
            setPadding(0, Ui.dp(c, 6), 0, 0)
        })
        box.addView(reset, Ui.lp(-2, -2).apply { topMargin = Ui.dp(c, 6) })
        update()
        return box
    }

    private class ChartView(c: Context, val labels: List<String>, val series: List<Pair<String, List<Double>>>, val bar: Boolean,
                            val unit: String, val colors: List<Int>) : View(c) {
        var invert = false                       // largest values at the bottom (depth)
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = Ui.dp(c, 11).toFloat(); color = Ui.muted(c) }
        private val grid = Paint().apply { color = Ui.line(c); strokeWidth = 1f }
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = Ui.dp(c, 2).toFloat(); style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        private val n = max(1, series.maxOfOrNull { it.second.size } ?: 1)
        private val minSpan = min(n.toFloat(), 3f)
        private val selected = mutableSetOf<Int>()
        private var from = 0f                // first index shown (fractional while moving)
        private var span = n.toFloat()       // how many indices are shown
        private var left = 0f
        var onChange: () -> Unit = {}

        val changed get() = selected.isNotEmpty() || span < n
        fun shown(k: Int) = selected.isEmpty() || k in selected
        fun toggle(k: Int) { if (!selected.remove(k)) selected += k; if (selected.size == series.size) selected.clear(); changedNow() }
        fun reset() { selected.clear(); from = 0f; span = n.toFloat(); changedNow() }
        /** The last value of series [k] in the window shown. */
        fun lastShown(k: Int): Double? = series[k].second.withIndex().lastOrNull { (i, v) -> !v.isNaN() && i <= to() }?.value
        private fun to() = ceil(from + span - 1).toInt().coerceAtMost(n - 1)
        private fun changedNow() { invalidate(); onChange() }

        private fun step() = (width - left) / span

        private val scaler = android.view.ScaleGestureDetector(c, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(g: android.view.ScaleGestureDetector): Boolean {
                val sx = if (g.currentSpanX > Ui.dp(context, 20)) g.previousSpanX / g.currentSpanX else 1f / g.scaleFactor
                val newSpan = (span * sx).coerceIn(minSpan, n.toFloat())
                val at = from + (g.focusX - left) / step()
                span = newSpan
                from = (at - (g.focusX - left) / step()).coerceIn(0f, n - span)
                changedNow()
                return true
            }
        })
        private val gestures = android.view.GestureDetector(c, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: android.view.MotionEvent) = true
            override fun onScroll(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, dx: Float, dy: Float): Boolean {
                if (span >= n || kotlin.math.abs(dx) < kotlin.math.abs(dy)) return false
                parent?.requestDisallowInterceptTouchEvent(true)
                from = (from + dx / step()).coerceIn(0f, n - span)
                changedNow()
                return true
            }
            override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
                if (span < n) { from = 0f; span = n.toFloat(); changedNow() }
                return true
            }
        })

        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
            if (e.pointerCount > 1) parent?.requestDisallowInterceptTouchEvent(true)
            scaler.onTouchEvent(e)
            if (!scaler.isInProgress) gestures.onTouchEvent(e)
            return true
        }

        override fun onDraw(canvas: Canvas) {
            val first = floor(from).toInt().coerceAtLeast(0)
            val last = to()
            val visible = series.indices.filter(::shown)
            val values = visible.flatMap { k -> series[k].second.subList(min(first, series[k].second.size), min(last + 1, series[k].second.size)) }
                .filter { !it.isNaN() }
            if (values.isEmpty()) return
            // Bars stand on zero; lines use the room between their lowest and highest values shown.
            var lo = if (bar) min(0.0, values.min()) else values.min(); var hi = values.max()
            if (!bar) {
                val pad = max((hi - lo) * 0.12, if (hi == lo) max(1.0, kotlin.math.abs(hi) * 0.1) else 0.0)
                lo = if (values.min() >= 0) max(0.0, lo - pad) else lo - pad
                hi += pad
                var unitStep = Math.pow(10.0, floor(kotlin.math.log10(hi - lo)))      // round bounds: 30–36 %, not 30.6–35.5
                if ((hi - lo) / unitStep < 3) unitStep /= 2
                lo = floor(lo / unitStep) * unitStep; hi = ceil(hi / unitStep) * unitStep
            }
            if (hi == lo) hi = lo + 1
            left = ink.measureText(fmt(hi) + unit) + Ui.dp(context, 6)
            val top = ink.textSize; val bottom = height - ink.textSize * 1.8f
            val h = bottom - top
            val step = step()
            // "invert": the largest values at the bottom (a dive's depth).
            fun y(v: Double) = (if (invert) top + (v - lo) / (hi - lo) * h else bottom - (v - lo) / (hi - lo) * h).toFloat()
            fun x(i: Int) = left + (i - from) * step + step / 2
            canvas.drawLine(left, y(lo), width.toFloat(), y(lo), grid)
            canvas.drawLine(left, y(hi), width.toFloat(), y(hi), grid)
            canvas.drawText(fmt(hi) + unit, 0f, y(hi) + ink.textSize / 3, ink)
            canvas.drawText(fmt(lo) + unit, 0f, y(lo) + ink.textSize / 3, ink)
            canvas.save()
            canvas.clipRect(left, 0f, width.toFloat(), height.toFloat())
            val lo1 = max(0, first - 1); val hi1 = min(n - 1, last + 1)
            visible.forEachIndexed { slot, k ->
                val vs = series[k].second
                val color = colors[k]
                if (bar) {
                    fill.color = color
                    val bw = step * 0.8f / visible.size
                    for (i in lo1..min(hi1, vs.size - 1)) { val v = vs[i]; if (!v.isNaN()) {
                        val bx = x(i) - step * 0.4f + slot * bw
                        canvas.drawRect(bx, min(y(v), y(0.0)), bx + bw * 0.9f, max(y(v), y(0.0)), fill)
                    } }
                } else {
                    pen.color = color; dot.color = color
                    val path = Path(); var started = false
                    for (i in lo1..min(hi1, vs.size - 1)) { val v = vs[i]; if (!v.isNaN()) {
                        if (started) path.lineTo(x(i), y(v)) else { path.moveTo(x(i), y(v)); started = true }
                    } }
                    canvas.drawPath(path, pen)
                    if (span <= 16) for (i in first..min(last, vs.size - 1)) { val v = vs[i]; if (!v.isNaN()) canvas.drawCircle(x(i), y(v), Ui.dp(context, 2).toFloat() + 1, dot) }
                }
            }
            canvas.restore()
            if (labels.isNotEmpty()) {
                val a = ceil(from).toInt().coerceIn(0, labels.size - 1)
                val z = last.coerceIn(0, labels.size - 1)
                listOf(a, (a + z) / 2, z).distinct().forEach { i ->
                    val tx = x(i) - ink.measureText(labels[i]) / 2
                    canvas.drawText(labels[i], tx.coerceIn(left, width - ink.measureText(labels[i])), height - ink.textSize * 0.4f, ink)
                }
            }
        }

        private fun fmt(v: Double) = if (kotlin.math.abs(v) >= 100 || v % 1.0 == 0.0) "%.0f".format(v) else "%.1f".format(v)
    }

    /** Points (and the line between them) drawn to scale, without map tiles; a touch opens them in a map app. */
    private fun map(c: Context, d: JSONObject): View {
        val pts = (d.optJSONArray("points") ?: JSONArray()).let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.has("lat") && it.has("lon") }
        }
        val box = Ui.column(c)
        if (pts.size > 1) box.addView(MapView(c, pts.map { it.optDouble("lat") to it.optDouble("lon") }, d.optBoolean("line")), Ui.lp(-1, Ui.dp(c, 160)))
        pts.take(20).forEach { p ->
            val label = p.optString("label").ifBlank { "%.5f, %.5f".format(p.optDouble("lat"), p.optDouble("lon")) }
            box.addView(Ui.listRow(c, label, "", Ui.accent(c)) {
                val uri = "geo:${p.optDouble("lat")},${p.optDouble("lon")}?q=${p.optDouble("lat")},${p.optDouble("lon")}(${Uri.encode(label)})"
                runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri))) }
            })
        }
        return box
    }

    private class MapView(c: Context, val pts: List<Pair<Double, Double>>, val line: Boolean) : View(c) {
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.accent(c); strokeWidth = Ui.dp(c, 3).toFloat(); style = Paint.Style.STROKE }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.accent(c) }

        override fun onDraw(canvas: Canvas) {
            val k = kotlin.math.cos(Math.toRadians(pts.map { it.first }.average()))
            val xs = pts.map { it.second * k }; val ys = pts.map { it.first }
            val span = max(max(xs.max() - xs.min(), ys.max() - ys.min()), 1e-6)
            val pad = Ui.dp(context, 12).toFloat()
            val scale = min(width - 2 * pad, height - 2 * pad) / span
            val ox = (width - (xs.max() - xs.min()) * scale) / 2; val oy = (height + (ys.max() - ys.min()) * scale) / 2
            fun x(i: Int) = (ox + (xs[i] - xs.min()) * scale).toFloat()
            fun y(i: Int) = (oy - (ys[i] - ys.min()) * scale).toFloat()
            if (line) {
                val path = Path().apply { moveTo(x(0), y(0)); for (i in 1 until pts.size) lineTo(x(i), y(i)) }
                canvas.drawPath(path, pen)
            }
            val r = Ui.dp(context, if (line) 3 else 5).toFloat()
            pts.indices.forEach { canvas.drawCircle(x(it), y(it), r, dot) }
        }
    }

    /** A file of the person's served by the gateway (a document kept in memory…): fetched with the token, then
     *  opened by the phone's viewer for its type. */
    private fun openGatewayFile(c: Context, path: String, title: String) {
        Thread {
            val file = runCatching {
                org.airanis.core.Gateway.http.newCall(org.airanis.core.Gateway.request(path).build()).execute().use { r ->
                    if (!r.isSuccessful) error("HTTP ${r.code}")
                    val mime = r.header("Content-Type").orEmpty().substringBefore(';').trim().ifBlank { "application/octet-stream" }
                    // The name the server gives (Content-Disposition) says the kind best (.gp5 has no common MIME type).
                    val given = Regex("""filename\*?=(?:UTF-8'')?"?([^";]+)""", RegexOption.IGNORE_CASE)
                        .find(r.header("Content-Disposition").orEmpty())?.groupValues?.get(1)?.let { Uri.decode(it) }.orEmpty()
                    val ext = given.substringAfterLast('.', "").lowercase().takeIf { it.matches(Regex("[a-z0-9]{1,5}")) }
                        ?: android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
                    val dir = java.io.File(c.cacheDir, "airanis-files").apply { mkdirs(); listFiles()?.forEach { f -> f.delete() } }
                    val name = title.replace(Regex("""[\\/:*?"<>|]"""), "").trim().take(60).ifBlank { "document" }
                    java.io.File(dir, "$name.$ext").also { f -> f.outputStream().use { o -> r.body!!.byteStream().copyTo(o) } } to mime
                }
            }.getOrNull()
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (file == null) { Notice.makeText(c, R.string.airanis_unavailable, android.widget.Toast.LENGTH_SHORT).show(); return@post }
                val uri = androidx.core.content.FileProvider.getUriForFile(c, "${c.packageName}.airanis.files", file.first)
                fun view(type: String) = c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                runCatching { view(file.second) }.recoverCatching { view("*/*") }   // no app for that exact type: let the person choose
                    .onFailure { Notice.makeText(c, R.string.airanis_device_no_app, android.widget.Toast.LENGTH_SHORT).show() }
            }
        }.start()
    }
}
