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
    val zone: Zone? = null,                   // the part of the last of [images] that was highlighted, sent with it (not kept)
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
    // A shared conversation (Sharing.kt): who wrote it (checked by the store), and whom it names with "@".
    val authorId: String = "",
    val authorName: String = "",
    val mentions: List<String> = emptyList(),
    val command: String = "",                 // "group.tool": a tool called with "/" (Commands), without the model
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
        if (authorId.isNotEmpty()) put("authorId", authorId).put("authorName", authorName)
        if (mentions.isNotEmpty()) put("mentions", JSONArray(mentions))
        if (command.isNotEmpty()) put("command", command)
    }

    companion object {
        fun from(j: JSONObject) = Message(j.optString("role"), j.optString("content"), failed = j.optBoolean("failed"),
            files = j.optJSONArray("files")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
            documents = j.optString("documents"), pinned = j.optBoolean("pinned"), queued = j.optBoolean("queued"),
            local = j.optBoolean("local"), image = j.optString("image"),
            versions = j.optJSONArray("versions")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
            version = j.optInt("version"), sent = j.optString("sent"), command = j.optString("command"),
            authorId = j.optString("authorId"), authorName = j.optString("authorName"),
            mentions = j.optJSONArray("mentions")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
            media = j.optJSONArray("media")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
            tools = j.optJSONArray("tools")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(ToolCall::from) } }.orEmpty(),
            widgets = j.optJSONArray("widgets")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Widget::from) } }.orEmpty(),
            creations = j.optJSONArray("creations")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(Creation::from) } }.orEmpty())
    }
}

/** The part of a picture the person highlighted (ui/ZoneEditor.kt), in base64: [mask], white on black, for the tools;
 *  [view], the picture with the part in colour, small, for the model to know what is there. */
data class Zone(val mask: String, val view: String) {
    fun toJson(): JSONObject = JSONObject().put("mask", mask).put("view", view)
    companion object { fun from(j: JSONObject) = Zone(j.optString("mask"), j.optString("view")) }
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
    /** Whose it is when someone shares it with this person (their id in the store); blank for one's own. */
    val sharedOwner: String get() = extra.optString("sharedOwner")
    val sharedOwnerName: String get() = extra.optString("sharedOwnerName")
    val isTheirs: Boolean get() = sharedOwner.isNotEmpty()
    /** The updatedAt of the store's copy this one comes from (null: not known): two people writing at once lose nothing. */
    val base: Long? get() = if (extra.has("base")) extra.optLong("base") else null
    /** The assistant it was started with, as it was then. */
    val assistant: Assistant? get() = extra.optJSONObject("assistant")?.let(Assistant::from)?.takeIf { it.name.isNotEmpty() }
    /** The app attached to it: the last page the assistant made or changed in it (its artifact's id). */
    val app: String? get() = messages.asReversed().firstNotNullOfOrNull { m ->
        m.widgets.lastOrNull { it.type == "artifact" && it.data.optString("type") == "html" }?.data?.optString("id")?.takeIf { it.isNotBlank() }
    }
    val storeVersion: Long get() = extra.optLong("storeVersion")

    /** The same, now that the store has it as [base], version [version]. */
    fun keptAs(base: Long, version: Long): Conversation =
        copy(extra = JSONObject(extra.toString()).put("base", base).put("storeVersion", version))

    /** The same, received from [owner]. Without the mini-app it came from: its buttons and its tool would run with this
     *  person's rights, on someone else's word. */
    fun from(owner: String, ownerName: String): Conversation =
        copy(extra = JSONObject(extra.toString()).put("sharedOwner", owner).put("sharedOwnerName", ownerName).apply { remove("miniapp") })

