package org.airanis.core

import android.content.Context
import org.airanis.core.ui.ArtifactStateStore
import org.airanis.core.ui.ArtifactStore
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.security.MessageDigest

/**
 * Mini-apps without a server: brought from a file the person chose, kept on the phone. Two kinds:
 *  - a screen described without code, as an entry of the store's catalog ({"id", "label", "config": {"blocks"…}}, or a
 *    list of them): its blocks are filled by the phone's own tools, the person's outside services, or a question to the model;
 *  - a page (.html), shown apart from everything as the assistant's own pages are (ArtifactActivity).
 * A file is not trusted: importing says what it uses ([uses]), and a block that fills itself never writes nor changes
 * anything ([run]); only something the person touches may.
 */
object LocalMiniApps {
    const val KIND = "miniapp"
    const val MAX = 2_000_000

    class Store(c: Context) : EntityStore(c, KIND)

    /** What a file asks for: [here] tools the phone has, [missing] ones it does not, [site] the page it opens. */
    data class Uses(val here: List<String>, val missing: List<String>, val site: String, val asks: Boolean)
    /** Read from a file, not kept yet. [html]: a page. */
    data class Found(val id: String, val label: String, val description: String, val config: JSONObject, val html: String = "")

    class Unreadable(val server: Boolean = false) : Exception()

