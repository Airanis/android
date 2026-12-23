package org.airanis.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

data class Message(
    val role: String,                         // "user" or "assistant"
    val content: String,
    val images: List<String> = emptyList(),   // base64, sent with this message only (not kept in the store)
    val failed: Boolean = false,
    val files: List<String> = emptyList(),    // names of the attached files, shown under the message
    val documents: String = "",               // text of the attached documents, sent to the model with the message
    val pinned: Boolean = false,              // listed in Pinned messages (drawer)
    val creations: List<Creation> = emptyList(),   // files the tools made with this answer (shown under it)
    val queued: Boolean = false,              // written offline: sent (and answered) when the network is back (Outbox)
    val local: Boolean = false,               // answered by the phone's own model (LocalModel)
    val tools: List<ToolCall> = emptyList(),  // the tools called for this answer (shown under it)
    val widgets: List<Widget> = emptyList(),  // results the tools gave to be drawn (a chart, a table…), under it
    val image: String = "",                   // a picture above an answer (a URL or a gateway path): a chat's greeting
    // Other answers to choose from (a card's other greetings, the answers before a Regenerate): all of them with the one
    // shown, [version] is its place; [content] is always versions[version]. Swiped left/right on the last answer.
    val versions: List<String> = emptyList(),
    val version: Int = 0,
    val media: List<String> = emptyList(),    // pictures and videos the user attached, kept on this phone (ChatMedia)
    val sent: String = "",                    // local mode: what left for the API for this answer (SentRequest, JSON)
) {
    /** The same message showing another of its versions (wraps around). */
    fun showing(step: Int): Message {
        if (versions.size < 2) return this
        val i = Math.floorMod(version + step, versions.size)
        return copy(content = versions[i], version = i)
    }

    /** What the model receives: the message, then each document as <document name="…">…</document>. */
    fun modelContent(): String = if (documents.isBlank()) content else content + "\n\n" + documents

    fun toJson(): JSONObject = JSONObject().put("role", role).put("content", content).apply {
        if (failed) put("failed", true)
        if (files.isNotEmpty()) put("files", JSONArray(files))
        if (documents.isNotEmpty()) put("documents", documents)
        if (pinned) put("pinned", true)
        if (creations.isNotEmpty()) put("creations", JSONArray(creations.map { it.toJson() }))
        if (queued) put("queued", true)
        if (local) put("local", true)
        if (tools.isNotEmpty()) put("tools", JSONArray(tools.map { it.toJson() }))
        if (widgets.isNotEmpty()) put("widgets", JSONArray(widgets.map { it.toJson() }))
        if (image.isNotEmpty()) put("image", image)
        if (versions.size > 1) { put("versions", JSONArray(versions)); put("version", version) }
        if (media.isNotEmpty()) put("media", JSONArray(media))
        if (sent.isNotEmpty()) put("sent", sent)
    }

    companion object {
        fun from(j: JSONObject) = Message(j.optString("role"), j.optString("content"), failed = j.optBoolean("failed"),
            files = j.optJSONArray("files")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
            documents = j.optString("documents"), pinned = j.optBoolean("pinned"), queued = j.optBoolean("queued"),
            local = j.optBoolean("local"), image = j.optString("image"),
            versions = j.optJSONArray("versions")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
            version = j.optInt("version"), sent = j.optString("sent"),
            media = j.optJSONArray("media")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
            tools = j.optJSONArray("tools")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(ToolCall::from) } }.orEmpty(),
            widgets = j.optJSONArray("widgets")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Widget::from) } }.orEmpty(),
            creations = j.optJSONArray("creations")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Creation::from) } }.orEmpty())
    }
}

/** A result a tool gave to be drawn (harness widgets.py): [type] says how ("chart", "table", "tablature"…), [data]
 *  holds what to draw. Drawn by ui/Widgets.kt; a type the app does not know is shown as text. */
data class Widget(val id: String, val type: String, val title: String, val data: JSONObject) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("type", type).put("title", title).put("data", data)
    companion object {
        fun from(j: JSONObject) = Widget(j.optString("id"), j.optString("type"), j.optString("title"), j.optJSONObject("data") ?: JSONObject())
    }
}

/** A tool called for an answer: what was asked of it and what it answered (both shortened by the server). */
data class ToolCall(val group: String, val label: String, val tool: String, val arguments: String, val ok: Boolean, val result: String) {
    fun toJson(): JSONObject = JSONObject().put("group", group).put("label", label).put("tool", tool)
        .put("arguments", arguments).put("ok", ok).put("result", result)
    companion object {
        fun from(j: JSONObject) = ToolCall(j.optString("group"), j.optString("label").ifBlank { j.optString("group") },
            j.optString("tool"), j.optString("arguments"), j.optBoolean("ok", true), j.optString("result"))
    }
}

data class Conversation(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val messages: List<Message> = emptyList(),
    val temporary: Boolean = false,          // never saved, never remembered
    val projectId: String? = null,
    val pinned: Boolean = false,             // shown first in the drawer
    val archived: Boolean = false,           // out of the drawer, in Archives
    val extra: JSONObject = JSONObject(),    // fields written by others (origin, scheduler…), kept as they are
) {
    fun toJson(): JSONObject = JSONObject(extra.toString()).put("id", id).put("title", title).put("createdAt", createdAt)
        .put("updatedAt", updatedAt).put("origin", extra.optString("origin").ifBlank { "android" })
        .put("projectId", projectId ?: JSONObject.NULL).put("pinned", pinned).put("archived", archived)
        .put("messages", JSONArray().apply { messages.forEach { put(it.toJson()) } })

    companion object {
        fun from(j: JSONObject): Conversation {
            val arr = j.optJSONArray("messages") ?: JSONArray()
            // The other fields, without writing out and parsing again the messages (most of the text).
            val extra = JSONObject(j, j.keys().asSequence().filter { it != "messages" }.toList().toTypedArray())
            return Conversation(j.optString("id"), j.optString("title"), j.optLong("createdAt"), j.optLong("updatedAt"),
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(Message::from) },
                projectId = j.optString("projectId").takeIf { it.isNotBlank() && it != "null" },
                pinned = j.optBoolean("pinned"), archived = j.optBoolean("archived"), extra = extra)
        }
    }
}

