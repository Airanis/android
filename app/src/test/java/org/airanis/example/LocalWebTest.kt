package org.airanis.example

import org.airanis.core.Airanis
import org.airanis.core.LocalTools
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The web tools against the real sites: only with WEB_TEST=1 (network), through WEB_PROXY (host:port) if given.
 *  The answers are written to build/web-test.txt to be read. */
@RunWith(RobolectricTestRunner::class)
class LocalWebTest {
    @Test fun realSites() {
        assumeTrue(System.getenv("WEB_TEST") == "1")
        System.getenv("WEB_PROXY")?.takeIf { it.isNotBlank() }?.let { p ->
            for (s in listOf("http", "https")) { System.setProperty("$s.proxyHost", p.substringBefore(':')); System.setProperty("$s.proxyPort", p.substringAfter(':')) }
        }
        val c = Airanis.context
        fun run(name: String, vararg a: Pair<String, Any>) = runCatching { LocalTools.run(c, name, JSONObject().apply { a.forEach { (k, v) -> put(k, v) } }, "")!! }
            .getOrElse { "FAILED ${it.javaClass.simpleName}: ${it.message}" }
        val out = listOf(
            "web_search" to run("web_search", "query" to "Open-Meteo API"),
            "wikipedia" to run("wikipedia", "query" to "Tour Eiffel", "lang" to "fr"),
            "weather" to run("weather", "place" to "Lyon, France", "days" to 2),
            "web_read" to run("web_read", "url" to "https://example.com/"),
            "web_read local" to run("web_read", "url" to "http://192.168.1.1/"),
        ).joinToString("\n\n========\n\n") { (k, v) -> "## $k\n" + v.take(1500) }
        java.io.File("build/web-test.txt").writeText(out)
    }
}
