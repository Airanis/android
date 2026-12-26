package org.airanis.core

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/**
 * What administrators set for everyone on the server: its models and tools (the harness's /admin/models, /admin/tools)
 * and the limits (the gateway's /admin/limits). All blocking. A read answers null when the server does not offer it (older,
 * or turned off). The harness and the gateway refuse anyone else.
 */
object ServerAdmin {
    /** [tools]: null when the server does not say. */
    data class Model(val name: String, val size: Long, val tools: Boolean?)
    data class Pull(val name: String, val state: String, val done: Long, val total: Long, val error: String) {
        val percent get() = if (total > 0) (100 * done / total).toInt() else 0
    }
    data class Models(val local: Boolean, val default: String, val offered: List<String>, val context: Int?, val installed: List<Model>,
                      val changed: Boolean, val canPull: Boolean, val pull: Pull?)
    /** [functions]: null when it does not answer. */
    data class Group(val id: String, val label: String, val description: String, val category: String, val functions: Int?,
                     val profiles: List<String>, val changed: Boolean, val added: Boolean)
    data class Rule(val name: String, val route: String, val paths: List<String>, val methods: List<String>, val profiles: List<String>,
                    val perMinute: Int, val perDay: Int, val perMonth: Int)
    /** [harness]: the name the gateway gives the assistant's route. */
    data class Limits(val editable: Boolean, val changed: Boolean, val rules: List<Rule>, val harness: String?)

    /** One thing looked at, in the server's own words. [state]: ok, warn or bad. */
    data class Check(val id: String, val state: String, val title: String, val text: String)

    internal fun checks(j: JSONObject) = objects(j.optJSONArray("checks")).map { Check(it.optString("id"), it.optString("state"), it.optString("title"), it.optString("text")) }
    /** What was asked of the machine last. [state]: asked, running, done or failed. */
    data class Asked(val what: String, val state: String, val text: String) { val busy get() = state == "asked" || state == "running" }
    /** Whether the machine backs up and updates itself when asked from here (the gateway's care.py); [update]: there is one. */
    data class Care(val on: Boolean, val update: Boolean, val last: Asked?)

    internal fun care(j: JSONObject) = j.optJSONObject("care")?.let { Care(it.optBoolean("on"), it.optBoolean("update"),
        it.optJSONObject("last")?.let { l -> Asked(l.optString("do"), l.optString("state"), if (l.isNull("text")) "" else l.optString("text")) }) }
    /** Null [Care] from an older server. */
    fun state(): Pair<List<Check>, Care?>? = read("/admin/state") { checks(it) to care(it) }
    fun care(what: String) { Gateway.json(Gateway.request("/admin/care").post(Gateway.body(JSONObject().put("do", what)))) }

    val QUESTIONS = listOf("^/chat$", "^/ask$")

    private val base get() = "${Airanis.config.harnessPath}/admin"

    private fun strings(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.optString(it) }
    private fun objects(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }

    internal fun models(j: JSONObject) = Models(j.optBoolean("local", true), j.optString("default"), strings(j.optJSONArray("offered")),
        if (j.isNull("context")) null else j.optInt("context"),
        objects(j.optJSONArray("installed")).map { Model(it.optString("name"), it.optLong("size"), if (it.isNull("tools")) null else it.optBoolean("tools")) },
        j.optBoolean("changed"), j.optBoolean("can_pull"),
        j.optJSONObject("pull")?.let { Pull(it.optString("name"), it.optString("state"), it.optLong("done"), it.optLong("total"), it.optString("error")) })

    internal fun groups(j: JSONObject) = objects(j.optJSONArray("items")).map {
        Group(it.optString("id"), it.optString("label"), it.optString("description"), it.optString("category").ifBlank { "other" },
            if (it.isNull("functions")) null else it.optInt("functions"), strings(it.optJSONArray("profiles")), it.optBoolean("changed"), it.optBoolean("added"))
    }

    internal fun limits(j: JSONObject) = Limits(j.optBoolean("editable"), j.optBoolean("changed"), objects(j.optJSONArray("rules")).map {
        Rule(it.optString("name"), it.optString("route"), strings(it.optJSONArray("paths")), strings(it.optJSONArray("methods")),
            strings(it.optJSONArray("profiles")), it.optInt("per_minute"), it.optInt("per_day"), it.optInt("per_month"))
    }, objects(j.optJSONArray("routes")).firstOrNull { it.optString("prefix") == Airanis.config.harnessPath }?.optString("name"))

    internal fun json(r: Rule) = JSONObject().put("name", r.name).put("route", r.route).put("paths", JSONArray(r.paths)).put("methods", JSONArray(r.methods))
        .put("profiles", JSONArray(r.profiles)).put("per_minute", r.perMinute).put("per_day", r.perDay).put("per_month", r.perMonth)

    private fun <T> read(path: String, make: (JSONObject) -> T): T? = try { make(Gateway.json(Gateway.request(path))) }
        catch (e: ApiError) { if (e.status in listOf(403, 404)) null else throw e }

    fun models(): Models? = read("$base/models", ::models)
    fun setModels(default: String, offered: List<String>, context: Int?) {
        val body = JSONObject().put("default", default).put("offered", JSONArray(offered)).apply { context?.let { put("context", it) } }
        Gateway.json(Gateway.request("$base/models").put(Gateway.body(body)))
    }
    fun resetModels() { Gateway.json(Gateway.request("$base/models").delete()) }
    fun pull(name: String) { Gateway.json(Gateway.request("$base/models/pull").post(Gateway.body(JSONObject().put("name", name)))) }
    fun stopPull() { Gateway.json(Gateway.request("$base/models/pull").delete()) }

    fun groups(): List<Group>? = read("$base/tools", ::groups)
    fun allow(group: String, profiles: List<String>) {
        Gateway.json(Gateway.request("$base/tools/${Uri.encode(group)}").put(Gateway.body(JSONObject().put("profiles", JSONArray(profiles)))))
    }
    /** Back to the server's file; a server added from the apps is removed. */
    fun resetGroup(group: String) { Gateway.json(Gateway.request("$base/tools/${Uri.encode(group)}").delete()) }
    fun addServer(form: JSONObject) { Gateway.json(Gateway.request("$base/tools").post(Gateway.body(form))) }

    fun limits(): Limits? = read("/admin/limits", ::limits)
    fun setLimits(rules: List<Rule>) {
        Gateway.json(Gateway.request("/admin/limits").put(Gateway.body(JSONObject().put("rules", JSONArray(rules.map(::json))))))
    }
    fun resetLimits() { Gateway.json(Gateway.request("/admin/limits").delete()) }
}
