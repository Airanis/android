package org.airanis.core

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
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
import com.google.ai.edge.litertlm.Message as Turn

/**
 * The phone's own language model: answers without a network (or always, if the person wants). Text only, but for the
 * Gemma 4 files (".litertlm"), which see the pictures of the last message. In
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
    private var lite: Engine? = null                    // the same, for a ".litertlm" file: one or the other
    @Volatile private var talk: Conversation? = null
    @Volatile private var loaded: String? = null        // the file [engine] or [lite] was made of
    @Volatile private var session: LlmInferenceSession? = null

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("airanis_local_model", Context.MODE_PRIVATE)
    private fun dir(c: Context) = File(c.getExternalFilesDir(null) ?: c.filesDir, "models").apply { mkdirs() }
    /** The models on this phone. */
    fun models(c: Context): List<File> = dir(c).listFiles().orEmpty().filter { KINDS.any(it.name::endsWith) && it.length() > 0 }.sortedBy { it.name }
    /** The one that answers: the person's choice, else the first there is. */
    fun file(c: Context): File = models(c).let { all -> val name = prefs(c).getString("current", null)
        all.firstOrNull { it.name == name } ?: all.firstOrNull() ?: File(dir(c), "$NAME.task") }
    /** Another of [models] answers, from the next message on. */
    fun choose(c: Context, f: File) { prefs(c).edit().putString("current", f.name).apply(); if (loaded != f.absolutePath) releaseIfIdle() }
    fun choiceOf(f: File): Choice? = CHOICES.firstOrNull { it.size == f.length() }
    fun label(c: Context, f: File): String = choiceOf(f)?.label ?: prefs(c).getString("label_${f.name}", null) ?: bare(f.name)
    /** ".task": MediaPipe, text only. ".litertlm": LiteRT-LM, which sees pictures too. */
    private const val LITE = ".litertlm"
    private val KINDS = listOf(".task", LITE)
    private fun bare(name: String) = KINDS.fold(name) { n, k -> n.removeSuffix(k) }
    fun sees(f: File) = f.name.endsWith(LITE)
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

    /** A model anyone may download without an account (local mode): the file is always the one checked ([sha256]). */
    data class Choice(val label: String, val size: Long, val ram: Int, val licence: String, val url: String, val sha256: String, val file: String,
                      val sees: Boolean = false)
    private const val HUB = "https://huggingface.co/litert-community"
    val CHOICES = listOf(
        Choice("Qwen 2.5 1.5B", 1_598_556_720, 6, "Apache 2.0", "$HUB/Qwen2.5-1.5B-Instruct/resolve/60257f9f1d00ca1f24cc5ce3b829b4139be1ca2b/" +
            "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.task", "82968d0a6c3872cf016fdbcfc591571605f4c7fd2b0f64d2533df502cc6596b3", "qwen2.5-1.5b.task"),
        // 16: on a phone with 12 GB it never got to its first word, and slowed the whole phone down.
        Choice("Phi-4 mini 3.8B", 3_910_050_199, 16, "MIT", "$HUB/Phi-4-mini-instruct/resolve/56afc01737f19f1b3fc9713be1f9cc859e4684b6/" +
            "Phi-4-mini-instruct_multi-prefill-seq_q8_ekv4096.task", "88665a75f6a0b5083ce65255139212ff6da705d5f682edbbd109eae784b2173c", "phi-4-mini.task"),
        // They see pictures too (Live). Not proposed first until they have run on enough real phones.
        Choice("Gemma 4 E2B", 2_481_831_936, 8, "Apache 2.0", "$HUB/gemma-4-E2B-it-litert-lm/resolve/c6a1202a829ddd234650c1adaebfa7215c935c8b/" +
            "gemma-4-E2B-it.litertlm", "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415", "gemma-4-e2b.litertlm", sees = true),
        Choice("Gemma 4 E4B", 3_486_040_064, 12, "Apache 2.0", "$HUB/gemma-4-E4B-it-litert-lm/resolve/b36a48015f01c40eb6f973fc4dd3b7e67d1f734e/" +
            "gemma-4-E4B-it.litertlm", "5fe10535721076d52470ace26f54952b1648fbbaf5e56f707e5432a74dc5bd1d", "gemma-4-e4b.litertlm", sees = true))

    /** The phone's memory in GB, as phones are sold (Android counts a little less). */
    fun ram(c: Context): Int = android.app.ActivityManager.MemoryInfo().also { c.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it) }
        .let { Math.ceil(it.totalMem / 1073741824.0).toInt() }
    /** The largest model this phone holds well, or null. */
    fun best(c: Context): Choice? = ram(c).let { r -> CHOICES.lastOrNull { !it.sees && it.ram <= r } }
    fun fits(c: Context, m: Choice) = dir(c).usableSpace > m.size + 300_000_000L

    /** Starts the download of [m], checked once whole: on Wi-Fi only (it waits for one), unless [mobile], agreed to by the person. */
    fun download(c: Context, m: Choice, mobile: Boolean = false) = enqueue(c, m.url, m.label, m.sha256, metered = mobile, name = m.file)

    /** No Wi-Fi (or one that counts its data): a download has to be agreed to, or to wait. */
    fun metered(c: Context): Boolean = c.getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered

    /** The download under way may use mobile data. */
    fun mobile(c: Context): Boolean = prefs(c).getBoolean("mobile", false)

    /** Blocking: the model the gateway offers, or null. */
    fun offer(): Offer? = runCatching {
        val items = Gateway.json(Gateway.request("/app/models")).optJSONArray("items") ?: return null
        (0 until items.length()).map { items.getJSONObject(it) }.firstOrNull { it.optString("name") == NAME }?.let { Offer(it.optLong("size")) }
    }.getOrNull()

    private fun downloads(c: Context) = c.getSystemService(DownloadManager::class.java)

    /** Download state: null when none, else (percent or -1, failed). */
    fun progress(c: Context): Pair<Int, Boolean>? {
        if (prefs(c).getBoolean("refused", false)) return 0 to true
        val id = prefs(c).getLong("download", -1).takeIf { it >= 0 } ?: return null
        return downloads(c).query(DownloadManager.Query().setFilterById(id))?.use { cur ->
            if (!cur.moveToFirst()) return null
            val status = cur.getInt(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            val got = cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
            val total = cur.getLong(cur.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            when (status) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    prefs(c).getString("sha", null)?.let { check(c, it); return 100 to false }
                    prefs(c).edit().remove("download").apply()
                    keep(c)
                    null
                }
                DownloadManager.STATUS_FAILED -> { prefs(c).edit().remove("download").apply(); partial(c).delete(); 0 to true }
                else -> (if (total > 0) (got * 100 / total).toInt() else -1) to false
            }
        }
    }

    /** The download becomes a model of the phone, and the one that answers. */
    private fun keep(c: Context) {
        val name = prefs(c).getString("target", null) ?: "$NAME.task"
        if (partial(c).renameTo(File(dir(c), name))) installed(c, name, prefs(c).getString("target_label", null))
    }
    private fun installed(c: Context, name: String, label: String?) {
        if (loaded == File(dir(c), name).absolutePath) loaded = null          // another file under the same name
        prefs(c).edit().putString("current", name).putString("label_$name", label).remove("gpu_bad_$name").apply()
        releaseIfIdle()
    }
    /** A file name of [wanted] that no other model has. */
    private fun free(c: Context, wanted: String): String {
        val kind = KINDS.firstOrNull { wanted.endsWith(it) } ?: ".task"
        val base = bare(wanted.substringAfterLast('/')).replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('.', '-').take(80).ifBlank { "model" }
        return generateSequence(1) { it + 1 }.map { if (it == 1) "$base$kind" else "$base-$it$kind" }.first { !File(dir(c), it).exists() }
    }

    @Volatile private var checking: Thread? = null

    /** Reads the downloaded file once more, off the screen's thread: kept only if it is the expected one. */
    private fun check(c: Context, sha: String) = synchronized(this) {
        if (checking != null) return@synchronized
        checking = Thread {
            val ok = runCatching {
                val d = java.security.MessageDigest.getInstance("SHA-256"); val buf = ByteArray(1 shl 20)
                partial(c).inputStream().use { i -> while (true) { val n = i.read(buf); if (n < 0) break; d.update(buf, 0, n) } }
                d.digest().joinToString("") { "%02x".format(it) } == sha
            }.getOrDefault(false)
            if (ok) keep(c) else partial(c).delete()
            prefs(c).edit().remove("download").remove("sha").putBoolean("refused", !ok).commit()
            checking = null
        }.apply { start() }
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
        prefs(c).edit().putLong("download", downloads(c).enqueue(request)).putString("target", "$NAME.task").putString("target_label", title).remove("sha").remove("refused").apply()
    }

    /** Local mode, no server to offer one: a .task file at an address the person gives, with the download manager. */
    fun downloadFrom(c: Context, url: String) {
        val name = free(c, Uri.parse(url.trim()).lastPathSegment.orEmpty())
        enqueue(c, url.trim(), bare(name), null, metered = true, name = name)
    }

    private fun enqueue(c: Context, url: String, title: String, sha: String?, metered: Boolean, name: String) {
        partial(c).delete()
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(title)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationUri(Uri.fromFile(partial(c)))
            .setAllowedOverMetered(metered)
            .setAllowedOverRoaming(false)           // abroad it can cost a fortune: it waits
        prefs(c).edit().putLong("download", downloads(c).enqueue(request)).putString("sha", sha).putBoolean("mobile", metered)
            .putString("target", name).putString("target_label", title).remove("refused").apply()
    }

    /** Blocking: copies a .task file the person picked (Files, a USB key…) into the app's storage. [progress]: percent. */
    fun importFrom(c: Context, uri: Uri, progress: (Int) -> Unit) {
        val shown = runCatching { c.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull()
        val name = free(c, shown.orEmpty())
        val total = runCatching { c.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L
        val out = File(dir(c), "import.tmp")          // a download may be under way
        try {
            c.contentResolver.openInputStream(uri)!!.use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(1 shl 20)
                    var done = 0L; var percent = -1
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        o.write(buf, 0, n); done += n
                        if (total > 0) (done * 100 / total).toInt().let { if (it != percent) { percent = it; progress(it) } }
                    }
                }
            }
            check(out.length() > 0) { "empty file" }
            check(out.renameTo(File(dir(c), name))) { "cannot keep the file" }
            installed(c, name, shown?.let(::bare))
        } finally { out.delete() }
    }

    /** Stops the download under way; the models of the phone stay. */
    fun cancel(c: Context) {
        prefs(c).getLong("download", -1).takeIf { it >= 0 }?.let { downloads(c).remove(it) }
        prefs(c).edit().remove("download").remove("sha").remove("refused").apply()
        partial(c).delete()
    }

    /** Takes [f] off the phone; the others stay, one of them answers. */
    fun delete(c: Context, f: File = file(c)) {
        if (loaded == f.absolutePath) { runCatching { session?.cancelGenerateResponseAsync() }; runCatching { talk?.cancelProcess() }; loaded = null; releaseIfIdle() }
        f.delete()
        prefs(c).edit().remove("label_${f.name}").remove("gpu_bad_${f.name}").apply()
    }

    private fun release() {
        runCatching { engine?.close() }.onFailure { android.util.Log.w("AiranisLocal", "model not closed", it) }
        runCatching { lite?.close() }.onFailure { android.util.Log.w("AiranisLocal", "model not closed", it) }
        engine = null; lite = null; loaded = null; stopped = false
    }

    // The model takes gigabytes: given back a while after the last answer, or as soon as the phone runs short.
    private const val IDLE_MS = 180_000L
    private val using = java.util.concurrent.atomic.AtomicInteger()
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private val rest = Runnable { releaseIfIdle() }
    private var watched = false
    // An answer was cancelled: MediaPipe no longer gives this model's memory back when it is closed. It is kept, and
    // used again, rather than loaded a second time beside itself.
    @Volatile private var stopped = false

    /** Off the screen's thread; never while an answer is written or the model loads. */
    private fun releaseIfIdle() {
        if ((engine == null && lite == null) || using.get() > 0 || stopped) return
        Thread {
            if (lock.tryLock()) try {
                if (using.get() == 0) { release(); android.util.Log.i("AiranisLocal", "model given back") }
            } finally { lock.unlock() }
        }.start()
    }

    private fun begin(c: Context) {
        using.incrementAndGet()
        main.removeCallbacks(rest)
        synchronized(this) {
            if (watched) return
            watched = true
        }
        c.applicationContext.registerComponentCallbacks(object : android.content.ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                // Leaving the screen (UI_HIDDEN) is no shortage: the person may be back in a moment.
                if (level != android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) releaseIfIdle()
            }
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {}
            @Deprecated("Deprecated in Java") override fun onLowMemory() = releaseIfIdle()
        })
    }
    private fun end() { if (using.decrementAndGet() == 0) { main.removeCallbacks(rest); main.postDelayed(rest, IDLE_MS) } }

    // ---- answering ---------------------------------------------------------------------------------------------

    /**
     * MediaPipe closes the whole app when the GPU fails it (no OpenCL, a model the driver refuses): nothing to catch.
     * So OpenCL is looked for first, and a mark is left while the GPU is tried, until its first word: found at the next
     * start, it says that the app died there, and the CPU is used from then on for that model.
     */
    private fun mayUseGpu(c: Context, name: String): Boolean {
        val p = prefs(c)
        p.getString("gpu_on", null)?.let { p.edit().remove("gpu_on").putBoolean("gpu_bad_$it", true).commit() }
        return !p.getBoolean("gpu_bad_$name", false) && OPENCL.any { File(it).exists() }
    }
    private val OPENCL = listOf("/vendor/lib64", "/system/vendor/lib64", "/vendor/lib64/egl", "/system/lib64", "/product/lib64")
        .flatMap { d -> listOf("libOpenCL.so", "libOpenCL-pixel.so", "libGLES_mali.so", "libPVROCL.so").map { "$d/$it" } }

    private suspend fun engine(c: Context): LlmInference = lock.withLock {
        val f = file(c)
        // Another model was chosen meanwhile: only one is in memory (unless an answer still uses it).
        if ((engine != null || lite != null) && loaded != f.absolutePath && using.get() <= 1) release()
        engine ?: run {
            fun build(backend: LlmInference.Backend) = LlmInference.createFromOptions(c.applicationContext,
                LlmInference.LlmInferenceOptions.builder().setModelPath(f.absolutePath)
                    .setMaxTokens(MAX_TOKENS).setPreferredBackend(backend).build())
            if (!mayUseGpu(c, f.name)) build(LlmInference.Backend.CPU)
            else {
                prefs(c).edit().putString("gpu_on", f.name).commit()
                runCatching { build(LlmInference.Backend.GPU) }.getOrElse {
                    prefs(c).edit().remove("gpu_on").putBoolean("gpu_bad_${f.name}", true).commit()
                    build(LlmInference.Backend.CPU)
                }
            }
        }.also { if (engine == null) { engine = it; loaded = f.absolutePath } }
    }

    private suspend fun lite(c: Context): Engine = lock.withLock {
        val f = file(c)
        if ((engine != null || lite != null) && loaded != f.absolutePath && using.get() <= 1) release()
        lite ?: run {
            fun build(b: () -> Backend) = Engine(EngineConfig(f.absolutePath, b(), visionBackend = b(), maxNumTokens = MAX_TOKENS, maxNumImages = Moments.SENT,
                cacheDir = c.cacheDir.absolutePath)).also { e -> try { e.initialize() } catch (x: Throwable) { runCatching { e.close() }; throw x } }
            if (!mayUseGpu(c, f.name)) build { Backend.CPU() }
            else {
                prefs(c).edit().putString("gpu_on", f.name).commit()
                runCatching { build { Backend.GPU() } }.getOrElse {
                    prefs(c).edit().remove("gpu_on").putBoolean("gpu_bad_${f.name}", true).commit()
                    build { Backend.CPU() }
                }
            }
        }.also { if (lite == null) { lite = it; loaded = f.absolutePath } }
    }

    /** The answer of a ".litertlm" model, which writes the marks of the turns itself; the last message with its pictures. */
    private suspend fun see(c: Context, system: String, messages: List<Message>, temperature: Float, onText: (String) -> Unit) {
        val kept = recent(system, messages).ifEmpty { return }
        val s = lite(c).createConversation(ConversationConfig(
            systemInstruction = system.takeIf { it.isNotBlank() }?.let { Contents.of(it) },
            initialMessages = kept.dropLast(1).map { m -> if (m.role == "user") Turn.user(m.content) else Turn.model(m.content) },
            samplerConfig = SamplerConfig(if (temperature < 0.2f) 1 else 40, 0.95, temperature.toDouble(), kotlin.random.Random.nextInt(1, Int.MAX_VALUE))))
        talk = s
        try {
            val m = kept.last()
            val pictures = m.images.takeLast(Moments.SENT).map { Content.ImageBytes(android.util.Base64.decode(it, android.util.Base64.DEFAULT)) }
            s.sendMessageAsync(Contents.of(pictures + Content.Text(m.content.ifBlank { "?" }))).collect { piece ->
                val text = piece.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                if (text.isNotEmpty()) { gpuWorks(c); onText(text) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            runCatching { s.cancelProcess() }; throw e
        } finally {
            talk = null
            runCatching { s.close() }.onFailure { android.util.Log.w("AiranisLocal", "conversation not closed", it) }
        }
    }

    /** How a family of models wants its turns written. */
    enum class Format(val user: String, val model: String, val end: String, val system: String = "") {
        GEMMA("<start_of_turn>user\n", "<start_of_turn>model\n", "<end_of_turn>\n"),
        CHATML("<|im_start|>user\n", "<|im_start|>assistant\n", "<|im_end|>\n", "<|im_start|>system\n"),
        PHI("<|user|>", "<|assistant|>", "<|end|>", "<|system|>")
    }

    /** What the file itself says (its METADATA holds the marks of the turns); Gemma's when it says nothing. */
    fun formatOf(f: File): Format = runCatching {
        java.util.zip.ZipFile(f).use { z -> z.getInputStream(z.getEntry("METADATA")).use { it.readBytes().toString(Charsets.ISO_8859_1) } }
    }.getOrDefault("").let { m -> when { "<|im_start|>" in m -> Format.CHATML; "<|assistant|>" in m -> Format.PHI; else -> Format.GEMMA } }

    /** The conversation as the model wants it, the latest turns that fit; the system text in its own turn, or before
     *  the first words of the person (Gemma has no turn for it). */
    fun prompt(system: String, messages: List<Message>, format: Format = Format.GEMMA): String {
        val kept = recent(system, messages)
        val room = room(system)
        return buildString {
            if (system.isNotBlank() && format.system.isNotEmpty()) append(format.system).append(system.trim()).append(format.end)
            kept.forEachIndexed { i, m ->
                append(if (m.role == "user") format.user else format.model)
                if (i == 0 && m.role == "user" && system.isNotBlank() && format.system.isEmpty()) append(system.trim()).append("\n\n")
                append(m.content.takeLast(room).trim()).append(format.end)
            }
            append(format.model)
        }
    }

    private fun room(system: String) = (PROMPT_CHARS - system.length).coerceAtLeast(PROMPT_CHARS / 4)      // for one message

    /** The latest turns that fit, beginning with the person's. */
    private fun recent(system: String, messages: List<Message>): List<Message> {
        val turns = messages.filter { (it.role == "user" || it.role == "assistant") && it.content.isNotBlank() }
        val room = room(system)
        val kept = ArrayDeque<Message>()
        var size = system.length
        for (m in turns.asReversed()) {
            if (kept.isNotEmpty() && size + m.content.length > PROMPT_CHARS) break
            kept.addFirst(m); size += minOf(m.content.length, room)
        }
        // The system text goes with the person's words: never without them.
        while (kept.size > 1 && kept.first().role != "user") kept.removeFirst()
        return kept.map { it.copy(content = it.content.takeLast(room)) }
    }

    private fun gpuWorks(c: Context) { if (prefs(c).contains("gpu_on")) prefs(c).edit().remove("gpu_on").apply() }

    /** Streams the answer to [onText] (pieces); cancellable. [onLoading]: the model is being loaded (a few seconds). */
    suspend fun answer(c: Context, system: String, messages: List<Message>, onLoading: () -> Unit,
                       temperature: Float = 0.7f, onText: (String) -> Unit) {
        check(ready(c)) { "no model on this phone" }
        begin(c)
        try { write(c, system, messages, onLoading, temperature, onText) } finally { end() }
    }

    private suspend fun write(c: Context, system: String, messages: List<Message>, onLoading: () -> Unit, temperature: Float, onText: (String) -> Unit) {
        if ((engine == null && lite == null) || loaded != file(c).absolutePath) onLoading()
        if (sees(file(c))) { see(c, system, messages, temperature, onText); return }
        val llm = engine(c)
        val s = LlmInferenceSession.createFromOptions(llm, LlmInferenceSession.LlmInferenceSessionOptions.builder()
            .setRandomSeed(kotlin.random.Random.nextInt(1, Int.MAX_VALUE))      // else "Answer again" says the same
            .setTemperature(temperature).setTopK(if (temperature < 0.2f) 1 else 40).setTopP(0.95f)
            .setGraphOptions(GraphOptions.builder().setEnableVisionModality(false).build())
            .setPromptTemplates(PromptTemplates.builder().setUserPrefix("").setUserSuffix("").setModelPrefix("")
                .setModelSuffix("").setSystemPrefix("").setSystemSuffix("").build())
            .build())
        session = s
        var writing: java.util.concurrent.Future<String>? = null
        try {
            val format = formatOf(loaded?.let(::File) ?: file(c))
            val mender = if (format == Format.CHATML) ToolText.Mender() else null
            s.addQueryChunk(prompt(system, messages, format))
            suspendCancellableCoroutine { cont ->
                val future = s.generateResponseAsync { partial, done ->
                    if (!partial.isNullOrEmpty()) { gpuWorks(c); (mender?.feed(partial) ?: partial).let { if (it.isNotEmpty()) onText(it) } }
                    if (done) mender?.finish()?.let { if (it.isNotEmpty()) onText(it) }
                    if (done && cont.isActive) cont.resume(Unit)
                }
                writing = future
                future.addListener({ runCatching { future.get() }.exceptionOrNull()?.let { if (cont.isActive) cont.resumeWithException(it) } }, Runnable::run)
                cont.invokeOnCancellation { stopped = true; runCatching { s.cancelGenerateResponseAsync() } }
            }
        } finally {
            session = null
            // Stopped halfway (a tool call read): the engine must be free before the next round starts.
            writing?.takeIf { !it.isDone }?.let { f -> kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.IO) {
                runCatching { f.get(5, java.util.concurrent.TimeUnit.SECONDS) }.onFailure { android.util.Log.w("AiranisLocal", "still writing", it) } } }
            runCatching { s.close() }.onFailure { android.util.Log.w("AiranisLocal", "session not closed", it) }
        }
    }
}
