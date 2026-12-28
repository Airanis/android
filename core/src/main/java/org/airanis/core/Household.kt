package org.airanis.core

import org.airanis.core.ui.Notice
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.content.FileProvider
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Files of the account (Airanis Store attachments): upload, download, open, share. Blocking calls: Dispatchers.IO. */
object Files {
    private val base get() = Airanis.config.storePath

    data class Picked(val name: String, val mime: String, val bytes: ByteArray)

    fun read(c: Context, uri: Uri): Picked {
        val name = c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment.orEmpty().ifBlank { "file" }
        val mime = c.contentResolver.getType(uri).orEmpty().ifBlank { "application/octet-stream" }
        return Picked(name, mime, c.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
    }

    /** Keeps the file in the account's attachments; returns its id. */
    fun upload(p: Picked, id: String = "f-" + UUID.randomUUID().toString().take(16)): String {
        Gateway.json(Gateway.request("$base/attachments/$id").header("X-Airanis-Filename", Uri.encode(p.name))
            .put(p.bytes.toRequestBody(p.mime.toMediaTypeOrNull())))
        return id
    }

    fun download(id: String): ByteArray {
        fun read(b: okhttp3.Request.Builder) = Gateway.http.newCall(b.build()).execute().use { r -> if (r.isSuccessful) r.body!!.bytes() to 200 else null to r.code }
        val (own, code) = read(Gateway.request("$base/attachments/${Uri.encode(id)}"))
        if (own != null) return own
        // Made for someone else of the shared conversation on screen: read through it.
        val shared = Sharing.open?.takeIf { code == 404 } ?: error("HTTP $code")
        val (theirs, refused) = read(Sharing.attachment(Airanis.context, shared, id))
        return theirs ?: error("HTTP $refused")
    }

    fun delete(id: String) { runCatching { Gateway.json(Gateway.request("$base/attachments/${Uri.encode(id)}").delete()) } }

    /** Writes [bytes] in the app's cache (shared through its FileProvider). */
    fun cached(c: Context, name: String, bytes: ByteArray, folder: String = "airanis-library"): File =
        File(File(c.cacheDir, folder).apply { mkdirs() }, name.replace(Regex("[/\\\\]"), "_").ifBlank { "file" }).apply { writeBytes(bytes) }

    private fun uri(c: Context, f: File): Uri = FileProvider.getUriForFile(c, "${c.packageName}.airanis.files", f)

    /** What a touch does: a picture opens here, full screen, to zoom; anything else in the phone's app for it. */
    fun view(a: Activity, f: File, mime: String) {
        if (mime.startsWith("image/")) org.airanis.core.ui.RemoteImages.showFile(a, f) { open(a, f, mime) } else open(a, f, mime)
    }

    fun open(a: Activity, f: File, mime: String) {
        runCatching {
            a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri(a, f), mime.ifBlank { "*/*" }).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }.onFailure { Notice.makeText(a, R.string.airanis_no_viewer, Toast.LENGTH_LONG).show() }
    }

    /** Several files to another app, or ([to]) to a screen of this one. */
    fun shareAll(a: Activity, files: List<Pair<File, String>>, to: Class<*>? = null) {
        val uris = ArrayList(files.map { uri(a, it.first) })
        val kinds = files.map { it.second.ifBlank { "*/*" } }.distinct()
        val type = kinds.singleOrNull() ?: kinds.map { it.substringBefore('/') }.distinct().singleOrNull()?.let { "$it/*" } ?: "*/*"
        val i = Intent(Intent.ACTION_SEND_MULTIPLE).setType(type).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        i.clipData = android.content.ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } }
        a.startActivity(if (to != null) i.setClass(a, to) else Intent.createChooser(i, null))
    }

    fun share(a: Activity, f: File, mime: String) {
        a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime.ifBlank { "*/*" })
            .putExtra(Intent.EXTRA_STREAM, uri(a, f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
    }
}

