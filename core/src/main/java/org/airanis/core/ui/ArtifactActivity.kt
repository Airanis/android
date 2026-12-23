package org.airanis.core.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.format.DateUtils
import android.view.Gravity
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.EntityStore
import org.airanis.core.R
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Artifacts of the account (harness builtin/artifacts.py): kept on the phone and in the store, entity "artifact". */
class ArtifactStore(context: Context) : EntityStore(context, "artifact") {
    /** Keeps a block of code as a new artifact; returns its id. */
    fun create(title: String, type: String, content: String, note: String): String {
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        val now = System.currentTimeMillis()
        save(JSONObject().put("id", id).put("title", title).put("type", type).put("conversation", "")
            .put("createdAt", now).put("updatedAt", now)
            .put("versions", JSONArray().put(JSONObject().put("n", 1).put("content", content).put("at", now).put("note", note))))
        return id
    }

    /** A new version, the oldest dropped past the harness's limits (30 versions, 1.5 M characters). */
    fun addVersion(a: JSONObject, content: String, note: String) {
        val vs = a.optJSONArray("versions") ?: JSONArray().also { a.put("versions", it) }
        val last = if (vs.length() > 0) vs.getJSONObject(vs.length() - 1).optInt("n") else 0
        val now = System.currentTimeMillis()
        vs.put(JSONObject().put("n", last + 1).put("content", content).put("at", now).put("note", note.take(200)))
        fun total() = (0 until vs.length()).sumOf { vs.getJSONObject(it).optString("content").length }
        while (vs.length() > 30 || (vs.length() > 1 && total() > 1_500_000)) vs.remove(0)
        a.put("updatedAt", now)
        save(a)
    }

    companion object {
        /** The artifact type of a fenced block's language: shown as a page when it can be, else as code. */
        fun typeOf(lang: String, code: String): String = when (lang.lowercase()) {
            "html", "htm" -> "html"
            "svg" -> "svg"
            "mermaid" -> "mermaid"
            "md", "markdown" -> "markdown"
            "xml" -> if (code.trimStart().startsWith("<svg")) "svg" else "code"
            "" -> if (Regex("(?i)^\\s*(<!doctype html|<html)").containsMatchIn(code)) "html" else "code"
            else -> "code"
        }
    }
}

/**
 * An artifact: a page, a small app, a picture (SVG), a diagram (Mermaid) or a document (Markdown) made by the
 * assistant or kept from a block of code, with its versions. Preview, code (changed here as a new version), copy,
 * share, back to a version.
 *
 * The preview is an isolated WebView: JavaScript on (that is the point), but the page has no origin (about:blank),
 * no file access, a Content-Security-Policy set by the app, and every request outside the public CDNs is refused, so
 * a page reaches neither the gateway nor the network.
 */
