package org.airanis.core.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.text.InputType
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.airanis.core.Airanis
import org.airanis.core.ApiError
import org.airanis.core.Creation
import org.airanis.core.CreationStore
import org.airanis.core.Files
import org.airanis.core.LibraryDoc
import org.airanis.core.LibraryStore
import org.airanis.core.R
import org.airanis.core.Vault
import org.airanis.core.VaultFingerprint
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID

/** A file of the library, the creations or the vault, as the gallery shows it. [load] blocks (network, decryption). */
class GalleryFile(val key: String, val name: String, val type: String, val size: Long, val at: Long, val detail: String = "",
                  val load: () -> ByteArray) {
    private val ext = name.substringAfterLast('.', "").lowercase()
    val isImage get() = type.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif")
    val isVideo get() = type.startsWith("video/") || ext in setOf("mp4", "webm", "mov", "mkv")
    val isSound get() = type.startsWith("audio/") || ext in setOf("mp3", "wav", "ogg", "opus", "m4a", "flac")
    val isPdf get() = type == "application/pdf" || ext == "pdf"
    val isText get() = type.startsWith("text/") || type == "application/json" || ext in setOf("txt", "md", "csv", "tsv", "json", "yaml", "yml", "toml", "xml", "srt", "log")
    val label get() = ext.takeIf { it.length in 1..5 }?.uppercase().orEmpty()

    companion object {
        fun of(store: LibraryStore, d: LibraryDoc, detail: String = "") = GalleryFile("doc:${d.id}", d.name, d.mime, d.size, d.createdAt, detail) { store.file(d) }
        fun of(k: Creation) = GalleryFile("creation:${k.id}", k.title.ifBlank { k.filename }, k.type, k.size, k.createdAt, k.filename.takeIf { it != k.title }.orEmpty()) { Files.download(k.attachment) }
        fun of(i: Vault.Item) = GalleryFile("vault:${i.id}", i.name, i.type, i.size, i.at) { Vault.get(i.id) }
    }
}

/**
 * Small pictures of files: the picture itself, the first page of a PDF, a frame of a video, the first lines of a text.
 * Made on the phone from the file, in memory only (a file of the vault is never written decrypted for this).
 */
internal object Thumbs {
    class Thumb(val picture: Bitmap? = null, val text: String = "")

    private const val SIDE = 360
    private const val MAX_IMAGE = 20L * 1024 * 1024
    private const val MAX_OTHER = 12L * 1024 * 1024
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val turns = Semaphore(3)
    private val kept = object : LruCache<String, Thumb>(24 * 1024) {
        override fun sizeOf(key: String, value: Thumb) = 1 + (value.picture?.byteCount ?: value.text.length * 2) / 1024
    }
    @Volatile private var epoch = 0

    fun drawable(f: GalleryFile) = f.isImage && f.size <= MAX_IMAGE || (f.isPdf || f.isVideo || f.isText) && f.size <= MAX_OTHER

    /** The vault closed: its pictures are forgotten. */
    fun forgetVault() { epoch++; kept.snapshot().keys.filter { it.startsWith("vault:") }.forEach { kept.remove(it) } }

    fun ready(f: GalleryFile): Thumb? = kept.get(f.key)

    /** [wanted] is asked again when its turn comes: a cell that left the screen for good reads nothing. */
    fun load(c: Context, f: GalleryFile, wanted: () -> Boolean, done: (Thumb) -> Unit) {
        val app = c.applicationContext
        scope.launch {
            val t = turns.withPermit {
                if (!wanted()) return@launch
                kept.get(f.key) ?: run {
                    val started = epoch
                    val made = runCatching { make(app, f) }.getOrNull() ?: return@launch
                    if (f.key.startsWith("vault:") && started != epoch) return@launch
                    made.also { kept.put(f.key, it) }
                }
            }
            withContext(Dispatchers.Main) { if (wanted()) done(t) }
        }
    }

    fun make(c: Context, f: GalleryFile): Thumb? {
        val bytes = f.load()
        return when {
            f.isImage -> image(bytes)?.let { Thumb(it) }
            f.isPdf -> pdf(c, bytes)?.let { Thumb(it) }
            f.isVideo -> video(bytes)?.let { Thumb(it) }
            else -> String(bytes, 0, minOf(bytes.size, 4000), Charsets.UTF_8).trim().take(500).takeIf { it.isNotEmpty() }?.let { Thumb(text = it) }
        }
    }

