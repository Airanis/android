package org.airanis.core

import android.content.Context
import android.net.Uri
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipFile

/**
 * Conversations brought from ChatGPT or Claude: the file each of them gives ("Export data"), a zip or its
 * conversations.json. Read on the phone, one conversation at a time (an export can weigh hundreds of megabytes): nothing
 * of it goes anywhere but the app's own conversations. The web app reads the same files the same way (js/import.js);
 * app/src/test/resources/import.json holds the cases both must pass.
 */
object ConversationImport {
    class Unreadable : Exception()
    /** [added] new ones, [already] here before (never replaced: they may have gone on since). */
    data class Result(val added: Int, val already: Int)

    private val ENTRY = Regex("(^|.*/)conversations[^/]*\\.json$", RegexOption.IGNORE_CASE)

    /** Blocking. Goes through the conversations of the export; Unreadable when it is not one. */
    fun read(c: Context, uri: Uri, found: (Conversation) -> Unit) {
        val copy = File.createTempFile("import", null, c.cacheDir)
        try {
            (c.contentResolver.openInputStream(uri) ?: throw Unreadable()).use { i -> copy.outputStream().use { i.copyTo(it) } }
            read(copy, found)
        } finally { copy.delete() }
    }

    fun read(file: File, found: (Conversation) -> Unit) {
        val zip = file.inputStream().use { it.read() == 'P'.code && it.read() == 'K'.code }
        try {
            if (!zip) { file.inputStream().use { list(it, found) }; return }
            ZipFile(file).use { z ->
                val parts = z.entries().asSequence().filter { !it.isDirectory && ENTRY.matches(it.name) }.toList()
                if (parts.isEmpty()) throw Unreadable()
                parts.forEach { e -> z.getInputStream(e).use { list(it, found) } }
            }
        } catch (e: java.io.IOException) { throw Unreadable() } catch (e: IllegalStateException) { throw Unreadable() }
    }

    /** Blocking: keeps the ones that are not here yet, in the archives if asked. They reach the server with the next sync. */
    fun bring(c: Context, uri: Uri, archive: Boolean, progress: (Int) -> Unit = {}): Result {
        val store = ConversationStore(c)
        var added = 0; var already = 0
        read(c, uri) { conv ->
            if (store.get(conv.id) != null) already++
            else { store.save(if (archive) conv.copy(archived = true) else conv); progress(++added) }
        }
        return Result(added, already)
    }

    // Reading -----------------------------------------------------------------------------------------------------------

    private fun list(input: InputStream, found: (Conversation) -> Unit) {
        val r = JsonReader(input.bufferedReader())
        fun items() { r.beginArray(); while (r.hasNext()) (value(r) as? JSONObject)?.let(::convert)?.let(found); r.endArray() }
        if (r.peek() == JsonToken.BEGIN_ARRAY) { items(); return }
        if (r.peek() != JsonToken.BEGIN_OBJECT) throw Unreadable()
        val single = JSONObject()                       // {"conversations": [...]}, or one conversation alone
        r.beginObject()
        while (r.hasNext()) {
            val name = r.nextName()
            if (name == "conversations" && r.peek() == JsonToken.BEGIN_ARRAY) items() else single.put(name, value(r))
        }
        convert(single)?.let(found)
    }

    private fun value(r: JsonReader): Any = when (r.peek()) {
        JsonToken.BEGIN_OBJECT -> JSONObject().also { o -> r.beginObject(); while (r.hasNext()) o.put(r.nextName(), value(r)); r.endObject() }
        JsonToken.BEGIN_ARRAY -> JSONArray().also { a -> r.beginArray(); while (r.hasNext()) a.put(value(r)); r.endArray() }
        JsonToken.STRING -> r.nextString()
        JsonToken.NUMBER -> r.nextDouble()
        JsonToken.BOOLEAN -> r.nextBoolean()
        else -> { r.nextNull(); JSONObject.NULL }
    }

    fun convert(j: JSONObject): Conversation? = runCatching {
        if (j.optJSONObject("mapping") != null) chatgpt(j) else if (j.optJSONArray("chat_messages") != null) claude(j) else null
    }.getOrNull()

