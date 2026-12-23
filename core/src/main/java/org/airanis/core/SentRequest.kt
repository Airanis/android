package org.airanis.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * What left the phone for one answer (local mode, a third-party API), in its parts, so that a screen can show the
 * message first and the rest on demand (ui/SentSheet). Kept with the answer as JSON (Message.sent).
 * [turns], [instructions] and [tools] are as the API read them; [originals] (token → what it stands for) never left:
 * it is there to show the person what was hidden, and [asText] leaves it out.
 */
class SentRequest(
    val to: String,
    val anonymized: Boolean?,                        // null: not known (an answer of an earlier version)
    val hidden: Int,
    val turns: List<Turn>,
    val instructions: String = "",
    val tools: List<Pair<String, String>> = emptyList(),   // name, description
    val originals: Map<String, String> = emptyMap(),
    val header: String = "",                         // the sentence an earlier version kept instead of the fields
) {
    /** [kind]: "user", "assistant", "call" (a tool asked by the model), "result" (what it gave back) or "text". */
    class Turn(val kind: String, val text: String, val images: Int = 0)

    private val last = turns.indexOfLast { it.kind == "user" }.let { if (it < 0) turns.indexOfLast { t -> t.kind == "text" } else it }
    /** The person's message, without the documents attached to it. */
    val message: String get() = turns.getOrNull(last)?.text.orEmpty().substringBefore(DOCUMENTS)
    val documents: String get() = turns.getOrNull(last)?.text.orEmpty().substringAfter(DOCUMENTS, "").let { if (it.isEmpty()) "" else "<document $it" }
    val images: Int get() = turns.getOrNull(last)?.images ?: 0
    val earlier: List<Turn> get() = turns.take(maxOf(last, 0))
    /** The tools used for this answer: what the model asked, what went back to it. */
    val toolTurns: List<Turn> get() = turns.drop(last + 1)

    /** Where the tokens are in [text]. */
    fun tokens(text: String): List<MatchResult> = if (anonymized == false) emptyList()
        else TOKEN.findAll(text).filter { originals.isEmpty() || it.value in originals }.toList()

    /** All of it as it left, to copy. */
    fun asText(): String = listOf(header.ifBlank { to }, instructions, tools.joinToString("\n") { "${it.first}: ${it.second}" },
        turns.joinToString("\n\n") { t -> mark(t.kind) + t.text + if (t.images > 0) " [+${t.images} image(s)]" else "" })
        .filter { it.isNotBlank() }.joinToString("\n\n")

    fun toJson(): JSONObject = JSONObject().put("to", to).put("anonymized", anonymized == true).put("hidden", hidden)
        .put("instructions", instructions)
        .put("tools", JSONArray(tools.map { JSONObject().put("name", it.first).put("description", it.second) }))
        .put("turns", JSONArray(turns.map { JSONObject().put("kind", it.kind).put("text", it.text).put("images", it.images) }))
        .put("originals", JSONObject(originals))

    companion object {
        /** A token of the anonymizer (PERSON_1, EMAIL_2…): personal data hidden from the API. */
        val TOKEN = Regex("\\b(PERSON|PLACE|ORG|ADDRESS|EMAIL|PHONE|IBAN|CARD|ID|URL|IP|COORDS|DATE|OTHER)_\\d+\\b")
        private const val DOCUMENTS = "\n\n<document "
        private val BLOCK = Regex("\\n\\n(?=[›‹=] )")
        private val HEADING = Regex("(?m)^— .* —$")

        private fun mark(kind: String) = when (kind) { "user" -> "› "; "assistant" -> "‹ "; "result" -> "= "; else -> "" }

        fun turnsOf(turns: List<LocalLlm.Turn>): List<Turn> = turns.flatMap { t -> when (t) {
            is LocalLlm.Turn.User -> listOf(Turn("user", t.text, t.images.size))
            is LocalLlm.Turn.Assistant -> (if (t.text.isBlank()) emptyList() else listOf(Turn("assistant", t.text))) +
                t.calls.map { Turn("call", "${it.name} ${it.arguments}") }
            is LocalLlm.Turn.Result -> listOf(Turn("result", t.content))
        } }

        /** Message.sent: JSON, or the plain text earlier versions kept (a sentence, the instructions, the conversation). */
        fun parse(sent: String): SentRequest {
            runCatching { JSONObject(sent) }.getOrNull()?.takeIf { it.has("turns") }?.let { j ->
                fun list(key: String) = j.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
                val originals = j.optJSONObject("originals") ?: JSONObject()
                return SentRequest(j.optString("to"), j.optBoolean("anonymized"), j.optInt("hidden"),
                    list("turns").map { Turn(it.optString("kind"), it.optString("text"), it.optInt("images")) }, j.optString("instructions"),
                    list("tools").map { it.optString("name") to it.optString("description") },
                    originals.keys().asSequence().associateWith { originals.optString(it) })
            }
            val heads = HEADING.findAll(sent).toList()
            if (heads.size < 2) return SentRequest("", null, 0, blocks(sent))
            // The conversation comes last; a line of the instructions may look like a heading, not the first one.
            val conversation = heads.last { h -> sent.substring(h.range.last + 1).trimStart().firstOrNull() in setOf('›', '‹', '=') || h == heads[1] }
            return SentRequest("", null, 0, blocks(sent.substring(conversation.range.last + 1).trim()),
                sent.substring(heads[0].range.last + 1, conversation.range.first).trim(), header = sent.substring(0, heads[0].range.first).trim())
        }

        /** An entry of the list of what was sent (Outgoing). */
        fun of(entry: JSONObject) = SentRequest(entry.optString("to"), entry.optBoolean("anonymized"), entry.optInt("hidden"), blocks(entry.optString("text")))

        /** "› question", "‹ answer", "= result" separated by empty lines; anything else is one text. */
        private fun blocks(text: String): List<Turn> = text.split(BLOCK).filter { it.isNotBlank() }.map { b -> when (b.take(2)) {
            "› " -> Turn("user", b.drop(2)); "‹ " -> Turn("assistant", b.drop(2)); "= " -> Turn("result", b.drop(2))
            else -> Turn("text", b)
        } }
    }
}
