package org.airanis.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** An item of a task's checklist (the luggage of a trip…). */
data class CheckItem(val id: String = UUID.randomUUID().toString().replace("-", "").take(12), val title: String, val done: Boolean = false) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("done", done)

    companion object {
        fun from(j: JSONObject) = CheckItem(j.optString("id").ifBlank { UUID.randomUUID().toString().replace("-", "").take(12) },
            j.optString("title"), j.optBoolean("done"))
    }
}

/** A thing to do: a title, done or not, and an optional checklist ([subtasks]). Kept in the store (kind "task"). */
data class Task(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val done: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val category: String = "",               // free text; the tasks of one category are shown together
    val description: String = "",
    val subtasks: List<CheckItem> = emptyList(),
    val extra: JSONObject = JSONObject(),    // fields written by others, kept as they are
) {
    fun toJson(): JSONObject = JSONObject(extra.toString()).put("id", id).put("title", title).put("done", done)
        .put("createdAt", createdAt).put("updatedAt", updatedAt).put("category", category).put("description", description)
        .put("subtasks", JSONArray().apply { subtasks.forEach { put(it.toJson()) } })

    companion object {
        fun from(j: JSONObject) = Task(j.optString("id"), j.optString("title"), j.optBoolean("done"), j.optLong("createdAt"),
            j.optLong("updatedAt"), j.optString("category").trim(), j.optString("description"),
            j.optJSONArray("subtasks")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(CheckItem::from) } }
                .orEmpty().filter { it.title.isNotBlank() }, j)
    }
}

/** Tasks of the account ([space] empty), or of a list shared with others: a space of the store ([SharedLists]). */
class TaskStore(context: Context, val space: String = "") : EntityStore(context, "task", space) {
    fun list(): List<Task> = all().map(Task::from).filter { it.id.isNotBlank() }.sortedBy { it.createdAt }
    fun task(id: String): Task? = get(id)?.let(Task::from)?.takeIf { it.id.isNotBlank() }
    fun save(t: Task) = save(t.copy(updatedAt = System.currentTimeMillis()).toJson())

    /** Categories in use, most used first. */
    fun categories(): List<String> = list().map { it.category }.filter(String::isNotBlank)
        .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
}

/** The store's shared spaces the person may write to, kept for offline use: each is a shared list of tasks. */
object SharedLists {
    private fun prefs(c: Context) = c.getSharedPreferences("airanis_shared_lists", Context.MODE_PRIVATE)

    fun cached(c: Context): List<StoreApi.Space> = runCatching {
        val a = JSONArray(prefs(c).getString(Auth(c).profile?.username.orEmpty(), "[]"))
        (0 until a.length()).map { a.getJSONObject(it) }.map { StoreApi.Space(it.getString("name"), it.getString("label"), false) }
    }.getOrDefault(emptyList())

    /** Blocking (Dispatchers.IO): asks the store again; the cached copy when offline. */
    fun refresh(c: Context): List<StoreApi.Space> {
        val got = runCatching { StoreApi.spaces().filter { !it.readOnly } }.getOrNull() ?: return cached(c)
        prefs(c).edit().putString(Auth(c).profile?.username.orEmpty(),
            JSONArray().apply { got.forEach { put(JSONObject().put("name", it.name).put("label", it.label)) } }.toString()).apply()
        return got
    }
}

/**
 * A note: free text the person keeps (an idea, a code, a list of books…). Kind "note", the harness's notes_* tools
 * read and write the same documents. [title] is optional: without it, the first line of the text is shown.
 */
data class Note(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val text: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val extra: JSONObject = JSONObject(),
) {
    /** The title, else the first line of the text. */
    fun heading(): String = title.trim().ifEmpty { text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().take(80) }

    /** The text without the line used as heading, on one line. */
    fun preview(): String {
        val body = if (title.isBlank()) text.trim().lines().drop(1).joinToString(" ") else text
        return body.replace(Regex("\\s+"), " ").trim().take(160)
    }

    fun toJson(): JSONObject = JSONObject(extra.toString()).put("id", id).put("title", title).put("text", text)
        .put("createdAt", createdAt).put("updatedAt", updatedAt)

    companion object {
        fun from(j: JSONObject) = Note(j.optString("id"), j.optString("title"), j.optString("text"),
            j.optLong("createdAt").takeIf { it > 0 } ?: j.optLong("updatedAt"), j.optLong("updatedAt"), j)
    }
}

class NoteStore(context: Context) : EntityStore(context, "note") {
    /** The most recently changed first. */
    fun list(): List<Note> = all().map(Note::from).filter { it.id.isNotBlank() }
    fun note(id: String): Note? = get(id)?.let(Note::from)?.takeIf { it.id.isNotBlank() }
    fun save(n: Note) = save(n.copy(updatedAt = System.currentTimeMillis()).toJson())
}

