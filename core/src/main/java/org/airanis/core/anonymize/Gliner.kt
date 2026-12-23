package org.airanis.core.anonymize

import android.util.JsonReader
import java.io.File
import java.io.Reader
import java.text.Normalizer

/**
 * GLiNER (span model, "markerV0") on the phone: a small encoder that finds names, places, organizations… in one
 * pass, much faster and steadier than the phone's language model. Model: urchade/gliner_multi_pii-v1 (Apache-2.0,
 * multilingual, French included), ONNX with 8-bit weights; see [NerModel] for how the phone gets it and [OnnxGliner]
 * for running it. This file holds what needs no runtime, checked against the Python library (tests): the tokenizer,
 * the words, the model's inputs and the decoding of its scores.
 */

/** A word of the text and where it is (characters). */
data class Word(val text: String, val start: Int, val end: Int)

/** An entity found: the exact characters of the text, its label and score. */
data class Entity(val text: String, val label: String, val start: Int, val end: Int, val score: Float)

/** GLiNER's "whitespace" splitter: \w+(?:[-_]\w+)*|\S with Unicode words. */
private val WORDS = Regex("[\\p{L}\\p{N}\\p{M}_]+(?:[-_][\\p{L}\\p{N}\\p{M}_]+)*|\\S")

fun splitWords(text: String): List<Word> = WORDS.findAll(text).map { Word(it.value, it.range.first, it.range.last + 1) }.toList()

/**
 * The model's SentencePiece (Unigram) tokenizer, read from its tokenizer.json: Viterbi over the pieces' scores,
 * "▁" before each word, unknown characters fused into one [UNK]. NFKC stands in for the precompiled normalizer.
 */
class UnigramTokenizer(
    private val pieces: Map<String, Pair<Int, Float>>,
    private val added: Map<String, Int>,
    private val unkId: Int,
) {
    private val maxLen = pieces.keys.maxOf { it.length }
    private val unkScore = pieces.values.minOf { it.second } - 10f
    val clsId = added["[CLS]"] ?: 1
    val sepId = added["[SEP]"] ?: 2

    fun id(special: String): Int = added[special] ?: error("no token $special")

    /** Ids of one word (or label), as the tokenizer gives them for a pre-split word. */
    fun encodeWord(word: String): List<Int> {
        added[word]?.let { return listOf(it) }
        val out = mutableListOf<Int>()
        for (part in Normalizer.normalize(word, Normalizer.Form.NFKC).trim().split(' ').filter { it.isNotEmpty() })
            out += viterbi("▁$part")
        return out
    }

    private fun viterbi(s: String): List<Int> {
        val n = s.length
        val best = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val from = IntArray(n + 1) { -1 }
        val token = IntArray(n + 1) { -1 }
        best[0] = 0f
        for (i in 0 until n) {
            if (best[i] == Float.NEGATIVE_INFINITY) continue
            var matched = false
            for (len in 1..minOf(maxLen, n - i)) {
                val p = pieces[s.substring(i, i + len)] ?: continue
                if (len == 1 || len == Character.charCount(s.codePointAt(i))) matched = true
                val score = best[i] + p.second
                if (score > best[i + len]) { best[i + len] = score; from[i + len] = i; token[i + len] = p.first }
            }
            if (!matched) {                         // no piece for this character: [UNK]
                val len = Character.charCount(s.codePointAt(i))
                val score = best[i] + unkScore
                if (score > best[i + len]) { best[i + len] = score; from[i + len] = i; token[i + len] = unkId }
            }
        }
        val ids = ArrayDeque<Int>()
        var at = n
        while (at > 0) { ids.addFirst(token[at]); at = from[at] }
        val fused = mutableListOf<Int>()
        for (id in ids) if (!(id == unkId && fused.lastOrNull() == unkId)) fused += id
        return fused
    }

    companion object {
        /** Reads tokenizer.json as a stream (250 000 pieces: no tree of the whole file). */
        fun read(reader: Reader): UnigramTokenizer {
            val pieces = HashMap<String, Pair<Int, Float>>(300_000)
            val added = HashMap<String, Int>()
            var unk = 3
            JsonReader(reader).use { r ->
                r.beginObject()
                while (r.hasNext()) when (r.nextName()) {
                    "added_tokens" -> {
                        r.beginArray()
                        while (r.hasNext()) {
                            var content = ""; var id = -1
                            r.beginObject()
                            while (r.hasNext()) when (r.nextName()) { "content" -> content = r.nextString(); "id" -> id = r.nextInt(); else -> r.skipValue() }
                            r.endObject()
                            added[content] = id
                        }
                        r.endArray()
                    }
                    "model" -> {
                        r.beginObject()
                        while (r.hasNext()) when (r.nextName()) {
                            "unk_id" -> unk = r.nextInt()
                            "vocab" -> {
                                r.beginArray()
                                var id = 0
                                while (r.hasNext()) {
                                    r.beginArray()
                                    val piece = r.nextString()
                                    val score = r.nextDouble().toFloat()
                                    r.endArray()
                                    pieces.putIfAbsent(piece, id to score)
                                    id++
                                }
                                r.endArray()
                            }
                            else -> r.skipValue()
                        }
                        r.endObject()
                    }
                    else -> r.skipValue()
                }
                r.endObject()
            }
            return UnigramTokenizer(pieces, added, unk)
        }

        fun read(file: File) = read(file.bufferedReader(Charsets.UTF_8))
    }
}