    private fun small(b: Bitmap): Bitmap {
        val scale = SIDE.toFloat() / minOf(b.width, b.height)
        return if (scale >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(1), (b.height * scale).toInt().coerceAtLeast(1), true)
    }

    private fun image(bytes: ByteArray): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (minOf(o.outWidth, o.outHeight) / (sample * 2) >= SIDE) sample *= 2
        val b = small(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null)
        val turn = when (runCatching { ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) }.getOrDefault(0)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f; ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> return b
        }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(turn) }, true)
    }

    private fun video(bytes: ByteArray): Bitmap? {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(object : MediaDataSource() {
                override fun getSize() = bytes.size.toLong()
                override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                    if (position >= bytes.size) return -1
                    val n = minOf(size.toLong(), bytes.size - position).toInt()
                    System.arraycopy(bytes, position.toInt(), buffer, offset, n)
                    return n
                }
                override fun close() {}
            })
            return (r.getFrameAtTime(1_000_000) ?: r.frameAtTime)?.let(::small)
        } finally { runCatching { r.release() } }
    }

    /** The first page, through a descriptor that reads the bytes from memory (no copy on the phone's storage). */
    private fun pdf(c: Context, bytes: ByteArray): Bitmap? {
        val thread = HandlerThread("airanis-pdf").apply { start() }
        try {
            val fd = c.getSystemService(StorageManager::class.java).openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, object : ProxyFileDescriptorCallback() {
                override fun onGetSize() = bytes.size.toLong()
                override fun onRead(offset: Long, size: Int, data: ByteArray): Int {
                    val n = minOf(size.toLong(), bytes.size - offset).toInt().coerceAtLeast(0)
                    if (n > 0) System.arraycopy(bytes, offset.toInt(), data, 0, n)
                    return n
                }
                override fun onRelease() {}
            }, Handler(thread.looper))
            return fd.use { PdfRenderer(it).use { doc -> doc.openPage(0).use { page ->
                val scale = SIDE.toFloat() / minOf(page.width, page.height)
                Bitmap.createBitmap((page.width * scale).toInt().coerceIn(1, 1200), (page.height * scale).toInt().coerceIn(1, 1200), Bitmap.Config.ARGB_8888).also { b ->
                    b.eraseColor(Color.WHITE)
                    page.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }.let { b -> if (b.height > b.width) Bitmap.createBitmap(b, 0, 0, b.width, b.width) else b }       // its top: the title
            } } }
        } finally { thread.quitSafely() }
    }
}

/** Files as thumbnails or as a list: the library, the creations, the vault, and [PickFilesActivity]. */
internal object FileGallery {
    private const val PAGE = 90
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("airanis_look", Context.MODE_PRIVATE)
    fun asList(c: Context) = prefs(c).getBoolean("files_as_list", false)

    /** The button of the top bar: thumbnails or list, remembered. */
    fun switcher(c: Context, redraw: () -> Unit) = Ui.Action(R.drawable.airanis_ic_apps, c.getString(R.string.airanis_files_view)) {
        prefs(c).edit().putBoolean("files_as_list", !asList(c)).apply(); redraw()
    }

    private fun detail(c: Context, f: GalleryFile) = listOf(f.detail, Formatter.formatShortFileSize(c, f.size),
        DateUtils.getRelativeTimeSpanString(f.at).toString()).filter { it.isNotBlank() }.joinToString(" · ")

