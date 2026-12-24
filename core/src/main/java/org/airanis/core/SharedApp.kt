package org.airanis.core

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.security.MessageDigest

/**
 * The app attached to a shared conversation (the store's chatapps.py), as someone in it sees it: its page, whoever's
 * account holds it, and what is done in it when that is common to everyone ([common]; else each person keeps their
 * own, as for a page of one's own). Kept on the phone, so it opens and is used offline; [sync] catches up. Several
 * people ticking at once lose nothing: what each changed is put into what is there ([merge]).
 */
class SharedApp(context: Context, private val owner: String, private val conversation: String, private val page: String) {
    private val app = context.applicationContext
    private val file: File get() {
        fun hash(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
        return File(File(app.filesDir, "shared-apps/" + hash(Auth(app).profile?.username ?: "guest")).apply { mkdirs() }, hash("$owner:$conversation:$page") + ".json")
    }
    private var kept: JSONObject = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())

    /** The page, as an artifact with its latest version only; null until read once. */
    val artifact: JSONObject? @Synchronized get() = kept.optJSONObject("page")
    val common: Boolean @Synchronized get() = kept.optString("data") == "common"
    /** The common state, as JSON text. */
    val state: String? @Synchronized get() = kept.opt("state")?.takeIf { it != JSONObject.NULL }?.let(::text)

    @Synchronized private fun write() = file.writeText(kept.toString())

    /** The page went from [before] to [now]: what it changed goes into the common state, which may have moved since. */
    @Synchronized fun keep(before: String?, now: String) {
        kept.put("state", merge(value(before), value(now), kept.opt("state")) ?: JSONObject.NULL).put("pending", true)
        write()
    }

    /** Blocking: sends what was done here, then reads what the others did. ApiError 403 or 404: no longer shared. */
    fun sync() {
        val base = StoreApi.appPath(owner, conversation) + "/" + Uri.encode(page)
        val (send, from) = synchronized(this) { (if (common && kept.optBoolean("pending")) copy(kept.opt("state")) else null) to copy(kept.opt("base")) }
        if (send != null) try {
            received(send, Gateway.json(Gateway.request("$base/state").put(Gateway.body(JSONObject().put("base", from ?: JSONObject.NULL).put("state", send)))))
        } catch (e: ApiError) { if (e.status != 409) throw e }            // not common any more: read below
        val got = Gateway.json(Gateway.request("$base?known=${kept.optLong("version")}"))
        synchronized(this) {
            got.optJSONObject("page")?.let { kept.put("page", it) }
            kept.put("version", got.optLong("version")).put("data", got.optString("data"))
            if (common) received(kept.opt("base"), got) else for (k in listOf("state", "base", "pending")) kept.remove(k)
            write()
        }
    }

    /** [answer] holds the store's state, which knows of [from]: what was done here since is put into it, to be sent. */
    @Synchronized private fun received(from: Any?, answer: JSONObject) {
        val theirs = answer.opt("state")
        val merged = merge(from, kept.opt("state"), theirs)
        kept.put("base", copy(theirs) ?: JSONObject.NULL).put("state", copy(merged) ?: JSONObject.NULL).put("pending", !same(merged, theirs))
        write()
    }

    /** No longer shared with this person: nothing of it stays here. */
    @Synchronized fun forget() { file.delete(); kept = JSONObject() }

    companion object {
        private object None

        /** Whether what is done in the app of a conversation is common to everyone in it. Blocking. */
        fun isCommon(owner: String, conversation: String): Boolean =
            Gateway.json(Gateway.request(StoreApi.appPath(owner, conversation))).optString("data") == "common"

        /** Its owner chooses. Blocking. */
        fun setCommon(owner: String, conversation: String, on: Boolean) {
            Gateway.json(Gateway.request(StoreApi.appPath(owner, conversation)).put(Gateway.body(JSONObject().put("data", if (on) "common" else "own"))))
        }

        private fun value(text: String?): Any? = text?.let { runCatching { JSONTokener(it).nextValue() }.getOrNull() }?.takeIf { it != JSONObject.NULL }
        private fun text(v: Any): String = if (v is String) JSONObject.quote(v) else v.toString()
        private fun copy(v: Any?): Any? = if (v == null || v == JSONObject.NULL) null else value(text(v))
        private fun plain(v: Any?): Any? = if (v == JSONObject.NULL) null else v

        /** The same JSON, whatever the order of its keys. */
        fun same(a: Any?, b: Any?): Boolean {
            val x = plain(a); val y = plain(b)
            return when {
                x is JSONObject && y is JSONObject -> x.length() == y.length() && x.keys().asSequence().all { y.has(it) && same(x.opt(it), y.opt(it)) }
                x is JSONArray && y is JSONArray -> x.length() == y.length() && (0 until x.length()).all { same(x.opt(it), y.opt(it)) }
                x is Number && y is Number -> x.toDouble() == y.toDouble()
                else -> x == y
            }
        }

        fun same(a: String?, b: String?): Boolean = same(value(a) as Any?, value(b) as Any?)

        /** What [mine] changed since [base], put into [stored]; key by key in objects, the rest as a whole. */
        fun merge(base: Any?, mine: Any?, stored: Any?): Any? {
            if (same(mine, base)) return plain(stored)
            val m = plain(mine); val s = plain(stored)
            if (m !is JSONObject || s !is JSONObject) return m
            val b = plain(base) as? JSONObject ?: JSONObject()
            val out = JSONObject()
            fun at(o: JSONObject, k: String): Any? = if (o.has(k)) o.opt(k) else None
            for (k in (s.keys().asSequence() + m.keys().asSequence()).toSet()) {
                val v = merge(at(b, k), at(m, k), at(s, k))
                if (v !== None) out.put(k, v ?: JSONObject.NULL)
            }
            return out
        }
    }
}