/** The model's inputs for one text (batch of one), as the Python library builds them. */
class GlinerInput(
    val words: List<Word>,
    val inputIds: LongArray,
    val wordsMask: LongArray,
    val spans: Array<LongArray>,       // (start word, end word), maxWidth per word
    val spanMask: BooleanArray,
) {
    val attentionMask = LongArray(inputIds.size) { 1 }

    companion object {
        fun build(text: String, labels: List<String>, tok: UnigramTokenizer, maxWidth: Int = 12, maxWords: Int = 384): GlinerInput {
            val words = splitWords(text).take(maxWords)
            val ids = mutableListOf(tok.clsId.toLong())
            val mask = mutableListOf(0L)
            val ent = tok.id("<<ENT>>").toLong()
            for (label in labels) {
                ids += ent; mask += 0
                for (id in tok.encodeWord(label)) { ids += id.toLong(); mask += 0 }
            }
            ids += tok.id("<<SEP>>").toLong(); mask += 0
            words.forEachIndexed { i, w ->
                tok.encodeWord(w.text).forEachIndexed { j, id -> ids += id.toLong(); mask += if (j == 0) (i + 1).toLong() else 0 }
            }
            ids += tok.sepId.toLong(); mask += 0
            val spans = ArrayList<LongArray>()
            val valid = ArrayList<Boolean>()
            for (i in words.indices) for (w in 0 until maxWidth) {
                spans += longArrayOf(i.toLong(), (i + w).toLong())
                valid += i + w < words.size
            }
            return GlinerInput(words, ids.toLongArray(), mask.toLongArray(), spans.toTypedArray(), valid.toBooleanArray())
        }
    }
}

/**
 * Entities from the model's scores, logits[word][width][label] (flattened), as the library's flat decoding does:
 * sigmoid above the threshold, then the best first, no two overlapping.
 */
fun decodeSpans(text: String, words: List<Word>, logits: FloatArray, maxWidth: Int, labels: List<String>,
                threshold: Float): List<Entity> {
    val found = mutableListOf<Entity>()
    for (i in words.indices) for (w in 0 until maxWidth) {
        if (i + w >= words.size) continue
        for (k in labels.indices) {
            val score = 1f / (1f + kotlin.math.exp(-logits[(i * maxWidth + w) * labels.size + k]))
            if (score > threshold) {
                val start = words[i].start
                val end = words[i + w].end
                found += Entity(text.substring(start, end), labels[k], start, end, score)
            }
        }
    }
    val kept = mutableListOf<Entity>()
    for (e in found.sortedByDescending { it.score })
        if (kept.none { !(e.start >= it.end || it.start >= e.end) }) kept += e
    return kept.sortedBy { it.start }
}
