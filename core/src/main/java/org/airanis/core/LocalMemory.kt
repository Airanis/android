package org.airanis.core

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.math.ln

/**
 * The memories of an app without a server (local mode): the same operations as MemoryApi, kept in a database on the
 * phone. Searched by words (accents and case ignored, rare words weigh more, recent ones break ties): no embedding
 * model to download, and a few thousand memories are read in a few milliseconds.
 */
object LocalMemory {
    private class Db(c: Context) : SQLiteOpenHelper(c, "airanis_memory.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE items (id TEXT PRIMARY KEY, memory TEXT NOT NULL, text TEXT NOT NULL, kind TEXT NOT NULL,
                title TEXT NOT NULL DEFAULT '', grp TEXT NOT NULL DEFAULT '', conversation TEXT NOT NULL DEFAULT '',
                meta TEXT NOT NULL DEFAULT '{}', ts TEXT NOT NULL)""")
            db.execSQL("CREATE INDEX items_memory ON items(memory)")
        }
        override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {}
    }

    @Volatile private var db: Db? = null
    private fun db(): SQLiteDatabase = (db ?: synchronized(this) { db ?: Db(Airanis.context).also { db = it } }).writableDatabase

    private fun now(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())

    private fun read(where: String, args: Array<String>, limit: Int = 500): List<MemoryApi.Item> =
        db().query("items", arrayOf("id", "text", "kind", "ts", "title", "grp", "meta"), where, args, null, null, "ts DESC", limit.toString()).use { c ->
            buildList {
                while (c.moveToNext()) add(MemoryApi.Item(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4),
                    c.getString(5), runCatching { JSONObject(c.getString(6)).optString("project_title") }.getOrDefault("")))
            }
        }

    fun items(name: String, limit: Int = 500): List<MemoryApi.Item> = read("memory = ?", arrayOf(name), limit)

    fun count(name: String): Int = db().rawQuery("SELECT COUNT(*) FROM items WHERE memory = ?", arrayOf(name)).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    private val STOP = setOf(
        "les", "des", "une", "est", "que", "qui", "pour", "pas", "dans", "sur", "avec", "mon", "mes", "ton", "tes", "son", "ses",
        "nous", "vous", "ils", "elle", "elles", "mais", "ou", "donc", "car", "aux", "par", "plus", "tout", "cette", "ces", "ete",
        "the", "and", "for", "are", "was", "with", "that", "this", "you", "your", "have", "has", "not", "but", "what", "who")

    /** Words of [s] that count for a search: lower case, no accents, 3 letters or more, common words left out. */
    fun words(s: String): Set<String> = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").split(Regex("[^\\p{L}\\p{N}]+"))
        .filter { it.length >= 3 && it !in STOP }.map { if (it.length > 5) it.trimEnd('s') else it }.toSet()

    /** The [n] memories of [name] closest to [query] (none share a word with it: nothing). */
    fun search(name: String, query: String, n: Int = 8): List<MemoryApi.Item> = search(listOf(name), query, n).map { it.second }

    /** Across several memories: (memory, item), best first. */
    fun search(names: List<String>, query: String, n: Int = 8): List<Pair<String, MemoryApi.Item>> {
        val q = words(query)
        if (q.isEmpty() || names.isEmpty()) return emptyList()
        val all = names.distinct().flatMap { m -> items(m, 5000).map { m to it } }
        val docs = all.map { words(it.second.title + " " + it.second.text) }
        val df = q.associateWith { w -> docs.count { w in it }.coerceAtLeast(1) }
        val total = all.size.toDouble()
        return all.indices.mapNotNull { i ->
            val hit = q.filter { it in docs[i] }
            if (hit.isEmpty()) null else Triple(i, hit.sumOf { ln(1 + total / df.getValue(it)) } / (1 + ln(1.0 + docs[i].size) / 4), all[i])
        }.sortedWith(compareByDescending<Triple<Int, Double, Pair<String, MemoryApi.Item>>> { it.second }.thenByDescending { it.third.second.timestamp })
            .take(n).map { it.third }
    }

    /** Keeps [text] in [name], unless the same thing is already there. Returns its id. */
    fun remember(name: String, text: String, kind: String = "fact", conversation: String = ""): String {
        val clean = text.trim()
        val key = words(clean)
        items(name, 5000).firstOrNull { it.text.trim().equals(clean, true) || (key.size >= 3 && words(it.text) == key) }?.let { return it.id }
        val id = UUID.randomUUID().toString()
        db().insert("items", null, ContentValues().apply {
            put("id", id); put("memory", name); put("text", clean); put("kind", kind); put("conversation", conversation); put("ts", now())
        })
        return id
    }

    fun edit(name: String, id: String, text: String) {
        db().update("items", ContentValues().apply { put("text", text.trim()); put("ts", now()) }, "memory = ? AND id = ?", arrayOf(name, id))
    }

    fun delete(name: String, id: String) { db().delete("items", "memory = ? AND id = ?", arrayOf(name, id)) }

    fun forgetConversation(name: String, conversationId: String) {
        db().delete("items", "memory = ? AND conversation = ?", arrayOf(name, conversationId))
    }

    /** Replaces the passages of [group] (documents of the Library): an empty list deletes them. */
    fun index(name: String, group: String, passages: List<Pair<String, JSONObject>>) {
        val d = db()
        d.beginTransaction()
        try {
            d.delete("items", "memory = ? AND grp = ?", arrayOf(name, group))
            passages.forEachIndexed { i, (text, meta) ->
                d.insert("items", null, ContentValues().apply {
                    put("id", "$name:$group-$i"); put("memory", name); put("text", text); put("kind", "document"); put("grp", group)
                    put("title", meta.optString("title")); put("meta", meta.toString()); put("ts", now())
                })
            }
            d.setTransactionSuccessful()
        } finally { d.endTransaction() }
    }

    private val COLUMNS = listOf("id", "memory", "text", "kind", "title", "grp", "conversation", "meta", "ts")

    /** Every row, for a backup. */
    fun dump(): org.json.JSONArray = db().query("items", COLUMNS.toTypedArray(), null, null, null, null, "ts").use { c ->
        org.json.JSONArray().apply { while (c.moveToNext()) put(JSONObject().apply { COLUMNS.forEachIndexed { i, k -> put(k, c.getString(i)) } }) } }

    /** Puts the rows of a backup in place of all those kept; all or nothing. */
    fun load(rows: org.json.JSONArray) {
        val d = db()
        d.beginTransaction()
        try {
            d.delete("items", null, null)
            for (i in 0 until rows.length()) rows.getJSONObject(i).let { r ->
                d.insertOrThrow("items", null, ContentValues().apply { COLUMNS.forEach { k -> put(k, r.getString(k)) } }) }
            d.setTransactionSuccessful()
        } finally { d.endTransaction() }
    }

    /** Everything, in every memory (Settings › Local mode › Erase the memory). */
    fun clear() { db().delete("items", null, null) }
}
