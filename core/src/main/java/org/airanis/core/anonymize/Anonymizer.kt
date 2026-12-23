package org.airanis.core.anonymize

import android.content.Context
import org.json.JSONObject
import java.util.Locale
import java.util.regex.Pattern

/**
 * The phone's anonymizer: what leaves for a third-party model carries tokens (PERSON_1, EMAIL_2…), never the
 * person's data. Same behaviour as the harness's (airanis_harness/anonymize), from the same shared files: rules.json
 * and prompt.<lang>.txt in assets/anonymize, corpus.jsonl in the app's tests (tools/sync-anonymize.sh copies them).
 * Only the local model differs: the phone's own ([PhoneDetector]), smaller than the server's.
 *
 * Layers, strongest first: fixed rules, the names the person lists, the recognizer ([Ner], GLiNER: phone only, the
 * server's language model does without), then the local language model on the masked text.
 * The table (token ↔ original) stays on the phone, for one request. Fail closed: when the model cannot be asked or
 * answers nonsense, [Blocked] is thrown and nothing must be sent.
 */
class Blocked(message: String, cause: Throwable? = null) : Exception(message, cause)

/** The local model that finds what only context reveals: given the whole prompt, returns its raw answer. */
fun interface Detector {
    suspend fun ask(prompt: String): String
}

/** A recognizer of names, places, organizations… (GLiNER on the phone): (exact text, kind) for each one found. */
fun interface Ner {
    suspend fun find(text: String): List<Pair<String, String>>
}

private const val WORD = "[\\p{L}\\p{N}_]"
private fun fold(s: String) = s.lowercase(Locale.ROOT)
private fun bounded(s: String): String =
    (if (Regex(WORD).matches(s.take(1))) "(?<!$WORD)" else "") + Pattern.quote(s) +
        (if (Regex(WORD).matches(s.takeLast(1))) "(?!$WORD)" else "")

val MODEL_KINDS = mapOf("person" to "PERSON", "place" to "PLACE", "org" to "ORG", "address" to "ADDRESS",
    "date" to "DATE", "id" to "ID", "email" to "EMAIL", "phone" to "PHONE", "other" to "OTHER")

object Checks {
    fun luhn(digits: String): Boolean {
        var total = 0
        var alt = false
        for (ch in digits.reversed()) {
            var d = ch - '0'
            if (alt) d = if (d > 4) d * 2 - 9 else d * 2
            total += d; alt = !alt
        }
        return total % 10 == 0
    }

    fun iban(text: String): Boolean {
        val s = text.replace(" ", "")
        if (s.length < 15) return false
        val moved = s.substring(4) + s.substring(0, 4)
        val digits = StringBuilder()
        for (c in moved) {
            val d = Character.digit(c, 36)
            if (d < 0) return false
            digits.append(d)
        }
        return digits.toString().toBigInteger().mod(97.toBigInteger()).toInt() == 1
    }

    fun check(name: String, text: String): Boolean {
        val digits = text.filter { it in '0'..'9' }
        return when {
            name.isEmpty() -> true
            name == "luhn" -> digits.length >= 9 && luhn(digits)
            name == "iban" -> iban(text)
            name.startsWith("digits>=") -> digits.length >= name.substringAfter(">=").toInt()
            else -> throw IllegalArgumentException("unknown check $name")
        }
    }
}

class Rules(val kinds: List<String>, private val rules: List<Triple<String, Pattern, String>>) {
    /** (string, kind) for each match, longest first where they overlap. */
    fun find(text: String): List<Pair<String, String>> {
        data class Span(val start: Int, val end: Int, val order: Int, val kind: String)
        val spans = mutableListOf<Span>()
        rules.forEachIndexed { order, (kind, pattern, check) ->
            val m = pattern.matcher(text)
            while (m.find()) {
                if (m.group().isNotBlank() && Checks.check(check, m.group())) spans += Span(m.start(), m.end(), order, kind)
            }
        }
        spans.sortWith(compareBy<Span>({ it.start }, { -(it.end - it.start) }, { it.order }))
        val out = mutableListOf<Pair<String, String>>()
        var end = -1
        for (s in spans) if (s.start >= end) { out += text.substring(s.start, s.end).trim() to s.kind; end = s.end }
        return out
    }

    companion object {
        fun parse(json: String): Rules {
            val data = JSONObject(json)
            val kinds = data.getJSONArray("kinds").let { a -> (0 until a.length()).map { a.getString(it) } }
            val rules = data.getJSONArray("rules").let { a ->
                (0 until a.length()).map { a.getJSONObject(it) }.map { r ->
                    val flags = if ("i" in r.optString("flags")) Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE else 0
                    Triple(r.getString("kind"), Pattern.compile(r.getString("pattern"), flags), r.optString("check"))
                }
            }
            return Rules(kinds, rules)
        }
    }
}

