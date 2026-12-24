package org.airanis.core

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Documents of one kind kept on the phone (one JSON file each, per account) and in the store, the newest copy winning
 * by `updatedAt`. Works offline; [sync] catches up. Used for projects and library documents; conversations have their
 * own store, which drops images before saving.
 */
open class EntityStore(context: Context, private val kind: String, private val space: String = "") {
    protected val app: Context = context.applicationContext
    private val dir: File get() {
        val who = Auth(app).profile?.username ?: "guest"
        val hash = MessageDigest.getInstance("SHA-256").digest(who.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)
        // A shared space (the household's list…): its own folder and queue, the store's ?space=.
        return File(app.filesDir, if (space.isBlank()) "$kind/$hash" else "$kind/$hash/space-$space").apply { mkdirs() }
    }
    private val pending get() = app.getSharedPreferences(if (space.isBlank()) "airanis_sync_$kind" else "airanis_sync_${kind}_space_$space", Context.MODE_PRIVATE)

    fun all(): List<JSONObject> = dir.listFiles { f -> f.extension == "json" }.orEmpty()
        .mapNotNull { runCatching { JSONObject(it.readText()) }.getOrNull() }
        .sortedByDescending { it.optLong("updatedAt") }

    fun get(id: String): JSONObject? = File(dir, "$id.json").takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }

    fun save(j: JSONObject) {
        val id = j.optString("id")
        File(dir, "$id.json").writeText(j.toString())
        pending.edit().putBoolean("put:$id", true).apply()
        HomeWidgets.changed(app, kind)
    }

    fun delete(id: String) {
        File(dir, "$id.json").delete()
        pending.edit().remove("put:$id").putBoolean("del:$id", true).apply()
        HomeWidgets.changed(app, kind)
    }

    /** Blocking (Dispatchers.IO): sends local changes, then takes newer copies from the store. */
    fun sync() {
        if (!Auth(app).isSignedIn) return
        if (Airanis.config.local) { pending.edit().clear().apply(); return }     // no server: the phone's copy is the only one
        for (key in pending.all.keys.toList()) {
            val id = key.substringAfter(':')
            runCatching {
                if (key.startsWith("del:")) StoreApi.delete(kind, id, space) else get(id)?.let { StoreApi.put(kind, id, it, space) }
                pending.edit().remove(key).apply()
            }
        }
        val local = all().associateBy { it.optString("id") }
        var news = false
        for (r in StoreApi.list(kind, space)) {
            if (r.deleted) { if (!pending.contains("put:${r.id}") && File(dir, "${r.id}.json").delete()) news = true; continue }
            val remote = r.data ?: continue
            val id = remote.optString("id")
            if (id.isBlank() || pending.contains("del:$id")) continue
            if ((local[id]?.optLong("updatedAt") ?: -1) < remote.optLong("updatedAt")) { File(dir, "$id.json").writeText(remote.toString()); news = true }
        }
        if (news) HomeWidgets.changed(app, kind)
    }
}
