package org.airanis.core

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Conversations and projects shared between people, and "@mentions". The store decides who reads and writes what; here:
 * what this person shares, the projects shared with them, whom they may mention, the mentions waiting for them. The
 * conversations themselves are in [ConversationStore], beside one's own.
 */
object Sharing {
    /** Someone "@" may name. [members]: it is a group. [outside]: not in the conversation yet; naming them shares it. */
    data class Person(val id: String, val name: String, val members: List<String> = emptyList(), val outside: Boolean = false)
    data class Share(val kind: String, val id: String, val member: String, val memberName: String)
    data class Mention(val owner: String, val conversationId: String, val index: Int, val author: String, val title: String, val excerpt: String) {
        val key get() = "$owner:$conversationId:$index"
    }

    /** The conversation the chat shows, while it is on screen: its mentions are seen, not notified. */
    @Volatile var visible: String = ""
    /** The shared conversation last shown: a file someone else's tools made is read through it ([Files.download]). */
    @Volatile var open: Conversation? = null

    // Kept per account ------------------------------------------------------------------------------------------------

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("airanis_sharing", Context.MODE_PRIVATE)
    private fun key(c: Context, name: String): String {
        val who = Auth(c.applicationContext).profile?.username ?: "guest"
        return name + ":" + MessageDigest.getInstance("SHA-256").digest(who.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
    }
    private fun objects(c: Context, name: String): List<JSONObject> =
        runCatching { JSONArray(prefs(c).getString(key(c, name), "[]")) }.getOrDefault(JSONArray()).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
    private fun keep(c: Context, name: String, list: List<JSONObject>) =
        prefs(c).edit().putString(key(c, name), JSONArray(list).toString()).apply()

    /** This person's id in the store; blank until read once. */
    fun me(c: Context): String = prefs(c).getString(key(c, "me"), "").orEmpty()

    fun mine(c: Context): List<Share> = objects(c, "mine").map { Share(it.optString("kind"), it.optString("id"), it.optString("member"), it.optString("memberName")) }
    private fun keepMine(c: Context, list: List<Share>) = keep(c, "mine", list.map {
        JSONObject().put("kind", it.kind).put("id", it.id).put("member", it.member).put("memberName", it.memberName) })

    /** Whether other people read this conversation: shared with this person, or by them (itself, or its project). */
    fun isShared(c: Context, conv: Conversation): Boolean = conv.isTheirs || (!Airanis.config.local && mine(c).any {
        (it.kind == "conversation" && it.id == conv.id) || (it.kind == "project" && it.id == conv.projectId) })

    // Projects shared with this person ----------------------------------------------------------------------------------

    class SharedProject(val project: Project, val owner: String, val ownerName: String)

    fun projects(c: Context): List<SharedProject> = objects(c, "projects").map {
        SharedProject(Project.from(it.optJSONObject("data") ?: JSONObject()).copy(id = it.optString("id")), it.optString("owner"), it.optString("ownerName")) }
    fun project(c: Context, id: String?): SharedProject? = if (id == null) null else projects(c).firstOrNull { it.project.id == id }

    class SharedAssistant(val assistant: Assistant, val owner: String, val ownerName: String)

    fun assistants(c: Context): List<SharedAssistant> = objects(c, "assistants").map {
        SharedAssistant(Assistant.from(it.optJSONObject("data") ?: JSONObject()).copy(id = it.optString("id")), it.optString("owner"), it.optString("ownerName")) }

    /** Blocking: keeps [items], reading again those that changed. */
    internal fun receiveProjects(c: Context, items: List<StoreApi.SharedItem>) = receive(c, "projects", items)
    internal fun receiveAssistants(c: Context, items: List<StoreApi.SharedItem>) = receive(c, "assistants", items)
    private fun receive(c: Context, name: String, items: List<StoreApi.SharedItem>) {
        val here = objects(c, name).associateBy { it.optString("owner") + ":" + it.optString("id") }
        keep(c, name, items.mapNotNull { i ->
            val old = here["${i.owner}:${i.id}"]
            if (old != null && old.optLong("version") == i.version) return@mapNotNull old
            val r = runCatching { StoreApi.sharedItem(i.owner, i.kind, i.id) }.getOrNull()
            if (r?.data == null) old else JSONObject().put("id", i.id).put("owner", i.owner).put("ownerName", i.ownerName)
                .put("version", r.version).put("data", r.data)
        })
    }

    // With the store (blocking) -----------------------------------------------------------------------------------------

    private val base get() = Airanis.config.storePath
    private fun enc(s: String) = Uri.encode(s)
    private fun list(j: JSONObject, name: String) = j.optJSONArray(name)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()

    /** Who this person is, what they share, and the mentions waiting for them (notified once). */
    fun refresh(c: Context) {
        if (Airanis.config.local || !Auth(c).isSignedIn) return
        if (me(c).isEmpty()) Gateway.json(Gateway.request("/auth/me")).optString("id").takeIf { it.isNotBlank() }?.let { prefs(c).edit().putString(key(c, "me"), it).apply() }
        refreshMine(c)
        refreshMentions(c)
    }

    fun refreshMine(c: Context) = keep(c, "mine", list(Gateway.json(Gateway.request("$base/shares/mine")), "shares"))

    /** Shares a conversation or a project with a person or a group ("group:…"), or stops. */
    fun set(c: Context, kind: String, id: String, member: String, name: String, on: Boolean) {
        val r = Gateway.request("$base/shares/${enc(kind)}/${enc(id)}/${enc(member)}")
        Gateway.json(if (on) r.put(Gateway.body(JSONObject())) else r.delete())
        keepMine(c, mine(c).filterNot { it.kind == kind && it.id == id && it.member == member } + if (on) listOf(Share(kind, id, member, name)) else emptyList())
    }

    /** Everyone in the conversation but this person. [saved]: the store has it (else: those of its project). */
    fun people(c: Context, conv: Conversation, saved: Boolean): List<Person> {
        if (!isShared(c, conv)) return emptyList()
        val me = me(c)
        val owner = conv.sharedOwner.ifEmpty { me }.ifEmpty { error("not known yet") }       // asked again later
        val (kind, id) = if (saved) "conversation" to conv.id else "project" to (conv.projectId ?: return emptyList())
        return list(Gateway.json(Gateway.request("$base/shared/${enc(owner)}/$kind/${enc(id)}/people")), "people")
            .map { Person(it.optString("id"), it.optString("name")) }.filter { it.id != me && it.name.isNotBlank() }
    }

    /** A file of [conv] that is not in this person's account. */
    fun attachment(c: Context, conv: Conversation, file: String) =
        Gateway.request("$base/shared/${enc(conv.sharedOwner.ifEmpty { me(c) })}/conversation/${enc(conv.id)}/attachments/${enc(file)}")

    // Mentions ----------------------------------------------------------------------------------------------------------

    fun mentions(c: Context): List<Mention> = objects(c, "mentions").map {
        Mention(it.optString("owner"), it.optString("conversationId"), it.optInt("messageIndex"), it.optString("authorName"), it.optString("title"), it.optString("excerpt")) }

    /** Blocking: reads the mentions waiting, and notifies the new ones. */
    fun refreshMentions(c: Context) {
        val before = mentions(c).map { it.key }.toSet()
        keep(c, "mentions", list(Gateway.json(Gateway.request("$base/mentions")), "mentions"))
        if (visible.isNotEmpty()) seen(c, visible)
        for (m in mentions(c)) if (m.key !in before)
            Notifier.show(c, "mention:${m.conversationId}", m.author.ifBlank { c.getString(R.string.airanis_mentioned) }, m.excerpt.ifBlank { m.title }, m.conversationId, type = "mention")
    }

    /** The person has the conversation open: its mentions are seen. True when there were some. */
    fun seen(c: Context, conversationId: String): Boolean {
        val all = objects(c, "mentions")
        val (now, rest) = all.partition { it.optString("conversationId") == conversationId }
        if (now.isEmpty()) return false
        keep(c, "mentions", rest)
        Notifier.cancel(c, "mention:$conversationId")
        val items = JSONArray(now.map { JSONObject().put("owner", it.optString("owner")).put("conversationId", conversationId).put("messageIndex", it.optInt("messageIndex")) })
        Thread { runCatching { Gateway.json(Gateway.request("$base/mentions/ack").post(Gateway.body(JSONObject().put("items", items)))) } }.start()
        return true
    }

    // "@" naming someone who is not in the conversation yet ---------------------------------------------------------------

    private const val CONTACTS_MS = 5 * 60_000L
    @Volatile private var known: Triple<String, Long, List<Person>>? = null

    /** The people and groups of the server this person may write to, as last read; null until [loadContacts]. */
    fun contacts(c: Context): List<Person>? = known?.takeIf { it.first == key(c, "") && System.currentTimeMillis() - it.second in 0..CONTACTS_MS }?.third

    /** Blocking (network). */
    fun loadContacts(c: Context): List<Person> {
        val got = MessagesApi.contacts()
        val me = me(c)
        return (got.people + got.groups).filter { it.id != me && it.name.isNotBlank() }.map { Person(it.id, it.name, it.members, outside = true) }
            .also { known = Triple(key(c, ""), System.currentTimeMillis(), it) }
    }

    /** Whether "@" may bring someone into [conv]: a plain conversation of one's own. (In a mini-app's, the messages may
     *  go to its tool, and it says things made for one person.) */
    fun mayInvite(conv: Conversation) = !Airanis.config.local && !conv.temporary && !conv.isTheirs && !conv.extra.has("miniapp")

    /** Whom "@" may name in [conv]: the [people] in it, then the others this person may write to and their groups. */
    fun everyone(c: Context, conv: Conversation, people: List<Person>): List<Person> {
        if (!mayInvite(conv)) return people
        val here = people.map { it.id }.toSet()
        val with = mine(c).filter { (it.kind == "conversation" && it.id == conv.id) || (it.kind == "project" && it.id == conv.projectId) }.map { it.member }.toSet()
        return people + contacts(c).orEmpty().filter { it.id !in here }.map { it.copy(outside = it.id !in with) }
    }

    /** The ids of the people named by [list]: a group is its members. */
    fun reach(list: List<Person>, me: String): List<String> = list.flatMap { p -> p.members.ifEmpty { listOf(p.id) } }.distinct().filter { it != me }

    /** Blocking: shares [conv] with [list], all of them or nobody; keeps it first when it is new. Returns it as kept. */
    fun invite(c: Context, store: ConversationStore, conv: Conversation, list: List<Person>): Conversation {
        val fresh = store.get(conv.id) == null
        val done = ArrayList<Person>()
        try {
            if (me(c).isEmpty()) refresh(c)
            if (fresh) store.save(conv)
            store.sync()
            val kept = store.get(conv.id)
            val base = kept?.base ?: throw java.io.IOException(c.getString(R.string.airanis_unavailable))      // it did not reach the store
            for (p in list) { set(c, "conversation", conv.id, p.id, p.name, true); done += p }
            return conv.keptAs(base, kept.storeVersion)
        } catch (e: Exception) {
            for (p in done) runCatching { set(c, "conversation", conv.id, p.id, p.name, false) }
            if (fresh) { store.delete(conv.id); runCatching { store.sync() } }
            throw e
        }
    }

    /** Lower case, without accents, letter for letter ("@noe" finds Noémie): positions stay those of [s]. */
    internal fun fold(s: String) = String(CharArray(s.length) { i ->
        val ch = s[i]
        (if (ch.code < 128) ch else java.text.Normalizer.normalize(ch.toString(), java.text.Normalizer.Form.NFD)
            .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }.singleOrNull() ?: ch).lowercaseChar()
    })

