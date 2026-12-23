package org.airanis.core

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Whole files of a conversation that tools need as they are (Office documents to read or edit): kept on the phone,
 *  sent with each request of that conversation in the "files" field; the model never sees them, only their names.
 *  The versions tools make are added too, so "now add a slide" works on the last one. */
object ConversationFiles {
    private const val MAX_FILES = 5
    const val MAX_BYTES = 20L * 1024 * 1024
    private const val KEEP_MS = 30L * 24 * 3600 * 1000
    private val OFFICE = setOf("docx", "xlsx", "pptx")
    /** Sounds and videos: the audio tools of a server (voice, editing, transcription…) work on them. */
    val MEDIA = mapOf("mp3" to "audio/mpeg", "wav" to "audio/wav", "m4a" to "audio/mp4", "aac" to "audio/aac",
        "ogg" to "audio/ogg", "oga" to "audio/ogg", "opus" to "audio/opus", "flac" to "audio/flac", "amr" to "audio/amr",
        "weba" to "audio/webm", "mp4" to "video/mp4", "mov" to "video/quicktime", "webm" to "video/webm", "3gp" to "video/3gpp",
        "mkv" to "video/x-matroska")

    fun wanted(name: String): Boolean = name.substringAfterLast('.', "").lowercase().let { it in OFFICE || it in MEDIA }
    fun media(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in MEDIA

    private fun folder(c: Context, conversation: String): File =
        File(c.filesDir, "conversation-files/${conversation.replace(Regex("[^\\w-]"), "_")}")

    fun add(c: Context, conversation: String, name: String, bytes: ByteArray) {
        if (conversation.isBlank()) return
        val dir = folder(c, conversation).apply { mkdirs() }
        File(dir, File(name).name.ifBlank { "file" }).writeBytes(bytes)
    }

    /** The most recent files first in, last out, within the limits: [{name, type, data}]. */
    fun payload(c: Context, conversation: String, extra: List<Pair<String, ByteArray>> = emptyList()): JSONArray {
        val files = (folder(c, conversation).listFiles()?.sortedBy { it.lastModified() }.orEmpty()
            .map { it.name to it.readBytes() } + extra).takeLast(MAX_FILES)
        val out = JSONArray()
        var total = 0L
        for ((name, bytes) in files.reversed()) {
            total += bytes.size
            if (total > MAX_BYTES) break
            out.put(JSONObject().put("name", name).put("type", type(name)).put("data", Base64.encodeToString(bytes, Base64.NO_WRAP)))
        }
        return JSONArray((0 until out.length()).map { out.get(it) }.reversed())
    }

    fun delete(c: Context, conversation: String) { folder(c, conversation).deleteRecursively() }

    /** Forgets the files of conversations untouched for 30 days. */
    fun prune(c: Context) {
        val now = System.currentTimeMillis()
        File(c.filesDir, "conversation-files").listFiles()?.forEach { dir ->
            if ((dir.listFiles()?.maxOfOrNull { it.lastModified() } ?: 0L) < now - KEEP_MS) dir.deleteRecursively()
        }
    }

    fun type(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "txt" -> "text/plain"
        "md" -> "text/markdown"
        else -> MEDIA[name.substringAfterLast('.', "").lowercase()] ?: "application/octet-stream"
    }
}