    // JSON's null is the text "null" for optString.
    private fun JSONObject.text(key: String) = if (isNull(key)) "" else optString(key)
    private fun JSONArray?.objects() = (0 until (this?.length() ?: 0)).mapNotNull { this!!.optJSONObject(it) }
    private fun safeId(s: String) = s.filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }.take(80)
    private fun seconds(j: JSONObject, key: String) = j.optDouble(key, 0.0).takeIf { !it.isNaN() }?.let { Math.round(it * 1000) } ?: 0L

    /** 2025-03-01T10:00:00.250000Z (fractions of any length; UTC). */
    private fun date(s: String): Long {
        val m = Regex("(\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d)(?:\\.(\\d+))?.*").matchEntire(s) ?: return 0
        val day = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return day.parse(m.groupValues[1])!!.time + m.groupValues[2].padEnd(3, '0').take(3).toLong()
    }

    /** Adds a message, joined to the one before when the same side goes on (an answer cut by tool calls). */
    private fun MutableList<Message>.push(m: Message) {
        val last = lastOrNull()
        if (last != null && last.role == "assistant" && m.role == "assistant")
            this[size - 1] = last.copy(content = listOf(last.content, m.content).filter { it.isNotEmpty() }.joinToString("\n\n"))
        else add(m)
    }

    private fun done(source: String, id: String, title: String, created: Long, updated: Long, messages: List<Message>, archived: Boolean): Conversation? {
        if (id.isEmpty() || messages.none { it.content.isNotEmpty() }) return null
        return Conversation("$source-$id", title.trim().take(200).ifEmpty { messages[0].content.replace(Regex("\\s+"), " ").take(60) },
            created, if (updated > 0) updated else created, messages, archived = archived,
            extra = JSONObject().put("origin", "import").put("importedFrom", source))
    }

    /** ChatGPT: a tree of messages (an edited question starts a branch); the branch shown last is the one kept. */
    private fun chatgpt(j: JSONObject): Conversation? {
        val tree = j.getJSONObject("mapping")
        var at = j.text("current_node")
        if (!tree.has(at)) at = tree.keys().asSequence().lastOrNull { (tree.optJSONObject(it)?.optJSONArray("children")?.length() ?: 0) == 0 }.orEmpty()
        val path = ArrayDeque<JSONObject>()
        val seen = HashSet<String>()
        while (at.isNotEmpty() && seen.add(at)) {
            val node = tree.optJSONObject(at) ?: break
            node.optJSONObject("message")?.let(path::addFirst)
            at = node.text("parent")
        }
        val messages = mutableListOf<Message>()
        for (m in path) {
            val role = m.optJSONObject("author")?.text("role")
            val content = m.optJSONObject("content") ?: continue
            val meta = m.optJSONObject("metadata")
            if (role != "user" && role != "assistant" || meta?.optBoolean("is_visually_hidden_from_conversation") == true) continue
            if (content.text("content_type") !in listOf("text", "multimodal_text") || m.text("recipient") !in listOf("", "all")) continue
            val parts = content.optJSONArray("parts") ?: JSONArray()
            val texts = (0 until parts.length()).map { i ->
                when (val p = parts.opt(i)) {
                    is String -> p
                    is JSONObject -> if (p.text("content_type") == "audio_transcription") p.text("text") else ""
                    else -> ""
                }
            }
            // Marks of its own interface (sources, cards), between private characters.
            val said = texts.filter { it.isNotEmpty() }.joinToString("\n").replace(Regex("\uE200[^\uE201]*\uE201"), "").replace(Regex("[\uE200-\uE206]"), "").trim()
            var files = meta?.optJSONArray("attachments").objects().map { it.text("name") }.filter { it.isNotEmpty() }
            if (files.isEmpty() && parts.objects().any { it.text("content_type") == "image_asset_pointer" }) files = listOf("image")
            if (said.isNotEmpty() || files.isNotEmpty()) messages.push(Message(role!!, said, files = files))
        }
        return done("chatgpt", safeId(j.text("conversation_id").ifEmpty { j.text("id") }), j.text("title"),
            seconds(j, "create_time"), seconds(j, "update_time"), messages, j.optBoolean("is_archived"))
    }

    private fun claude(j: JSONObject): Conversation? {
        val messages = mutableListOf<Message>()
        for (m in j.getJSONArray("chat_messages").objects()) {
            val blocks = m.optJSONArray("content").objects().filter { it.text("type") == "text" }.map { it.text("text") }.filter { it.isNotEmpty() }
            val said = (if (blocks.isNotEmpty()) blocks.joinToString("\n\n") else m.text("text"))
                .replace(Regex("```\\s*\\nThis block is not supported on your current device yet\\.\\s*\\n```"), "").replace(Regex("\n{3,}"), "\n\n").trim()
            val attached = m.optJSONArray("attachments").objects().filter { it.text("file_name").isNotEmpty() || it.text("extracted_content").isNotEmpty() }
            fun name(a: JSONObject) = a.text("file_name").ifEmpty { "text" }
            val files = (attached.map(::name) + m.optJSONArray("files").objects().map { it.text("file_name") }.filter { it.isNotEmpty() }).distinct()
            val documents = attached.filter { it.text("extracted_content").isNotEmpty() }.joinToString("\n\n") {
                "<document name=\"${name(it).replace('"', '\'').replace('\n', ' ')}\">\n${it.text("extracted_content")}\n</document>" }
            if (said.isNotEmpty() || files.isNotEmpty())
                messages.push(Message(if (m.text("sender") == "human") "user" else "assistant", said, files = files, documents = documents))
        }
        return done("claude", safeId(j.text("uuid")), j.text("name"), date(j.text("created_at")), date(j.text("updated_at")), messages, false)
    }
}
