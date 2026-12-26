package org.airanis.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * An assistant: a name, instructions and tools for one kind of help, made by a person for themselves, shared with people of
 * the server or sent as a small file (the web app's js/assistants.js reads the same). Kept in the store (kind "assistant").
 * A chat started with one keeps a copy ([Conversation.extra] "assistant"): it goes on the same when the assistant changes,
 * is deleted, or is no longer shared.
 */
data class Assistant(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val description: String = "",
    val instructions: String = "",
    val tools: List<String> = emptyList(),
    val starters: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val apart: Boolean = false,              // its own memory and documents, each person theirs
) {
    /** The memory of an assistant kept apart; blank: the chat's usual ones. */
    val memoryName: String get() = if (apart && Regex("[A-Za-z0-9_-]{1,50}").matches(id)) "a-$id" else ""

    private fun content(j: JSONObject) = j.put("name", name).put("description", description).put("instructions", instructions)
        .put("tools", JSONArray(tools)).put("starters", JSONArray(starters)).apply { if (apart) put("apart", true) }
    fun toJson(): JSONObject = content(JSONObject().put("id", id).put("createdAt", createdAt).put("updatedAt", updatedAt))
    fun toFile(): String = content(JSONObject().put("airanis_assistant", 1)).toString(1)
    /** The copy a conversation keeps. */
    fun kept(): JSONObject = content(JSONObject().put("id", id))

    companion object {
        private fun list(a: JSONArray?, count: Int, max: Int) =
            (0 until (a?.length() ?: 0)).map { a!!.optString(it).trim().take(max) }.filter { it.isNotEmpty() }.take(count)

        /** Whoever wrote it: nothing but these fields, at these lengths. */
        fun from(j: JSONObject) = Assistant(j.optString("id"), j.optString("name").trim().take(60), j.optString("description").trim().take(200),
            j.optString("instructions").trim().take(8000), list(j.optJSONArray("tools"), 20, 80), list(j.optJSONArray("starters"), 4, 160),
            j.optLong("createdAt"), j.optLong("updatedAt"), j.opt("apart") == true)

        /** Null when the file is something else. */
        fun fromFile(text: String): Assistant? = runCatching { JSONObject(text) }.getOrNull()?.takeIf { it.optInt("airanis_assistant") == 1 }
            ?.let { from(it).copy(id = UUID.randomUUID().toString(), createdAt = System.currentTimeMillis()) }?.takeIf { it.name.isNotEmpty() && it.instructions.isNotEmpty() }
    }
}

class AssistantStore(context: Context) : EntityStore(context, "assistant") {
    fun list(): List<Assistant> = all().map(Assistant::from).filter { it.id.isNotBlank() }.sortedBy { it.name.lowercase() }
    fun assistant(id: String?): Assistant? = id?.let { get(it) }?.let(Assistant::from)
    fun save(a: Assistant) = save(a.copy(updatedAt = System.currentTimeMillis()).toJson())
}
