package org.airanis.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.util.zip.ZipInputStream

/**
 * The wake word, heard on the phone (continuous listening): Vosk speech recognition limited to a grammar of the
 * wake phrases ("<name>", "dis <name>"), close-sounding decoys (so that a near phrase is not forced onto the name)
 * and [unk] for everything else. Nothing leaves the phone before the word. No training: Vosk's small French model,
 * downloaded once from the gateway ([WakeModel]).
 *
 * A name the model does not know is written with words it knows: "Airanis" is heard as "air anis". The word counts
 * after "dis" or at the start of a sentence; its score is the lowest confidence of its words, compared with the
 * sensitivity threshold (measured: "Dis <name>" 24/24, few false wakes).
 */
class WakeWord(context: Context, private val name: WakeName) : AutoCloseable {
    private val model: Model
    private val recognizer: Recognizer

    init {
        require(WakeModel.ready(context)) { "speech model missing" }
        LibVosk.setLogLevel(LogLevel.WARNINGS)
        model = Model(WakeModel.dir(context).absolutePath)
        recognizer = Recognizer(model, 16000f, JSONArray(grammar(name)).toString()).apply { setWords(true) }
    }

    /** A block of [BLOCK] 16-bit samples; a score 0..1 at the end of a sentence, 0 the rest of the time. */
    fun feed(block: ShortArray): Float {
        if (!recognizer.acceptWaveForm(block, block.size)) return 0f
        return score(recognizer.result, name)
    }

    /** After a wake: start afresh. */
    fun reset() = recognizer.reset()

    override fun close() { runCatching { recognizer.close(); model.close() } }

    companion object {
        const val BLOCK = 1280

        private val DIS = setOf("dis", "dit", "dix")
        private val DECOYS = ("laura dora lora cora aurore norbert noé noah nolan nina mona léa lola nous moi donc maman " +
            "papa mon loup alors merci au revoir dors encore mince main mine de rien dix minutes bonjour tout mais non " +
            "tu viens mot dimanche midi ça va quoi oui pas un une il elle on je a et à la les des en pour qui que avec sur " +
            "faire bien martin marie arnaud charlie albert arrive marin jardin avis lune lucas louise lucie attention " +
            "intéressant comment pourquoi pourtant paris iran harnais ananas tunis venise denise maïs terrain parisien " +
            "air aire hier anis anniversaire annie arnaud renaud ernest irène irina noëlle nicolas nice niche " +
            "nouveau novembre neuf iris orange oranges oscar orient horizon marguerite margaux")
            .split(' ')

        fun grammar(name: WakeName): List<String> {
            val words = name.phrases.flatMap { it.split(' ') }.toSet()
            return DECOYS.filter { it !in words } + name.phrases.flatMap { p -> listOf("dis $p", "dit $p", "dix $p", p) } + "[unk]"
        }

        /** Score of a Vosk result (JSON with "result": words and confidences) for [name]; 0 when it is not there. */
        fun score(json: String, name: WakeName): Float {
            val items = runCatching { JSONObject(json).optJSONArray("result") }.getOrNull() ?: return 0f
            val w = (0 until items.length()).mapNotNull { items.optJSONObject(it) }
            val t = w.map { it.optString("word") }
            val first = t.indexOfFirst { it != "[unk]" }
            for (phrase in name.phrases.map { it.split(' ') }) {
                for (i in t.indices) {
                    if (i + phrase.size > t.size || t.subList(i, i + phrase.size) != phrase) continue
                    // After "dis", or at the start of the sentence ("Airanis, …").
                    if ((i > 0 && t[i - 1] in DIS) || i == first) return (i until i + phrase.size).minOf { w[it].optDouble("conf").toFloat() }
                }
            }
            return 0f
        }
    }
}

/** A wake word to choose (Settings › Assistant): its label and the words the model hears for it. */
data class WakeName(val id: String, val label: String, val phrases: List<String>) {
    companion object {
        /** Names the French model knows (or that it hears as known words); Airanis by default. */
        val ALL = listOf(
            WakeName("airanis", "Airanis", listOf("air anis", "aire anis", "hère anis")),
            WakeName("nova", "Nova", listOf("nova")),
            WakeName("iris", "Iris", listOf("iris")),
            WakeName("orion", "Orion", listOf("orion")),
            WakeName("oscar", "Oscar", listOf("oscar")),
            WakeName("margot", "Margot", listOf("margot")),
            WakeName("assistant", "Assistant", listOf("assistant")),
        )
        const val DEFAULT = "airanis"

        fun of(id: String) = ALL.firstOrNull { it.id == id } ?: ALL.first { it.id == DEFAULT }
    }
}

/**
 * Vosk's small French model (vosk-model-small-fr-0.22, ~42 MB) for the wake word. Not in the APK (each update would
 * download it again): the gateway serves it once ([updates.models] vosk-fr), the phone unpacks it in filesDir.
 */
object WakeModel {
    const val SIZE_MB = 42

    fun dir(c: Context) = File(c.filesDir, "vosk-fr")

    fun ready(c: Context) = File(dir(c), "am/final.mdl").isFile && File(dir(c), ".complete").isFile

    /** Blocking (network): downloads and unpacks; [progress] receives 0..100. */
    fun download(c: Context, progress: (Int) -> Unit) {
        val tmp = File(c.filesDir, "vosk-fr.tmp").apply { deleteRecursively(); mkdirs() }
        Gateway.http.newCall(Gateway.request("/app/models/vosk-fr").build()).execute().use { r ->
            check(r.isSuccessful) { "HTTP ${r.code}" }
            val body = r.body ?: error("empty")
            val total = body.contentLength().takeIf { it > 0 } ?: (SIZE_MB * 1_000_000L)
            val counted = Counting(body.byteStream()) { read -> progress((read * 100 / total).toInt().coerceIn(0, 99)) }
            ZipInputStream(counted.buffered()).use { zip ->
                val root = tmp.canonicalPath + File.separator
                while (true) {
                    val e = zip.nextEntry ?: break
                    val rel = e.name.substringAfter('/', "")          // "vosk-model-small-fr-0.22/am/final.mdl" → "am/final.mdl"
                    if (rel.isEmpty()) continue
                    val f = File(tmp, rel)
                    check(f.canonicalPath.startsWith(root)) { "bad path in the archive" }
                    if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { zip.copyTo(it) } }
                }
            }
        }
        check(File(tmp, "am/final.mdl").isFile) { "incomplete archive" }
        File(tmp, ".complete").writeText("vosk-model-small-fr-0.22\n")
        dir(c).deleteRecursively()
        check(tmp.renameTo(dir(c))) { "cannot install" }
        progress(100)
    }

    private class Counting(private val src: java.io.InputStream, private val onRead: (Long) -> Unit) : java.io.InputStream() {
        private var read = 0L
        private var told = 0L
        private fun step(n: Int) { if (n > 0) { read += n; if (read - told > 400_000) { told = read; onRead(read) } } }
        override fun read(): Int = src.read().also { if (it >= 0) step(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = src.read(b, off, len).also { step(it) }
        override fun close() = src.close()
    }
}