/** A message between two people of the household (kind "message", see airanis_store/messages.py). */
data class HouseMessage(val id: String, val from: String, val fromName: String, val to: List<String>, val toNames: List<String>,
                        val text: String, val files: List<FileRef>, val at: Long, val read: Boolean, val outgoing: Boolean,
                        val raw: JSONObject) {
    data class FileRef(val id: String, val name: String, val type: String, val size: Long)

    /** The other side of the thread: the sender, or the (first) recipient of what I sent. */
    val peer: String get() = if (outgoing) (if (to.size == 1) to[0] else to.sorted().joinToString(",")) else from
    val peerName: String get() = if (outgoing) toNames.joinToString(", ") else fromName

    companion object {
        private fun strings(a: JSONArray?) = a?.let { (0 until it.length()).map(it::optString) }.orEmpty()
        fun from(j: JSONObject) = HouseMessage(j.optString("id"), j.optString("from"), j.optString("fromName"),
            strings(j.optJSONArray("to")), strings(j.optJSONArray("toNames")), j.optString("text"),
            (j.optJSONArray("files") ?: JSONArray()).let { a -> (0 until a.length()).map { a.getJSONObject(it) }
                .map { FileRef(it.optString("id"), it.optString("name"), it.optString("type"), it.optLong("size")) } },
            j.optLong("at"), j.optBoolean("read"), j.optBoolean("outgoing"), j)
    }
}

class MessageStore(context: Context) : EntityStore(context, "message") {
    fun list(): List<HouseMessage> = all().map(HouseMessage::from).filter { it.id.isNotBlank() }.sortedBy { it.at }
    fun unread(): Int = list().count { !it.outgoing && !it.read }
    fun markRead(m: HouseMessage) = save(JSONObject(m.raw.toString()).put("read", true).put("updatedAt", System.currentTimeMillis()))
}

object MessagesApi {
    private val base get() = Airanis.config.storePath

    /** [members]: of a group, those this person may write to. */
    data class Contact(val id: String, val name: String, val members: List<String> = emptyList())
    data class Contacts(val canSend: Boolean, val people: List<Contact>, val groups: List<Contact>)
    data class Rules(val id: String, val name: String, val profile: String, val receive: String, val send: Boolean, val locked: Boolean)

    fun contacts(): Contacts {
        val j = Gateway.json(Gateway.request("$base/messages/contacts"))
        fun list(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }.map { Contact(it.optString("id"), it.optString("name"),
            it.optJSONArray("members")?.let { m -> (0 until m.length()).map(m::optString) }.orEmpty()) }
        return Contacts(j.optBoolean("can_send"), list(j.optJSONArray("contacts")), list(j.optJSONArray("groups")))
    }

    fun send(to: List<String>, text: String, files: List<String>) {
        Gateway.json(Gateway.request("$base/messages").post(Gateway.body(JSONObject().put("to", JSONArray(to))
            .put("text", text).put("files", JSONArray(files)))))
    }

    private fun rules(j: JSONObject) = Rules(j.optString("id"), j.optString("name"), j.optString("profile"),
        j.optString("receive", "everyone"), j.optBoolean("send", true), j.optBoolean("locked"))

    fun settings(): Rules = rules(Gateway.json(Gateway.request("$base/messages/settings")))

    fun setReceive(receive: String) {
        Gateway.json(Gateway.request("$base/messages/settings").put(Gateway.body(JSONObject().put("receive", receive))))
    }

    /** Administrators: every account's rules. */
    fun all(): List<Rules> {
        val a = Gateway.json(Gateway.request("$base/messages/admin")).optJSONArray("users") ?: JSONArray()
        return (0 until a.length()).map { rules(a.getJSONObject(it)) }
    }

    fun setRules(user: String, change: JSONObject) {
        Gateway.json(Gateway.request("$base/messages/admin/${Uri.encode(user)}").put(Gateway.body(change)))
    }
}