    /** [chosen]: when picking, the keys chosen; a touch then calls [onTouch] and the cell shows its state. */
    fun view(c: Context, files: List<GalleryFile>, chosen: Set<String>? = null, onLong: ((GalleryFile) -> Unit)? = null, onTouch: (GalleryFile) -> Unit): View {
        val root = Ui.column(c)
        var shown = PAGE
        fun draw() {
            root.removeAllViews()
            val some = files.take(shown)
            if (chosen == null && asList(c)) root.addView(Ui.group(c, *some.map { f ->
                Ui.listRow(c, f.name, detail(c, f)) { onTouch(f) }.apply { if (onLong != null) setOnLongClickListener { onLong(f); true } }
            }.toTypedArray()), Ui.lp())
            else {
                val columns = (c.resources.configuration.screenWidthDp / 125).coerceIn(2, 8)
                some.chunked(columns).forEach { line ->
                    root.addView(LinearLayout(c).apply {
                        line.forEach { f -> addView(cell(c, f, chosen, onLong, onTouch), weight(c)) }
                        repeat(columns - line.size) { addView(View(c), weight(c)) }
                    }, Ui.lp().apply { bottomMargin = Ui.dp(c, 12) })
                }
            }
            if (files.size > shown) root.addView(Ui.button(c, c.getString(R.string.airanis_show_more, files.size - shown), primaryStyle = false) { shown += PAGE; draw() },
                Ui.lp().apply { topMargin = Ui.dp(c, 8) })
        }
        draw()
        return root
    }

    private fun weight(c: Context) = LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(c, 4); marginEnd = Ui.dp(c, 4) }

    private fun cell(c: Context, f: GalleryFile, chosen: Set<String>?, onLong: ((GalleryFile) -> Unit)?, onTouch: (GalleryFile) -> Unit): View = Ui.column(c).apply {
        val picture = Tile(c, f)
        val name = Ui.text(c, f.name, Ui.T.CAPTION, Ui.muted(c), 1).apply { setPadding(Ui.dp(c, 2), Ui.dp(c, 5), Ui.dp(c, 2), 0) }
        fun mark() {
            val on = chosen != null && f.key in chosen
            picture.foreground = if (on) Ui.round(0, 14f, c).apply { setStroke(Ui.dp(c, 3), Ui.accent(c)) } else null
            name.setTextColor(if (on) Ui.accent(c) else Ui.muted(c))
            isSelected = on
        }
        addView(picture, Ui.lp()); addView(name, Ui.lp())
        contentDescription = f.name + ", " + detail(c, f)
        setOnClickListener { onTouch(f); mark() }
        if (onLong != null) setOnLongClickListener { onLong(f); true }
        mark()
    }

    /** A square that asks for its picture when it comes on screen. */
    private class Tile(c: Context, private val f: GalleryFile) : FrameLayout(c), ViewTreeObserver.OnPreDrawListener {
        private val icon = ImageView(c).apply {
            setImageResource(when { f.isImage -> R.drawable.airanis_ic_image; f.isVideo -> R.drawable.airanis_ic_video; f.isSound -> R.drawable.airanis_ic_play; else -> R.drawable.airanis_ic_file })
            setColorFilter(Ui.muted(c))
        }
        private val type = Ui.text(c, f.label, Ui.T.CAPTION, Ui.muted(c), 1).apply { setPadding(Ui.dp(c, 8), 0, 0, Ui.dp(c, 6)) }
        private var asked = !Thumbs.drawable(f)
        @Volatile private var here = false
        private val rect = Rect()

        init {
            background = Ui.round(Ui.surface(c), 14f, c)
            clipToOutline = true
            addView(icon, LayoutParams(Ui.dp(c, 32), Ui.dp(c, 32), Gravity.CENTER))
            addView(type, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START))
            Thumbs.ready(f)?.let { asked = true; show(it) }
        }

        override fun onMeasure(w: Int, h: Int) = super.onMeasure(w, MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w), MeasureSpec.EXACTLY))
        override fun onAttachedToWindow() { super.onAttachedToWindow(); here = true; if (!asked) viewTreeObserver.addOnPreDrawListener(this) }
        override fun onDetachedFromWindow() { here = false; viewTreeObserver.removeOnPreDrawListener(this); super.onDetachedFromWindow() }

        override fun onPreDraw(): Boolean {
            if (!asked && getGlobalVisibleRect(rect)) {
                asked = true
                post { viewTreeObserver.removeOnPreDrawListener(this) }
                Thumbs.load(context, f, { here }, ::show)
            }
            return true
        }

        private fun show(t: Thumbs.Thumb) {
            removeAllViews()
            if (t.picture != null) addView(ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageBitmap(t.picture) }, LayoutParams(-1, -1))
            else addView(TextView(context).apply {
                text = t.text; textSize = 7f; setTextColor(Ui.fg(context)); setPadding(Ui.dp(context, 8), Ui.dp(context, 8), Ui.dp(context, 8), 0)
            }, LayoutParams(-1, -1))
            if (t.picture == null || f.isVideo || f.isPdf) addView(if (f.isVideo) icon.apply { setColorFilter(Color.WHITE) } else type)
        }
    }
}

