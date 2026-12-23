package org.airanis.example

import androidx.test.core.app.ApplicationProvider
import org.airanis.core.TextExtract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The attachments read as text besides plain text and PDF: OpenDocument, PowerPoint, EPUB, RTF, HTML. */
@RunWith(RobolectricTestRunner::class)
class TextExtractTest {
    private val app = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
    }.toByteArray()

    @Test fun openDocument() {
        val odt = zip("mimetype" to "application/vnd.oasis.opendocument.text",
            "content.xml" to "<office:text><text:p>Premier &amp; second</text:p><text:p>Fin</text:p></office:text>")
        assertEquals("Premier & second\nFin", TextExtract.text(app, "lettre.odt", "", odt)!!.trim())
    }

    @Test fun slidesInTheirOrder() {
        val pptx = zip("ppt/slides/slide10.xml" to "<a:p>Dix</a:p>", "ppt/slides/slide2.xml" to "<a:p>Deux</a:p>")
        val text = TextExtract.text(app, "deck.pptx", "", pptx)!!
        assertTrue(text.indexOf("Deux") < text.indexOf("Dix"))
    }

    @Test fun epubChapters() {
        val epub = zip("mimetype" to "application/epub+zip",
            "OEBPS/ch1.xhtml" to "<html><head><title>x</title></head><body><p>Il était une fois</p></body></html>",
            "OEBPS/ch2.xhtml" to "<html><body><p>La suite</p></body></html>")
        val text = TextExtract.text(app, "conte.epub", "", epub)!!
        assertTrue(text.contains("Il était une fois") && text.contains("La suite"))
        assertFalse(text.contains("<p>"))
    }

    @Test fun rtfAndHtml() {
        val rtf = "{\\rtf1\\ansi{\\fonttbl{\\f0 Arial;}}\\f0 Caf\\'e9 cr\\u232?me\\par Ligne deux}"
        assertEquals("Café crème\nLigne deux", TextExtract.text(app, "note.rtf", "", rtf.toByteArray(Charsets.ISO_8859_1)))
        val html = "<html><head><style>p{}</style></head><body><h1>Titre</h1><p>Un &nbsp;texte</p><script>x()</script></body></html>"
        assertEquals("Titre\nUn  texte", TextExtract.text(app, "page.html", "text/html", html.toByteArray()))
    }
}