/**
 * Conversations of the signed-in user: kept on the phone (one JSON file each, per account) and in the store
 * (kind "conversation"), the newest copy winning by updatedAt. Works offline; [sync] catches up.
 */
class ConversationStore(context: Context) {
    private val app = context.applicationContext
    private val dir: File get() {
        val who = Auth(app).profile?.username ?: "guest"
        val hash = MessageDigest.getInstance("SHA-256").digest(who.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
        return File(app.filesDir, "conversations/$hash").apply { mkdirs() }
    }
    private val pending get() = app.getSharedPreferences("airanis_sync", Context.MODE_PRIVATE)
    /** The store's `now` at the last sync, per account (not in [pending], whose every key is a change to send). */
    private val cursors get() = app.getSharedPreferences("airanis_sync_cursor", Context.MODE_PRIVATE)

    /** Every conversation, newest first. Files read once per process and again only when they change: with hundreds
     *  of conversations, reading and parsing them all at each call (drawer, sync, screens) made the app crawl. */
    fun list(): List<Conversation> {
        val dir = dir                         // the account's folder: worked out once (it reads the session)
        val files = dir.listFiles { f -> f.extension == "json" }.orEmpty()
        val out = ArrayList<Conversation>(files.size)
        synchronized(cache) {
            val seen = HashSet<String>(files.size)
            for (f in files) {
                seen += f.path
                val stamp = f.lastModified() to f.length()
                val hit = cache[f.path]
                val conv = if (hit != null && hit.first == stamp) hit.second
                    else runCatching { Conversation.from(JSONObject(f.readText())) }.getOrNull()?.also { cache[f.path] = stamp to it }
                if (conv != null) out += conv
            }
            cache.keys.retainAll { !it.startsWith(dir.path + "/") || it in seen }
        }
        return out.sortedByDescending { it.updatedAt }
    }

    fun get(id: String): Conversation? = File(dir, "$id.json").takeIf { it.isFile }?.let { f ->
        val stamp = f.lastModified() to f.length()
        synchronized(cache) { cache[f.path]?.takeIf { it.first == stamp }?.second }
            ?: runCatching { Conversation.from(JSONObject(f.readText())) }.getOrNull()?.also { synchronized(cache) { cache[f.path] = stamp to it } }
    }

    /** True once [list] has read this account's files: it then answers without touching the disk much. */
    val warm: Boolean get() = dir.let { d ->
        synchronized(cache) { cache.keys.any { it.startsWith(d.path + "/") } } || d.listFiles { f -> f.extension == "json" }.isNullOrEmpty()
    }

    private fun write(c: Conversation) {
        val f = File(dir, "${c.id}.json")
        f.writeText(c.toJson().toString())
        synchronized(cache) { cache[f.path] = (f.lastModified() to f.length()) to c }
    }

    fun save(c: Conversation) {
        if (c.temporary) return
        write(c.copy(messages = c.messages.map { it.copy(images = emptyList()) }))
        pending.edit().putBoolean("put:${c.id}", true).apply()
    }

    fun delete(id: String) {
        File(dir, "$id.json").let { f -> f.delete(); synchronized(cache) { cache.remove(f.path) } }
        pending.edit().remove("put:$id").putBoolean("del:$id", true).apply()
    }

    /** Blocking (Dispatchers.IO): sends local changes, then takes newer copies from the store: only what changed
     *  since the last sync (the store's cursor), not every conversation each time. */
    fun sync() {
        if (!Auth(app).isSignedIn) return
        if (Airanis.config.local) { pending.edit().clear().apply(); return }     // no server: the phone's copy is the only one
        for (key in pending.all.keys.toList()) {
            val id = key.substringAfter(':')
            runCatching {
                if (key.startsWith("del:")) StoreApi.delete("conversation", id)
                else get(id)?.let { StoreApi.put("conversation", id, it.toJson()) }
                pending.edit().remove(key).apply()
            }
        }
        val cursorKey = dir.name
        val (records, now) = StoreApi.changes("conversation", java.lang.Double.longBitsToDouble(cursors.getLong(cursorKey, 0L)))
        for (r in records) {
            if (r.deleted) {
                if (!pending.contains("put:${r.id}")) File(dir, "${r.id}.json").let { f -> f.delete(); synchronized(cache) { cache.remove(f.path) } }
                continue
            }
            val remote = r.data?.let { runCatching { Conversation.from(it) }.getOrNull() } ?: continue
            if (remote.id.isBlank() || pending.contains("del:${remote.id}")) continue
            if ((get(remote.id)?.updatedAt ?: -1) < remote.updatedAt) write(remote)
        }
        cursors.edit().putLong(cursorKey, java.lang.Double.doubleToRawLongBits(now)).apply()
    }

    companion object {
        /** path -> ((lastModified, length), conversation), shared by every screen of the process. */
        private val cache = HashMap<String, Pair<Pair<Long, Long>, Conversation>>()
    }
}
