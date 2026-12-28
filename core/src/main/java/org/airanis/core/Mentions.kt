package org.airanis.core

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** "#word:" and the first letters: the things of a server that a message may name (harness mentions.py; an older one: collections.py,
 *  collections_mention). The server gives the words, the lists, a thumbnail for each, a line of help, and the text written for the one chosen. */
object Mentions {
    /** [more]: written instead of [text] when the message names one already. [first]: before the others (a favourite). [image]: a path of the gateway. */
    data class Thing(val text: String, val more: String, val title: String, val detail: String, val words: String, val first: Boolean = false, val image: String = "")
    data class Typed(val at: Int, val word: String, val letters: String)
    data class Found(val items: List<Thing>, val help: String = "")

    const val LETTERS = 2
    private const val SHORT = 30                        // a list this short shows whole, before any letter
    private const val KEEP_MS = 5 * 60_000L
    private const val AGAIN_MS = 30_000L
    private class Words(val account: String, val at: Long, val paths: Map<String, String>)      // word -> where its things are
    private val none = Found(emptyList())
    @Volatile private var words: Words? = null
    private val things = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Found>>()    // account and word -> until when, what

    private fun account() = Airanis.config.gatewayUrl + " " + Auth(Airanis.context).profile?.name.orEmpty()
    private fun wordsKept() = words?.takeIf { it.account == account() && System.currentTimeMillis() - it.at < KEEP_MS }

    /** What [word] may name if it is known already; null: [load] it. */
    fun of(word: String): Found? {
        if (Airanis.config.local || wordsKept()?.let { word !in it.paths } == true) return none
        return things["${account()} $word"]?.takeIf { System.currentTimeMillis() < it.first }?.second
    }

    private fun wordsNow(): Map<String, String> {
        wordsKept()?.let { return it.paths }
        val base = "${Airanis.config.harnessPath}/mentions"; val old = "${Airanis.config.harnessPath}/collections"
        val paths = try {
            objects(Gateway.json(Gateway.request(base)).optJSONArray("items")).associate { Sharing.fold(it.optString("word")) to "$base/${Uri.encode(it.optString("word"))}" }
        } catch (e: ApiError) {
            if (e.status != 404) return emptyMap()                                              // down: asked again later
            runCatching { objects(Gateway.json(Gateway.request(old)).optJSONArray("items")) }.getOrDefault(emptyList())
                .associate { Sharing.fold(it.optString("mention")) to "$old/${Uri.encode(it.optString("group"))}/mentions" }
        } catch (e: Exception) { return emptyMap() }
        return paths.filterKeys { it.isNotBlank() }.also { words = Words(account(), System.currentTimeMillis(), it) }
    }

    /** Blocking. An older server, or a profile without any: nothing. */
    fun load(word: String) {
        val key = "${account()} $word"
        val got = wordsNow()[word]?.let { path -> runCatching { Gateway.json(Gateway.request(path)).let { Found(parse(it), it.optString("help")) } }.getOrNull() }
        things[key] = System.currentTimeMillis() + (if (got == null) AGAIN_MS else KEEP_MS) to (got ?: none)
    }

    private fun objects(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

    fun parse(j: JSONObject): List<Thing> = objects(j.optJSONArray("items")).map {
        Thing(it.optString("text"), it.optString("text_more"), it.optString("title"), it.optString("detail"), it.optString("words"), it.optBoolean("first"),
            it.optString("image").takeIf { p -> p.startsWith("/") }.orEmpty())
    }.filter { it.text.isNotBlank() && it.text.none(Char::isWhitespace) }

    private val TYPED = Regex("(?:^|[\\s\\[(,;+])#([\\p{L}\\d_-]+):([^\\s:]*)$")

    /** What is being typed before the cursor, or null. */
    fun typed(before: String): Typed? = TYPED.find(before)?.destructured?.let { (word, letters) ->
        Typed(before.length - word.length - letters.length - 2, Sharing.fold(word), letters)
    }

    /** What to offer for [letters]: a long list waits for two of them. */
    fun offered(letters: String, found: Found) = if (letters.length < LETTERS && found.items.size > SHORT) emptyList() else matching(letters, found.items)

    /** What the server gives may have changed: asked again at the next letters. */
    fun forget() { words = null; things.clear() }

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
