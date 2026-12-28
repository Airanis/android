package org.airanis.core.ui

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.VideoView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.airanis.core.Files
import org.airanis.core.PictureCollections
import org.airanis.core.R
import org.airanis.core.TextExtract
import java.io.File
import java.util.UUID

/**
 * A file the viewer shows. [key] tells it apart in its place (an attachment, an address, a path). [url]: a picture
 * RemoteImages knows, [preview] its small copy; else [load] gives the bytes (blocking: network, decryption). [words]: a text that
 * goes with it, read and copied by a button at the top. [redo]: what a button writes in a new chat, to have it made again.
 */
class MediaPage(val key: String, val name: String, val type: String, val url: String = "", val preview: String = url,
                val words: PictureCollections.Words? = null, val redo: String = "", val load: (() -> ByteArray)? = null) {
    private val as_ = GalleryFile(key, name, type, 0, 0) { ByteArray(0) }
    val isImage get() = as_.isImage
    val isVideo get() = as_.isVideo
    val isPdf get() = as_.isPdf
    /** What is seen in one go: pictures and videos, or documents. Null for a sound: it has no page. */
    val family: String? get() = when { isImage || isVideo -> "media"; as_.isSound -> null; else -> "document" }
}

/** A screen whose files follow one another in the viewer (a conversation): all of them, in their order. */
interface MediaPages {
    fun mediaPages(): List<MediaPage>
    /** A temporary conversation: what is asked again from it is temporary too. */
    val leavesNothing: Boolean get() = false
}

/**
 * Files full screen, over the app: swipe left or right for the one before or after. A picture zooms (a tap closes it), a
 * video plays here, a PDF and the text of a document are read here; the button opens the file in another app. Copies a
 * video or a PDF needs are deleted when the viewer closes.
 */
object MediaViewer {
    private const val FOLDER = "airanis-viewer"

    /** Shows the file [key] among those of the screen [c] belongs to; false when that screen has no such file. */
    fun openIn(c: Context, key: String): Boolean {
        var a: Context? = c
        while (a is ContextWrapper && a !is Activity) a = a.baseContext
        val all = (a as? MediaPages)?.mediaPages() ?: return false
        val page = all.firstOrNull { it.key == key } ?: return false
        val family = page.family ?: return false
        val near = all.filter { it.family == family }
        show(a as Activity, near, near.indexOf(page))
        return true
    }

