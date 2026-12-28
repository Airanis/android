package org.airanis.core

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** "#word:" and two letters: the things of a tool server that a message may name (harness collections.py, collections_mention).
 *  The server gives the word, the list, and the text written for the one chosen. */
object Mentions {
    /** [more]: written instead of [text] when the message names one already. [first]: before the others (a favourite). */
    data class Thing(val text: String, val more: String, val title: String, val detail: String, val words: String, val first: Boolean = false)
    data class Typed(val at: Int, val word: String, val letters: String)

    const val LETTERS = 2
    private const val KEEP_MS = 5 * 60_000L
    @Volatile private var known: Triple<String, Long, Map<String, List<Thing>>>? = null      // account, when, things by word

    private fun account() = Airanis.config.gatewayUrl + " " + Auth(Airanis.context).profile?.name.orEmpty()

    /** The things by word if they are known already; null: [load] them. */
    fun list(): Map<String, List<Thing>>? = if (Airanis.config.local) emptyMap()
        else known?.takeIf { it.first == account() && System.currentTimeMillis() - it.second < KEEP_MS }?.third

    /** Blocking. An older server, or a profile without any: none. */
    fun load(): Map<String, List<Thing>> {
        val base = "${Airanis.config.harnessPath}/collections"
        val got = mutableMapOf<String, List<Thing>>()
        for (g in runCatching { objects(Gateway.json(Gateway.request(base)).optJSONArray("items")) }.getOrDefault(emptyList())) {
            val word = Sharing.fold(g.optString("mention"))
            if (word.isNotBlank()) runCatching { got[word] = parse(Gateway.json(Gateway.request("$base/${Uri.encode(g.optString("group"))}/mentions"))) }
        }
        known = Triple(account(), System.currentTimeMillis(), got)
        return got
    }

    private fun objects(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

    fun parse(j: JSONObject): List<Thing> = objects(j.optJSONArray("items")).map {
        Thing(it.optString("text"), it.optString("text_more"), it.optString("title"), it.optString("detail"), it.optString("words"), it.optBoolean("first"))
    }.filter { it.text.isNotBlank() && it.text.none(Char::isWhitespace) }

    private val TYPED = Regex("(?:^|[\\s\\[(,;+])#([\\p{L}\\d_-]+):([^\\s:]*)$")

    /** What is being typed before the cursor, or null. */
    fun typed(before: String): Typed? = TYPED.find(before)?.destructured?.let { (word, letters) ->
        if (letters.length < LETTERS) null else Typed(before.length - word.length - letters.length - 2, Sharing.fold(word), letters)
    }

    /** What the server gives may have changed: asked again at the next letters. */
    fun forget() { known = null }

    /** Those [letters] may mean: the favourites, then the others; in each, the names that begin with them, then a word of the name or title, then anywhere. */
    fun matching(letters: String, all: List<Thing>): List<Thing> {
        val q = Sharing.fold(letters)
        fun rank(x: Thing): Int {
            val name = Sharing.fold(x.text); val title = Sharing.fold(x.title)
            return when {
                name.startsWith(q) -> 0
                "$name $title".split(Regex("[\\s_.-]+")).any { it.startsWith(q) } -> 1
                q in name || q in title || q in Sharing.fold(x.words) -> 2
                else -> 3
            }
        }
        return all.map { rank(it) to it }.filter { it.first < 3 }.sortedWith(compareBy({ !it.second.first }, { it.first })).map { it.second }
    }

    /** The text of the one chosen, for a message that already is [text]; [before]: its part before the cursor. In a set,
     *  « [#word:a, #word:b] », each stands alone. */
    fun written(word: String, x: Thing, text: String, before: String = ""): String {
        val near = if (before.lastIndexOf('[') > before.lastIndexOf(']')) before.substring(before.indexOfLast { it in "[,;" } + 1) else text
        return "#$word:" + (if (x.more.isNotBlank() && Regex("(?:^|[\\s\\[(,;+])#${Regex.escape(word)}:\\S", RegexOption.IGNORE_CASE).containsMatchIn(near)) x.more else x.text) + " "
    }
}
