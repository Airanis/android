package org.airanis.core

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Commands: "/" and the first letters list the server's tools; the one chosen runs at once, without the model (harness
 *  commands.py). What it works on: the files of the message, else the latest one of the conversation that suits. */
object Commands {
    data class Param(val name: String, val description: String, val required: Boolean)
    data class Command(val id: String, val name: String, val title: String, val group: String, val text: Param? = null,
                       val needs: List<String> = emptyList(), val takes: List<String> = emptyList(),
                       val options: List<Param> = emptyList(), val confirm: Boolean = false, val zone: Boolean = false) {
        /** The kinds of file it works on: image, sound, video, document. */
        val kinds: List<String> get() = needs.ifEmpty { takes }
    }
    /** An earlier file of the conversation: a tool's [creation], or a file sent from this phone ([path]). */
    data class Earlier(val name: String, val creation: Creation? = null, val path: String = "")
    /** What goes with the request of a command. */
    data class Call(val id: String, val creations: List<String> = emptyList(), val images: List<String> = emptyList(), val files: JSONArray = JSONArray(),
                    /** Its pictures are the latest of the conversation, not sent with it. */ val implied: Boolean = false)

    private const val KEEP_MS = 5 * 60_000L
    @Volatile private var known: Triple<String, Long, List<Command>>? = null      // account, when, commands

    private fun account() = Airanis.config.gatewayUrl + " " + Auth(Airanis.context).profile?.name.orEmpty()

    /** The commands if they are known already; null: [load] them. */
    fun list(): List<Command>? = if (Airanis.config.local) emptyList()
        else known?.takeIf { it.first == account() && System.currentTimeMillis() - it.second < KEEP_MS }?.third

    /** Blocking. An older server, or a profile without commands: none. */
    fun load(): List<Command> {
        val got = runCatching { parse(Gateway.json(Gateway.request("${Airanis.config.harnessPath}/commands"))) }.getOrDefault(emptyList())
        known = Triple(account(), System.currentTimeMillis(), got)
        return got
    }

    /** Whether a tool of the server can change a part of a picture only (an older server does not say it: then no). */
    fun changesPart(): Boolean {
        if (Airanis.config.local) return false
        val all = list() ?: run { kotlin.concurrent.thread { load() }; return true }
        return all.isEmpty() || all.any { it.zone }          // none known: a profile without commands
    }

    fun parse(j: JSONObject): List<Command> {
        fun param(o: JSONObject) = Param(o.optString("name"), o.optString("description"), o.optBoolean("required"))
        fun words(a: JSONArray?) = a?.let { (0 until it.length()).map { i -> it.optString(i) } }.orEmpty()
        val items = j.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { items.optJSONObject(it) }.filter { it.optString("id").contains('.') && it.optString("name").isNotBlank() }.map { o ->
            Command(o.optString("id"), o.optString("name"), o.optString("title").ifBlank { o.optString("name") }, o.optString("group"),
                o.optJSONObject("text")?.let(::param), words(o.optJSONArray("needs")), words(o.optJSONArray("takes")),
                o.optJSONArray("options")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::param) } }.orEmpty(), o.optBoolean("confirm"), o.optBoolean("zone"))
        }
    }

    private val NAMED = Regex("^\\s*/([^\\s/]+)(?=\\s|$)")
    private val TYPED = Regex("^\\s*/([^\\s/]*)$")

    /** "/name …" -> its command, or null (then it is an ordinary message). */
    fun named(text: String, all: List<Command>): Command? =
        NAMED.find(text)?.groupValues?.get(1)?.let { n -> all.firstOrNull { Sharing.fold(it.name) == Sharing.fold(n) } }

    /** What "/abc" may mean while it is typed: a word of the name begins with it ("/image" finds /edit-image), the names
     *  that begin with it first; each letter narrows the list. No name: those holding it anywhere in name, title or group. */
    fun matching(before: String, all: List<Command>): List<Command> {
        val q = Sharing.fold(TYPED.find(before)?.groupValues?.get(1) ?: return emptyList())
        val (starts, others) = all.partition { Sharing.fold(it.name).startsWith(q) }
        return (starts + others.filter { "-$q" in Sharing.fold(it.name) }).ifEmpty { all.filter { q in Sharing.fold("${it.name} ${it.title} ${it.group}") } }
    }

    private fun kind(type: String) = when {
        type.startsWith("image/") -> "image"; type.startsWith("audio/") -> "sound"; type.startsWith("video/") -> "video"; else -> "document"
    }
    private fun kindOfPath(path: String) = when { ChatMedia.isVideo(path) -> "video"; ChatMedia.isAudio(path) -> "sound"; else -> "image" }

    /** The latest file of [messages] this command can work on. */
    fun latest(c: Command, messages: List<Message>): Earlier? {
        if (c.kinds.isEmpty()) return null
        for (m in messages.asReversed()) {
            m.creations.lastOrNull { it.attachment.isNotBlank() && kind(it.type) in c.kinds }?.let { return Earlier(it.title.ifBlank { it.filename }, creation = it) }
            m.media.lastOrNull { kindOfPath(it) in c.kinds && File(it).isFile }?.let {
                return Earlier(if (kindOfPath(it) == "sound") ChatMedia.displayName(it) else "", path = it) }
        }
        return null
    }

    /** What the last message of [messages], a command, is sent with. [files]: the conversation's files; [shared]: a creation
     *  may be someone else's, it is read through the conversation. Blocking. */
    fun call(id: String, messages: List<Message>, files: JSONArray?, shared: Boolean): Call {
        val asked = messages.last { it.role == "user" }
        val all = files?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
        val own = all.filter { it.optString("name") in asked.files }
        if (asked.images.isNotEmpty() || own.isNotEmpty() || asked.documents.isNotBlank()) return Call(id, images = asked.images, files = JSONArray(own))
        val c = (list() ?: load()).firstOrNull { it.id == id }
        val last = c?.let { latest(it, messages) }
        if (last?.creation != null && !shared) return Call(id, creations = listOf(last.creation.id))
        val (name, bytes) = when {
            last?.creation != null -> last.creation.filename to (runCatching { Files.download(last.creation.attachment) }.getOrNull() ?: return Call(id))
            last != null && File(last.path).length() <= ConversationFiles.MAX_BYTES -> File(last.path).name to File(last.path).readBytes()
            // An Office document sent earlier: among the conversation's files.
            else -> return Call(id, files = JSONArray(if (c != null && "document" in c.kinds) all.filter { kind(it.optString("type")) == "document" }.takeLast(1) else emptyList()))
        }
        val data = Base64.encodeToString(bytes, Base64.NO_WRAP)
        val type = last.creation?.type ?: if (kindOfPath(last.path) == "image") "image/jpeg" else ConversationFiles.type(name)
        return if (type.startsWith("image/")) Call(id, images = listOf(data), implied = true)
            else Call(id, files = JSONArray().put(JSONObject().put("name", name).put("type", type).put("data", data)))
    }
}
