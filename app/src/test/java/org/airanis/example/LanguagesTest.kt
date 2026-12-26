package org.airanis.example

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.LocalLlm
import org.airanis.core.PhoneTools
import org.airanis.core.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Locale

/** Each language says everything English says, with the same values in it; the phone's model is helped in each. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LanguagesTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val languages = listOf("fr", "de", "es", "it")
    private fun inLanguage(l: String) = c.createConfigurationContext(Configuration(c.resources.configuration).apply { setLocale(Locale(l)) }).resources
    private fun values(s: String) = Regex("%(?:\\d+\\$)?[.\\d]*[sdf%]").findAll(s).map { it.value }.toSortedSet().toString()
    private fun ids(k: Class<*>) = k.fields.filter { it.name.startsWith("airanis_") }.associate { it.name to it.getInt(null) }

    @Test fun `every text is in every language`() {
        val en = inLanguage("en"); val bad = mutableListOf<String>()
        // Said alike in several languages, or not a text: names, units, numbers.
        for (l in languages) {
            val r = inLanguage(l); var same = 0; val strings = ids(R.string::class.java)
            for ((n, id) in strings) {
                val a = en.getString(id); val b = r.getString(id)
                if (values(a) != values(b)) bad += "$l $n: $b"
                if (b.isBlank() && a.isNotBlank()) bad += "$l $n is empty"
                if (a == b && a.length > 25 && ' ' in a) { same++; bad += "$l $n is in English: $a" }
            }
            for ((n, id) in ids(R.plurals::class.java)) for (q in listOf(1, 5)) if (values(en.getQuantityString(id, q)) != values(r.getQuantityString(id, q))) bad += "$l $n for $q"
            for ((n, id) in ids(R.array::class.java)) en.getStringArray(id).zip(r.getStringArray(id)).forEach { (a, b) -> if (a.split("|").first() != b.split("|").first() && "|" in a || a.count { it == '|' } != b.count { it == '|' }) bad += "$l $n: $b" }
        }
        assertEquals(bad.joinToString("\n"), 0, bad.size)
    }

    /** Android shows English for a text that a language does not have, without a word: read in the files. */
    @Test fun `no text is forgotten`() {
        val res = listOf("../core/src/main/res", "core/src/main/res").map(::File).first { it.isDirectory }
        fun names(folder: String) = File(res, folder).listFiles()!!.filter { it.extension == "xml" }.flatMap { f ->
            Regex("<(?:string|plurals|string-array) name=\"(\\w+)\"([^>]*)").findAll(f.readText()).filter { "translatable=\"false\"" !in it.groupValues[2] }.map { it.groupValues[1] }.toList() }.toSet()
        val english = names("values") - setOf("airanis_app_name", "airanis_welcome_title")     // the name, left to each app
        for (l in languages) assertEquals(l, emptySet<String>(), english - names("values-$l"))
    }

    private val tools = PhoneTools.calls("en").keys.map { LocalLlm.ToolSpec(it, "", org.json.JSONObject()) }

    @Test fun `the phone's model gets the tools and the examples of the person's language`() {
        for (l in languages + "en") {
            val lines = PhoneTools.examples(tools, l).lines().drop(2)
            assertEquals(l, tools.size, lines.size)
            for (line in lines) {
                val said = line.substringBeforeLast("\" -> ").trim('"'); val tool = tools.first { "\"name\": \"${it.name}\"" in line || "\"${it.name}\"" in line || it.name in line.substringAfterLast("\" -> ") }
                assertTrue("$l: $said -> ${tool.name}, not in ${PhoneTools.pick(tools, said, l).map { it.name }}", PhoneTools.pick(tools, said, l).any { it.name == tool.name })
            }
            if (l != "en") assertFalse("$l has English examples", lines.any { "What are my tasks" in it })
        }
        assertTrue(PhoneTools.pick(tools, "Erzähl mir einen kurzen Witz", "de").isEmpty())
        assertTrue(PhoneTools.pick(tools, "Cuéntame un chiste corto", "es").isEmpty())
        assertTrue(PhoneTools.pick(tools, "Raccontami una barzelletta breve", "it").isEmpty())
    }
}