/** A file made for the person by the assistant's tools (kind "creation", see airanis_harness/creations.py). */
data class Creation(val id: String, val title: String, val filename: String, val type: String, val size: Long,
                    val attachment: String, val conversationId: String, val source: String, val createdAt: Long,
                    val recipe: JSONObject? = null,
                    /** {"owner", "id"}: the shared conversation it was made in, when this one continues it elsewhere. */
                    val sharedIn: JSONObject? = null,
                    /** Pictures that differ by one setting only: {"id", "name", "label"} (airanis_harness/creations.py). */
                    val series: JSONObject? = null) {
    /** The series this picture belongs to, blank for none. */
    val seriesId: String get() = if (isImage) series?.optString("id").orEmpty() else ""

    val isImage: Boolean get() = type.startsWith("image/")

    /** Its short reference, e.g. #audio-c3po-4f2a: written in a message (any chat), the server joins the file
     *  (airanis_harness/creations.py, code_of: only the kind and the 4 characters count). */
    val code: String get() {
        val kind = when { type.startsWith("image/") -> "img"; type.startsWith("audio/") -> "audio"
            type.startsWith("video/") -> "video"; else -> "doc" }
        val plain = java.text.Normalizer.normalize(title.ifBlank { filename }, java.text.Normalizer.Form.NFKD)
            .replace(Regex("[^\\p{ASCII}]"), "").lowercase()
        val words = plain.split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        val word = (words.firstOrNull { it.length >= 3 && !it.all(Char::isDigit) } ?: words.firstOrNull() ?: "file").take(12)
        return "#$kind-$word-${id.take(4).lowercase()}"
    }

    /** Copies [code] for the clipboard, with a short message saying so. */
    fun copyCode(c: android.content.Context) {
        (c.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .setPrimaryClip(android.content.ClipData.newPlainText("reference", code))
        Notice.makeText(c, c.getString(R.string.airanis_reference_copied, code), android.widget.Toast.LENGTH_LONG).show()
    }

    /** The message that asks for it again: what the person said, then how the tool was called (to change at will). */
    fun redoText(): String {
        val r = recipe ?: return ""
        val how = "(${r.optString("group")}.${r.optString("tool")} ${r.optJSONObject("args") ?: JSONObject()})"
        return r.optString("said").ifBlank { title.ifBlank { filename } }.trim() + "\n" + how
    }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("filename", filename).put("type", type)
        .put("size", size).put("attachment", attachment).put("conversationId", conversationId).put("source", source)
        .put("createdAt", createdAt).apply { if (recipe != null) put("recipe", recipe); if (sharedIn != null) put("sharedIn", sharedIn); if (series != null) put("series", series) }

    companion object {
        fun from(j: JSONObject) = Creation(j.optString("id"), j.optString("title"), j.optString("filename"), j.optString("type"),
            j.optLong("size"), j.optString("attachment"), j.optString("conversationId"), j.optString("source"), j.optLong("createdAt"),
            j.optJSONObject("recipe"), j.optJSONObject("sharedIn"), j.optJSONObject("series"))

        /** The pictures of a series together, at the place of the first; every other file alone. */
        fun grouped(all: List<Creation>): List<List<Creation>> = all.groupBy { it.seriesId.ifBlank { "file ${it.id}" } }.values.toList()

        /** [all] with only [k] left of its series, now a picture like the others. */
        fun keeping(all: List<Creation>, k: Creation): List<Creation> =
            all.filter { it.id == k.id || it.seriesId != k.seriesId }.map { if (it.id == k.id) it.copy(series = null) else it }
    }
}

/**
 * Tool groups whose creations stay hidden in Creations until the person asks to see them (the server's
 * [mcp.<name>] discreet = true). The last answer is kept: known at once, and without a network.
 */
object Discreet {
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("airanis_discreet", Context.MODE_PRIVATE)

    /** Null: never asked yet. */
    fun groups(c: Context): Set<String>? = if (Airanis.config.local) emptySet() else prefs(c).getStringSet("groups", null)

    /** Blocking. A server without this setting (404) hides nothing. */
    fun refresh(c: Context) {
        if (Airanis.config.local) return
        val names = try {
            val a = Gateway.json(Gateway.request("${Airanis.config.harnessPath}/creations/discreet")).optJSONArray("groups") ?: JSONArray()
            (0 until a.length()).map { a.optString(it) }.toSet()
        } catch (e: ApiError) { if (e.status == 404) emptySet() else return } catch (e: Exception) { return }
        prefs(c).edit().putStringSet("groups", names).apply()
    }

    fun hides(k: Creation, groups: Set<String>?) = groups != null && (k.recipe?.optString("group").orEmpty().ifBlank { k.source }) in groups
}

class CreationStore(context: Context) : EntityStore(context, "creation") {
    fun list(): List<Creation> = all().map(Creation::from).filter { it.id.isNotBlank() }.sortedByDescending { it.createdAt }
}

/**
 * The vault: private files, encrypted on the server (on the phone in local mode: LocalVault), opened with a code (see airanis_store/vault.py). The session
 * stays in memory only, and is dropped after 10 minutes without use (the server closes it too).
 */
object Vault {
    private val base get() = "${Airanis.config.storePath}/vault"
    private const val IDLE = 9 * 60_000L

    data class Item(val id: String, val name: String, val type: String, val size: Long, val at: Long, val source: String)
    data class State(val exists: Boolean, val open: Boolean)

    @Volatile private var session: String = ""
    @Volatile private var lastUse = 0L

    val isOpen: Boolean get() = session.isNotBlank() && System.currentTimeMillis() - lastUse < IDLE

    private fun req(path: String) = Gateway.request("$base$path").also { if (isOpen) it.header("X-Airanis-Vault", session) }
        .also { lastUse = System.currentTimeMillis() }

    /** Local mode: the phone's vault, closed after the same time without use; null with a server. */
    private fun phone(): LocalVault? = if (!Airanis.config.local) null else LocalVault.also { if (!isOpen) it.close(); lastUse = System.currentTimeMillis() }

    fun state(): State {
        phone()?.let { return State(it.exists, it.open) }
        val j = Gateway.json(req("/state"))
        if (!j.optBoolean("open")) session = ""
        return State(j.optBoolean("exists"), j.optBoolean("open"))
    }

    /** Creates the vault; returns the recovery key (shown once). */
    fun create(code: String): String {
        phone()?.let { v -> return v.create(code).also { session = "phone" } }
        val j = Gateway.json(req("/create").post(Gateway.body(JSONObject().put("code", code))))
        session = j.optString("session"); lastUse = System.currentTimeMillis()
        return j.optString("recovery")
    }

    fun open(code: String = "", recovery: String = "") {
        phone()?.let { it.open(code, recovery); session = "phone"; return }
        val body = if (recovery.isNotBlank()) JSONObject().put("recovery", recovery) else JSONObject().put("code", code)
        session = Gateway.json(req("/open").post(Gateway.body(body))).optString("session"); lastUse = System.currentTimeMillis()
    }

    fun close() {
        phone()?.let { it.close(); session = ""; return }
        runCatching { Gateway.json(req("/close").post(Gateway.body(JSONObject()))) }
        session = ""
    }

    /** Deletes the whole vault (open). */
    fun destroy() { phone()?.destroy() ?: Gateway.json(req("").delete()); session = "" }

    fun changeCode(code: String) { phone()?.changeCode(code) ?: Gateway.json(req("/code").post(Gateway.body(JSONObject().put("code", code)))) }

    fun list(): List<Item> {
        phone()?.let { return it.list() }
        val a = Gateway.json(req("/items")).optJSONArray("items") ?: JSONArray()
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            Item(it.optString("id"), it.optString("name"), it.optString("type"), it.optLong("size"), it.optLong("at"), it.optString("source"))
        }
    }

    fun get(id: String): ByteArray = phone()?.get(id) ?: Gateway.http.newCall(req("/items/$id").build()).execute().use { r ->
        if (r.code == 401) session = ""
        check(r.isSuccessful) { "HTTP ${r.code}" }; r.body!!.bytes()
    }

    fun delete(id: String) { phone()?.delete(id) ?: Gateway.json(req("/items/$id").delete()) }

    /** Adds a file: works with the vault closed. */
    fun add(p: Files.Picked, source: String = "") {
        phone()?.let { it.add(p.name, p.mime, source, p.bytes); return }
        Gateway.json(req("/items").header("X-Airanis-Filename", Uri.encode(p.name)).header("X-Airanis-Source", Uri.encode(source))
            .put(p.bytes.toRequestBody(p.mime.toMediaTypeOrNull())))
    }

    /** Puts one of the account's attachments in the vault (works with the vault closed). */
    fun addAttachment(id: String) { Gateway.json(req("/items/from-attachment/${Uri.encode(id)}").post(Gateway.body(JSONObject()))) }
}
