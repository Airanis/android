package org.airanis.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * A project: its own instructions (after those of its parent projects), its own memory and library, default tools
 * and deep thinking for its conversations. Kept in the store (kind "project").
 */
data class Project(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val instructions: String = "",
    val tools: Set<String> = emptySet(),
    val think: Boolean = false,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val color: String = "#9D6CFF",
    val parentId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val memory: String = "",                 // an existing memory to use (a project brought from elsewhere)
    // What is worth knowing everywhere comes up from this project's memory into the main one (harness
    // builtin.synthesis, each week). Off by default: a project's memory stays in the project.
    val toMainMemory: Boolean = false,
) {
    /** The project's memory; the gateway makes it per user. Its library is indexed there too. */
    val memoryName get() = memory.ifBlank { "p-$id" }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("instructions", instructions)
        .put("tools", JSONArray(tools.toList())).put("think", think).put("pinned", pinned).put("archived", archived)
        .put("color", color).put("parentId", parentId ?: JSONObject.NULL).put("createdAt", createdAt).put("updatedAt", updatedAt)
        .apply { if (memory.isNotBlank()) put("memory", memory) }.put("synthesis", toMainMemory)

    companion object {
        fun from(j: JSONObject) = Project(j.optString("id"), j.optString("name"), j.optString("instructions"),
            j.optJSONArray("tools")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }.orEmpty(),
            j.optBoolean("think"), j.optBoolean("pinned"), j.optBoolean("archived"), j.optString("color", "#9D6CFF"),
            j.optString("parentId").takeIf { it.isNotBlank() && it != "null" }, j.optLong("createdAt"), j.optLong("updatedAt"),
            j.optString("memory"), j.optBoolean("synthesis"))
    }
}

class ProjectStore(context: Context) : EntityStore(context, "project") {
    fun list(): List<Project> = all().map(Project::from).filter { it.id.isNotBlank() }
    fun project(id: String?): Project? = id?.let { get(it) }?.let(Project::from)
    fun save(p: Project) = save(p.copy(updatedAt = System.currentTimeMillis()).toJson())

    /** Instructions of the project, after those of its parents (outermost first). */
    fun instructions(p: Project): String {
        val chain = mutableListOf(p)
        var parent = project(p.parentId)
        while (parent != null && chain.none { it.id == parent!!.id }) { chain.add(0, parent); parent = project(parent.parentId) }
        return chain.mapNotNull { it.instructions.ifBlank { null } }.joinToString("\n\n")
    }
}