class ArtifactActivity : AppCompatActivity() {
    private val store by lazy { ArtifactStore(this) }
    private lateinit var id: String
    private var artifact: JSONObject? = null
    private var shown = 0                 // version on screen
    private var code = false
    private lateinit var body: LinearLayout
    private lateinit var bar: LinearLayout
    private lateinit var caption: android.widget.TextView
    private var web: WebView? = null
    private var editor: EditText? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = intent.getStringExtra(EXTRA_ID).orEmpty()
        shown = intent.getIntExtra(EXTRA_VERSION, 0)
        Ui.window(this)
        val c = this
        caption = Ui.text(c, "", Ui.T.CAPTION, Ui.muted(c)).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, Ui.dp(c, 6)) }
        bar = Ui.row(c).apply { setPadding(Ui.dp(c, Ui.GUTTER), 0, Ui.dp(c, Ui.GUTTER), Ui.dp(c, 8)) }
        body = Ui.column(c).apply { setPadding(Ui.dp(c, 8), 0, Ui.dp(c, 8), Ui.dp(c, 8)) }
        setContentView(Ui.column(c).apply {
            setBackgroundColor(Ui.bg(c))
            addView(Ui.topBar(c, getString(R.string.airanis_artifact), actions = listOf(
                Ui.Action(R.drawable.airanis_ic_schedule, getString(R.string.airanis_artifact_versions)) { versions() },
                Ui.Action(R.drawable.airanis_ic_message, getString(R.string.airanis_artifact_work)) { work() },
                Ui.Action(R.drawable.airanis_ic_more, getString(R.string.airanis_options)) { more() })), Ui.lp())
            addView(caption, Ui.lp())
            addView(HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(bar) }, Ui.lp())
            addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        load()
    }

    private var started = false

    /** Back from the chat where the assistant changed it: its new version is shown. */
    override fun onResume() {
        super.onResume()
        if (started && editor == null) load() else started = true
    }

    /** A chat with the artifacts tools, about this one: the assistant reads it and changes it (a version each time). */
    private fun work() {
        val a = artifact ?: return
        if (!org.airanis.core.Auth(this).isSignedIn) { Toast.makeText(this, R.string.airanis_sign_in_first, Toast.LENGTH_SHORT).show(); return }
        ChatActivity.discuss(this, JSONObject().put("title", a.optString("title"))
            .put("context", getString(R.string.airanis_artifact_work_context, a.optString("title"), a.optString("id"), label(this, type())))
            .put("tools", JSONArray().put("artifacts")))
    }

    private fun published(): JSONObject? = artifact?.optJSONObject("published")?.takeIf { it.optString("url").isNotBlank() }

    /** Publishing (when the server offers it), copy and share. */
    private fun more() {
        val a = artifact ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            val can = published() != null || runCatching { org.airanis.core.HarnessApi.publishing().optBoolean("enabled") }.getOrDefault(false)
            withContext(Dispatchers.Main) { if (!isFinishing) moreSheet(a, can) }
        }
    }

    private fun moreSheet(a: JSONObject, canPublish: Boolean) {
        val pub = published()
        val last = all().lastOrNull()?.optInt("n") ?: 0
        val items = mutableListOf<Sheet.Item>()
        if (pub == null && canPublish) items += Sheet.item(getString(R.string.airanis_artifact_publish), R.drawable.airanis_ic_send) { publish() }
        if (pub != null) {
            items += Sheet.item(getString(R.string.airanis_artifact_open_page), R.drawable.airanis_ic_fullscreen) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(pub.optString("url")))) }
            }
            items += Sheet.item(getString(R.string.airanis_artifact_copy_link), R.drawable.airanis_ic_copy) {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(a.optString("title"), pub.optString("url")))
                Toast.makeText(this, R.string.airanis_copied, Toast.LENGTH_SHORT).show()
            }
            if (pub.optInt("version") != last) items += Sheet.item(getString(R.string.airanis_artifact_republish, last), R.drawable.airanis_ic_refresh) { publish() }
            items += Sheet.item(getString(R.string.airanis_artifact_unpublish), R.drawable.airanis_ic_delete, danger = true) { unpublish() }
        }
        items += Sheet.item(getString(R.string.airanis_copy), R.drawable.airanis_ic_copy) { copy() }
        items += Sheet.item(getString(R.string.airanis_share), R.drawable.airanis_ic_share) { share() }
        Sheet.show(this, pub?.let { getString(R.string.airanis_artifact_published_version, it.optInt("version")) } ?: a.optString("title"), items)
    }

    /** Publishes the latest version (synced first: the server publishes what it has); the link is copied. */
    private fun publish() {
        Toast.makeText(this, R.string.airanis_artifact_publishing, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            val got = runCatching { store.sync(); org.airanis.core.HarnessApi.publish(id) }
            runCatching { store.sync() }
            withContext(Dispatchers.Main) {
                got.onSuccess { p ->
                    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(artifact?.optString("title"), p.optString("url")))
                    Toast.makeText(c(), getString(R.string.airanis_artifact_published, p.optString("url")), Toast.LENGTH_LONG).show()
                    store.get(id)?.let { artifact = it; paint() }
                }.onFailure { e ->
                    val off = (e as? org.airanis.core.ApiError)?.status == 404
                    Toast.makeText(c(), if (off) getString(R.string.airanis_artifact_publish_off) else getString(R.string.airanis_artifact_publish_failed, e.message.orEmpty()), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun unpublish() {
        lifecycleScope.launch(Dispatchers.IO) {
            val got = runCatching { org.airanis.core.HarnessApi.unpublish(id) }
            runCatching { store.sync() }
            withContext(Dispatchers.Main) {
                if (got.isSuccess) { Toast.makeText(c(), R.string.airanis_artifact_unpublished, Toast.LENGTH_SHORT).show(); store.get(id)?.let { artifact = it; paint() } }
                else Toast.makeText(c(), getString(R.string.airanis_artifact_publish_failed, got.exceptionOrNull()?.message.orEmpty()), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun load() {
        artifact = store.get(id)
        if (artifact != null) paint()
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { store.sync() }
            withContext(Dispatchers.Main) {
                val fresh = store.get(id)
                if (fresh == null) {
                    if (artifact == null) { Toast.makeText(c(), R.string.airanis_artifact_missing, Toast.LENGTH_LONG).show(); finish() }
                    return@withContext
                }
                if (editor == null && (artifact == null || fresh.optLong("updatedAt") != artifact?.optLong("updatedAt"))) {
                    artifact = fresh; paint()
                }
            }
        }
    }

    private fun c() = this

    private fun all(): List<JSONObject> = artifact?.optJSONArray("versions")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()

    private fun current(): JSONObject? = all().let { vs -> vs.firstOrNull { it.optInt("n") == shown } ?: vs.lastOrNull() }

    private fun type() = artifact?.optString("type").orEmpty().ifBlank { "html" }

    private fun paint() {
        val a = artifact ?: return
        val v = current() ?: return
        shown = v.optInt("n")
        val last = all().last().optInt("n")
        (window.decorView.findViewWithTag<android.widget.TextView>("title"))?.text = a.optString("title").ifBlank { getString(R.string.airanis_artifact) }
        caption.text = listOf(label(this, type()), getString(R.string.airanis_artifact_version, shown) +
            (if (shown == last) "" else " · " + getString(R.string.airanis_artifact_old)),
            v.optString("note"), DateUtils.getRelativeTimeSpanString(v.optLong("at")).toString(),
            published()?.let { getString(R.string.airanis_artifact_published_version, it.optInt("version")) }.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
        bar.removeAllViews()
        val previewable = type() != "code"
        if (previewable) {
            bar.addView(Ui.chip(this, getString(R.string.airanis_artifact_preview), !code) { if (code) { code = false; paint() } }, chipLp())
            bar.addView(Ui.chip(this, getString(R.string.airanis_canvas), code) { if (!code) { code = true; paint() } }, chipLp())
        }
        if (shown != last) bar.addView(Ui.chip(this, getString(R.string.airanis_artifact_restore), false) { restore(v) }, chipLp())
        body.removeAllViews()
        web?.destroy(); web = null; editor = null
        if (code || !previewable) codeView(v.optString("content")) else body.addView(webView(document(type(), v.optString("content"), a.optString("title"))), LinearLayout.LayoutParams(-1, -1))
    }

    private fun chipLp() = Ui.lp(-2).apply { marginEnd = Ui.dp(this@ArtifactActivity, 8) }

    private fun codeView(text: String) {
        val c = this
        val field = Ui.field(c, "", text).apply {
            typeface = Typeface.MONOSPACE; textSize = 13f; gravity = Gravity.TOP; minLines = 20
            setHorizontallyScrolling(true)
        }
        editor = field
        body.addView(ScrollView(c).apply { isFillViewport = true; addView(HorizontalScrollView(c).apply { isFillViewport = true; addView(field) }) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        body.addView(Ui.row(c).apply {
            setPadding(0, Ui.dp(c, 8), 0, 0)
            addView(Ui.button(c, getString(R.string.airanis_canvas_reset), false) { field.setText(text) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Ui.button(c, getString(R.string.airanis_save)) {
                val changed = field.text.toString()
                if (changed == text) return@button
                artifact?.let { store.addVersion(it, changed, getString(R.string.airanis_artifact_note_edited)) }
                shown = 0; editor = null; paint(); syncSoon()
                Toast.makeText(c, R.string.airanis_artifact_saved, Toast.LENGTH_SHORT).show()
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(c, 10) })
        }, Ui.lp())
    }

    private fun versions() {
        val vs = all().reversed()
        if (vs.isEmpty()) return
        Sheet.show(this, getString(R.string.airanis_artifact_versions), vs.map { v ->
            Sheet.item(getString(R.string.airanis_artifact_version, v.optInt("n")) + listOf(v.optString("note"),
                DateUtils.getRelativeTimeSpanString(v.optLong("at")).toString()).filter { it.isNotBlank() }.joinToString(" · ", " · "),
                R.drawable.airanis_ic_schedule, active = v.optInt("n") == shown) { shown = v.optInt("n"); paint() }
        })
    }

    private fun restore(v: JSONObject) {
        val a = artifact ?: return
        store.addVersion(a, v.optString("content"), getString(R.string.airanis_artifact_note_restored, v.optInt("n")))
        shown = 0; paint(); syncSoon()
    }

    private fun syncSoon() = lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }

    private fun copy() {
        val text = editor?.text?.toString() ?: current()?.optString("content") ?: return
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(artifact?.optString("title"), text))
        Toast.makeText(this, R.string.airanis_copied, Toast.LENGTH_SHORT).show()
    }

    /** As a file other apps open (a page in the browser, an .svg, a .md…). */
    private fun share() {
        val a = artifact ?: return
        val v = current() ?: return
        val ext = when (type()) { "html" -> "html"; "svg" -> "svg"; "markdown" -> "md"; "mermaid" -> "mmd"; else -> "txt" }
        val mime = when (type()) { "html" -> "text/html"; "svg" -> "image/svg+xml"; "markdown" -> "text/markdown"; else -> "text/plain" }
        val name = a.optString("title").ifBlank { "artifact" }.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().ifBlank { "artifact" }
        val dir = java.io.File(cacheDir, "airanis-exports").apply { mkdirs() }
        val file = java.io.File(dir, "$name.$ext").apply { writeText(v.optString("content")) }
        org.airanis.core.ConversationExport.share(this, file, mime)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun webView(html: String): WebView = WebView(this).apply {
        web = this
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = false
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.setGeolocationEnabled(false)
        setBackgroundColor(Color.WHITE)
        background = Ui.round(Color.WHITE, 14f, this@ArtifactActivity)
        clipToOutline = true
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url
                val allowed = url.scheme == "https" && url.host in CDN_HOSTS
                return if (allowed) null else WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                // A link out of the page opens in the browser, never in the preview.
                if (request.url.scheme == "https") runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                return true
            }
        }
        loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
    }

    override fun onDestroy() { web?.destroy(); super.onDestroy() }

    companion object {
        const val EXTRA_ID = "artifact_id"
        const val EXTRA_VERSION = "artifact_version"
        private val CDN_HOSTS = setOf("cdnjs.cloudflare.com", "cdn.jsdelivr.net", "unpkg.com", "fonts.googleapis.com", "fonts.gstatic.com")
        private const val CDN = "https://cdnjs.cloudflare.com https://cdn.jsdelivr.net https://unpkg.com"
        private const val CSP = "default-src 'none'; script-src 'unsafe-inline' 'unsafe-eval' $CDN; style-src 'unsafe-inline' $CDN https://fonts.googleapis.com; " +
            "font-src data: $CDN https://fonts.gstatic.com; img-src data: blob: $CDN; media-src data: blob:; connect-src 'none'; form-action 'none'; base-uri 'none'"
        private const val BASE_CSS = "body{font:15px/1.55 system-ui,sans-serif;margin:16px;color:#1d1b2e;background:#fff}img,svg{max-width:100%}pre{overflow:auto}"

        fun open(c: Context, id: String, version: Int = 0) =
            c.startActivity(Intent(c, ArtifactActivity::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_VERSION, version))

        fun label(c: Context, type: String): String = c.getString(when (type) {
            "svg" -> R.string.airanis_artifact_svg; "mermaid" -> R.string.airanis_artifact_mermaid
            "markdown" -> R.string.airanis_artifact_markdown; "code" -> R.string.airanis_canvas; else -> R.string.airanis_artifact_html
        })

        private fun esc(s: String) = android.text.Html.escapeHtml(s)

        /** A self-contained page for the preview, with the app's CSP in it. */
        fun document(type: String, content: String, title: String): String {
            val meta = "<meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><meta http-equiv=\"Content-Security-Policy\" content=\"$CSP\">"
            return when (type) {
                "svg" -> "<!doctype html><html><head>$meta<title>${esc(title)}</title><style>$BASE_CSS body{display:grid;place-items:center;min-height:90vh}</style></head><body>$content</body></html>"
                "mermaid" -> "<!doctype html><html><head>$meta<title>${esc(title)}</title><style>$BASE_CSS</style></head><body><pre class=\"mermaid\">${esc(content)}</pre>" +
                    "<script src=\"https://cdn.jsdelivr.net/npm/mermaid@10.9.1/dist/mermaid.min.js\"></script><script>mermaid.initialize({startOnLoad:true,securityLevel:'strict'});</script></body></html>"
                "markdown" -> "<!doctype html><html><head>$meta<title>${esc(title)}</title><style>$BASE_CSS body{max-width:760px;margin:24px auto;padding:0 16px}</style></head><body><div id=\"d\"></div>" +
                    "<textarea id=\"s\" hidden>${esc(content)}</textarea><script src=\"https://cdn.jsdelivr.net/npm/marked@12.0.2/marked.min.js\"></script>" +
                    "<script>document.getElementById('d').innerHTML=marked.parse(document.getElementById('s').value);</script></body></html>"
                else -> {
                    val head = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(content)
                    val html = Regex("<html[^>]*>", RegexOption.IGNORE_CASE).find(content)
                    when {
                        head != null -> content.replaceRange(head.range.last + 1, head.range.last + 1, meta)
                        html != null -> content.replaceRange(html.range.last + 1, html.range.last + 1, "<head>$meta</head>")
                        else -> "<!doctype html><html><head>$meta<title>${esc(title)}</title><style>$BASE_CSS</style></head><body>$content</body></html>"
                    }
                }
            }
        }

        /** The card of an "artifact" widget, under an answer: title, kind, version, and Open. */
        fun card(c: Context, data: JSONObject): android.view.View = Ui.listRow(c,
            c.getString(R.string.airanis_artifact_open),
            listOf(label(c, data.optString("type")), c.getString(R.string.airanis_artifact_version, data.optInt("version", 1)),
                if (data.optInt("lines") > 0) c.resources.getQuantityString(R.plurals.airanis_artifact_lines, data.optInt("lines"), data.optInt("lines")) else "")
                .filter { it.isNotBlank() }.joinToString(" · ")) {
            open(c, data.optString("id"), data.optInt("version"))
        }

        /** Keeps a block of code of an answer as an artifact, then opens it. */
        fun keep(a: Activity, lang: String, code: String) {
            val store = ArtifactStore(a)
            val type = ArtifactStore.typeOf(lang, code)
            val title = Regex("(?is)<title>(.*?)</title>").find(code)?.groupValues?.get(1)?.trim()?.take(120)
                ?: Regex("(?m)^#\\s+(.+)$").find(code)?.groupValues?.get(1)?.trim()?.take(120)
                ?: a.getString(R.string.airanis_artifact_from_code, lang.ifBlank { label(a, type) })
            val id = store.create(title, type, code, a.getString(R.string.airanis_artifact_note_kept))
            (a as? AppCompatActivity)?.lifecycleScope?.launch(Dispatchers.IO) { runCatching { store.sync() } }
            open(a, id)
        }
    }
}
