package org.airanis.core.ui

import android.app.Activity
import android.content.Context
import android.media.MediaPlayer
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import org.airanis.core.Files
import org.airanis.core.R
import org.json.JSONArray
import org.json.JSONObject

/**
 * The "file" widget: files a tool made from a mini-app (the person's creations). A picture shows in place, a sound
 * plays in place (a second touch stops it, one sound at a time), a video or another file opens in the phone's app.
 */
object FileItems {
    private var player: MediaPlayer? = null
    private var playing: ImageView? = null
    private var playingId = ""

    fun view(c: Context, d: JSONObject): LinearLayout = Ui.column(c).apply {
        val items = d.optJSONArray("items") ?: JSONArray()
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            val type = it.optString("type")
            if (type.startsWith("image/")) { addView(picture(c, it), Ui.lp().apply { topMargin = Ui.dp(c, 6) }); continue }
            val sound = type.startsWith("audio/")
            val icon = ImageView(c).apply {
                setImageResource(if (sound) (if (playingId == it.optString("attachment")) R.drawable.airanis_ic_stop else R.drawable.airanis_ic_play)
                                 else R.drawable.airanis_ic_file)
                setColorFilter(Ui.accent(c))
            }
            addView(Ui.row(c).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(c, 4), Ui.dp(c, 10), Ui.dp(c, 4), Ui.dp(c, 10))
                background = Ui.ripple()
                addView(icon, LinearLayout.LayoutParams(Ui.dp(c, 32), Ui.dp(c, 32)).apply { marginEnd = Ui.dp(c, 12) })
                addView(Ui.text(c, it.optString("title").ifBlank { it.optString("filename") }, Ui.T.BODY, Ui.fg(c), 2), LinearLayout.LayoutParams(0, -2, 1f))
                setOnClickListener { _ -> if (sound) toggle(c, it, icon) else open(c, it) }
            }, Ui.lp())
        }
    }

    /** A picture made from the mini-app: shown here (scaled down), a touch opens it in the phone's viewer. */
    private fun picture(c: Context, it: JSONObject): ImageView = ImageView(c).apply {
        adjustViewBounds = true
        maxHeight = Ui.dp(c, 360)
        minimumHeight = Ui.dp(c, 120)
        scaleType = ImageView.ScaleType.FIT_START
        background = Ui.round(Ui.surface(c), 14f, c)
        clipToOutline = true
        contentDescription = it.optString("title")
        setOnClickListener { _ -> open(c, it) }
        fetch(c, it) { f ->
            if (f == null) return@fetch
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(f.path, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= 1080) sample *= 2
            android.graphics.BitmapFactory.decodeFile(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
                ?.let { b -> setImageBitmap(b) }
        }
    }

    private fun fetch(c: Context, it: JSONObject, done: (java.io.File?) -> Unit) {
        Thread {
            // An attachment of the store, or a file of the gateway ("url": a path such as /api/fichiers/…, a manual's PDF).
            val f = runCatching { Files.cached(c, it.optString("filename").ifBlank { "son" }, bytes(it)) }.getOrNull()
            android.os.Handler(android.os.Looper.getMainLooper()).post { done(f) }
        }.start()
    }

    private fun bytes(it: JSONObject): ByteArray {
        val url = it.optString("url")
        return if (url.startsWith("/")) org.airanis.core.Gateway.http.newCall(org.airanis.core.Gateway.request(url).build()).execute()
            .use { r -> check(r.isSuccessful) { "HTTP ${r.code}" }; r.body!!.bytes() }
        else Files.download(it.optString("attachment"))
    }

    fun page(it: JSONObject) = MediaPage(it.optString("attachment").ifBlank { it.optString("url") },
        it.optString("filename").ifBlank { it.optString("title") }, it.optString("type"),
        redo = org.airanis.core.Creation.from(it).redoText()) { bytes(it) }

    /** Among the files of the conversation, or of this widget in a mini-app. */
    private fun open(c: Context, it: JSONObject) {
        val a = c as? Activity ?: return
        val p = page(it)
        if (!MediaViewer.openIn(a, p.key)) MediaViewer.show(a, listOf(p), 0)
    }

    private fun toggle(c: Context, it: JSONObject, icon: ImageView) {
        val id = it.optString("attachment").ifBlank { it.optString("url") }
        val again = playingId == id
        stop()
        if (again) return
        playingId = id; playing = icon
        icon.setImageResource(R.drawable.airanis_ic_stop)
        fetch(c, it) { f ->
            if (playingId != id) return@fetch
            val p = f?.let { file -> runCatching { MediaPlayer().apply {
                setDataSource(file.path); setOnCompletionListener { stop() }; prepare(); start() } }.getOrNull() }
            if (p == null) { Notice.makeText(c, R.string.airanis_unavailable, Toast.LENGTH_SHORT).show(); stop() } else player = p
        }
    }

    fun stop() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        playing?.setImageResource(R.drawable.airanis_ic_play)
        playing = null; playingId = ""
    }
}
