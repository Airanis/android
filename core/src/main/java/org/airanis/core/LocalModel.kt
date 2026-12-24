package org.airanis.core

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import com.google.mediapipe.tasks.genai.llminference.GraphOptions
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import com.google.mediapipe.tasks.genai.llminference.PromptTemplates
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The phone's own language model: answers without a network (or always, if the person wants), text only. In
 * local mode it calls the phone's tools too (ToolText).
 * The gateway offers it as the model "phone-llm" ([updates] models: a MediaPipe .task file such as Gemma 3n); the
 * phone downloads it once with Android's download manager (it goes on with the screen off and resumes after a
 * cut), into the app's own storage. Runs on the GPU when the phone allows it, else on the CPU.
 */
object LocalModel {
    const val NAME = "phone-llm"
    const val NEVER = "never"
    const val OFFLINE = "offline"
    const val ALWAYS = "always"
    private const val MAX_TOKENS = 4096
    const val PROMPT_CHARS = 8000            // ~3 characters a token; the rest is for the answer

    private val lock = Mutex()
    private var engine: LlmInference? = null
    @Volatile private var session: LlmInferenceSession? = null

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("airanis_local_model", Context.MODE_PRIVATE)
    private fun dir(c: Context) = File(c.getExternalFilesDir(null) ?: c.filesDir, "models").apply { mkdirs() }
    fun file(c: Context) = File(dir(c), "$NAME.task")
    private fun partial(c: Context) = File(dir(c), "$NAME.task.dl")
    fun ready(c: Context) = file(c).length() > 0

    /** When the chat answers on the phone: [NEVER], [OFFLINE] (default: when there is no network) or [ALWAYS]. */
    var mode: String
        get() = prefs(Airanis.context).getString("mode", OFFLINE) ?: OFFLINE
        set(v) = prefs(Airanis.context).edit().putString("mode", v).apply()

    /** Whether the next answer is the phone's. */
    fun answersHere(c: Context): Boolean = !Airanis.config.local && ready(c) && when (mode) {
        ALWAYS -> true
        OFFLINE -> !Net.online(c)
        else -> false
    }

    // ---- download ----------------------------------------------------------------------------------------------

    data class Offer(val size: Long)

    /** Blocking: the model the gateway offers, or null. */
    fun offer(): Offer? = runCatching {
        val items = Gateway.json(Gateway.request("/app/models")).optJSONArray("items") ?: return null
        (0 until items.length()).map { items.getJSONObject(it) }.firstOrNull { it.optString("name") == NAME }?.let { Offer(it.optLong("size")) }
    }.getOrNull()

    private fun downloads(c: Context) = c.getSystemService(DownloadManager::class.java)

