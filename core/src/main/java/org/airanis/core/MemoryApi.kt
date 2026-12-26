package org.airanis.core

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** What the assistant remembers (Airanis Memory through the gateway, which keeps each person's memories apart). */
object MemoryApi {
    data class Item(val id: String, val text: String, val kind: String, val timestamp: String, val title: String, val group: String,
                    val projectTitle: String = "")   // kind "synthesis": the project it comes from

    /** Local mode: kept on the phone (LocalMemory). */
    private val local get() = Airanis.config.local

    private fun base(name: String) = "${Airanis.config.memoryPath}/memories/${Uri.encode(name)}"

    private fun item(j: JSONObject) = Item(j.optString("id"), j.optString("text"), j.optString("kind"),
        j.optString("timestamp"), j.optString("title"), j.optJSONObject("metadata")?.optString("groupe").orEmpty(),
        j.optString("project_title").ifBlank { j.optJSONObject("metadata")?.optString("project_title").orEmpty() })

    fun items(name: String): List<Item> {
        if (local) return LocalMemory.items(name)
        val arr = Gateway.json(Gateway.request("${base(name)}/items?limit=500")).optJSONArray("items") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map(::item)
    }

    /** Blocking: everything in memory [name], a page at a time. */
    fun forgetAll(name: String) {
        repeat(200) { val some = items(name); if (some.isEmpty()) return; some.forEach { delete(name, it.id) } }
    }

    fun search(name: String, query: String, n: Int = 8): List<Item> {
        if (local) return LocalMemory.search(name, query, n)
        val r = Gateway.json(Gateway.request("${base(name)}/search").post(Gateway.body(JSONObject().put("query", query).put("n", n))))
        val arr = r.optJSONArray("matches") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map(::item)
    }

    /** The synthesis of the project memories into the main one (harness builtin.synthesis): {last, projects,
     *  changed, facts, running, available}; null when the server has none. */
    fun synthesis(): JSONObject? = if (local) null else runCatching { Gateway.json(Gateway.request("${Airanis.config.harnessPath}/synthesis")) }.getOrNull()
        ?.takeIf { it.optBoolean("available") }

    fun synthesizeNow() {
        if (local) return
        Gateway.json(Gateway.request("${Airanis.config.harnessPath}/synthesis/run").post(Gateway.body(JSONObject())))
    }

    fun remember(name: String, text: String) {
        if (local) { LocalMemory.remember(name, text); return }
        Gateway.json(Gateway.request("${base(name)}/store").post(Gateway.body(JSONObject().put("text", text).put("kind", "fact"))))
    }

    fun edit(name: String, id: String, text: String) {
        if (local) return LocalMemory.edit(name, id, text)
        Gateway.json(Gateway.request("${base(name)}/items/${Uri.encode(id)}").put(Gateway.body(JSONObject().put("text", text))))
    }

    fun delete(name: String, id: String) {
        if (local) return LocalMemory.delete(name, id)
        Gateway.json(Gateway.request("${base(name)}/items/${Uri.encode(id)}").delete())
    }

    /** Forgets what [name] drew from a conversation erased by the person (its memories, documents, exchanges waiting). */
    fun forgetConversation(name: String, conversationId: String) {
        if (local) return LocalMemory.forgetConversation(name, conversationId)
        Gateway.json(Gateway.request("${base(name)}/conversations/${Uri.encode(conversationId)}").delete())
    }

        /** Replaces the passages of [group] (an empty list deletes them). */
    fun index(name: String, group: String, passages: List<Pair<String, JSONObject>>) {
        if (local) return LocalMemory.index(name, group, passages)
        val items = JSONArray()
        passages.forEachIndexed { i, (text, meta) -> items.put(JSONObject().put("id", "$group-$i").put("text", text).put("meta", meta)) }
        Gateway.json(Gateway.request("${base(name)}/bulk").post(Gateway.body(JSONObject().put("groupe", group).put("items", items))))
    }
}
