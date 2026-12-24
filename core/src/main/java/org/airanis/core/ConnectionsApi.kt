package org.airanis.core

import org.json.JSONObject

/** The person's own MCP servers: outside services their assistant may use. Kept by the harness (/connections), or on the
 *  phone without a server ([McpClient]). */
object ConnectionsApi {
    data class Connection(val id: String, val label: String, val url: String, val state: String, val error: String,
                          val tools: List<String>, val authorize: String, val real: Boolean = false) {
        val waiting get() = state == "authorize" || state == "connecting"
    }
    data class Listing(val items: List<Connection>, val signIn: Boolean)

    private val base get() = "${Airanis.config.harnessPath}/connections"

    private val local get() = Airanis.config.local

    internal fun from(j: JSONObject) = Connection(j.optString("id"), j.optString("label"), j.optString("url"), j.optString("state"),
        j.optString("error"), j.optJSONArray("tools")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(), j.optString("authorize"))

    /** Blocking; null when this installation does not offer it (off, an older harness, not for this person). */
    fun list(): Listing? = if (local) Listing(McpClient.list(Airanis.context), true) else try {
        val j = Gateway.json(Gateway.request(base))
        j.optJSONArray("items")?.let { a -> Listing((0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::from) }, j.optBoolean("sign_in")) }
    } catch (e: ApiError) { if (e.status in listOf(403, 404)) null else throw e }

    /** Blocking. [Connection.authorize]: the page where the person signs in to the service, when it asks for it. */
    fun add(form: JSONObject): Connection = if (local) McpClient.add(Airanis.context, form) else from(Gateway.json(Gateway.request(base).post(Gateway.body(form))))
    fun again(id: String): Connection = if (local) McpClient.again(Airanis.context, id) else from(Gateway.json(Gateway.request("$base/${android.net.Uri.encode(id)}/connect").post(Gateway.body(JSONObject()))))
    fun remove(id: String) { if (local) McpClient.remove(Airanis.context, id) else Gateway.json(Gateway.request("$base/${android.net.Uri.encode(id)}").delete()) }
}
