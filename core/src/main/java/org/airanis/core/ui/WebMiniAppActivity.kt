package org.airanis.core.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import org.airanis.core.Airanis
import org.airanis.core.R
import org.json.JSONObject

/**
 * A mini-app published as a web page (catalog entry with config.url). It stays on its own site: links elsewhere
 * open in the browser. Pages under the gateway, and every file they load from it, go with the person's sign-in; a
 * config.url starting with "/" is a path of the gateway.
 */
class WebMiniAppActivity : AppCompatActivity() {
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.window(this)
        val url = intent.getStringExtra("url").orEmpty().let { if (it.startsWith("/")) Airanis.config.gatewayUrl + it else it }
            .takeIf { it.startsWith("https://", ignoreCase = true) } ?: "about:blank"      // never over plain HTTP
        val host = Uri.parse(url).host
        val gatewayHost = Uri.parse(Airanis.config.gatewayUrl).host
        val web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            setBackgroundColor(Ui.bg(context))
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.url.host == host) return false
                    startActivity(Intent(Intent.ACTION_VIEW, request.url)); return true
                }

                // The page's own files (scripts, data, pictures) under the gateway go with the person's sign-in too.
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): android.webkit.WebResourceResponse? {
                    if (request.url.scheme == "http") return android.webkit.WebResourceResponse("text/plain", "utf-8", 403, "Forbidden",
                        emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
                    if (request.method != "GET" || request.url.host != gatewayHost) return null
                    return runCatching {
                        val b = okhttp3.Request.Builder().url(request.url.toString())
                        request.requestHeaders.forEach { (k, v) -> if (!k.equals("Authorization", true) && !k.equals("Cookie", true)) b.header(k, v) }
                        val r = client(applicationContext).newCall(b.build()).execute()
                        val type = r.header("Content-Type").orEmpty()
                        val mime = type.substringBefore(';').trim().ifBlank { guess(request.url.path.orEmpty()) }
                        val charset = Regex("charset=([^;]+)").find(type)?.groupValues?.get(1)?.trim() ?: "utf-8"
                        android.webkit.WebResourceResponse(mime, charset, r.code, r.message.ifBlank { "OK" },
                            r.headers.toMultimap().mapValues { it.value.joinToString(", ") }
                                .filterKeys { !it.equals("Content-Type", true) && !it.equals("Content-Length", true) },
                            r.body!!.byteStream())
                    }.getOrNull()
                }
            }
        }
        setContentView(Ui.column(this).apply {
            addView(Ui.topBar(this@WebMiniAppActivity, intent.getStringExtra("title").orEmpty(), actions = listOf(
                Ui.Action(R.drawable.airanis_ic_message, getString(R.string.airanis_mini_app_chat)) { openChat() })), Ui.lp())
            addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        val gateway = Uri.parse(Airanis.config.gatewayUrl).host
        val token = if (host == gateway) org.airanis.core.Auth(this).token else null
        if (token != null) web.loadUrl(url, mapOf("Authorization" to "Bearer $token")) else web.loadUrl(url)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (web.canGoBack()) web.goBack() else finish() }
        })
    }

    /** The chat button (top right): a chat about this mini-app, with the tool groups of its catalog entry's "chat". */
    private fun openChat() {
        val title = intent.getStringExtra("title").orEmpty()
        val own = intent.getStringExtra("chat")?.let { runCatching { JSONObject(it) }.getOrNull() }
        val about = own ?: JSONObject().put("title", title).put("context", getString(R.string.airanis_mini_app_chat_context, title))
        if (!about.has("title")) about.put("title", title)
        about.put("app", MiniApps.origin(intent.getStringExtra("id").orEmpty(), title, intent.getStringExtra("iconPath").orEmpty()))
        ChatActivity.discuss(this, about)
    }

    private fun guess(path: String) = when (path.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html"; "js" -> "application/javascript"; "css" -> "text/css"; "json" -> "application/json"
        "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"; "svg" -> "image/svg+xml"; "webp" -> "image/webp"
        "woff2" -> "font/woff2"; "woff" -> "font/woff"; "mp3" -> "audio/mpeg"
        else -> "application/octet-stream"
    }

    companion object {
        private var cached: okhttp3.OkHttpClient? = null

        /** The gateway's client with a disk cache: a page's big files (a game's data…) are fetched once. */
        @Synchronized fun client(c: Context): okhttp3.OkHttpClient = cached ?: org.airanis.core.Gateway.http.newBuilder()
            .cache(okhttp3.Cache(java.io.File(c.cacheDir, "web-mini-apps"), 400L * 1024 * 1024)).build().also { cached = it }

        fun intent(c: Context, title: CharSequence, url: String, chat: JSONObject? = null, id: String = "", iconPath: String = "") =
            Intent(c, WebMiniAppActivity::class.java).putExtra("title", title.toString()).putExtra("url", url)
                .putExtra("id", id).putExtra("iconPath", iconPath)
                .apply { if (chat != null) putExtra("chat", chat.toString()) }
    }
}