    /** A new conversation of this person's going on from message [i]: what was said up to it, this one untouched. [me]:
     *  their id, when others are in it too; the copy is private, and the files made there are read through it. */
    fun branch(i: Int, shared: Boolean, me: String): Conversation {
        val now = System.currentTimeMillis()
        val through = if (shared) JSONObject().put("owner", sharedOwner.ifEmpty { me }).put("id", id) else null
        return Conversation(title = title, createdAt = now, updatedAt = now, projectId = if (isTheirs) null else projectId,
            messages = messages.take(i + 1).map { m -> m.copy(mentions = emptyList(), pinned = false, creations = m.creations.map { k ->
                if (through == null || k.sharedIn != null) k else k.copy(sharedIn = through) }) },
            extra = JSONObject().put("branchOf", JSONObject().put("id", id).put("title", title)).apply {
                extra.optJSONObject("assistant")?.let { put("assistant", JSONObject(it.toString())) }
                if (!isTheirs) extra.optJSONObject("miniapp")?.let { put("miniapp", JSONObject(it.toString())) } })
    }

    /** What the store receives: without what only this phone needs. */
    fun toStore(): JSONObject = toJson().apply { LOCAL_FIELDS.forEach { remove(it) } }

    fun toJson(): JSONObject = JSONObject(extra.toString()).put("id", id).put("title", title).put("createdAt", createdAt)
        .put("updatedAt", updatedAt).put("origin", extra.optString("origin").ifBlank { "android" })
        .put("projectId", projectId ?: JSONObject.NULL).put("pinned", pinned).put("archived", archived)
        .put("messages", JSONArray().apply { messages.forEach { put(it.toJson()) } })

