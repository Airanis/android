package org.airanis.core

import org.json.JSONObject

/** The person's own MCP servers, kept by the harness (/connections): outside services their assistant may use. */
object ConnectionsApi {
    data class Connection(val id: String, val label: String, val url: String, val state: String, val error: String,
                          val tools: List<String>, val authorize: String) {
        val waiting get() = state == "authorize" || state == "connecting"
    }
    data class Listing(val items: List<Connection>, val signIn: Boolean)

    private val base get() = "${Airanis.config.harnessPath}/connections"

    internal fun from(j: JSONObject) = Connection(j.optString("id"), j.optString("label"), j.optString("url"), j.optString("state"),
        j.optString("error"), j.optJSONArray("tools")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(), j.optString("authorize"))

    /** Blocking; null when this installation does not offer it (off, an older harness, not for this person). */
    fun list(): Listing? = try {
        val j = Gateway.json(Gateway.request(base))
        j.optJSONArray("items")?.let { a -> Listing((0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::from) }, j.optBoolean("sign_in")) }
    } catch (e: ApiError) { if (e.status in listOf(403, 404)) null else throw e }

    /** Blocking. [Connection.authorize]: the page where the person signs in to the service, when it asks for it. */
    fun add(form: JSONObject): Connection = from(Gateway.json(Gateway.request(base).post(Gateway.body(form))))
    fun again(id: String): Connection = from(Gateway.json(Gateway.request("$base/${android.net.Uri.encode(id)}/connect").post(Gateway.body(JSONObject()))))
    fun remove(id: String) { Gateway.json(Gateway.request("$base/${android.net.Uri.encode(id)}").delete()) }
}
