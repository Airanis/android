package org.airanis.core

import android.content.Context
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Timeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * The language models of local mode (no server): the phone's own (LocalModel), or a third-party API the person gives
 * in Settings (an OpenAI-compatible address, such as OpenAI, Mistral, OpenRouter or an Ollama on the home network, or
 * Claude's API), called straight from the phone. Address, model and key are CloudApi's (the key sealed on the phone).
 */
object LocalLlm {
    data class ToolSpec(val name: String, val description: String, val parameters: JSONObject)
    data class ToolUse(val id: String, val name: String, val arguments: JSONObject)

    sealed class Turn {
        data class User(val text: String, val images: List<String> = emptyList()) : Turn()
        data class Assistant(val text: String, val calls: List<ToolUse> = emptyList()) : Turn()
        data class Result(val id: String, val name: String, val content: String) : Turn()
    }

    class Reply(val text: String, val calls: List<ToolUse>)

    interface Provider {
        val label: String
        val tools: Boolean            // can call the app's tools
        val leavesPhone: Boolean      // what it reads goes out (anonymized first when the person wants)
        fun round(system: String, turns: List<Turn>, tools: List<ToolSpec>, temperature: Double?, call: LocalCall, onText: (String) -> Unit): Reply
    }

    /** The one this message uses: the API when it is on and filled in, else the phone's model (null: none yet). */
    /** Who answers without a server: [LocalModel.ALWAYS] the phone, [LocalModel.NEVER] the API, [LocalModel.OFFLINE] the API
     *  and, without a network, the phone; null: nobody yet. What is missing leaves its place to the other. */
    fun source(c: Context): String? = when {
        CloudApi.active(c) -> if (LocalModel.ready(c)) LocalModel.mode else LocalModel.NEVER
        LocalModel.ready(c) -> LocalModel.ALWAYS
        else -> null
    }

    /** The next answer is the API's. */
    fun byApi(c: Context): Boolean = when (source(c)) {
        LocalModel.NEVER -> true
        LocalModel.OFFLINE -> Net.online(c)
        else -> false
    }

    fun provider(c: Context): Provider? = when {
        byApi(c) -> if (CloudApi.isClaude(CloudApi.url(c))) Claude(CloudApi.url(c), CloudApi.model(c).ifBlank { CLAUDE_DEFAULT }, CloudApi.key(c))
            else OpenAi(CloudApi.url(c), CloudApi.model(c), CloudApi.key(c))
        LocalModel.ready(c) -> Phone(c)
        else -> null
    }

    const val CLAUDE_DEFAULT = "claude-opus-5-5"

    val http: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS).build()
    }

    private fun mediaType(b64: String) = when {
        b64.startsWith("iVBOR") -> "image/png"
        b64.startsWith("UklGR") -> "image/webp"
        b64.startsWith("R0lGOD") -> "image/gif"
        else -> "image/jpeg"
    }

    /** HTTPS with a post-quantum key exchange only (PqTls), unless the person turned it off. */
    private val pqHttp: OkHttpClient by lazy { PqTls.client(http) }

    /** Sends [req] through [call] (so Stop cuts it) and gives each SSE "data:" payload to [onData]. */
    private fun sse(req: Request, call: LocalCall, onData: (event: String, data: String) -> Unit) {
        val pq = req.url.isHttps && LocalHarness.postQuantum(Airanis.context)
        val real = (if (pq) pqHttp else http).newCall(req)
        call.attach(real)
        val response = try { real.execute() } catch (e: IOException) {
            // A refused handshake: Android's TLS says SSLException, Bouncy Castle's a TlsException (fatal alert).
            if (!pq || call.isCanceled() || (e !is javax.net.ssl.SSLException && e !is org.bouncycastle.tls.TlsException)) throw e
            throw IOException(Airanis.context.getString(R.string.airanis_local_pq_refused, req.url.host), e)
        }
        response.use { r ->
            if (!r.isSuccessful) {
                val body = r.body?.string().orEmpty()
                val detail = runCatching { JSONObject(body).let { j -> j.optJSONObject("error")?.optString("message") ?: j.optString("error") ?: j.optString("detail") } }
                    .getOrNull()?.takeIf { it.isNotBlank() } ?: body.take(300)
                throw ApiError(r.code, "HTTP ${r.code}: $detail")
            }
            val source = r.body!!.source()
            var event = ""
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                when {
                    line.startsWith("event:") -> event = line.substring(6).trim()
                    line.startsWith("data:") -> { val d = line.substring(5).trim(); if (d == "[DONE]") return; onData(event, d) }
                    line.isBlank() -> event = ""
                }
            }
        }
    }

    /** Blocking: the models the API at [url] offers this [key] for chatting, the newest first. Nothing else is sent: a
     *  way to check an address and a key. [ApiError] when it refuses. */
    fun models(url: String, key: String): List<String> {
        val claude = CloudApi.isClaude(url)
        val base = url.trim().trimEnd('/').removeSuffix("/chat/completions").removeSuffix("/messages")
        val req = Request.Builder().url(if (claude) base.removeSuffix("/v1") + "/v1/models?limit=100" else "$base/models").apply {
            if (claude) header("x-api-key", key).header("anthropic-version", "2023-06-01")
            else if (key.isNotBlank()) header("Authorization", "Bearer $key")
        }.build()
        val pq = req.url.isHttps && LocalHarness.postQuantum(Airanis.context)
        val client = (if (pq) pqHttp else http).newBuilder().readTimeout(30, TimeUnit.SECONDS).build()
        val response = try { client.newCall(req).execute() } catch (e: IOException) {
            if (!pq || (e !is javax.net.ssl.SSLException && e !is org.bouncycastle.tls.TlsException)) throw e
            throw IOException(Airanis.context.getString(R.string.airanis_local_pq_refused, req.url.host), e)
        }
        val body = response.use { r -> if (!r.isSuccessful) throw ApiError(r.code, "HTTP ${r.code}"); r.body!!.string() }
        val list = runCatching { JSONObject(body).optJSONArray("data") }.getOrNull() ?: throw ApiError(200, "HTTP 200")
        return (0 until list.length()).mapNotNull { list.optJSONObject(it) }.filter { it.optString("id").isNotBlank() }
            .sortedByDescending { it.optLong("created") }.map { it.optString("id") }.distinct().filterNot { NOT_CHAT.containsMatchIn(it) }
    }
    private val NOT_CHAT = Regex("embed|whisper|tts|transcribe|moderation|dall-e|image|audio|realtime|sora|rerank|\\bocr\\b|bge-", RegexOption.IGNORE_CASE)

    // ---- OpenAI-compatible ------------------------------------------------------------------------------------

    class OpenAi(private val url: String, private var model: String, private val key: String) : Provider {
        override val label get() = "${runCatching { java.net.URI(url).host }.getOrNull().orEmpty()} · $model"

        /** No model given: the first one GET /models lists, kept in the settings (shown there, and asked once). */
        private fun pickModel() {
            if (model.isNotBlank()) return
            val base = url.trimEnd('/').removeSuffix("/chat/completions")
            val req = Request.Builder().url("$base/models").apply { if (key.isNotBlank()) header("Authorization", "Bearer $key") }.build()
            val pq = req.url.isHttps && LocalHarness.postQuantum(Airanis.context)
            val id = (if (pq) pqHttp else http).newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw IOException(Airanis.context.getString(R.string.airanis_local_model_unlisted, r.code))
                runCatching { JSONObject(r.body!!.string()).optJSONArray("data")?.optJSONObject(0)?.optString("id") }.getOrNull()
            }
            if (id.isNullOrBlank()) throw IOException(Airanis.context.getString(R.string.airanis_local_model_unlisted, 200))
            model = id
            CloudApi.setModel(Airanis.context, id)
        }
        override val tools = true
        override val leavesPhone = true
        private var toolsRefused = false

        private fun endpoint() = url.trimEnd('/').let { if (it.endsWith("/chat/completions")) it else "$it/chat/completions" }

        override fun round(system: String, turns: List<Turn>, tools: List<ToolSpec>, temperature: Double?, call: LocalCall, onText: (String) -> Unit): Reply {
            val messages = JSONArray().put(JSONObject().put("role", "system").put("content", system))
            for (t in turns) messages.put(when (t) {
                is Turn.User -> JSONObject().put("role", "user").put("content", if (t.images.isEmpty()) t.text else JSONArray().apply {
                    put(JSONObject().put("type", "text").put("text", t.text))
                    t.images.forEach { put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:${mediaType(it)};base64,$it"))) }
                })
                is Turn.Assistant -> JSONObject().put("role", "assistant").put("content", t.text).apply {
                    if (t.calls.isNotEmpty()) put("tool_calls", JSONArray().apply { t.calls.forEach { u ->
                        put(JSONObject().put("id", u.id).put("type", "function").put("function", JSONObject().put("name", u.name).put("arguments", u.arguments.toString())))
                    } })
                }
                is Turn.Result -> JSONObject().put("role", "tool").put("tool_call_id", t.id).put("content", t.content)
            })
            pickModel()
            val withTools = tools.isNotEmpty() && !toolsRefused
            val body = JSONObject().put("model", model).put("messages", messages).put("stream", true)
            if (withTools) body.put("tools", JSONArray().apply { tools.forEach { s ->
                put(JSONObject().put("type", "function").put("function", JSONObject().put("name", s.name).put("description", s.description).put("parameters", s.parameters)))
            } })
            temperature?.let { body.put("temperature", it) }
            val req = Request.Builder().url(endpoint()).post(body.toString().toRequestBody(Gateway.JSON))
                .apply { if (key.isNotBlank()) header("Authorization", "Bearer $key") }.build()
            val text = StringBuilder()
            val calls = sortedMapOf<Int, Triple<StringBuilder, StringBuilder, StringBuilder>>()   // index → (id, name, arguments)
            try {
                sse(req, call) { _, data ->
                    val j = runCatching { JSONObject(data) }.getOrNull() ?: return@sse
                    j.optJSONObject("error")?.let { throw IOException(it.optString("message").ifBlank { it.toString() }) }
                    val delta = j.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: return@sse
                    delta.optString("content").takeIf { it.isNotEmpty() && !delta.isNull("content") }?.let { text.append(it); onText(it) }
                    val tc = delta.optJSONArray("tool_calls") ?: return@sse
                    for (i in 0 until tc.length()) {
                        val d = tc.optJSONObject(i) ?: continue
                        val slot = calls.getOrPut(d.optInt("index", i)) { Triple(StringBuilder(), StringBuilder(), StringBuilder()) }
                        d.optString("id").takeIf { it.isNotEmpty() && !d.isNull("id") }?.let { slot.first.setLength(0); slot.first.append(it) }
                        d.optJSONObject("function")?.let { f ->
                            f.optString("name").takeIf { it.isNotEmpty() && !f.isNull("name") }?.let { slot.second.append(it) }
                            f.optString("arguments").takeIf { !f.isNull("arguments") }?.let { slot.third.append(it) }
                        }
                    }
                }
            } catch (e: ApiError) {
                // A server that does not take tools (some local models): once more without them, for this provider.
                if (withTools && e.status in 400..422 && text.isEmpty() && e.message.orEmpty().contains("tool", true)) {
                    toolsRefused = true
                    return round(system, turns, emptyList(), temperature, call, onText)
                }
                throw e
            }
            return Reply(text.toString(), calls.values.filter { it.second.isNotEmpty() }.mapIndexed { i, (id, name, args) ->
                ToolUse(id.toString().ifBlank { "call_$i" }, name.toString(), runCatching { JSONObject(args.toString().ifBlank { "{}" }) }.getOrElse { JSONObject() })
            })
        }
    }

    // ---- Claude ---------------------------------------------------------------------------------------------------

    class Claude(private val url: String, private val model: String, private val key: String) : Provider {
        override val label get() = "Claude · $model"
        override val tools = true
        override val leavesPhone = true

        private fun endpoint() = url.trimEnd('/').let { when {
            it.endsWith("/v1/messages") -> it
            it.endsWith("/v1") -> "$it/messages"
            else -> "$it/v1/messages"
        } }

        override fun round(system: String, turns: List<Turn>, tools: List<ToolSpec>, temperature: Double?, call: LocalCall, onText: (String) -> Unit): Reply {
            val messages = JSONArray()
            fun add(role: String, blocks: JSONArray) {
                if (blocks.length() == 0) return
                val last = if (messages.length() > 0) messages.getJSONObject(messages.length() - 1) else null
                if (last?.optString("role") == role) { val c = last.getJSONArray("content"); for (i in 0 until blocks.length()) c.put(blocks.get(i)) }
                else messages.put(JSONObject().put("role", role).put("content", blocks))
            }
            for (t in turns) when (t) {
                is Turn.User -> add("user", JSONArray().apply {
                    t.images.forEach { put(JSONObject().put("type", "image").put("source", JSONObject().put("type", "base64").put("media_type", mediaType(it)).put("data", it))) }
                    if (t.text.isNotBlank()) put(JSONObject().put("type", "text").put("text", t.text))
                })
                is Turn.Assistant -> add("assistant", JSONArray().apply {
                    if (t.text.isNotBlank()) put(JSONObject().put("type", "text").put("text", t.text))
                    t.calls.forEach { put(JSONObject().put("type", "tool_use").put("id", it.id).put("name", it.name).put("input", it.arguments)) }
                })
                is Turn.Result -> add("user", JSONArray().put(JSONObject().put("type", "tool_result").put("tool_use_id", t.id).put("content", t.content)))
            }
            // The conversation starts with the person; an answer kept from earlier would be refused first.
            while (messages.length() > 0 && messages.getJSONObject(0).optString("role") != "user") messages.remove(0)
            val body = JSONObject().put("model", model).put("max_tokens", 8192).put("stream", true).put("messages", messages)
            if (system.isNotBlank()) body.put("system", system)
            if (tools.isNotEmpty()) body.put("tools", JSONArray().apply { tools.forEach { s ->
                put(JSONObject().put("name", s.name).put("description", s.description).put("input_schema", s.parameters))
            } })
            val req = Request.Builder().url(endpoint()).post(body.toString().toRequestBody(Gateway.JSON))
                .header("x-api-key", key).header("anthropic-version", "2023-06-01").build()
            val text = StringBuilder()
            val blocks = sortedMapOf<Int, Triple<String, String, StringBuilder>>()     // index → (id, name, input JSON)
            sse(req, call) { _, data ->
                val j = runCatching { JSONObject(data) }.getOrNull() ?: return@sse
                when (j.optString("type")) {
                    "content_block_start" -> j.optJSONObject("content_block")?.takeIf { it.optString("type") == "tool_use" }?.let {
                        blocks[j.optInt("index")] = Triple(it.optString("id"), it.optString("name"), StringBuilder())
                    }
                    "content_block_delta" -> j.optJSONObject("delta")?.let { d ->
                        when (d.optString("type")) {
                            "text_delta" -> d.optString("text").takeIf { it.isNotEmpty() }?.let { text.append(it); onText(it) }
                            "input_json_delta" -> { blocks[j.optInt("index")]?.third?.append(d.optString("partial_json")) }
                            else -> {}
                        }
                    }
                    "error" -> throw IOException(j.optJSONObject("error")?.optString("message") ?: data)
                }
            }
            return Reply(text.toString(), blocks.values.map { (id, name, input) ->
                ToolUse(id, name, runCatching { JSONObject(input.toString().ifBlank { "{}" }) }.getOrElse { JSONObject() })
            })
        }
    }

    // ---- the phone's model ------------------------------------------------------------------------------------

    class Phone(private val c: Context) : Provider {
        private companion object { const val RESULT_MAX = 1800 }
        override val label get() = c.getString(R.string.airanis_local_model)
        override val tools = true                       // written in its text (ToolText)
        override val leavesPhone = false

        override fun round(system: String, turns: List<Turn>, tools: List<ToolSpec>, temperature: Double?, call: LocalCall, onText: (String) -> Unit): Reply {
            val history = turns.mapNotNull { t -> when (t) {
                is Turn.User -> Message("user", t.text, images = t.images)
                is Turn.Assistant -> Message("assistant", (t.text + t.calls.joinToString("") { "\n" + ToolText.call(it) }).trim())
                is Turn.Result -> Message("user", ToolText.result(t, RESULT_MAX))
            } }
            val text = StringBuilder()
            val reader = ToolText.Reader(tools.map { it.name }.toSet())
            val repeats = ToolText.Repeats()
            fun put(s: String) { if (s.isNotEmpty()) { text.append(s); onText(s) } }
            fun show(s: String) = put(repeats.feed(s))
            val instructions = if (tools.isEmpty()) system else system + "\n\n" + ToolText.instructions(tools)
            var failure: Throwable? = null
            var extra = 0
            runBlocking {
                val job = launch {
                    try {
                        LocalModel.answer(c, instructions, history, onLoading = {}, temperature = (temperature ?: 0.7).toFloat().let { if (tools.isEmpty()) it else minOf(it, 0.1f) }) {
                            if (repeats.stuck) coroutineContext[Job]?.cancel()
                            else if (tools.isEmpty()) show(it)
                            else if (!reader.complete) show(reader.feed(it))
                            // The call is whole: the model mostly stops there by itself. Cut only if it goes on, since
                            // MediaPipe never gives back the memory of a model whose answer was cancelled.
                            else if (++extra > 40) coroutineContext[Job]?.cancel()
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { failure = e }
                }
                call.attach(job)
                job.join()
            }
            failure?.let { throw it }
            if (tools.isEmpty()) { put(repeats.finish()); return Reply(text.toString(), emptyList()) }
            val (rest, use) = reader.finish()
            show(rest); put(repeats.finish())
            return Reply(text.toString(), listOfNotNull(use))
        }
    }
}

/**
 * What the chat screen holds to stop an answer of local mode: cancels the request being read (an API) or the phone
 * model's generation. An okhttp3.Call so the screens keep the one way of stopping they have for the server.
 */
class LocalCall : okhttp3.Call {
    @Volatile private var cancelled = false
    @Volatile private var http: okhttp3.Call? = null
    @Volatile private var job: Job? = null

    fun attach(c: okhttp3.Call) { http = c; if (cancelled) c.cancel() }
    fun attach(j: Job) { job = j; if (cancelled) j.cancel() }
    fun check() { if (cancelled) throw IOException("Canceled") }

    override fun cancel() { cancelled = true; http?.cancel(); job?.cancel() }
    override fun isCanceled() = cancelled
    override fun request(): Request = Request.Builder().url("http://localhost/").build()
    override fun execute(): Response = throw UnsupportedOperationException()
    override fun enqueue(responseCallback: Callback) = throw UnsupportedOperationException()
    override fun isExecuted() = true
    override fun timeout(): Timeout = Timeout.NONE
    override fun clone(): okhttp3.Call = LocalCall()
}

/** What left the phone in local mode (Settings › Local mode › What was sent): the last 100 requests, as sent. */
object Outgoing {
    private const val KEEP = 100
    private fun file(c: Context) = File(c.filesDir, "airanis-outgoing.jsonl")

    @Synchronized
    fun log(c: Context, where: String, anonymized: Boolean, hidden: Int, text: String) {
        val f = file(c)
        val lines = (if (f.isFile) f.readLines() else emptyList()).takeLast(KEEP - 1) +
            JSONObject().put("at", System.currentTimeMillis()).put("to", where).put("anonymized", anonymized)
                .put("hidden", hidden).put("text", text.takeLast(6000)).toString()
        f.writeText(lines.joinToString("\n", postfix = "\n"))
    }

    fun entries(c: Context): List<JSONObject> = file(c).takeIf { it.isFile }?.readLines().orEmpty()
        .mapNotNull { runCatching { JSONObject(it) }.getOrNull() }.reversed()

    fun clear(c: Context) { file(c).delete() }
}
