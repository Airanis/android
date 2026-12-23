package org.airanis.core.anonymize

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Request
import org.airanis.core.Airanis
import org.airanis.core.Gateway
import org.airanis.core.LocalLlm
import java.io.File
import java.nio.LongBuffer
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * The anonymizer's recognizer on the phone: GLiNER multi PII (urchade/gliner_multi_pii-v1, Apache-2.0) with
 * 8-bit weights (4-bit token embeddings), ~300 MB. Not in the APK: the gateway serves it once ([updates] models "phone-ner", a zip with
 * model.onnx, model.onnx.data and tokenizer.json), or, without a server, the app's repository on GitHub ([ARCHIVE],
 * checked against its SHA-256); the phone unpacks it in its own storage. Runs on the CPU with
 * onnxruntime; nothing leaves the phone.
 */
object NerModel {
    const val NAME = "phone-ner"
    const val SIZE_MB = 300
    /** Without a server: a release of the app's repository, always the same file (a new model gets a new address). */
    const val ARCHIVE = "https://github.com/airanis/android/releases/download/name-finder-1/gliner-multi-pii-q8.zip"
    const val ARCHIVE_SHA256 = "ed866fbff9d50070044c4c896211c90e1edb4ca9548114193d7f015e44c05a2d"
    private val FILES = listOf("model.onnx", "model.onnx.data", "tokenizer.json")

    fun dir(c: Context) = File(c.getExternalFilesDir(null) ?: c.filesDir, NAME)
    fun ready(c: Context) = FILES.all { File(dir(c), it).isFile } && File(dir(c), ".complete").isFile

    /** Blocking (network): downloads and unpacks; [progress] receives 0..100. */
    fun download(c: Context, progress: (Int) -> Unit) =
        if (Airanis.config.local) install(c, LocalLlm.http.newCall(Request.Builder().url(ARCHIVE).build()), ARCHIVE_SHA256, progress)
        else install(c, Gateway.http.newCall(Gateway.request("/app/models/$NAME").build()), null, progress)

    /** [sha256]: what the whole archive must be, or nothing of it is kept. */
    fun install(c: Context, call: Call, sha256: String?, progress: (Int) -> Unit) {
        val tmp = File(dir(c).parentFile, "$NAME.tmp").apply { deleteRecursively(); mkdirs() }
        try { call.execute().use { r ->
            check(r.isSuccessful) { "HTTP ${r.code}" }
            val body = r.body ?: error("empty")
            val total = body.contentLength().takeIf { it > 0 } ?: (SIZE_MB * 1_000_000L)
            var read = 0L
            var told = 0L
            val counted = object : java.io.FilterInputStream(body.byteStream()) {
                override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also {
                    if (it > 0) { read += it; if (read - told > 1_000_000) { told = read; progress((read * 100 / total).toInt().coerceIn(0, 99)) } }
                }
            }
            val digest = MessageDigest.getInstance("SHA-256")
            val input = DigestInputStream(counted, digest).buffered()
            ZipInputStream(input).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val name = e.name.substringAfterLast('/')          // files only, wherever the archive put them
                    if (e.isDirectory || name !in FILES) continue
                    File(tmp, name).outputStream().use { zip.copyTo(it) }
                }
                val rest = ByteArray(8192)
                while (input.read(rest) >= 0) { /* the end of the archive counts in its SHA-256 too */ }
            }
            check(sha256 == null || digest.digest().joinToString("") { "%02x".format(it) } == sha256) { "not the expected archive" }
        } } catch (e: Exception) { tmp.deleteRecursively(); throw e }
        check(FILES.all { File(tmp, it).isFile }) { "incomplete archive" }
        File(tmp, ".complete").writeText("gliner_multi_pii-v1 q8 e4\n")
        release()
        dir(c).deleteRecursively()
        check(tmp.renameTo(dir(c))) { "cannot install" }
        progress(100)
    }

    fun delete(c: Context) { release(); dir(c).deleteRecursively() }

    private val lock = Mutex()
    private var loaded: OnnxGliner? = null

    suspend fun get(c: Context): OnnxGliner = lock.withLock {
        loaded ?: withContext(Dispatchers.IO) {
            check(ready(c)) { "no recognizer on this phone" }
            OnnxGliner(File(dir(c), "model.onnx"), UnigramTokenizer.read(File(dir(c), "tokenizer.json")))
        }.also { loaded = it }
    }

    fun release() { runCatching { loaded?.close() }; loaded = null }
}

/** One GLiNER model in onnxruntime. Thread-safe for runs (onnxruntime sessions are). */
class OnnxGliner(model: File, val tokenizer: UnigramTokenizer) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = env.createSession(model.absolutePath, OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(4)
    })

    fun find(text: String, labels: List<String>, threshold: Float, maxWidth: Int = 12): List<Entity> {
        val input = GlinerInput.build(text, labels, tokenizer, maxWidth)
        if (input.words.isEmpty()) return emptyList()
        val n = input.inputIds.size.toLong()
        val tensors = mapOf(
            "input_ids" to OnnxTensor.createTensor(env, LongBuffer.wrap(input.inputIds), longArrayOf(1, n)),
            "attention_mask" to OnnxTensor.createTensor(env, LongBuffer.wrap(input.attentionMask), longArrayOf(1, n)),
            "words_mask" to OnnxTensor.createTensor(env, LongBuffer.wrap(input.wordsMask), longArrayOf(1, n)),
            "text_lengths" to OnnxTensor.createTensor(env, arrayOf(longArrayOf(input.words.size.toLong()))),
            "span_idx" to OnnxTensor.createTensor(env, arrayOf(input.spans)),
            "span_mask" to OnnxTensor.createTensor(env, arrayOf(input.spanMask)),
        )
        try {
            session.run(tensors, setOf("logits")).use { out ->
                @Suppress("UNCHECKED_CAST")
                val logits = (out.get(0).value as Array<Array<Array<FloatArray>>>)[0]
                val flat = FloatArray(input.words.size * maxWidth * labels.size)
                for (i in input.words.indices) for (w in 0 until maxWidth) for (k in labels.indices)
                    flat[(i * maxWidth + w) * labels.size + k] = logits[i][w][k]
                return decodeSpans(text, input.words, flat, maxWidth, labels, threshold)
            }
        } finally {
            tensors.values.forEach { it.close() }
        }
    }

    override fun close() = session.close()
}

/** GLiNER as the anonymizer's [Ner]: its labels mapped to the shared kinds. */
class GlinerNer(private val context: Context, private val threshold: Float = 0.5f) : Ner {
    override suspend fun find(text: String): List<Pair<String, String>> {
        val model = NerModel.get(context)
        return withContext(Dispatchers.Default) { model.find(text, LABELS.keys.toList(), threshold) }
            .map { it.text to LABELS.getValue(it.label) }
    }

    companion object {
        /** What the model looks for (its training labels), and the kind of token each one becomes. */
        val LABELS = linkedMapOf(
            "person" to "PERSON", "location" to "PLACE", "organization" to "ORG", "address" to "ADDRESS",
            "date of birth" to "DATE", "username" to "ID", "phone number" to "PHONE", "email" to "EMAIL",
        )
    }
}