    /** The mini-apps of a file; throws [Unreadable] when there is none this phone can open. */
    fun read(name: String, text: String): List<Found> {
        val t = text.removePrefix("\uFEFF").trim()
        if (t.startsWith("<")) {
            val title = Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE).find(t)?.groupValues?.get(1)?.let(LocalTools::text).orEmpty()
                .ifBlank { name.substringBeforeLast('.').replace('_', ' ').trim() }.ifBlank { "Mini-app" }.take(60)
            return listOf(Found(ident(title), title, "", JSONObject(), t))
        }
        val entries: List<JSONObject> = when (val v = runCatching { JSONTokener(t).nextValue() }.getOrNull()) {
            is JSONArray -> v.objects()
            is JSONObject -> (v.optJSONArray("items") ?: v.optJSONArray("miniapps"))?.objects() ?: listOf(v)
            else -> throw Unreadable()
        }
        val found = entries.mapNotNull { e ->
            val config = e.optJSONObject("config") ?: return@mapNotNull null
            val label = e.optString("label").trim().take(60).ifBlank { return@mapNotNull null }
            val page = config.optString("url")
            if (config.optJSONArray("blocks").objects().isEmpty() && !page.startsWith("https://")) return@mapNotNull null
            Found(ident(e.optString("id").ifBlank { label }), label, e.optString("description").trim().take(300), config)
        }
        if (found.isEmpty()) throw Unreadable(server = entries.any { it.optJSONObject("config")?.has("generate") == true })
        return found.take(30)
    }

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    /** Marked as brought from a file: never the id of a mini-app of the app itself. */
    private fun ident(id: String): String {
        val plain = id.lowercase().replace(Regex("[^a-z0-9_-]+"), "-").trim('-').take(40)
        return "file-" + if (plain.isNotEmpty()) plain else MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).take(6).joinToString("") { "%02x".format(it) }
    }

    /** Every tool named anywhere in it: its blocks, actions, settings, pages. */
    fun uses(c: Context, f: Found): Uses {
        val tools = linkedSetOf<String>()
        var asks = false
        fun walk(v: Any?) {
            when (v) {
                is JSONObject -> {
                    v.optString("tool").takeIf { it.contains('.') }?.let { tools += it }
                    if (v.optString("ask").isNotBlank()) asks = true
                    v.keys().forEach { walk(v.opt(it)) }
                }
                is JSONArray -> (0 until v.length()).forEach { walk(v.opt(it)) }
            }
        }
        walk(f.config)
        val (here, missing) = tools.partition { t -> find(c, t.substringBefore('.'), t.substringAfter('.')) != null }
        return Uses(here, missing, f.config.optString("url").takeIf { it.isNotBlank() && f.config.optJSONArray("blocks") == null }?.let { android.net.Uri.parse(it).host }.orEmpty(), asks)
    }

    fun kept(c: Context, id: String): JSONObject? = Store(c).get(id)

    /** Keeps it; one of the same id is replaced (a newer file), what was done in its page stays. */
    fun keep(c: Context, f: Found) {
        val now = System.currentTimeMillis()
        val record = JSONObject().put("id", f.id).put("label", f.label).put("description", f.description).put("config", f.config).put("updatedAt", now)
        if (f.html.isNotEmpty()) {
            val pages = ArtifactStore(c)
            val before = kept(c, f.id)?.optString("page")?.takeIf { it.isNotBlank() }?.let { pages.get(it) }
            val note = c.getString(R.string.airanis_mini_app_imported)
            record.put("page", if (before != null) { pages.addVersion(before.put("title", f.label), f.html, note); before.optString("id") } else pages.create(f.label, "html", f.html, note))
        }
        Store(c).save(record)
    }

    fun remove(c: Context, id: String) {
        kept(c, id)?.optString("page")?.takeIf { it.isNotBlank() }?.let { ArtifactStore(c).delete(it); ArtifactStateStore(c).delete(it) }
        Store(c).delete(id)
        java.io.File(c.filesDir, "miniapps/$id.json").delete()                  // what its screen had fetched
    }

    /** The file to give someone: (name, type, content). */
    fun export(c: Context, id: String): Triple<String, String, String>? {
        val r = kept(c, id) ?: return null
        val name = r.optString("label").replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().ifBlank { "mini-app" }
        val page = r.optString("page").takeIf { it.isNotBlank() }?.let { ArtifactStore(c).get(it) }
        if (page != null) return Triple("$name.html", "text/html", page.optJSONArray("versions")?.let { it.optJSONObject(it.length() - 1) }?.optString("content").orEmpty())
        return Triple("$name.json", "application/json", JSONObject().put("id", id.removePrefix("file-")).put("label", r.optString("label"))
            .put("description", r.optString("description")).put("config", r.optJSONObject("config") ?: JSONObject()).toString(2))
    }

    // ---- their tools ---------------------------------------------------------------------------------------------------

    /** The phone's tools that only read. */
    private val reading = setOf("tasks_list", "notes_search", "note_read", "calendar_list", "calculate", "web_search", "web_read", "wikipedia", "weather",
        "documents_list", "document_read", "schedule_list", "memory_search")
    private val writing = setOf("task_add", "task_done", "note_write", "event_add", "reminder_add")

    private class Runner(val reads: Boolean, val service: McpClient.Tool? = null)

    /** "group.tool": a tool of the service of that name, else the phone's own (whatever the group is called). */
    private fun find(c: Context, group: String, tool: String): Runner? {
        McpClient.tools(c).firstOrNull { it.name == tool && McpClient.prefix(it.label) == McpClient.prefix(group) }?.let { return Runner(it.readOnly, it) }
        if (tool in LocalTools.outward && !LocalTools.web(c)) return null
        return when (tool) { in reading -> Runner(true); in writing -> Runner(false); else -> null }
    }

    /** The names, for the model, of the reading tools a question may use: [tools] are groups, names or "group.tool". */
    fun offered(c: Context, tools: List<String>): Set<String> {
        val own = reading.filter { t -> tools.any { it == t || it.substringAfter('.', "") == t } }.filter { it !in LocalTools.outward || LocalTools.web(c) }
        val group = tools.flatMap { g -> when (g) { "web" -> LocalTools.outward; "tasks" -> setOf("tasks_list"); "calendar" -> setOf("calendar_list"); "notes" -> setOf("notes_search", "note_read"); else -> emptySet() } }
        val services = McpClient.tools(c).filter { s -> s.readOnly && tools.any { McpClient.prefix(it.substringBefore('.')) == McpClient.prefix(s.label) && (!it.contains('.') || it.substringAfter('.') == s.name) } }
        return (own + group + services.map { it.spec.name }).toSet()
    }

    /** Blocking: a block's tool, or one the person touched ([touched]): what it says, and what to draw. */
    fun run(c: Context, group: String, tool: String, args: JSONObject, touched: Boolean): Pair<String, List<Widget>> {
        val r = find(c, group, tool) ?: error(c.getString(R.string.airanis_mini_app_no_tool, "$group.$tool"))
        if (!r.reads && !touched) error(c.getString(R.string.airanis_mini_app_only_touched, "$group.$tool"))
        if (r.service != null) return McpClient.call(c, r.service, args, masked = false) to emptyList()
        drawn(c, tool, args)?.let { return it.joinToString("\n") { l -> l.text } to listOf(list(it)) }
        val memories = listOf(Airanis.config.memoryName, Airanis.config.documentsMemory)
        val said = if (tool == "memory_search") LocalMemory.search(memories, args.optString("query"), 8).joinToString("\n") { "- " + it.second.text }
            else LocalTools.run(c, tool, args, "") ?: LocalWork.run(c, tool, args, LocalTurn(memories = memories)) ?: error("unknown tool $tool")
        return said to emptyList()
    }

    /** Those the home screen's widgets draw already, in the person's language. */
    private fun drawn(c: Context, tool: String, a: JSONObject): List<WidgetLine>? {
        val block = JSONObject().put("max", 50)
        when (tool) {
            "tasks_list" -> block.put("type", "tasks").put("category", a.optString("category"))
            "calendar_list" -> { if (a.optString("start").isNotBlank()) return null; block.put("type", "calendar").put("days", a.optInt("days", 7).coerceIn(1, 62)) }
            "weather" -> {
                val place = a.optString("place").trim(); val days = a.optInt("days", 3).coerceIn(1, 7)
                HomeWidgets.keep(c, place, days, LocalTools.forecast(c, place, days))
                block.put("type", "weather").put("place", place).put("days", days)
            }
            else -> return null
        }
        return HomeWidgets.linesOf(c, block).filter { it.kind != WidgetLine.Kind.HEAD }
    }
    private fun list(lines: List<WidgetLine>) = Widget("", "list", "", JSONObject().put("items", JSONArray(lines.map { JSONObject().put("title", it.text).put("subtitle", it.sub) })))
}
