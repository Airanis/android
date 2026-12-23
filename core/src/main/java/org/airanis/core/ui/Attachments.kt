package org.airanis.core.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.OpenableColumns

/**
 * Reads a file picked in the composer. Text-like files (plain text, Markdown, CSV, JSON, code…) become a
 * <document> block sent with the message; so do OpenDocument, EPUB, RTF and HTML (their text). A PDF with a text
 * layer is read as text, a scan becomes images of its first pages, which a vision model reads. Word, Excel and
 * PowerPoint also go whole to the office tools; sounds and videos to the audio tools. Other binary files are refused.
 */
object Attachments {
    /** [raw]: the file itself, for an Office document the tools read and edit (see ConversationFiles). */
    class Read(val name: String, val text: String?, val images: List<Bitmap>, val raw: ByteArray? = null,
               val rawName: String = name)

    private const val MAX_TEXT = 120_000
    /** Longer texts (a book, a big report) are not put in the message: sent whole to the reading tools. */
    private const val LONG_TEXT = 61_440
    private const val PREVIEW = 3_072
    private const val MAX_PDF_PAGES = 6

    fun read(c: Context, uri: Uri): Read? {
        val name = c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment.orEmpty()
        val type = c.contentResolver.getType(uri).orEmpty()
        val pdf = type == "application/pdf" || name.endsWith(".pdf", true)
        val bytes = c.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        if (pdf) {
            // A PDF with a text layer is read as text (long: to the reading tools); a scan, as images of its pages.
            val text = runCatching { org.airanis.core.TextExtract.text(c, name, "application/pdf", bytes) }.getOrNull()
            if (text.isNullOrBlank() || text.count { it.isLetter() } < 200) return Read(name, null, pdfPages(c, uri))
            if (text.length > LONG_TEXT) return textRead(name, runCatching { org.airanis.core.TextExtract.pdfWithPages(c, bytes) }.getOrDefault(text))
            return textRead(name, text)
        }
        val safe = name.replace("\"", "'")
        if (org.airanis.core.ConversationFiles.media(name)) {
            // A sound or a video: the model only knows its name; the tools that take files get it whole.
            if (bytes.size > org.airanis.core.ConversationFiles.MAX_BYTES) return Read(name,
                "<attachment name=\"$safe\">(too large for the tools: 20 MB at most; cut it first)</attachment>", emptyList())
            return Read(name, "<attachment name=\"$safe\" type=\"${org.airanis.core.ConversationFiles.type(name)}\">" +
                "(sound or video file: the audio tools can work on it)</attachment>", emptyList(), bytes)
        }
        if (org.airanis.core.ConversationFiles.wanted(name)) {
            // Word: its text for the model; Excel, PowerPoint: the office tools read them.
            val full = runCatching { org.airanis.core.TextExtract.text(c, name, type, bytes) }.getOrNull()
            if (full != null && full.length > LONG_TEXT) return textRead(name, full)   // a manuscript: the reading tools
            val text = full?.let { if (it.length > MAX_TEXT) it.take(MAX_TEXT) + "\n[…]" else it }
            return Read(name, "<document name=\"$safe\">\n${text ?: "(office file: read it with the office tools)"}\n</document>",
                emptyList(), bytes)
        }
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext in org.airanis.core.TextExtract.READ || type == "text/html") {
            val text = runCatching { org.airanis.core.TextExtract.text(c, name, type, bytes) }.getOrNull()
            if (!text.isNullOrBlank()) return textRead(name, text)
        }
        if (bytes.take(4096).any { it == 0.toByte() }) return null   // binary
        return textRead(name, String(bytes, Charsets.UTF_8))
    }

    private fun textRead(name: String, text: String): Read {
        val safeName = name.replace("\"", "'")
        if (text.length > LONG_TEXT) {
            val start = text.take(PREVIEW).trimEnd()
            return Read(name, "<document name=\"$safeName\" long=\"true\" characters=\"${text.length}\">\n$start\n[…]\n" +
                "(Long document, sent whole to the reading tools: use them to answer about it.)\n</document>",
                emptyList(), text.toByteArray(Charsets.UTF_8), "$name.txt")
        }
        val shown = if (text.length > MAX_TEXT) text.take(MAX_TEXT) + "\n[…]" else text
        return Read(name, "<document name=\"$safeName\">\n$shown\n</document>", emptyList())
    }

    private fun pdfPages(c: Context, uri: Uri): List<Bitmap> =
        c.contentResolver.openFileDescriptor(uri, "r")!!.use { fd ->
            PdfRenderer(fd).use { pdf ->
                (0 until minOf(pdf.pageCount, MAX_PDF_PAGES)).map { i ->
                    pdf.openPage(i).use { page ->
                        val scale = 1536f / maxOf(page.width, page.height)
                        Bitmap.createBitmap((page.width * scale).toInt(), (page.height * scale).toInt(), Bitmap.Config.ARGB_8888).also {
                            it.eraseColor(Color.WHITE)
                            page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                }
            }
        }
}
