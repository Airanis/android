package org.airanis.core.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.util.LruCache
import android.widget.ImageView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.airanis.core.Airanis
import org.airanis.core.Gateway
import java.util.concurrent.TimeUnit

/** Pictures of widgets (a gallery's thumbnails), loaded by address and kept in memory. Addresses of the gateway (or
 *  starting with "/") go with the person's token; others with no credentials at all; "data:image/…" is read in place. */
object RemoteImages {
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    const val THUMB = 160                // the side of a thumbnail in a line of a list
    private val plain by lazy { Gateway.httpsOnly(OkHttpClient.Builder()).connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun load(view: ImageView, url: String, maxPx: Int) {
        // Kept by size class: a thumbnail never stands for the picture shown full screen.
        val key = if (maxPx > 1024) "$url#full" else if (maxPx <= THUMB) "$url#thumb" else url
        view.tag = url
        cache.get(key)?.let { view.setImageBitmap(it); return }
        scope.launch {
            val bmp = runCatching { fetch(url, maxPx) }.getOrNull() ?: return@launch
            cache.put(key, bmp)
            withContext(Dispatchers.Main) { if (view.tag == url) view.setImageBitmap(bmp) }
        }
    }

    /**
     * The picture full screen, over the app (a modal), to zoom (ZoomImageView): [preview] (a thumbnail already loaded,
     * or the small copy of [url]) at once, the sharp one when it comes. A tap or Back closes it. Any picture of the app
     * can open here: a chat's greeting, a widget's picture, a gallery's.
     */
    fun show(c: android.content.Context, url: String, preview: String = url) {
        if (!MediaViewer.openIn(c, url)) fill(viewer(c), url, preview)          // in a conversation: with those around it
    }

    internal fun fill(view: ImageView, url: String, preview: String) {
        (cache.get(url) ?: cache.get(preview))?.let { view.setImageBitmap(it) }
        val screen = view.resources.displayMetrics
        load(view, url, maxOf(screen.widthPixels, screen.heightPixels, 1600))
    }

    /** The picture of [f] in the same viewer, never kept in memory (a vault's file; two files of one name).
     *  [unreadable]: this phone cannot draw it (an SVG…). */
    fun showFile(a: android.app.Activity, f: java.io.File, unreadable: () -> Unit) {
        scope.launch {
            val bmp = runCatching { whole(f.readBytes()) }.getOrNull()
            withContext(Dispatchers.Main) {
                if (a.isFinishing || a.isDestroyed) return@withContext
                if (bmp == null) unreadable() else viewer(a).setImageBitmap(bmp)
            }
        }
    }

    /** At most 16 million pixels, turned the way the camera was held. */
    internal fun whole(bytes: ByteArray): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var sample = 1
        while (o.outWidth.toLong() * o.outHeight / (sample * sample) > 16_000_000) sample *= 2
        val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val turn = when (runCatching { ExifInterface(java.io.ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0) }.getOrDefault(0)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f; ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> return b
        }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, android.graphics.Matrix().apply { postRotate(turn) }, true)
    }

    private fun viewer(c: android.content.Context): ZoomImageView {
        val dialog = android.app.Dialog(c, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val view = ZoomImageView(c) { dialog.dismiss() }.apply {
            setBackgroundColor(0xFF000000.toInt())
            contentDescription = c.getString(org.airanis.core.R.string.airanis_close)
        }
        dialog.setContentView(view)
        // No screenshots of the vault's pictures either: the dialog has its own window.
        val secure = android.view.WindowManager.LayoutParams.FLAG_SECURE
        if (((c as? android.app.Activity)?.window?.attributes?.flags ?: 0) and secure != 0) dialog.window?.addFlags(secure)
        dialog.show()
        return view
    }

    private fun fetch(url: String, maxPx: Int): Bitmap? {
        if (url.startsWith("file://")) {     // a picture or a video the user attached, kept on the phone (ChatMedia)
            val path = url.removePrefix("file://")
            if (org.airanis.core.ChatMedia.isVideo(path)) return org.airanis.core.ChatMedia.frame(path)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxPx && bounds.outHeight / (sample * 2) >= maxPx) sample *= 2
            return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        }
        if (url.startsWith("data:image/")) {     // a picture inside the widget (a tool with no address to serve it)
            val bytes = android.util.Base64.decode(url.substringAfter(","), android.util.Base64.DEFAULT)
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
        val bytes = bytes(url) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxPx && bounds.outHeight / (sample * 2) >= maxPx) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /** The picture as it is (blocking); null when it cannot be had. */
    internal fun bytes(url: String): ByteArray? {
        if (url.startsWith("file://")) return java.io.File(url.removePrefix("file://")).readBytes()
        if (url.startsWith("data:image/")) return android.util.Base64.decode(url.substringAfter(","), android.util.Base64.DEFAULT)
        val ours = url.startsWith("/") || url.startsWith(Airanis.config.gatewayUrl + "/")
        val full = if (url.startsWith("/")) Gateway.url(url) else url
        if (!ours && !full.startsWith("https://")) return null
        val client = if (ours) Gateway.http else plain
        return client.newCall(Request.Builder().url(full).header("User-Agent", "Airanis").build()).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
    }
}