/** The names file: "Hélène", "place: Saint-Malo", "org: École des Érables"; # comments. */
fun parseNames(text: String): List<Pair<String, String>> = text.lines().mapNotNull { raw ->
    val line = raw.substringBefore("#").trim()
    if (line.isEmpty()) return@mapNotNull null
    val kind = line.substringBefore(":", "").trim().lowercase(Locale.ROOT)
    val name = line.substringAfter(":", "").trim()
    if (kind in MODEL_KINDS && name.isNotEmpty()) name to MODEL_KINDS.getValue(kind) else line to "PERSON"
}

/** Token ↔ original for one request. The same string (any case) keeps its token. */
class Table(val kinds: List<String>) {
    private val byKey = LinkedHashMap<String, String>()
    val byToken = LinkedHashMap<String, String>()
    private val counts = LinkedHashMap<String, Int>()
    private var pattern: Pattern? = null
    private val restoreRe = Regex("\\[?\\b(" + kinds.joinToString("|") + ")_(\\d+)\\b\\]?")

    fun add(original: String, kind: String): String {
        val o = original.trim()
        byKey[fold(o)]?.let { return it }
        val n = (counts[kind] ?: 0) + 1
        counts[kind] = n
        val token = "${kind}_$n"
        byKey[fold(o)] = token; byToken[token] = o
        pattern = null
        return token
    }

    fun known(original: String) = fold(original.trim()) in byKey
    fun isToken(text: String) = restoreRe.matches(text.trim())

    fun mask(text: String): String {
        if (byKey.isEmpty() || text.isEmpty()) return text
        val p = pattern ?: Pattern.compile(byToken.values.sortedByDescending { it.length }.joinToString("|") { bounded(it) },
            Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE).also { pattern = it }
        val m = p.matcher(text)
        val sb = StringBuffer()
        while (m.find()) m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(byKey[fold(m.group())] ?: m.group()))
        m.appendTail(sb)
        return sb.toString()
    }

    fun restore(text: String): String =
        if (byToken.isEmpty() || text.isEmpty()) text
        else restoreRe.replace(text) { byToken["${it.groupValues[1]}_${it.groupValues[2]}"] ?: it.value }

    fun summary(): Map<String, Int> = counts.toMap()
}

/** Puts the originals back in a streamed answer; holds back a tail that may be the start of a token. */
class StreamRestorer(private val table: Table) {
    private var buf = ""
    private val tail = Regex("\\[?([A-Z]{1,8})(_\\d*)?$")

    fun feed(chunk: String): String {
        buf += chunk
        val m = tail.find(buf)
        val held = m != null && table.kinds.any { it.startsWith(m.groupValues[1]) } &&
            (m.groups[2] == null || m.groupValues[1] in table.kinds)
        val out: String
        if (held) { out = buf.substring(0, m!!.range.first); buf = buf.substring(m.range.first) } else { out = buf; buf = "" }
        return table.restore(out)
    }

    fun flush(): String = table.restore(buf).also { buf = "" }
}

/** The local model's JSON: {"items": [{"text", "kind"}]}. Throws when it is not that. */
fun parseItems(answer: String): List<Pair<String, String>> {
    val start = answer.indexOf('{')
    val end = answer.lastIndexOf('}')
    if (start < 0 || end < start) {
        if (Regex("\\[\\s*]").containsMatchIn(answer)) return emptyList()
        throw IllegalArgumentException("no JSON object")
    }
    val items = JSONObject(answer.substring(start, end + 1)).optJSONArray("items") ?: throw IllegalArgumentException("no items list")
    return (0 until items.length()).mapNotNull { i ->
        when (val item = items.get(i)) {
            is JSONObject -> item.optString("text").trim().takeIf { item.has("text") }
                ?.let { it to (MODEL_KINDS[item.optString("kind").lowercase(Locale.ROOT)] ?: "OTHER") }
            is String -> item.trim() to "OTHER"
            else -> null
        }
    }
}

/** Pieces the local model reads at once, cut between paragraphs, else at a space (no name cut in two). */
fun chunks(text: String, size: Int = 3000): List<String> {
    if (text.length <= size) return listOf(text)
    val pieces = mutableListOf<String>()
    for (raw in text.split(Regex("(?<=\\n\\s{0,20}\\n)"))) {
        var part = raw
        while (part.length > size) {
            val cut = part.lastIndexOf(' ', size - 1).takeIf { it >= size / 2 } ?: size
            pieces += part.substring(0, cut); part = part.substring(cut)
        }
        pieces += part
    }
    val out = mutableListOf<String>()
    var cur = StringBuilder()
    for (p in pieces) {
        if (cur.isNotEmpty() && cur.length + p.length > size) { out += cur.toString(); cur = StringBuilder() }
        cur.append(p)
    }
    if (cur.isNotEmpty()) out += cur.toString()
    return out.filter { it.isNotBlank() }
}

