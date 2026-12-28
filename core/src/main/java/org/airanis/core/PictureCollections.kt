package org.airanis.core

import android.content.Context
import android.net.Uri
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Collections of pictures kept by a tool server (harness collections.py): any picture can be put in one, with a caption.
 * What they are for is the server's business: it gives the name of the tab, the buttons (actions) and its work in progress
 * (jobs). Without such a server, nothing of this shows. Blocking calls: Dispatchers.IO.
 */
object PictureCollections {
    /** [fixed]: its server fills them itself, they are only looked at. */
    data class Group(val id: String, val label: String, val fixed: Boolean = false)
    /** What opens a closed one: a passphrase, sent to [path] of the gateway, never to the harness. */
    data class Unlock(val path: String, val label: String)
    data class Names(val ready: Boolean, val message: String, val items: List<Pair<String, Int>>, val unlock: Unlock? = null, val open: String = "")
    /** [text]: what goes with a picture of a page (what made it…), under [label]; [note]: said after it, not copied. */
    data class Words(val label: String, val text: String, val note: String = "")
    data class Item(val id: String, val caption: String, val section: String = "", val words: Words? = null,
                    /** What to write in a new chat to have one like it, blank for nothing. */
                    val redo: String = "")
    data class Field(val id: String, val label: String, val type: String, val value: String, val hint: String, val options: List<Pair<String, String>>)
    data class Action(val id: String, val label: String, val hint: String, val button: String, val danger: Boolean, val fields: List<Field>, val icon: String = "")
    /** [name]: the collection to show now when it changed (renamed, copied), "" when it is no more; else null. */
    data class Said(val message: String, val name: String?)
    data class Job(val id: String, val label: String, val state: String, val detail: String, val progress: Int?, val stop: Boolean)
    /** [message]: said when there is no picture. */
    data class Content(val items: List<Item>, val actions: List<Action>, val jobs: List<Job>, val message: String = "")
    /** The page of a picture of fixed ones: its text (Markdown), a link (https), its pictures. */
    data class About(val title: String, val text: String, val link: String, val linkLabel: String, val items: List<Item>, val actions: List<Action>, val itemsLabel: String,
                     val made: Made? = null)
    /** What the person made with it, from their creations; [empty]: said when there is none. */
    data class Made(val label: String, val empty: String, val items: List<Creation>)

    private val base get() = "${Airanis.config.harnessPath}/collections"
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("airanis_collections", Context.MODE_PRIVATE)
    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    /** Those of the last answer of the server. */
    fun groups(c: Context): List<Group> = if (Airanis.config.local) emptyList() else
        runCatching { JSONArray(prefs(c).getString("groups", "[]")).objects().map { Group(it.optString("group"), it.optString("label"), it.optBoolean("fixed")) } }.getOrDefault(emptyList())

    /** Those a picture can be put in. */
    fun open(c: Context): List<Group> = groups(c).filter { !it.fixed }

    /** Asks the server; true when the answer changed. One without collections (404), or not for this person, has none. */
    fun refresh(c: Context): Boolean {
        if (Airanis.config.local) return false
        val said = try { (Gateway.json(Gateway.request(base)).optJSONArray("items") ?: JSONArray()).toString() }
        catch (e: ApiError) { if (e.status == 404 || e.status == 403) "[]" else return false } catch (e: Exception) { return false }
        val before = prefs(c).getString("groups", "[]")
        prefs(c).edit().putString("groups", said).apply()
        return said != before
    }

    /** "Add to Albums". */
    fun addLabel(c: Context) = c.getString(R.string.airanis_col_add_to, open(c).joinToString(", ") { it.label })

    private fun at(group: String, rest: String = "") = Gateway.request("$base/${Uri.encode(group)}$rest")
    private fun post(group: String, what: String, body: JSONObject) = Gateway.json(at(group, "/$what").post(Gateway.body(body)))

    fun names(group: String): Names = Gateway.json(at(group)).let { j ->
        Names(j.optBoolean("ready", true), j.optString("message"), j.optJSONArray("items").objects().map { it.optString("name") to it.optInt("count") },
            j.optJSONObject("unlock")?.let { u -> Unlock(u.optString("path"), u.optString("label")) }?.takeIf { PATH.matches(it.path) }, j.optString("open"))
    }