    /** Download state: null when none, else (percent or -1, failed). */
    fun progress(c: Context): Pair<Int, Boolean>? {
        val id = prefs(c).getLong("download", -1).takeIf { it >= 0 } ?: return null
        return downloads(c).query(DownloadManager.Query().setFilterById(id))?.use { cur ->
            if (!cur.moveToFirst()) return null
            val status = cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val got = cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    prefs(c).edit().remove("download").apply()
                    partial(c).renameTo(file(c))
                    null
                }
                DownloadManager.STATUS_FAILED -> { prefs(c).edit().remove("download").apply(); partial(c).delete(); 0 to true }
                else -> (if (total > 0) (got * 100 / total).toInt() else -1) to false
            }
        }
    }

    /** Blocking (network): asks the gateway for a 24 h link, then hands it to the download manager. */
    fun download(c: Context, title: String) {
        val link = Gateway.json(Gateway.request("/app/models/$NAME/link")).getString("url")
        partial(c).delete()
        val request = DownloadManager.Request(Uri.parse(Airanis.config.gatewayUrl + link))
            .setTitle(title)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationUri(Uri.fromFile(partial(c)))
            .setAllowedOverMetered(true)
        prefs(c).edit().putLong("download", downloads(c).enqueue(request)).apply()
    }

    /** Local mode, no server to offer one: a .task file at an address the person gives, with the download manager. */
    fun downloadFrom(c: Context, url: String, title: String) {
        partial(c).delete()
        val request = DownloadManager.Request(Uri.parse(url.trim()))
            .setTitle(title)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationUri(Uri.fromFile(partial(c)))
            .setAllowedOverMetered(true)
        prefs(c).edit().putLong("download", downloads(c).enqueue(request)).apply()
    }

    /** Blocking: copies a .task file the person picked (Files, a USB key…) into the app's storage. [progress]: percent. */
    fun importFrom(c: Context, uri: Uri, progress: (Int) -> Unit) {
        release()
        val total = runCatching { c.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L
        val out = partial(c)
        try {
            c.contentResolver.openInputStream(uri)!!.use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(1 shl 20)
                    var done = 0L; var shown = -1
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        o.write(buf, 0, n); done += n
                        if (total > 0) (done * 100 / total).toInt().let { if (it != shown) { shown = it; progress(it) } }
                    }
                }
            }
            check(out.length() > 0) { "empty file" }
            file(c).delete()
            check(out.renameTo(file(c))) { "cannot keep the file" }
        } finally { out.delete() }
    }

    fun delete(c: Context) {
        release()
        prefs(c).getLong("download", -1).takeIf { it >= 0 }?.let { downloads(c).remove(it) }
        prefs(c).edit().remove("download").apply()
        partial(c).delete(); file(c).delete()
    }

    fun release() {
        runCatching { session?.cancelGenerateResponseAsync() }
        runCatching { engine?.close() }
        engine = null
    }

    // ---- answering ---------------------------------------------------------------------------------------------

    private suspend fun engine(c: Context): LlmInference = lock.withLock {
        engine ?: run {
            fun build(backend: LlmInference.Backend) = LlmInference.createFromOptions(c.applicationContext,
                LlmInference.LlmInferenceOptions.builder().setModelPath(file(c).absolutePath)
                    .setMaxTokens(MAX_TOKENS).setPreferredBackend(backend).build())
            runCatching { build(LlmInference.Backend.GPU) }.getOrElse { build(LlmInference.Backend.CPU) }
        }.also { engine = it }
    }

    /** The conversation in Gemma's turn format (system text before the first user turn), the latest turns that fit. */
    fun prompt(system: String, messages: List<Message>): String {
        val turns = messages.filter { (it.role == "user" || it.role == "assistant") && it.content.isNotBlank() }
        val room = (PROMPT_CHARS - system.length).coerceAtLeast(PROMPT_CHARS / 4)      // for one message
        val kept = ArrayDeque<Message>()
        var size = system.length
        for (m in turns.asReversed()) {
            if (kept.isNotEmpty() && size + m.content.length > PROMPT_CHARS) break
            kept.addFirst(m); size += minOf(m.content.length, room)
        }
        // The system text goes with the person's words: never without them.
        while (kept.size > 1 && kept.first().role != "user") kept.removeFirst()
        return buildString {
            kept.forEachIndexed { i, m ->
                append(if (m.role == "user") "<start_of_turn>user\n" else "<start_of_turn>model\n")
                if (i == 0 && m.role == "user" && system.isNotBlank()) append(system.trim()).append("\n\n")
                append(m.content.takeLast(room).trim()).append("<end_of_turn>\n")
            }
            append("<start_of_turn>model\n")
        }
    }

    /** Streams the answer to [onText] (pieces); cancellable. [onLoading]: the model is being loaded (a few seconds). */
    suspend fun answer(c: Context, system: String, messages: List<Message>, onLoading: () -> Unit,
                       temperature: Float = 0.7f, onText: (String) -> Unit) {
        check(ready(c)) { "no model on this phone" }
        if (engine == null) onLoading()
        val llm = engine(c)
        val s = LlmInferenceSession.createFromOptions(llm, LlmInferenceSession.LlmInferenceSessionOptions.builder()
            .setTemperature(temperature).setTopK(if (temperature < 0.2f) 1 else 40).setTopP(0.95f)
            .setGraphOptions(GraphOptions.builder().setEnableVisionModality(false).build())
            .setPromptTemplates(PromptTemplates.builder().setUserPrefix("").setUserSuffix("").setModelPrefix("")
                .setModelSuffix("").setSystemPrefix("").setSystemSuffix("").build())
            .build())
        session = s
        var writing: java.util.concurrent.Future<String>? = null
        try {
            s.addQueryChunk(prompt(system, messages))
            suspendCancellableCoroutine { cont ->
                val future = s.generateResponseAsync { partial, done ->
                    if (!partial.isNullOrEmpty()) onText(partial)
                    if (done && cont.isActive) cont.resume(Unit)
                }
                writing = future
                future.addListener({ runCatching { future.get() }.exceptionOrNull()?.let { if (cont.isActive) cont.resumeWithException(it) } }, Runnable::run)
                cont.invokeOnCancellation { runCatching { s.cancelGenerateResponseAsync() } }
            }
        } finally {
            session = null
            // Stopped halfway (a tool call read): the engine must be free before the next round starts.
            writing?.takeIf { !it.isDone }?.let { f -> kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.IO) {
                runCatching { f.get(5, java.util.concurrent.TimeUnit.SECONDS) } } }
            runCatching { s.close() }
        }
    }
}