    private fun wordChar(ch: Char?) = ch != null && (ch.isLetterOrDigit() || ch == '_')

    /** Those of [people] whose "@Name" is in [text]; the longest names first, so "@Anne Laure" is not "@Anne". */
    fun mentioned(text: String, people: List<Person>): List<Person> {
        val rest = StringBuilder(fold(text))
        return people.sortedByDescending { it.name.length }.filter { p ->
            val mark = "@" + fold(p.name)
            var found = false
            var at = rest.indexOf(mark, 0, ignoreCase = true)
            while (at >= 0) {
                if (!wordChar(rest.getOrNull(at + mark.length)) && !wordChar(rest.getOrNull(at - 1))) {
                    found = true
                    for (i in at until at + mark.length) rest.setCharAt(i, ' ')
                }
                at = rest.indexOf(mark, at + mark.length, ignoreCase = true)
            }
            found
        }
    }

    /** A message that starts with someone's name is for them: the assistant does not answer it. */
    fun addressed(text: String, people: List<Person>): Boolean {
        val start = text.trimStart()
        return start.startsWith("@") && mentioned(start, people).any { fold(start).startsWith("@" + fold(it.name)) }
    }

    /** Whom the "@…" at the end of [before] (the text up to the cursor) may mean, and where it starts (-1: nothing typed). */
    fun suggestions(before: String, people: List<Person>): Pair<Int, List<Person>> {
        val at = before.lastIndexOf('@')
        if (at < 0 || wordChar(before.getOrNull(at - 1))) return -1 to emptyList()
        val typed = before.substring(at + 1)
        if (typed.length > 40 || '\n' in typed) return -1 to emptyList()
        // The beginning of any of the names: "@ker" finds Bastien Kermadec.
        val f = fold(typed)
        fun starts(name: String) = name.indices.any { (it == 0 || !wordChar(name[it - 1])) && name.startsWith(f, it) }
        return at to people.filter { starts(fold(it.name)) && !it.name.equals(typed, ignoreCase = true) }
    }