    companion object {
        private val LOCAL_FIELDS = listOf("sharedOwner", "sharedOwnerName", "base", "storeVersion")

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
 * (kind "conversation"), the newest copy winning by updatedAt. Works offline; [sync] catches up. Those shared with the
 * person are kept beside them ([Conversation.isTheirs]); in a shared one, what everyone wrote is kept (Sharing.kt).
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

    private fun write(c: Conversation) = synchronized(cache) {
        val f = File(dir, "${c.id}.json")
        f.writeText(c.toJson().toString())
        cache[f.path] = (f.lastModified() to f.length()) to c
    }

    private fun forget(id: String) = synchronized(cache) { File(dir, "$id.json").let { f -> f.delete(); cache.remove(f.path) } }

    fun save(c: Conversation) {
        if (c.temporary) return
        synchronized(cache) {
            write(c.copy(messages = c.messages.map { it.copy(images = emptyList()) }))
            pending.edit().putBoolean("put:${c.id}", true).apply()
        }
    }

    /** Changed here and not sent yet. */
    fun waiting(id: String) = pending.contains("put:$id")

    fun delete(id: String) {
        forget(id)
        pending.edit().remove("put:$id").putBoolean("del:$id", true).apply()
    }

    /** Sends the kept copy of [id]; what others wrote meanwhile comes back with the answer. */
    private fun send(id: String) {
        val sent = get(id) ?: run { pending.edit().remove("put:$id").apply(); return }
        val base = sent.base?.let { latest(id, it) } ?: if (sent.isTheirs || Sharing.isShared(app, sent)) 0L else null
        val r = try { StoreApi.putConversation(sent.sharedOwner, id, sent.toStore(), base) }
        catch (e: ApiError) {
            // No longer shared with this person (or deleted by its owner): the change has nowhere to go.
            if (sent.isTheirs && e.status in listOf(403, 404)) { pending.edit().remove("put:$id").apply(); forget(id); return }
            throw e
        }
        if (r.optBoolean("stale")) { pending.edit().remove("put:$id").apply(); return }
        val at = r.optLong("updatedAt", sent.updatedAt)
        val version = r.optLong("version")
        synchronized(cache) {
            val now = get(id) ?: return
            val same = now === sent                          // else changed while it was being sent: sent again after
            val merged = r.optString("data").takeIf { r.optBoolean("merged") && it.isNotBlank() }
            if (merged == null) {
                sent.base?.let { bases["$id:$it"] = at }
                write((if (same) now.copy(updatedAt = at) else now).keptAs(at, version))
            } else if (same) write(received(JSONObject(merged), id, sent.sharedOwner, sent.sharedOwnerName, at, version))
            if (same) pending.edit().remove("put:$id").apply()
        }
    }

    private fun received(data: JSONObject, id: String, owner: String, ownerName: String, base: Long, version: Long): Conversation =
        Conversation.from(data).copy(id = id).let { if (owner.isEmpty()) it else it.from(owner, ownerName) }.keptAs(base, version)

    /** The store's copy that [base] has become since: a screen still holds the conversation as it was before the last
     *  sending, and nobody else wrote in between. */
    private fun latest(id: String, base: Long): Long {
        var b = base
        repeat(100) { b = bases["$id:$b"]?.takeIf { it != b } ?: return b }
        return b
    }

    /** Blocking: a shared conversation read again, if someone wrote in it. */
    fun refresh(id: String) {
        if (pending.contains("put:$id")) { send(id); return }
        val c = get(id) ?: return
        val r = StoreApi.conversation(c.sharedOwner, id, c.storeVersion)
        val data = r.data ?: return
        synchronized(cache) {
            if (pending.contains("put:$id") || get(id) == null) return
            write(received(data, id, c.sharedOwner, c.sharedOwnerName, data.optLong("updatedAt"), r.version))
        }
    }

    /** What others share with this person: the new and changed ones read, those no longer shared removed. */
    private fun receiveShared() {
        val items = StoreApi.sharedWithMe()
        val still = HashSet<String>()
        // The id names a file here, and someone else chose it.
        for (i in items.filter { it.kind == "conversation" && it.id.matches(Regex("[A-Za-z0-9_-]{1,120}")) }) {
            val here = get(i.id)
            if (here != null && here.sharedOwner != i.owner) continue          // one's own is never replaced
            still += i.id
            if (pending.contains("put:${i.id}") || pending.contains("del:${i.id}") || here?.storeVersion == i.version) continue
            val r = runCatching { StoreApi.sharedItem(i.owner, i.kind, i.id) }.getOrNull() ?: continue
            val data = r.data ?: continue
            synchronized(cache) {
                if (!pending.contains("put:${i.id}")) write(received(data, i.id, i.owner, i.ownerName, data.optLong("updatedAt"), r.version))
            }
        }
        for (c in list()) if (c.isTheirs && c.id !in still && !pending.contains("put:${c.id}")) forget(c.id)
        Sharing.receiveProjects(app, items.filter { it.kind == "project" })
        Sharing.receiveAssistants(app, items.filter { it.kind == "assistant" })
    }

    /** Blocking (Dispatchers.IO): sends local changes, then takes newer copies from the store: only what changed
     *  since the last sync (the store's cursor), not every conversation each time. */
    fun sync() {
        if (!Auth(app).isSignedIn) return
        if (Airanis.config.local) { pending.edit().clear().apply(); return }     // no server: the phone's copy is the only one
        for (key in pending.all.keys.toList()) {
            val id = key.substringAfter(':')
            runCatching {
                if (key.startsWith("del:")) { StoreApi.delete("conversation", id); pending.edit().remove(key).apply() } else send(id)
            }
        }
        val cursorKey = dir.name
        val (records, now) = StoreApi.changes("conversation", java.lang.Double.longBitsToDouble(cursors.getLong(cursorKey, 0L)))
        for (r in records) {
            if (r.deleted) {
                if (!pending.contains("put:${r.id}")) forget(r.id)
                continue
            }
            val remote = r.data?.let { runCatching { Conversation.from(it) }.getOrNull() } ?: continue
            if (remote.id.isBlank() || pending.contains("del:${remote.id}")) continue
            synchronized(cache) {
                val here = get(remote.id)
                // A shared one with a change waiting: sending it brings what the others wrote.
                if (here != null && pending.contains("put:${remote.id}") && Sharing.isShared(app, here)) return@synchronized
                if ((here?.updatedAt ?: -1) < remote.updatedAt) write(remote.keptAs(remote.updatedAt, r.version))
            }
        }
        cursors.edit().putLong(cursorKey, java.lang.Double.doubleToRawLongBits(now)).apply()
        runCatching { receiveShared() }                 // offline meanwhile, or a store that does not share: kept as they are
    }

    companion object {
        /** path -> ((lastModified, length), conversation), shared by every screen of the process. */
        private val cache = HashMap<String, Pair<Pair<Long, Long>, Conversation>>()
        /** "id:base" -> the base that replaced it, when this phone's own sending did ([latest]). */
        private val bases = java.util.concurrent.ConcurrentHashMap<String, Long>()
    }
}
