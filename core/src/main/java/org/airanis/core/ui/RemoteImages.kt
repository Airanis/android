package org.airanis.core.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
    private val plain by lazy { Gateway.httpsOnly(OkHttpClient.Builder()).connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun load(view: ImageView, url: String, maxPx: Int) {
        // Kept by size class: a thumbnail never stands for the picture shown full screen.
        val key = if (maxPx > 1024) "$url#full" else url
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
        val dialog = android.app.Dialog(c, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val view = ZoomImageView(c) { dialog.dismiss() }.apply {
            setBackgroundColor(0xFF000000.toInt())
            contentDescription = c.getString(org.airanis.core.R.string.airanis_close)
        }
        dialog.setContentView(view)
        dialog.show()
        (cache.get(url) ?: cache.get(preview))?.let { view.setImageBitmap(it) }
        load(view, url, maxOf(c.resources.displayMetrics.widthPixels, c.resources.displayMetrics.heightPixels, 1600))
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
        val ours = url.startsWith("/") || url.startsWith(Airanis.config.gatewayUrl + "/")
        val full = if (url.startsWith("/")) Gateway.url(url) else url
        if (!ours && !full.startsWith("https://")) return null
        val client = if (ours) Gateway.http else plain
        val bytes = client.newCall(Request.Builder().url(full).header("User-Agent", "Airanis").build()).execute().use { r ->
            if (!r.isSuccessful) return null
            r.body?.bytes() ?: return null
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxPx && bounds.outHeight / (sample * 2) >= maxPx) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
