package org.airanis.core

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The tool run_code of local mode: the model writes JavaScript, a hidden page runs it apart (assets/airanis/run.html, the
 * web app's own): no site of its own, no network, no file, nothing of the app, stopped after [SECONDS]. All it gets are the
 * texts given to it ([filesOf]).
 */
object RunCode {
    private const val SECONDS = 10

    private fun prefs(c: Context) = c.getSharedPreferences("airanis_local", Context.MODE_PRIVATE)
    fun enabled(c: Context) = prefs(c).getBoolean("code", true)
    fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean("code", on).apply()

    val spec get() = LocalLlm.ToolSpec("run_code", "Runs JavaScript on this phone, apart from everything (no network, no import, $SECONDS seconds): exact calculations, dates, sorting and counting, " +
        "going through the files of the conversation. The code is the body of an async function: return the result, or console.log it. `files` gives the text of the conversation's files by name. " +
        "show({type: \"chart\", title, data: {kind: \"line\" | \"bar\", labels: [], series: [{name, values: []}]}}) or show({type: \"table\", title, data: {columns: [], rows: [[]]}}) draws it for the person.",
        JSONObject().put("type", "object").put("properties", JSONObject().put("code", JSONObject().put("type", "string").put("description", "The JavaScript")))
            .put("required", org.json.JSONArray(listOf("code"))))

    /** The files read in a conversation (the <document name="…">text</document> blocks of its messages): name to text. */
    fun filesOf(messages: List<Message>): Map<String, String> = messages.flatMap { m ->
        Regex("<document name=\"([^\"]*)\"[^>]*>\\n?([\\s\\S]*?)\\n?</document>").findAll(m.modelContent()).map { it.groupValues[1] to it.groupValues[2] } }.toMap()

    /** Blocking, never on the main thread. What the model reads of the run; [show] gets what the code draws. */
    fun run(c: Context, code: String, files: Map<String, String>, call: LocalCall?, show: (Widget) -> Unit): String {
        require(code.isNotBlank()) { "code missing" }
        val r = execute(c.applicationContext, code, files, call)
        val widgets = r.optJSONArray("widgets")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
            .map { Widget(UUID.randomUUID().toString().take(12), it.optString("type"), it.optString("title"), it.optJSONObject("data") ?: JSONObject()) }
        widgets.forEach(show)
        val said = listOfNotNull(r.optString("printed").trim().takeIf { it.isNotEmpty() }?.let { "Printed:\n$it" },
            r.optString("value").takeIf { it.isNotEmpty() }?.let { "Returned:\n$it" },
            widgets.takeIf { it.isNotEmpty() }?.joinToString(", ", "Shown to the person: ", ".") { it.title.ifBlank { it.type } })
        if (!r.optBoolean("ok")) error((listOf(r.optString("error").ifBlank { "it failed" }) + said).joinToString("\n\n"))
        return said.joinToString("\n\n").ifEmpty { "Done, without a result: return a value, or console.log it." }
    }

    private class Bridge(val id: String, val done: CompletableFuture<JSONObject>) {
        @JavascriptInterface fun done(json: String) {
            runCatching { JSONObject(json) }.getOrNull()?.takeIf { it.optString("id") == id }?.let(done::complete)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun execute(c: Context, code: String, files: Map<String, String>, call: LocalCall?): JSONObject {
        val main = Handler(Looper.getMainLooper())
        val id = UUID.randomUUID().toString()
        val done = CompletableFuture<JSONObject>()
        val page = c.assets.open("airanis/run.html").bufferedReader().use { it.readText() }
        val job = JSONObject().put("id", id).put("code", code).put("files", JSONObject(files)).put("seconds", SECONDS).toString()
            .replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        var web: WebView? = null
        main.post {
            runCatching {
                web = WebView(c).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = false; settings.allowFileAccess = false; settings.allowContentAccess = false; settings.blockNetworkLoads = true
                    addJavascriptInterface(Bridge(id, done), "AiranisRun")
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                            if (request.url.scheme == "http" || request.url.scheme == "https") WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0))) else null
                        override fun onPageFinished(view: WebView, url: String?) = view.evaluateJavascript("run($job)", null)
                        // Too much memory: Android ends the page's process, never the app's.
                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            done.complete(JSONObject().put("error", "stopped: it used too much memory")); return true
                        }
                    }
                    loadDataWithBaseURL(null, page, "text/html", "utf-8", null)
                }
            }.onFailure { done.completeExceptionally(IllegalStateException("this phone cannot run code: ${it.message}")) }
        }
        try {
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(SECONDS + 10L)
            while (System.nanoTime() < end) {
                call?.check()
                try { return done.get(200, TimeUnit.MILLISECONDS) }
                catch (e: TimeoutException) { /* the person may have stopped the answer */ }
                catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
            }
            return JSONObject().put("error", "this phone did not run it")
        } finally { main.post { runCatching { web?.destroy() } } }
    }
}
