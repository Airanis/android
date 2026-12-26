package org.airanis.core

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * A document of the library: the file is kept in the store (attachment), its text is cut into passages indexed in
 * the memory of its place (the project's, or the chat memory), so conversations there find what it says.
 */
data class LibraryDoc(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val mime: String = "",
    val size: Long = 0,
    val projectId: String? = null,
    val memory: String = "",
    val passages: Int = 0,
    val chars: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val assistantId: String? = null,         // of an assistant kept apart (Assistant.apart)
) {
    val group get() = "doc-$id"

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("mime", mime).put("size", size)
        .put("projectId", projectId ?: JSONObject.NULL).put("memory", memory).put("passages", passages).put("chars", chars)
        .put("createdAt", createdAt).put("updatedAt", updatedAt).apply { if (assistantId != null) put("assistantId", assistantId) }

    companion object {
        fun from(j: JSONObject) = LibraryDoc(j.optString("id"), j.optString("name"), j.optString("mime"), j.optLong("size"),
            j.optString("projectId").takeIf { it.isNotBlank() && it != "null" }, j.optString("memory"), j.optInt("passages"),
            j.optInt("chars"), j.optLong("createdAt"), j.optLong("updatedAt"), j.optString("assistantId").takeIf { it.isNotBlank() && it != "null" })
    }
}

class LibraryStore(context: Context) : EntityStore(context, "library") {
    fun list(projectId: String?, assistantId: String? = null): List<LibraryDoc> =
        all().map(LibraryDoc::from).filter { it.id.isNotBlank() && it.projectId == projectId && it.assistantId == assistantId }
    fun everything(): List<LibraryDoc> = all().map(LibraryDoc::from).filter { it.id.isNotBlank() }

    /** Local mode: the files themselves, on the phone. */
    private fun kept(id: String) = java.io.File(java.io.File(app.filesDir, "library-files").apply { mkdirs() }, java.io.File(id).name)

    /** Blocking (network): reads the file, keeps it in the store, indexes its passages in [memory]. */
    fun add(uri: Uri, projectId: String?, memory: String, assistantId: String? = null): LibraryDoc {
        val name = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment.orEmpty()
        val mime = app.contentResolver.getType(uri).orEmpty().ifBlank { "application/octet-stream" }
        val bytes = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val text = TextExtract.text(app, name, mime, bytes) ?: throw IllegalArgumentException("unsupported")
        if (text.isBlank()) throw IllegalArgumentException("empty")
        val doc = LibraryDoc(name = name, mime = mime, size = bytes.size.toLong(), projectId = projectId, memory = memory, assistantId = assistantId)
        if (Airanis.config.local) kept(doc.id).writeBytes(bytes)
        else Gateway.json(Gateway.request("${Airanis.config.storePath}/attachments/${doc.id}")
            .header("X-Airanis-Filename", name.filter { it.code in 32..126 }.ifBlank { "document" })
            .put(bytes.toRequestBody(mime.toMediaTypeOrNull())))
        val passages = TextExtract.passages(text).map { it to JSONObject().put("title", name).put("doc", doc.id) }
        MemoryApi.index(memory, doc.group, passages)
        val saved = doc.copy(passages = passages.size, chars = text.length)
        save(saved.toJson())
        return saved
    }

    /** Blocking (network): removes the passages, the file and the entry. */
    fun remove(doc: LibraryDoc) {
        runCatching { MemoryApi.index(doc.memory, doc.group, emptyList()) }
        if (Airanis.config.local) kept(doc.id).delete()
        else runCatching { Gateway.json(Gateway.request("${Airanis.config.storePath}/attachments/${doc.id}").delete()) }
        delete(doc.id)
    }

    /** Blocking (network): the original file. */
    fun file(doc: LibraryDoc): ByteArray = if (Airanis.config.local) kept(doc.id).readBytes() else Gateway.http.newCall(Gateway.request("${Airanis.config.storePath}/attachments/${doc.id}").build())
        .execute().use { r -> check(r.isSuccessful) { "HTTP ${r.code}" }; r.body!!.bytes() }
}

/** Text of a file: plain text and its relatives, PDF (text layer), Word (.docx), OpenDocument (.odt, .ods, .odp),
 *  PowerPoint (.pptx), EPUB, RTF and HTML. */
object TextExtract {
    private const val PASSAGE = 1500

    /** A PDF's text with a "<!-- page N -->" mark before each page, so the reading tools can cite pages. */
    fun pdfWithPages(c: Context, bytes: ByteArray): String {
        PDFBoxResourceLoader.init(c.applicationContext)
        return PDDocument.load(ByteArrayInputStream(bytes)).use { doc ->
            val strip = PDFTextStripper()
            buildString {
                for (p in 1..doc.numberOfPages) {
                    strip.startPage = p; strip.endPage = p
                    append("<!-- page $p -->\n").append(strip.getText(doc)).append("\n")
                }
            }
        }
    }

    private const val OVERLAP = 200

    fun text(c: Context, name: String, mime: String, bytes: ByteArray): String? {
        val lower = name.lowercase()
        return when {
            mime == "application/pdf" || lower.endsWith(".pdf") -> {
                PDFBoxResourceLoader.init(c.applicationContext)
                PDDocument.load(ByteArrayInputStream(bytes)).use { PDFTextStripper().getText(it) }
            }
            lower.endsWith(".docx") -> xmlText(bytes, "word/document.xml", "</w:p>")
            lower.endsWith(".odt") || lower.endsWith(".ods") || lower.endsWith(".odp") -> xmlText(bytes, "content.xml", "</text:p>")
            lower.endsWith(".pptx") -> zipTexts(bytes, Regex("ppt/slides/slide(\\d+)\\.xml"), "</a:p>")
            lower.endsWith(".epub") -> zipTexts(bytes, Regex(".*\\.(x?html?)"), "</p>")
            lower.endsWith(".rtf") -> rtfText(String(bytes, Charsets.ISO_8859_1))
            lower.endsWith(".html") || lower.endsWith(".htm") || mime == "text/html" -> htmlText(String(bytes, Charsets.UTF_8))
            bytes.take(4096).any { it == 0.toByte() } -> null
            else -> String(bytes, Charsets.UTF_8)
        }
    }

    /** The formats [text] reads besides plain text (for the composer: a zip or binary file of one of these is fine). */
    val READ = setOf("pdf", "docx", "odt", "ods", "odp", "pptx", "epub", "rtf", "html", "htm")

    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&apos;", "'").replace("&nbsp;", " ").replace("&#160;", " ").replace("&amp;", "&")

    private fun htmlText(html: String): String = unescape(html
        .replace(Regex("(?is)<(script|style|head)[^>]*>.*?</\\1>"), "")
        .replace(Regex("(?i)</(p|div|h[1-6]|li|tr)>|<br\\s*/?>"), "\n")
        .replace(Regex("<[^>]+>"), "")).replace(Regex("\n{3,}"), "\n\n").trim()

    /** RTF: the text without its control words and groups of fonts, colours, pictures (enough for the model). */
    private fun rtfText(rtf: String): String {
        var s = rtf.replace(Regex("\\{\\\\\\*[^{}]*(\\{[^{}]*\\}[^{}]*)*\\}"), "")
            .replace(Regex("\\{\\\\(fonttbl|colortbl|stylesheet|info|pict)[^{}]*(\\{[^{}]*\\}[^{}]*)*\\}"), "")
        s = s.replace(Regex("\\\\'([0-9a-fA-F]{2})")) { it.groupValues[1].toInt(16).toChar().toString() }
            .replace(Regex("\\\\u(-?\\d+)\\??")) { (it.groupValues[1].toInt().let { n -> if (n < 0) n + 65536 else n }).toChar().toString() }
            .replace(Regex("\\\\(par|line)\\b ?"), "\n").replace(Regex("\\\\tab\\b ?"), "\t")
            .replace(Regex("\\\\[a-zA-Z]+-?\\d* ?"), "").replace(Regex("[{}]"), "")
        return s.replace(Regex("\n{3,}"), "\n\n").trim()
    }

    /** The text of the zip entries matching [pattern] (slides in their order, the chapters of an EPUB). */
    private fun zipTexts(bytes: ByteArray, pattern: Regex, paragraphEnd: String): String? {
        val parts = sortedMapOf<String, String>(compareBy({ Regex("\\d+").findAll(it).lastOrNull()?.value?.toIntOrNull() ?: 0 }, { it }))
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (pattern.matches(e.name)) parts[e.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        if (parts.isEmpty()) return null
        return parts.values.joinToString("\n\n") { xml ->
            if (paragraphEnd == "</p>") htmlText(xml) else unescape(xml.replace(paragraphEnd, "\n").replace(Regex("<[^>]+>"), ""))
        }
    }

    private fun xmlText(bytes: ByteArray, entry: String, paragraphEnd: String): String? {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: return null
                if (e.name == entry) {
                    val xml = zip.readBytes().toString(Charsets.UTF_8)
                    return xml.replace(paragraphEnd, "\n").replace(Regex("<[^>]+>"), "")
                        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
                }
            }
        }
    }

    /** Passages of about 1 500 characters, cut at a paragraph or a sentence when possible, slightly overlapping. */
    fun passages(text: String): List<String> {
        val clean = text.replace("\r", "").replace(Regex("\n{3,}"), "\n\n").trim()
        val out = mutableListOf<String>()
        var start = 0
        while (start < clean.length) {
            var end = minOf(clean.length, start + PASSAGE)
            if (end < clean.length) {
                val cut = maxOf(clean.lastIndexOf("\n\n", end), clean.lastIndexOf(". ", end))
                if (cut > start + PASSAGE / 2) end = cut + 1
            }
            out += clean.substring(start, end).trim()
            if (end >= clean.length) break
            start = maxOf(end - OVERLAP, start + 1)
        }
        return out.filter { it.isNotBlank() }
    }
}