    /** [elsewhere]: the folder of the cache for the copy handed to another app. */
    fun show(a: Activity, pages: List<MediaPage>, start: Int, elsewhere: String = "airanis-library") {
        if (pages.isEmpty() || a.isFinishing || a.isDestroyed) return
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val folder = File(a.cacheDir, FOLDER).apply { deleteRecursively() }
        val dialog = Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        // No screenshots of the vault's files either: the dialog has its own window.
        val secure = (a.window?.attributes?.flags ?: 0) and WindowManager.LayoutParams.FLAG_SECURE != 0
        if (secure) dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        val count = Ui.text(a, "", Ui.T.SMALL, Color.WHITE, 1).apply { setShadowLayer(4f, 0f, 0f, Color.BLACK) }
        val pager = ViewPager2(a)
        // "Add to…" a collection of pictures: every picture of the app opens here, so it is offered for all of them.
        var keeps = PictureCollections.open(a).isNotEmpty()
        val add = button(a, R.drawable.airanis_ic_library, PictureCollections.addLabel(a)) {
            val p = pages[pager.currentItem]
            AddToCollection.ask(a, listOf { Files.Picked(p.name.ifBlank { "picture" }, p.type, p.load?.invoke() ?: RemoteImages.bytes(p.url) ?: error(a.getString(R.string.airanis_unavailable))) })
        }
        val words = button(a, R.drawable.airanis_ic_notes, a.getString(R.string.airanis_picture_text)) { pages[pager.currentItem].words?.let { said(a, it, secure) } }
        // In the message field of a new chat, not sent: it can be changed first.
        val redo = button(a, R.drawable.airanis_ic_refresh, a.getString(R.string.airanis_redo_chat)) {
            val text = pages[pager.currentItem].redo
            if (text.isNotBlank()) { dialog.dismiss(); ChatActivity.write(a, text, temporary = (a as? MediaPages)?.leavesNothing == true) }
        }
        // Never from the vault: what is there does not leave it by a touch.
        val parts = !secure && org.airanis.core.Commands.changesPart()
        lateinit var adapter: Pages
        val part = button(a, R.drawable.airanis_ic_brush, a.getString(R.string.airanis_zone_title)) {
            val p = pages[pager.currentItem]
            ZoneEditor.open(a, { if (p.load != null) adapter.bytes(p) else RemoteImages.bytes(p.url) }) { h -> dialog.dismiss(); ChatActivity.change(a, h) }
        }
        adapter = Pages(a, pages, start, scope, folder, secure, { dialog.dismiss() })
        pager.adapter = adapter
        pager.offscreenPageLimit = 1                   // the next picture is ready before the swipe
        fun arrived(position: Int) {
            add.visibility = if (keeps && pages[position].isImage) View.VISIBLE else View.GONE
            part.visibility = if (parts && pages[position].isImage) View.VISIBLE else View.GONE
            words.visibility = if (pages[position].words != null) View.VISIBLE else View.GONE
            redo.visibility = if (pages[position].redo.isNotBlank()) View.VISIBLE else View.GONE
            words.contentDescription = pages[position].words?.label?.ifBlank { null } ?: a.getString(R.string.airanis_picture_text)
            count.text = if (pages.size > 1) "${position + 1} / ${pages.size}" else ""
            adapter.arrive(position)
        }
        pager.setCurrentItem(start, false); arrived(start)          // the first one is not told to the callback
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() { override fun onPageSelected(position: Int) = arrived(position) })
        fun outside() {
            val p = pages[pager.currentItem]
            scope.launch {
                val f = withContext(Dispatchers.IO) { runCatching { Files.cached(a, p.name.ifBlank { "file" }, adapter.bytes(p), "$elsewhere/${UUID.randomUUID()}") }.getOrNull() }
                if (f == null) Notice.makeText(a, R.string.airanis_unavailable, android.widget.Toast.LENGTH_SHORT).show() else Files.open(a, f, p.type)
            }
        }
        adapter.outside = ::outside
        val bar = Ui.row(a).apply {
            setPadding(Ui.dp(a, 16), Ui.dp(a, 12), Ui.dp(a, 12), 0)
            addView(count, LinearLayout.LayoutParams(0, -2, 1f))
            addView(part, LinearLayout.LayoutParams(Ui.dp(a, 42), Ui.dp(a, 42)).apply { marginEnd = Ui.dp(a, 8) })
            addView(words, LinearLayout.LayoutParams(Ui.dp(a, 42), Ui.dp(a, 42)).apply { marginEnd = Ui.dp(a, 8) })
            addView(redo, LinearLayout.LayoutParams(Ui.dp(a, 42), Ui.dp(a, 42)).apply { marginEnd = Ui.dp(a, 8) })
            addView(add, LinearLayout.LayoutParams(Ui.dp(a, 42), Ui.dp(a, 42)).apply { marginEnd = Ui.dp(a, 8) })
            if (pages.any { it.load != null }) addView(button(a, R.drawable.airanis_ic_fullscreen, a.getString(R.string.airanis_open_with)) { if (pages[pager.currentItem].load != null) outside() })
            addView(button(a, R.drawable.airanis_ic_close, a.getString(R.string.airanis_close)) { dialog.dismiss() }, LinearLayout.LayoutParams(Ui.dp(a, 42), Ui.dp(a, 42)).apply { marginStart = Ui.dp(a, 8) })
        }
        dialog.setContentView(FrameLayout(a).apply {
            setBackgroundColor(Color.BLACK)
            addView(pager, FrameLayout.LayoutParams(-1, -1))
            addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        })
        dialog.setOnKeyListener { _, code, e ->          // a television's remote, a keyboard
            val step = when (code) { KeyEvent.KEYCODE_DPAD_LEFT -> -1; KeyEvent.KEYCODE_DPAD_RIGHT -> 1; else -> 0 }
            if (step == 0 || pager.currentItem + step !in pages.indices) false
            else { if (e.action == KeyEvent.ACTION_DOWN) pager.currentItem += step; true }
        }
        dialog.setOnDismissListener { adapter.close(); scope.cancel(); folder.deleteRecursively() }
        dialog.show()
        scope.launch {
            withContext(Dispatchers.IO) { PictureCollections.refresh(a) }
            keeps = PictureCollections.open(a).isNotEmpty()
            add.contentDescription = PictureCollections.addLabel(a)
            add.visibility = if (keeps && pages[pager.currentItem].isImage) View.VISIBLE else View.GONE
        }
    }

    /** The text that goes with a picture, over it: to read, to select, to copy whole. */
    private fun said(a: Activity, w: PictureCollections.Words, secure: Boolean) {
        val sheet = Sheet.open(a, w.label.ifBlank { a.getString(R.string.airanis_picture_text) }) { sheet ->
            addView(Ui.text(a, w.text, Ui.T.BODY).apply { setTextIsSelectable(true); setPadding(Ui.dp(a, 6), Ui.dp(a, 10), Ui.dp(a, 6), 0) }, Ui.lp())
            if (w.note.isNotBlank()) addView(Ui.text(a, w.note, Ui.T.SMALL, Ui.muted(a)).apply { setTextIsSelectable(true); setPadding(Ui.dp(a, 6), Ui.dp(a, 12), Ui.dp(a, 6), 0) }, Ui.lp())
            addView(Ui.button(a, a.getString(R.string.airanis_copy)) {
                a.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText(w.label, w.text))
                Notice.makeText(a, R.string.airanis_copied, android.widget.Toast.LENGTH_SHORT).show()
                sheet.dismiss()
            }, Ui.lp().apply { topMargin = Ui.dp(a, 16) })
        }
        if (secure) sheet.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun button(c: Context, icon: Int, label: String, run: () -> Unit): View = Ui.iconButton(c, icon, label, onClick = run).apply {
        background = Ui.pressable(c, Ui.oval(0x99000000.toInt()))
        ((this as ViewGroup).getChildAt(0) as ImageView).setColorFilter(Color.WHITE)
    }

    private class Holder(val box: FrameLayout) : RecyclerView.ViewHolder(box)

    private class Pages(val a: Activity, val pages: List<MediaPage>, first: Int, val scope: CoroutineScope, val folder: File, val secure: Boolean,
                        val close: () -> Unit) : RecyclerView.Adapter<Holder>() {
        var outside: () -> Unit = {}
        private var current = first
        private var opened = first                      // the one touched: a video starts by itself, those swiped to do not
        private val waiting = HashMap<Int, () -> Unit>()     // videos and documents: read when they are the one shown
        private val videos = HashMap<Int, VideoView>()
        private val renderers = mutableListOf<PdfRenderer>()
        @Volatile private var kept: Pair<MediaPage, ByteArray>? = null

        /** The last file read is kept: "open in another app" does not fetch it again. */
        fun bytes(p: MediaPage): ByteArray = kept?.takeIf { it.first === p }?.second ?: p.load!!().also { kept = p to it }

        override fun getItemCount() = pages.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(FrameLayout(parent.context).apply { layoutParams = ViewGroup.LayoutParams(-1, -1) })
        override fun onViewRecycled(h: Holder) { h.box.removeAllViews(); h.box.tag = null }

        fun arrive(position: Int) {
            current = position
            videos.forEach { (i, v) -> if (i != position) runCatching { v.pause() } }
            waiting.remove(position)?.invoke()
        }

        fun close() { videos.values.forEach { runCatching { it.stopPlayback() } }; renderers.forEach { runCatching { it.close() } }; kept = null }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val p = pages[position]
            h.box.removeAllViews(); h.box.tag = p
            videos.remove(position)?.let { runCatching { it.stopPlayback() } }
            if (p.isImage) { picture(h.box, p); return }
            h.box.addView(ProgressBar(a), FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            val start = { read(h.box, p, position) }
            if (position == current) start() else waiting[position] = start
        }

        private fun fill(box: FrameLayout, v: View) { box.removeAllViews(); box.addView(v, FrameLayout.LayoutParams(-1, -1)) }

        private fun picture(box: FrameLayout, p: MediaPage) {
            val view = ZoomImageView(a) { close.invoke() }.apply { contentDescription = p.name.ifBlank { a.getString(R.string.airanis_image) } }
            fill(box, view)
            if (p.url.isNotBlank()) { RemoteImages.fill(view, p.url, p.preview); return }
            val wait = ProgressBar(a); box.addView(wait, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            scope.launch {
                val b = withContext(Dispatchers.IO) { runCatching { RemoteImages.whole(p.load!!()) }.getOrNull() }
                if (box.tag !== p) return@launch
                box.removeView(wait)
                if (b == null) card(box, p) else view.setImageBitmap(b)
            }
        }

        private fun read(box: FrameLayout, p: MediaPage, position: Int) {
            scope.launch {
                val made: Any? = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = bytes(p)
                        when {
                            p.isVideo || p.isPdf -> File(File(folder, UUID.randomUUID().toString()).apply { mkdirs() }, if (p.isPdf) "file.pdf" else "file." + p.name.substringAfterLast('.', "mp4")).apply { writeBytes(bytes) }
                                .let { f -> if (p.isPdf) PdfRenderer(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)) else f }
                            else -> TextExtract.text(a, p.name, p.type, bytes)?.trim()?.takeIf { it.isNotEmpty() }
                        }
                    }.getOrNull()
                }
                if (made is PdfRenderer) renderers += made
                if (box.tag !== p) return@launch
                when (made) {
                    is File -> video(box, p, made, position)
                    is PdfRenderer -> pdf(box, made)
                    is String -> text(box, made)
                    else -> card(box, p)
                }
            }
        }

        private fun video(box: FrameLayout, p: MediaPage, f: File, position: Int) {
            box.removeAllViews()
            val v = VideoView(a).apply { if (secure) setSecure(true) }
            val play = ImageView(a).apply {
                setImageResource(R.drawable.airanis_ic_play); setColorFilter(Color.WHITE); background = Ui.oval(0x99000000.toInt())
                val s = Ui.dp(a, 14); setPadding(s, s, s, s)
            }
            val bar = SeekBar(a)
            videos[position] = v
            val tick = object : Runnable {
                override fun run() {
                    if (videos[position] !== v) return
                    if (v.isPlaying && !bar.isPressed) bar.progress = v.currentPosition
                    play.visibility = if (v.isPlaying) View.GONE else View.VISIBLE
                    box.postDelayed(this, 250)
                }
            }
            v.setOnPreparedListener {
                bar.max = v.duration.coerceAtLeast(1)
                if (position == opened && position == current) v.start() else v.seekTo(1)
                opened = -1
                box.post(tick)
            }
            v.setOnErrorListener { _, _, _ -> videos.remove(position); card(box, p); true }
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, value: Int, byPerson: Boolean) { if (byPerson) v.seekTo(value) }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
            box.contentDescription = p.name
            box.setOnClickListener { if (v.isPlaying) v.pause() else v.start() }
            box.addView(v, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            box.addView(play, FrameLayout.LayoutParams(Ui.dp(a, 64), Ui.dp(a, 64), Gravity.CENTER))
            box.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(Ui.dp(a, 12), 0, Ui.dp(a, 12), Ui.dp(a, 28)) })
            v.setVideoPath(f.path)
        }

        /** Its pages one under the other, drawn as they come on screen (one at a time: PdfRenderer allows no more). */
        private fun pdf(box: FrameLayout, doc: PdfRenderer) {
            val turn = Mutex()
            val width = a.resources.displayMetrics.widthPixels
            fill(box, RecyclerView(a).apply {
                layoutManager = LinearLayoutManager(a)
                clipToPadding = false; setPadding(0, Ui.dp(a, 64), 0, Ui.dp(a, 24))
                adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                    override fun getItemCount() = doc.pageCount
                    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(ImageView(a).apply {
                        layoutParams = RecyclerView.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(a, 8) }
                        adjustViewBounds = true; minimumHeight = width; setBackgroundColor(Color.WHITE)
                    }) {}
                    override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                        val view = h.itemView as ImageView
                        view.tag = i; view.setImageDrawable(null)
                        scope.launch {
                            val b = withContext(Dispatchers.IO) { turn.withLock { runCatching { doc.openPage(i).use { page ->
                                Bitmap.createBitmap(width, (width.toFloat() * page.height / page.width).toInt().coerceIn(1, width * 4), Bitmap.Config.ARGB_8888).also {
                                    it.eraseColor(Color.WHITE); page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                }
                            } }.getOrNull() } }
                            if (view.tag == i && b != null) view.setImageBitmap(b)
                        }
                    }
                }
            })
        }

        private fun text(box: FrameLayout, s: String) = fill(box, ScrollView(a).apply {
            setBackgroundColor(Ui.bg(a))
            addView(TextView(a).apply {
                text = if (s.length > SHOWN) s.take(SHOWN) + "\n[…]" else s
                textSize = 15f; setTextColor(Ui.fg(a)); setLineSpacing(0f, 1.25f); setTextIsSelectable(true)
                setPadding(Ui.dp(a, 20), Ui.dp(a, 68), Ui.dp(a, 20), Ui.dp(a, 32))
            })
        })

        /** Nothing this screen can draw (or a file out of reach): its name, and the way to another app. */
        private fun card(box: FrameLayout, p: MediaPage) = fill(box, Ui.column(a).apply {
            gravity = Gravity.CENTER; setPadding(Ui.dp(a, 24), 0, Ui.dp(a, 24), 0)
            addView(ImageView(a).apply { setImageResource(R.drawable.airanis_ic_file); setColorFilter(Color.LTGRAY) }, LinearLayout.LayoutParams(Ui.dp(a, 56), Ui.dp(a, 56)))
            addView(Ui.text(a, p.name, Ui.T.BODY, Color.WHITE, 3).apply { gravity = Gravity.CENTER; setPadding(0, Ui.dp(a, 14), 0, Ui.dp(a, 18)) }, Ui.lp())
            if (p.load != null) addView(Ui.button(a, a.getString(R.string.airanis_open_with)) { outside() }, LinearLayout.LayoutParams(-2, -2))
        })
    }

    private const val SHOWN = 200_000
}