    /** A plain path of this gateway: the passphrase goes nowhere else. */
    private val PATH = Regex("/api(/[A-Za-z0-9_-]+)+")

    /** Opens a closed one. [ApiError] 403: the passphrase is wrong. */
    fun unlock(u: Unlock, secret: String) { Gateway.json(Gateway.request(u.path).post(Gateway.body(JSONObject().put("secret", secret)))) }

    fun show(group: String, name: String): Content = Gateway.json(at(group, "/show?name=${Uri.encode(name)}")).let { j ->
        Content(j.optJSONArray("items").objects().map { Item(it.optString("id"), it.optString("caption"), it.optString("section")) },
            actions(j),
            j.optJSONArray("jobs").objects().map { Job(it.optString("id"), it.optString("label"), it.optString("state"), it.optString("detail"),
                if (it.isNull("progress")) null else it.optInt("progress"), it.optBoolean("stop")) }, j.optString("message"))
    }

    private fun actions(j: JSONObject) = j.optJSONArray("actions").objects().map { a ->
        Action(a.optString("id"), a.optString("label"), a.optString("hint"), a.optString("button").ifBlank { a.optString("label") }, a.optBoolean("danger"), a.optJSONArray("fields").objects().map { f ->
            Field(f.optString("id"), f.optString("label"), f.optString("type"), f.opt("value")?.takeIf { it != JSONObject.NULL }?.toString().orEmpty(), f.optString("hint"),
                f.optJSONArray("options").objects().map { it.optString("id") to it.optString("label") })
        }, a.optString("icon"))
    }

    fun about(group: String, name: String, id: String): About = Gateway.json(at(group, "/about?name=${Uri.encode(name)}&id=${Uri.encode(id)}")).let { j ->
        About(j.optString("title"), j.optString("text"), j.optString("link").takeIf { it.startsWith("https://") }.orEmpty(), j.optString("link_label"),
            j.optJSONArray("items").objects().map { Item(it.optString("id"), it.optString("caption"),
                words = it.optString("text").takeIf { t -> t.isNotBlank() }?.let { t -> Words(it.optString("text_label"), t, it.optString("note")) }, redo = it.optString("redo")) }, actions(j), j.optString("items_label"),
            j.optJSONObject("made")?.let { m -> Made(m.optString("label"), m.optString("empty"), m.optJSONArray("items").objects().map(Creation::from).filter { it.id.isNotBlank() }) })
    }

    fun file(group: String, name: String, id: String, small: Boolean = false): ByteArray =
        Gateway.http.newCall(at(group, "/file?name=${Uri.encode(name)}&id=${Uri.encode(id)}${if (small) "&small=1" else ""}").build()).execute().use { r ->
            if (r.isSuccessful) r.body!!.bytes() else throw ApiError(r.code, "HTTP ${r.code}")
        }

    /** Puts one picture in [name], made first with [create]; the name the server kept. */
    fun add(group: String, name: String, create: Boolean, picture: Files.Picked): String {
        val type = picture.mime.takeIf { it.startsWith("image/") && !it.endsWith("*") } ?: "image/jpeg"
        val body = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("name", name).addFormDataPart("create", create.toString())
            .addFormDataPart("file", picture.name.ifBlank { "picture" }, picture.bytes.toRequestBody(type.toMediaTypeOrNull())).build()
        return Gateway.json(at(group, "/add").post(body)).optString("name").ifBlank { name }
    }

    fun caption(group: String, name: String, id: String, text: String) { post(group, "caption", JSONObject().put("name", name).put("id", id).put("text", text)) }
    /** A caption proposed by the model; not kept. */
    fun describe(group: String, name: String, id: String): String = post(group, "describe", JSONObject().put("name", name).put("id", id)).optString("text")
    fun remove(group: String, name: String, id: String) { post(group, "remove", JSONObject().put("name", name).put("ids", JSONArray(listOf(id)))) }
    fun act(group: String, name: String, action: String, values: JSONObject): Said =
        post(group, "action", JSONObject().put("name", name).put("action", action).put("values", values)).also { Mentions.forget() }.let { Said(it.optString("message"), it.opt("name") as? String) }
    fun stop(group: String, name: String, job: String): String = post(group, "stop", JSONObject().put("name", name).put("job", job)).optString("message")
}
