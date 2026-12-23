package org.airanis.example

import org.airanis.core.anonymize.GlinerInput
import org.airanis.core.anonymize.UnigramTokenizer
import org.airanis.core.anonymize.decodeSpans
import org.airanis.core.anonymize.splitWords
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * The phone's GLiNER against the Python library (gliner 0.2.30, on the 8-bit model the phone gets): resources/gliner/cases.json holds, for a few
 * sentences, the inputs the library gave the ONNX model, the scores it got back and the entities it decoded.
 * Decoding is always checked; the tokenizer only when GLINER_DIR names a folder with the model's tokenizer.json
 * (16 MB, not in the repository).
 */
@RunWith(RobolectricTestRunner::class)
class GlinerTest {
    private val cases: List<JSONObject> by lazy {
        JSONArray(javaClass.classLoader!!.getResource("gliner/cases.json")!!.readText()).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    }

    private fun JSONArray.longs(): LongArray = LongArray(length()) { getLong(it) }
    private fun JSONObject.labels() = getJSONArray("labels").let { a -> (0 until a.length()).map { a.getString(it) } }

    @Test fun wordsAsTheLibrarySplitsThem() {
        assertEquals(listOf("Saint-Jean-de-Monts", ",", "l", "'", "été", "2015", "a_b", "!"),
            splitWords("Saint-Jean-de-Monts, l'été 2015 a_b!").map { it.text })
    }

    @Test fun decodingGivesTheLibrarysEntities() {
        for (c in cases) {
            val text = c.getString("text")
            val words = splitWords(text)
            assertEquals(c.getJSONObject("inputs").getJSONArray("text_lengths").getJSONArray(0).getInt(0), words.size)
            val logits = c.getJSONArray("logits").getJSONArray(0)
            val labels = c.labels()
            val flat = FloatArray(words.size * 12 * labels.size)
            for (i in 0 until logits.length()) for (w in 0 until 12) for (k in labels.indices)
                flat[(i * 12 + w) * labels.size + k] = logits.getJSONArray(i).getJSONArray(w).getDouble(k).toFloat()
            val got = decodeSpans(text, words, flat, 12, labels, c.getDouble("threshold").toFloat())
            val want = c.getJSONArray("entities").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            assertEquals(text, want.map { Triple(it.getString("text"), it.getString("label"), it.getInt("start")) },
                got.map { Triple(it.text, it.label, it.start) })
        }
    }

    @Test fun inputsAsTheLibraryBuildsThem() {
        val dir = System.getenv("GLINER_DIR")?.let(::File)
        assumeTrue("GLINER_DIR not set", dir != null && File(dir, "tokenizer.json").isFile)
        val tok = UnigramTokenizer.read(File(dir, "tokenizer.json"))
        for (c in cases) {
            val inputs = c.getJSONObject("inputs")
            val built = GlinerInput.build(c.getString("text"), c.labels(), tok)
            assertEquals(c.getString("text"), inputs.getJSONArray("input_ids").getJSONArray(0).longs().toList(), built.inputIds.toList())
            assertEquals(inputs.getJSONArray("words_mask").getJSONArray(0).longs().toList(), built.wordsMask.toList())
            val spans = inputs.getJSONArray("span_idx").getJSONArray(0)
            assertEquals((0 until spans.length()).map { spans.getJSONArray(it).longs().toList() }, built.spans.map { it.toList() })
            val mask = inputs.getJSONArray("span_mask").getJSONArray(0)
            assertEquals((0 until mask.length()).map { mask.getBoolean(it) }, built.spanMask.toList())
        }
    }
}
