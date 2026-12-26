package org.airanis.core

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Sealed things: a conversation, a note, a document or a memory encrypted on this phone, with a key the server never sees
 * (the store's sealed.py; same format in the web app's js/seal.js, written down in the store's README).
 *
 *   sealkey/main   the account's key (AES-256), encrypted by the passphrase (PBKDF2) and by the recovery key
 *   sealed/<id>    box = base64(iv + AES-GCM(key, JSON of the thing)); its files: attachments, each with its own key
 *
 * The clear copy is deleted only once the sealed one was read back and opened. Everything here blocks (Dispatchers.IO).
 */
object Seal {
    private const val V = 1
    private const val ROUNDS = 600_000
    private const val MAX_ROUNDS = 10_000_000
    const val MIN = 10                                  // characters of a passphrase
    private const val IV = 12
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"        // no I, L, O, U: read aloud or copied by hand

    /** Wrong passphrase or recovery key. */
    class Wrong : Exception()
    /** Not opened on this phone. */
    class Closed : Exception()
    /** Sealed, but the clear copy could not all be deleted. */
    class Half(cause: Throwable) : Exception(cause.message, cause)

    /** [thing]: null for one this key does not open (from an older key). */
    class Item(val id: String, val thing: JSONObject?) {
        val what get() = thing?.optString("what").orEmpty()
        val name get() = thing?.optString("name").orEmpty()
        val at get() = thing?.optLong("at") ?: 0
        val share get() = thing?.optBoolean("share") == true
        val data get() = thing?.optJSONObject("data") ?: JSONObject()
        val files get() = objects(thing?.optJSONArray("files"))
    }

    /** A file to seal with a thing. [of]: its attachment in the clear. */
    class Clear(val of: String, val name: String, val type: String, val creation: JSONObject? = null, val load: () -> ByteArray)

    private fun objects(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }
    private fun random(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.DEFAULT)

    internal fun lock(key: ByteArray, data: ByteArray, about: String): ByteArray {
        val iv = random(IV)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(about.toByteArray())
        return iv + c.doFinal(data)
    }

    internal fun unlock(key: ByteArray, blob: ByteArray, about: String): ByteArray = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, blob, 0, IV))
        c.updateAAD(about.toByteArray())
        c.doFinal(blob, IV, blob.size - IV)
    } catch (e: java.security.GeneralSecurityException) { throw Wrong() } catch (e: IllegalArgumentException) { throw Wrong() }

    private fun fromPassphrase(passphrase: String, salt: ByteArray, rounds: Int): ByteArray {
        require(rounds in ROUNDS..MAX_ROUNDS) { "rounds" }
        val spec = PBEKeySpec(Normalizer.normalize(passphrase, Normalizer.Form.NFC).toCharArray(), salt, rounds, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    private fun newRecovery() = random(32).map { ALPHABET[it.toInt() and 31] }.joinToString("").chunked(4).joinToString("-")
    private fun fromRecovery(typed: String): ByteArray {
        val clean = typed.uppercase(java.util.Locale.ROOT).replace('O', '0').replace(Regex("[IL]"), "1").replace(Regex("[^0-9A-Z]"), "")
        return MessageDigest.getInstance("SHA-256").digest("airanis-seal-recovery:$clean".toByteArray())
    }

    // The key on this phone: in memory; also kept, encrypted by Android's keystore, when the person asks ---------------------

    @Volatile private var key: ByteArray? = null
    private var owner = ""
    @Volatile private var cached: List<Item>? = null
    private fun prefs(c: Context) = c.getSharedPreferences("airanis_seal", Context.MODE_PRIVATE)
    private fun who(c: Context) = Auth(c).profile?.username.orEmpty()

    /** Neither without a server (nothing leaves the phone) nor for a child (a lost passphrase is for good). */
    fun offered(c: Context) = !Airanis.config.local && Auth(c).isSignedIn && !ParentalControl.isChild(c)

    @Synchronized fun isOpen(c: Context): Boolean {
        val me = who(c)
        if (owner != me) { key = null; cached = null; owner = me }
        if (key == null && me.isNotEmpty()) prefs(c).takeIf { it.getString("account", null) == me }?.getString("key", null)
            ?.let { TokenVault.open(it) }?.let { key = unb64(it) }
        return key != null
    }

    @Synchronized private fun use(c: Context, raw: ByteArray, keep: Boolean) {
        key = raw; owner = who(c); cached = null
        prefs(c).edit().clear().apply { if (keep) putString("account", owner).putString("key", TokenVault.seal(b64(raw))) }.apply()
    }

    @Synchronized fun close(c: Context) { key = null; cached = null; prefs(c).edit().clear().apply() }

    private fun opened(c: Context): ByteArray { if (!isOpen(c)) throw Closed(); return key ?: throw Closed() }

    private fun keyDocument() = StoreApi.list("sealkey").firstOrNull { it.id == "main" && !it.deleted && it.data != null }
    fun exists() = keyDocument() != null
    private fun putKey(d: JSONObject, known: String) = StoreApi.putKnown("sealkey", "main", d, known)

    private fun JSONObject.wrap(raw: ByteArray, passphrase: String): JSONObject {
        val salt = random(16)
        return put("salt", b64(salt)).put("rounds", ROUNDS).put("code", b64(lock(fromPassphrase(passphrase, salt, ROUNDS), raw, "airanis-seal:key:code")))
            .put("updatedAt", System.currentTimeMillis())
    }

    /** First use: makes the key; returns the recovery key, shown once. ApiError 409 when another device did it meanwhile. */
    fun create(c: Context, passphrase: String, keep: Boolean): String {
        val raw = random(32); val recovery = newRecovery()
        putKey(JSONObject().put("id", "main").put("v", V).wrap(raw, passphrase).put("recovery", b64(lock(fromRecovery(recovery), raw, "airanis-seal:key:recovery"))), "")
        use(c, raw, keep)
        return recovery
    }

    internal fun raw(d: JSONObject, passphrase: String, recovery: String): ByteArray {
        check(d.optInt("v") == V) { "version" }
        return if (recovery.isNotBlank()) unlock(fromRecovery(recovery), unb64(d.getString("recovery")), "airanis-seal:key:recovery")
            else unlock(fromPassphrase(passphrase, unb64(d.getString("salt")), d.getInt("rounds")), unb64(d.getString("code")), "airanis-seal:key:code")
    }

    fun open(c: Context, passphrase: String, keep: Boolean) = use(c, raw(keyDocument()!!.data!!, passphrase, ""), keep)

    /** Another passphrase, given the one before or the recovery key: what is sealed stays as it is. */
    fun change(c: Context, before: String, recovery: String, next: String, keep: Boolean) {
        val doc = keyDocument()!!
        val k = raw(doc.data!!, before, recovery)
        putKey(JSONObject(doc.data.toString()).wrap(k, next), doc.version.toString())
        use(c, k, keep)
    }

    // Things ----------------------------------------------------------------------------------------------------------------

    internal fun thing(key: ByteArray, id: String, box: String) = JSONObject(String(unlock(key, unb64(box), "airanis-seal:$id")))

    /** All of them, the newest first. */
    fun list(c: Context, again: Boolean = false): List<Item> {
        val k = opened(c)
        cached?.takeIf { !again }?.let { return it }
        return StoreApi.list("sealed").filter { !it.deleted && it.data?.has("box") == true }
            .map { r -> Item(r.id, runCatching { thing(k, r.id, r.data!!.getString("box")) }.getOrNull()) }
            .sortedByDescending { it.at }.also { if (key === k) cached = it }
    }

    private fun sealFile(f: Clear): JSONObject {
        val id = "sealed-${UUID.randomUUID()}"; val k = random(32); val bytes = f.load()
        Files.upload(Files.Picked("sealed", "application/octet-stream", lock(k, bytes, "airanis-seal-file:$id")), id)
        return JSONObject().put("of", f.of).put("name", f.name).put("type", f.type.ifBlank { "application/octet-stream" })
            .put("creation", f.creation ?: JSONObject.NULL).put("id", id).put("key", b64(k)).put("size", bytes.size)
    }

    /** A file of a sealed thing, as it was. */
    fun file(f: JSONObject): ByteArray = f.getString("id").let { id -> unlock(unb64(f.getString("key")), Files.download(id), "airanis-seal-file:$id") }

    private fun write(c: Context, id: String, thing: JSONObject) {
        val k = opened(c); val plain = thing.toString().toByteArray()
        StoreApi.put("sealed", id, JSONObject().put("id", id).put("v", V).put("box", b64(lock(k, plain, "airanis-seal:$id"))).put("updatedAt", System.currentTimeMillis()))
        val back = StoreApi.one("sealed", id).data?.optString("box").orEmpty()
        check(unlock(k, unb64(back), "airanis-seal:$id").contentEquals(plain)) { "not read back" }
    }

    /** Seals, then runs [clear], which deletes the clear copy. When something fails before that, nothing is changed. */
    private fun keep(c: Context, what: String, name: String, data: JSONObject, files: List<Clear> = emptyList(), share: Boolean? = null, clear: () -> Unit) {
        opened(c)
        val id = UUID.randomUUID().toString(); val done = mutableListOf<JSONObject>()
        try {
            for (f in files) { val s = sealFile(f); done += s; file(s) }          // each read back, and opened
            write(c, id, JSONObject().put("v", V).put("at", System.currentTimeMillis()).put("what", what).put("name", name).put("data", data)
                .apply { if (share != null) put("share", share) }.put("files", JSONArray(done)))
        } catch (e: Exception) {
            runCatching { StoreApi.delete("sealed", id) }
            done.forEach { Files.delete(it.getString("id")) }
            throw e
        }
        cached = null
        try { clear() } catch (e: Exception) { throw Half(e) }
    }

    /** One that only this person has: what several people wrote is not one person's to seal. */
    fun canSeal(c: Context, conv: Conversation) = offered(c) && !conv.temporary && !conv.isTheirs && conv.app == null && conv.messages.isNotEmpty() && !Sharing.isShared(c, conv)

    fun conversation(c: Context, conv: Conversation) {
        val store = ConversationStore(c)
        store.sync()
        check(!store.waiting(conv.id)) { "not sent yet" }
        val data = StoreApi.conversation("", conv.id, 0).data ?: error("gone")
        val creations = StoreApi.list("creation").mapNotNull { r -> r.data?.takeIf { !r.deleted } }
        val files = mutableListOf<Clear>()
        for (m in objects(data.optJSONArray("messages"))) for (k in objects(m.optJSONArray("creations"))) {
            val of = k.optString("attachment")
            if (of.isBlank() || k.optJSONObject("sharedIn") != null || files.any { it.of == of }) continue
            // One already deleted from the library must not stop the rest.
            val bytes = runCatching { Files.download(of) }.getOrElse { if (it.message == "HTTP 404") null else throw it } ?: continue
            files += Clear(of, k.optString("name").ifBlank { k.optString("title").ifBlank { "file" } }, k.optString("type").ifBlank { k.optString("mime") },
                creations.firstOrNull { it.optString("attachment") == of }) { bytes }
        }
        val onServer = files.toList()
        // Pictures and sounds attached here never left this phone: sealed too, and back among the creations if it is undone.
        for (f in ChatMedia.all(c, conv.id)) {
            val id = UUID.randomUUID().toString(); val of = "f-" + id.take(16); val name = ChatMedia.displayName(f.path)
            val type = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: if (f.extension == "jpg") "image/jpeg" else "application/octet-stream"
            files += Clear(of, name, type, JSONObject().put("id", id).put("title", name).put("filename", name).put("type", type).put("size", f.length())
                .put("attachment", of).put("conversationId", conv.id).put("source", "android").put("createdAt", f.lastModified())) { f.readBytes() }
        }
        val memories = (ChatTurn.prepare(c, conv, ChatOptions.load(c)).memories + Airanis.config.chatMemories() + SharedMemories.names(c)).distinct()
        keep(c, "conversation", data.optString("title"), data, files) {
            store.delete(conv.id)
            StoreApi.delete("conversation", conv.id)
            ConversationFiles.delete(c, conv.id); ChatMedia.delete(c, conv.id)
            for (f in onServer) { f.creation?.let { StoreApi.delete("creation", it.optString("id")); CreationStore(c).delete(it.optString("id")) }; Files.delete(f.of) }
            memories.forEach { MemoryApi.forgetConversation(it, conv.id) }             // and what was drawn from it
            runCatching { store.sync() }
        }
    }

    fun note(c: Context, id: String) {
        val store = NoteStore(c)
        store.sync()
        val data = store.get(id) ?: error("gone")
        keep(c, "note", data.optString("title").ifBlank { data.optString("text").trim().lineSequence().first().take(80) }, data) { StoreApi.delete("note", id); store.delete(id); runCatching { store.sync() } }
    }

    fun document(c: Context, doc: LibraryDoc) {
        val store = LibraryStore(c)
        keep(c, "document", doc.name, store.get(doc.id) ?: doc.toJson(), listOf(Clear(doc.id, doc.name, doc.mime) { store.file(doc) })) {
            MemoryApi.index(doc.memory, doc.group, emptyList())                 // said when it fails, unlike in remove()
            StoreApi.delete("library", doc.id)
            store.remove(doc)
            runCatching { store.sync() }
        }
    }

    /** Something to remember that the server does not know. [share]: joined to each message, so the model reads it then. */
    fun memory(c: Context, text: String, share: Boolean) = keep(c, "memory", text.take(80), JSONObject().put("text", text), share = share) {}
    fun setShare(c: Context, item: Item, share: Boolean) { write(c, item.id, JSONObject(item.thing!!.toString()).put("share", share)); cached = null }

    /** The memories joined to the messages of [conversationId], when it is open here; never in front of others. */
    fun joined(c: Context, conversationId: String): String = runCatching {
        if (!offered(c) || !isOpen(c)) return ""
        val conv = ConversationStore(c).get(conversationId)
        if (conv != null && (conv.isTheirs || Sharing.isShared(c, conv))) return ""
        val said = list(c).filter { it.what == "memory" && it.share }.joinToString("\n") { "- " + it.data.optString("text") }
        if (said.isEmpty()) "" else c.getString(R.string.airanis_seal_joined) + "\n" + said
    }.getOrDefault("")

    fun erase(item: Item) {
        StoreApi.delete("sealed", item.id)
        item.files.forEach { Files.delete(it.optString("id")) }
        cached = null
    }

    /** Back in the clear, where it was, for the server's assistant to use again. */
    fun unseal(c: Context, item: Item) {
        val now = System.currentTimeMillis()
        val data = JSONObject(item.data.toString()).put("updatedAt", now); val id = data.optString("id")
        for (f in item.files) {
            val bytes = file(f); val name = f.optString("name"); val type = f.optString("type")
            Files.upload(Files.Picked(name, type, bytes), f.getString("of"))
            f.optJSONObject("creation")?.let { StoreApi.put("creation", it.getString("id"), JSONObject(it.toString()).put("updatedAt", now)) }
            if (item.what == "document") MemoryApi.index(data.optString("memory"), "doc-$id", TextExtract.passages(TextExtract.text(c, name, type, bytes).orEmpty())
                .map { it to JSONObject().put("title", data.optString("name")).put("doc", id) })
        }
        when (item.what) {
            "conversation" -> { StoreApi.put("conversation", id, data); runCatching { ConversationStore(c).sync() } }
            "note" -> { StoreApi.put("note", id, data); runCatching { NoteStore(c).sync() } }
            "document" -> { StoreApi.put("library", id, data); runCatching { LibraryStore(c).sync() } }
            "memory" -> MemoryApi.remember(Airanis.config.memoryName, data.optString("text"))
            else -> error("unknown kind")
        }
        erase(item)
    }
}