/**
 * An event of the calendar: start and end in milliseconds (local time), or a whole day. Kind "event".
 * [rrule] repeats it (iCalendar RRULE, start/end are those of the first occurrence); [readOnly] events come from an
 * external calendar ([source] "feed:<name>"). Fields this app does not know are kept in [extra] and written back.
 */
data class Event(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val start: Long = System.currentTimeMillis(),
    val end: Long = start + 3600_000L,
    val allDay: Boolean = false,
    val notes: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val location: String = "",
    val rrule: String = "",
    val source: String = "",
    val readOnly: Boolean = false,
    val extra: JSONObject = JSONObject(),
) {
    fun toJson(): JSONObject = JSONObject(extra.toString()).put("id", id).put("title", title).put("start", start).put("end", end)
        .put("allDay", allDay).put("notes", notes).put("createdAt", createdAt).put("updatedAt", updatedAt)
        .put("location", location).put("rrule", rrule).put("source", source).put("readOnly", readOnly)

    companion object {
        fun from(j: JSONObject) = Event(j.optString("id"), j.optString("title"), j.optLong("start"), j.optLong("end"),
            j.optBoolean("allDay"), j.optString("notes"), j.optLong("createdAt"), j.optLong("updatedAt"),
            j.optString("location"), j.optString("rrule"), j.optString("source"), j.optBoolean("readOnly"), j)
    }
}

/** One occurrence of an event, series already expanded by the harness (GET <harness>/calendar/occurrences). */
data class Occurrence(val eventId: String, val title: String, val start: Long, val end: Long, val allDay: Boolean,
                      val notes: String, val location: String, val readOnly: Boolean, val recurrent: Boolean) {
    companion object {
        private fun ms(iso: String) = java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli()

        fun from(j: JSONObject): Occurrence {
            val start = ms(j.optString("start"))
            val end = j.optString("end").takeIf { it.isNotBlank() && it != "null" }?.let(::ms) ?: start
            // Whole days end at the following midnight: keep the app's convention (last millisecond of the day).
            return Occurrence(j.optString("eventId"), j.optString("title"), start, if (j.optBoolean("allDay")) end - 1 else end,
                j.optBoolean("allDay"), j.optString("notes"), j.optString("location"), j.optBoolean("readOnly"), j.optBoolean("recurrent"))
        }

        fun of(e: Event) = Occurrence(e.id, e.title, e.start, e.end, e.allDay, e.notes, e.location, e.readOnly || e.source.isNotBlank(), e.rrule.isNotBlank())
    }
}

/** Occurrences between two days (YYYY-MM-DD, end excluded), from the harness. Blocking: call from Dispatchers.IO. */
object CalendarApi {
    /** From what is on the phone: the app's events, and in local mode the phone's calendars the person chose. */
    fun kept(c: Context, from: Long, to: Long): List<Occurrence> =
        (LocalCalendar.occurrences(EventStore(c).list(), from, to) + PhoneCalendar.occurrences(c, from, to)).sortedBy { it.start }

    fun occurrences(start: String, end: String): List<Occurrence> {
        if (Airanis.config.local) {                       // no harness: expanded on the phone
            val f = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            return kept(Airanis.context, f.parse(start)!!.time, f.parse(end)!!.time)
        }
        val r = Gateway.json(Gateway.request("${Airanis.config.harnessPath}/calendar/occurrences?start=$start&end=$end").get())
        val items = r.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).map { Occurrence.from(items.getJSONObject(it)) }
    }
}

class EventStore(context: Context) : EntityStore(context, "event") {
    fun list(): List<Event> = all().map(Event::from).filter { it.id.isNotBlank() }.sortedBy { it.start }
    fun save(e: Event) = save(e.copy(updatedAt = System.currentTimeMillis()).toJson())
}

/**
 * Entries of the drawer pinned under the message field of the home page (4 at most), kept in the store
 * (kind "preference", id "home_pins") so every phone of the account shows the same.
 */
class HomePins(context: Context) : EntityStore(context, "preference") {
    fun keys(): List<String> = get(ID)?.optJSONArray("pins")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()

    fun set(keys: List<String>) = save(JSONObject().put("id", ID).put("pins", JSONArray(keys.take(MAX))).put("updatedAt", System.currentTimeMillis()))

    companion object {
        const val MAX = 4
        private const val ID = "home_pins"
        /** Key of a menu entry: its action, and its target for generic actions (a mini-app, an address…). */
        fun key(e: Menus.Entry) = if (e.target.isBlank()) e.action else "${e.action}:${e.target}"
    }
}