/**
 * Files of the library, the creations or the vault to attach to a message: several can be chosen. The result holds
 * the paths of copies in the app's cache ([EXTRA_FILES]), which the chat deletes once read.
 */
class PickFilesActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private lateinit var tabs: LinearLayout
    private lateinit var attach: TextView
    private val chosen = LinkedHashMap<String, GalleryFile>()
    private var tab = "documents"
    private var turn = 0
    private var fingerprintAsked = false
    private var sending = false

    private fun toast(id: Int) = Toast.makeText(this, id, Toast.LENGTH_LONG).show()
    private fun note(id: Int) = Ui.text(this, getString(id), Ui.T.SMALL, Ui.muted(this)).apply { setPadding(Ui.dp(this@PickFilesActivity, 6), Ui.dp(this@PickFilesActivity, 4), Ui.dp(this@PickFilesActivity, 6), Ui.dp(this@PickFilesActivity, 12)) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)       // the vault may be shown here
        tab = savedInstanceState?.getString("tab") ?: intent.getStringExtra(EXTRA_FROM) ?: tab
        // Copies the chat did not get to read (the app was closed meanwhile).
        lifecycleScope.launch(Dispatchers.IO) { File(cacheDir, FOLDER).listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 3_600_000 }?.forEach { it.deleteRecursively() } }
        tabs = Ui.row(this).apply { setPadding(Ui.dp(context, Ui.GUTTER), Ui.dp(context, 2), Ui.dp(context, Ui.GUTTER), Ui.dp(context, 8)) }
        page = Ui.scrollScreen(this, Ui.column(this).apply {
            addView(Ui.topBar(this@PickFilesActivity, getString(R.string.airanis_attach)), Ui.lp())
            addView(tabs, Ui.lp())
        })
        attach = Ui.button(this, "") { send() }
        (page.parent.parent as LinearLayout).addView(attach, Ui.lp().apply { setMargins(Ui.dp(attach.context, Ui.GUTTER), Ui.dp(attach.context, 8), Ui.dp(attach.context, Ui.GUTTER), Ui.dp(attach.context, 16)) })
        draw()
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putString("tab", tab) }

    private fun count() {
        attach.visibility = if (chosen.isEmpty()) View.GONE else View.VISIBLE
        attach.text = getString(R.string.airanis_attach_n, chosen.size)
    }

    private fun draw() {
        val mine = ++turn
        count()
        tabs.removeAllViews()
        listOf("documents" to R.string.airanis_documents_tab, "creations" to R.string.airanis_creations, "vault" to R.string.airanis_vault)
            .filter { !Airanis.config.local || it.first != "creations" }.forEach { (id, label) ->
                tabs.addView(Ui.chip(this, getString(label), id == tab) { if (tab != id) { tab = id; draw() } }, Ui.lp(-2).apply { marginEnd = Ui.dp(this@PickFilesActivity, 8) })
            }
        page.removeAllViews()
        page.addView(note(R.string.airanis_loading))
        val from = tab
        lifecycleScope.launch(Dispatchers.IO) {
            val library = LibraryStore(this@PickFilesActivity)
            val creations = CreationStore(this@PickFilesActivity)
            fun kept(): List<GalleryFile> = if (from == "documents") library.everything().sortedByDescending { it.createdAt }.map { GalleryFile.of(library, it) } else creations.list().map { GalleryFile.of(it) }
            if (from == "vault") {
                val state = runCatching { Vault.state() }.getOrNull()
                val items = if (state?.open == true) runCatching { Vault.list() }.getOrNull() else null
                withContext(Dispatchers.Main) {
                    if (mine != turn) return@withContext
                    page.removeAllViews()
                    when {
                        state == null || state.open && items == null -> page.addView(note(R.string.airanis_unavailable))
                        !state.exists -> page.addView(note(R.string.airanis_vault_none_yet))
                        !state.open -> { Thumbs.forgetVault(); locked() }
                        else -> { page.addView(note(R.string.airanis_vault_attach_hint)); grid(items.orEmpty().sortedByDescending { it.at }.map { GalleryFile.of(it) }) }
                    }
                }
                return@launch
            }
            val before = kept()
            withContext(Dispatchers.Main) { if (mine == turn && before.isNotEmpty()) { page.removeAllViews(); grid(before) } }
            runCatching { if (from == "documents") library.sync() else creations.sync() }
            val after = kept()
            withContext(Dispatchers.Main) { if (mine == turn && (after.isEmpty() || after.map { it.key } != before.map { it.key })) { page.removeAllViews(); grid(after) } }
        }
    }

    private fun grid(files: List<GalleryFile>) {
        if (files.isEmpty()) { page.addView(note(R.string.airanis_pick_empty)); return }
        page.addView(FileGallery.view(this, files, chosen.keys) { f ->
            if (sending) return@view
            if (chosen.remove(f.key) == null) { if (chosen.size < MAX) chosen[f.key] = f else toast(R.string.airanis_pick_max) }
            count()
        }, Ui.lp())
    }

    private fun locked() {
        val code = Ui.field(this, getString(R.string.airanis_vault_code)).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; isSingleLine = true; imeOptions = EditorInfo.IME_ACTION_DONE
            setOnEditorActionListener { _, _, _ -> unlock(text.toString()); true }
        }
        page.addView(note(R.string.airanis_vault_closed))
        if (VaultFingerprint.enabled(this)) {
            page.addView(Ui.button(this, getString(R.string.airanis_vault_fingerprint_open)) { byFingerprint() }, Ui.lp().apply { bottomMargin = Ui.dp(this@PickFilesActivity, 16) })
            if (!fingerprintAsked) { fingerprintAsked = true; page.post { byFingerprint() } }
        }
        page.addView(code, Ui.lp())
        page.addView(Ui.button(this, getString(R.string.airanis_vault_open)) { unlock(code.text.toString()) }, Ui.lp().apply { topMargin = Ui.dp(this@PickFilesActivity, 10) })
    }

    private fun byFingerprint() = VaultFingerprint.read(this, ::unlock) { m -> if (m != null) Toast.makeText(this, m, Toast.LENGTH_LONG).show() }

    private fun unlock(code: String) {
        if (code.isBlank()) return
        lifecycleScope.launch(Dispatchers.IO) {
            val e = runCatching { Vault.open(code) }.exceptionOrNull()
            withContext(Dispatchers.Main) {
                if (e == null) draw() else toast(if (e is ApiError && e.status == 403) R.string.airanis_vault_wrong_code else R.string.airanis_unavailable)
            }
        }
    }

    private fun send() {
        if (sending || chosen.isEmpty()) return
        sending = true
        attach.text = getString(R.string.airanis_loading)
        val files = chosen.values.toList()
        lifecycleScope.launch(Dispatchers.IO) {
            val paths = files.mapNotNull { f ->
                runCatching {
                    // The chat goes by the extension: a creation shown by its title gets its file's.
                    val name = listOf(f.name, f.detail).firstOrNull { it.substringAfterLast('.', "").length in 1..5 }
                        ?: (f.name + (android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(f.type)?.let { ".$it" } ?: ""))
                    Files.cached(this@PickFilesActivity, name, f.load(), "$FOLDER/${UUID.randomUUID()}").path
                }.getOrNull()
            }
            withContext(Dispatchers.Main) {
                sending = false
                if (paths.size < files.size) toast(R.string.airanis_file_failed)
                if (paths.isEmpty()) { count(); return@withContext }
                setResult(RESULT_OK, Intent().putStringArrayListExtra(EXTRA_FILES, ArrayList(paths)))
                finish()
            }
        }
    }

    companion object {
        const val EXTRA_FILES = "files"
        private const val EXTRA_FROM = "from"
        private const val FOLDER = "airanis-picked"
        private const val MAX = 10

        /** [from]: "documents", "creations" or "vault", the tab shown first. */
        fun intent(c: Context, from: String) = Intent(c, PickFilesActivity::class.java).putExtra(EXTRA_FROM, from)
    }
}