    // Who says what -----------------------------------------------------------------------------------------------------

    /** The name of whoever wrote [m] when it is someone else than this person; an unsigned message is the owner's. */
    fun other(c: Context, conv: Conversation, m: Message, me: String = me(c)): String? {
        if (m.role != "user" || (m.authorId.isEmpty() && !conv.isTheirs)) return null
        val id = m.authorId.ifEmpty { conv.sharedOwner }
        if (id == me) return null
        return m.authorName.ifBlank { conv.sharedOwnerName.takeIf { id == conv.sharedOwner }.orEmpty() }.ifBlank { c.getString(R.string.airanis_someone) }
    }

    /** [messages] as the model reads them: when several people wrote, each message says whose it is. */
    fun spoken(c: Context, conv: Conversation, messages: List<Message>): List<Message> {
        val me = me(c)
        val names = messages.map { other(c, conv, it, me) }
        if (names.all { it == null }) return messages
        val mine = Auth(c).profile?.name.orEmpty().ifBlank { c.getString(R.string.airanis_you) }
        return messages.mapIndexed { i, m -> if (m.role != "user") m else m.copy(content = "[${names[i] ?: mine}] ${m.content}") }
    }

    /** A result shown in a shared conversation: its pages and its menus, which call tools, would do so with the rights
     *  of whoever touches them. It is shown, without them. */
    fun inert(w: Widget): Widget = w.copy(data = strip(w.data) as JSONObject)

    private val ACTIVE = setOf("open", "menu", "more", "tool", "blocks", "action", "actions")
    private fun strip(v: Any?): Any? = when (v) {
        is JSONObject -> JSONObject().also { o -> v.keys().forEach { k -> if (k !in ACTIVE) o.put(k, strip(v.opt(k))) } }
        is JSONArray -> JSONArray().also { a -> for (i in 0 until v.length()) a.put(strip(v.opt(i))) }
        else -> v
    }
}