class Anonymizer(
    private val detector: Detector?,
    private val prompt: String,               // prompt.<lang>.txt, with $text
    private val names: List<Pair<String, String>> = emptyList(),
    private val rules: Rules,
    passes: Int = 2,
    private val failClosed: Boolean = true,
    private val cacheSize: Int = 500,
    private val ner: Ner? = null,              // between the names and the language model ([GlinerNer])
) {
    private val passes = passes.coerceAtLeast(1)
    private val cache = object : LinkedHashMap<String, List<Pair<String, String>>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Pair<String, String>>>?) = size > cacheSize
    }

    fun table() = Table(rules.kinds)

    private suspend fun modelFinds(masked: String, table: Table): List<Pair<String, String>> {
        val found = mutableListOf<Pair<String, String>>()
        for (chunk in chunks(masked)) {
            val items = try {
                parseItems(detector!!.ask(prompt.replace("\$text", chunk)))
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (failClosed) throw Blocked("local model: ${e.javaClass.simpleName}: ${e.message}", e)
                return found
            }
            for ((text, kind) in items) {
                if (text.length < 2 || table.isToken(text) || fold(text) !in fold(chunk)) continue
                if (Regex("[\\W\\d_]*").matches(text) && kind !in setOf("ID", "PHONE", "DATE")) continue
                found += text to kind
            }
        }
        return found
    }

    private fun namesIn(text: String): List<Pair<String, String>> = names.filter { (name, _) ->
        fold(name) in fold(text) && Pattern.compile(bounded(name), Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE).matcher(text).find()
    }

    /** Registers in [table] everything to hide in [text] (cached by text). */
    suspend fun detect(text: String, table: Table) {
        if (text.isBlank()) return
        val hit = synchronized(cache) { cache[text] } ?: run {
            val local = Table(rules.kinds)
            val hit = mutableListOf<Pair<String, String>>()
            for ((o, k) in rules.find(text) + namesIn(text)) { local.add(o, k); hit += o to k }
            if (ner != null) {
                val masked = local.mask(text)
                val found = try {
                    chunks(masked, 1500).flatMap { ner.find(it) }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    if (failClosed) throw Blocked("recognizer: ${e.javaClass.simpleName}: ${e.message}", e)
                    emptyList()
                }
                val tokens = Regex("\\b(" + rules.kinds.joinToString("|") + ")_\\d+\\b")
                for ((o, k) in found) {
                    // Tokens already there are not names ("PERSON_1 Dupont": only "Dupont" is new).
                    for (part in o.split(tokens).map { it.trim(' ', ',', '.', '\'', '-') }) {
                        if (part.length < 2 || local.known(part) || !Regex("[\\p{L}\\p{N}]").containsMatchIn(part)) continue
                        local.add(part, k); hit += part to k
                    }
                }
            }
            if (detector != null) {
                repeat(passes) {
                    val new = modelFinds(local.mask(text), local).filter { !local.known(it.first) }
                    if (new.isEmpty()) return@run hit.also { h -> synchronized(cache) { cache[text] = h } }
                    for ((o, k) in new) { local.add(o, k); hit += o to k }
                }
            }
            hit.also { h -> synchronized(cache) { cache[text] = h } }
        }
        for ((o, k) in hit) table.add(o, k)
    }

    suspend fun text(text: String, table: Table = table()): Pair<String, Table> {
        detect(text, table)
        return table.mask(text) to table
    }

    /** Several texts of one request (a conversation): all detected first, so a name found late is masked everywhere. */
    suspend fun texts(texts: List<String>, table: Table = table()): List<String> {
        for (t in texts) detect(t, table)
        return texts.map { table.mask(it) }
    }

    companion object {
        /** The shared rules and prompt from assets/anonymize; [detector] null = rules and names only. */
        fun fromAssets(c: Context, detector: Detector?, names: List<Pair<String, String>> = emptyList(),
                       lang: String = Locale.getDefault().language, passes: Int = 2, failClosed: Boolean = true,
                       ner: Ner? = null): Anonymizer {
            fun read(name: String) = c.assets.open("anonymize/$name").use { it.readBytes().toString(Charsets.UTF_8) }
            val prompt = runCatching { read("prompt.$lang.txt") }.getOrElse { read("prompt.en.txt") }
            return Anonymizer(detector, prompt, names, Rules.parse(read("rules.json")), passes, failClosed, ner = ner)
        }
    }
}
