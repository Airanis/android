package org.airanis.example

import org.airanis.core.anonymize.*

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.regex.Pattern

/** Same checks as the harness's tests/test_anonymize.py, on the same shared corpus (rules and names layers). */
@RunWith(RobolectricTestRunner::class)
class AnonymizerTest {
    private fun resource(name: String) = javaClass.classLoader!!.getResource("anonymize/$name")!!.readText()
    private fun asset(name: String) = File("../core/src/main/assets/anonymize/$name").readText()
    private val rules by lazy { Rules.parse(asset("rules.json")) }
    private val names by lazy { parseNames(resource("corpus-names.txt")) }
    private fun anonymizer(detector: Detector? = null, failClosed: Boolean = true, names: List<Pair<String, String>> = this.names) =
        Anonymizer(detector, asset("prompt.fr.txt"), names, rules, failClosed = failClosed)

    private fun leaked(hide: String, masked: String) =
        Pattern.compile("(?<![\\p{L}\\p{N}_])" + Pattern.quote(hide) + "(?![\\p{L}\\p{N}_])",
            Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE).matcher(masked).find()

    @Test fun corpusWithoutModel() = runBlocking {
        val failures = mutableListOf<String>()
        var n = 0
        for (line in resource("corpus.jsonl").lines().filter { it.isNotBlank() }) {
            val e = JSONObject(line)
            if (e.getString("layer") !in setOf("rules", "names")) continue
            n++
            val (masked, table) = anonymizer().text(e.getString("text"))
            val hide = e.getJSONArray("hide").let { a -> (0 until a.length()).map { a.getString(it) } }
            val keep = e.getJSONArray("keep").let { a -> (0 until a.length()).map { a.getString(it) } }
            hide.filter { leaked(it, masked) }.forEach { failures += "${e.getString("id")} leaked $it: $masked" }
            keep.filter { it !in masked }.forEach { failures += "${e.getString("id")} lost $it: $masked" }
            if (table.restore(masked).lowercase() != e.getString("text").lowercase()) failures += "${e.getString("id")} restore"
        }
        assertTrue(n >= 15)
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test fun sharedFilesMatchTheHarness() {
        val harness = File("../../harness/airanis_harness/anonymize")
        if (!harness.isDirectory) return           // built outside the Airanis workspace
        for (f in listOf("rules.json", "prompt.en.txt", "prompt.fr.txt"))
            assertEquals("$f: run tools/sync-anonymize.sh", File(harness, f).readText(), asset(f))
        for (f in listOf("corpus.jsonl", "corpus-names.txt"))
            assertEquals("$f: run tools/sync-anonymize.sh", File(harness, f).readText(), resource(f))
    }

    @Test fun namesFile() {
        assertTrue("Capucine" to "PERSON" in names)
        assertTrue("Saint-Aubin-du-Cormier" to "PLACE" in names)
        assertTrue("École des Tilleuls" to "ORG" in names)
    }

    @Test fun tableSameStringSameTokenAndRestore() {
        val t = Table(rules.kinds)
        assertEquals("PERSON_1", t.add("Hélène", "PERSON"))
        assertEquals("PERSON_1", t.add("hélène", "PERSON"))
        assertEquals("PERSON_2", t.add("Bastien", "PERSON"))
        assertEquals("PERSON_1 et PERSON_2, Bastiens non", t.mask("Hélène et Bastien, Bastiens non"))
        assertEquals("Bonjour Bastien et Hélène, pas PERSON_9.", t.restore("Bonjour [PERSON_2] et PERSON_1, pas PERSON_9."))
    }

    @Test fun streamRestorerTokenCutBetweenChunks() {
        val t = Table(rules.kinds).apply { add("Hélène", "PERSON") }
        val r = StreamRestorer(t)
        val out = listOf("Dis à PER", "SON", "_", "1 que OK", " c'est bon").joinToString("") { r.feed(it) } + r.flush()
        assertEquals("Dis à Hélène que OK c'est bon", out)
    }

    @Test fun parseItemsReadsTheModel() {
        assertEquals(listOf("Marc" to "PERSON", "Quimper" to "PLACE"),
            parseItems("Voici : {\"items\": [{\"text\": \"Marc\", \"kind\": \"person\"}, {\"text\": \"Quimper\", \"kind\": \"place\"}]}"))
        assertEquals(emptyList<Pair<String, String>>(), parseItems("{\"items\": []}"))
        try { parseItems("Je ne peux pas."); fail() } catch (_: IllegalArgumentException) {}
    }

    @Test fun chunksCutAtSpaces() {
        val text = List(2000) { "mot" }.joinToString(" ")
        val parts = chunks(text, 500)
        assertTrue(parts.all { it.length <= 500 })
        assertEquals(text, parts.joinToString(""))
        assertTrue(parts.all { it.trim().startsWith("mot") })
    }

    /** A phone model that reports the given words when the text it reads holds them. */
    private class Finder(val words: List<Pair<String, String>>) : Detector {
        val prompts = mutableListOf<String>()
        override suspend fun ask(prompt: String): String {
            prompts += prompt
            val text = prompt.substring(prompt.lastIndexOf("<<<"))
            val items = (words.filter { it.first in text } + ("Nantes" to "place"))      // Nantes: invented
                .joinToString(",") { "{\"text\": \"${it.first}\", \"kind\": \"${it.second}\"}" }
            return "{\"items\": [$items]}"
        }
    }

    @Test fun modelLayerMasksWhatItFindsAndIgnoresInventions() = runBlocking {
        val finder = Finder(listOf("Thibault" to "person", "Quimper" to "place"))
        val (masked, table) = anonymizer(finder).text("Mon frère Thibault habite à Quimper avec Capucine.")
        assertEquals("Mon frère PERSON_2 habite à PLACE_1 avec PERSON_1.", masked)
        assertFalse("Capucine" in finder.prompts[0])            // the model reads the masked text
        assertEquals(mapOf("PERSON" to 2, "PLACE" to 1), table.summary())
    }

    @Test fun modelFailureBlocks() = runBlocking {
        try { anonymizer(Detector { "Désolé, je ne peux pas." }).text("Mon frère Thibault."); fail() } catch (_: Blocked) {}
        try { anonymizer(Detector { error("no model on this phone") }).text("Mon frère Thibault."); fail() } catch (_: Blocked) {}
    }

    @Test fun modelFailureToleratedWhenNotFailClosed() = runBlocking {
        assertEquals("Écris à EMAIL_1", anonymizer(Detector { "n'importe quoi" }, failClosed = false).text("Écris à a.b@c.fr").first)
    }

    @Test fun textsShareOneTable() = runBlocking {
        val a = anonymizer(Finder(listOf("Quimper" to "place")), names = listOf("Hélène" to "PERSON"))
        val out = a.texts(listOf("On va où ?", "Chez Hélène, à Quimper.", "Quimper, c'est loin ?"))
        assertEquals(listOf("On va où ?", "Chez PERSON_1, à PLACE_1.", "PLACE_1, c'est loin ?"), out)
    }
}
