package org.airanis.core

import org.json.JSONObject
import org.json.JSONTokener

/**
 * Tools for a model that has no way of its own to call them (the phone's: MediaPipe gives and takes text only). They
 * are listed in the instructions, the model writes one line, <tool>{"name": …, "arguments": {…}}</tool>, and reads the
 * result in the next turn. Small models are clumsy: a call without its tags (JSON alone, or in a fenced block), without
 * its last braces, or followed by an invented result is understood all the same.
 */
object ToolText {
    const val OPEN = "<tool>"
    const val CLOSE = "</tool>"

    /** The instructions: how to call, then one short line for each tool. */
    fun instructions(tools: List<LocalLlm.ToolSpec>): String = buildString {
        append("To use a tool, answer with this line only, then stop:\n")
        append("$OPEN{\"name\": \"tool_name\", \"arguments\": {\"argument\": \"value\"}}$CLOSE\n")
        append("You then read its result and answer the person. One tool at a time. Never invent a result, never say something is done ")
        append("without the tool. No tool needed: just answer. \"?\" marks an optional argument. Tools:\n")
        tools.forEach { append(line(it)).append('\n') }
        append(PhoneTools.examples(tools))
    }.trimEnd()

    private fun line(t: LocalLlm.ToolSpec): String {
        val props = t.parameters.optJSONObject("properties") ?: JSONObject()
        val required = t.parameters.optJSONArray("required")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        val args = props.keys().asSequence().joinToString(", ") { k ->
            val choices = props.optJSONObject(k)?.optJSONArray("enum")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }.orEmpty()
            k + (if (k in required) "" else "?") + (if (choices.isEmpty()) "" else "=" + choices.joinToString("|"))
        }
        return "- ${t.name}($args): ${t.description.substringBefore(". ").take(150).trimEnd('.')}"
    }

    fun call(u: LocalLlm.ToolUse) = OPEN + JSONObject().put("name", u.name).put("arguments", u.arguments) + CLOSE

    fun result(r: LocalLlm.Turn.Result, max: Int) = "Result of ${r.name}:\n" +
        (if (r.content.length > max) r.content.take(max) + "\n[cut]" else r.content) + "\n\nAnswer the person, or use another tool."

    // The tag as small models write it: <tool>{, <tool_call>{, tool{, <tool {…
    private val START = Regex("""<?/?\s*(?<![\p{L}\d_])tool(?:_call)?\s*>?\s*(?:```(?:json)?\s*)?(?=\{)|<tool(?:_call)?>""")
    private val PERHAPS = Regex("""(?:<\s*/?\s*(?:t(?:o(?:o(?:l[\w]*)?)?)?)?|(?<![\p{L}\d_])t(?:o(?:o(?:l(?:_\w*)?)?)?)?)\s*>?\s*(?:`{1,3}(?:j|js|jso|json)?\s*)?$""")

    /** Reads an answer as it comes: [feed] gives what may be shown (never a call), [finish] the rest and the calls. */
    class Reader(private val names: Set<String>) {
        private val all = StringBuilder()
        private var shown = 0
        private var sure = false          // a real tag, not the bare word "tool"
        private var opened = -1           // where the call's text starts, after its tag
        /** The call is whole: what the model would add after it is not wanted. */
        val complete: Boolean get() = opened >= 0 && objectEnd(all, opened) >= 0

        fun feed(piece: String): String {
            all.append(piece)
            if (opened >= 0) return ""
            START.find(all, shown)?.let { opened = it.range.last + 1; sure = it.value.startsWith("<"); return show(it.range.first) }
            // Perhaps a call without its tag: kept until the end, which tells.
            val start = all.trimStart()
            if (start.isEmpty() || start.startsWith("{") || start.startsWith("```") || "```".startsWith(start)) return ""
            return show(PERHAPS.find(all, shown)?.range?.first ?: all.length)
        }

        private fun show(to: Int): String = if (to <= shown) "" else all.substring(shown, to).also { shown = to }

        fun finish(): Pair<String, LocalLlm.ToolUse?> {
            // Unreadable: a call all the same, so that the model is told and tries again.
            if (opened >= 0) {
                val use = parse(all.substring(opened))
                if (sure || use?.name in names) return "" to (use ?: LocalLlm.ToolUse("text", "unreadable", JSONObject()))
                return show(all.length) to null
            }
            val bare = parse(all.toString())?.takeIf { shown == 0 && it.name in names }
            return if (bare != null) "" to bare else show(all.length) to null
        }
    }

    /**
     * A small model goes round in circles: the same sentence again and again (MediaPipe has no penalty for it). A
     * sentence already said is not shown again: it is held while it reads like an earlier one, and dropped if it is
     * the same to the end. [stuck]: nothing new comes any more. Code is left alone, short lines too.
     */
    class Repeats {
        private val said = mutableSetOf<String>()
        private val now = StringBuilder()          // the sentence being written
        private var shown = 0                       // how much of it is on the screen
        private var code = false
        private var dropped = 0
        val stuck: Boolean get() = dropped >= 3

        fun feed(piece: String): String {
            val out = StringBuilder()
            for (ch in piece) {
                // "." ends a sentence once a space follows it: not 3.5, nor the "2." of a list.
                if (ch.isWhitespace() && ch != '\n' && now.isNotEmpty() && now.last() in ".!?…" && key(now).isNotEmpty()) end(out)
                now.append(ch)
                if (ch == '\n') end(out)
            }
            if (!perhapsAgain()) show(out)
            return out.toString()
        }
        fun finish(): String = StringBuilder().also { end(it) }.toString()

        private fun show(out: StringBuilder) { out.append(now, shown, now.length); shown = now.length }
        private fun perhapsAgain(): Boolean {
            if (shown > 0 || code) return false
            val k = key(now)
            return k.isEmpty() || said.any { it.length >= MIN && it.startsWith(k) }
        }
        private fun end(out: StringBuilder) {
            val k = key(now)
            if (now.trimStart().startsWith("```")) code = !code
            if (!code && shown == 0 && k.length >= MIN && k in said) dropped++
            else { show(out); if (!code && k.length >= MIN) { said += k; dropped = 0 } }
            now.clear(); shown = 0
        }
        /** Its letters and figures, without the number or the dash of a list. */
        private fun key(s: CharSequence) = s.toString().trim().replace(LIST, "").lowercase().filter { it.isLetterOrDigit() || it == ' ' }.trim()
        private companion object { const val MIN = 20; val LIST = Regex("^(?:[-*•]|\\d+[.)])(?:\\s+|$)") }
    }

    /** Where the first JSON object from [from] ends (its last brace), or -1 while it is not whole. */
    private fun objectEnd(s: CharSequence, from: Int): Int {
        var depth = 0; var quoted = false; var i = from
        while (i < s.length) {
            val c = s[i]
            if (quoted) { if (c == '\\') i++ else if (c == '"') quoted = false }
            else when (c) { '"' -> quoted = true; '{' -> depth++; '}' -> if (--depth <= 0) return i }
            i++
        }
        return -1
    }

    /**
     * Accents that come out as their UTF-8 bytes, a letter each ("tÃ¢ches"): MediaPipe does it with the words' pieces of
     * models of the GPT-2 kind (Qwen). [feed] gives them mended, holding back what may be the start of one.
     */
    class Mender {
        private var held = ""
        fun feed(piece: String): String {
            val s = held + piece
            // A lead byte and what follows it, at the end: perhaps cut.
            val at = Regex("[\u00C2-\u00F4][\u0080-\u00BF\u0100-\u0143]{0,2}$").find(s)?.range?.first?.takeIf { s.length - it < length(s[it]) } ?: s.length
            held = s.substring(at)
            return mend(s.substring(0, at))
        }
        fun finish(): String = held.also { held = "" }

        private fun length(lead: Char) = when { lead < '\u00E0' -> 2; lead < '\u00F0' -> 3; else -> 4 }
        private fun mend(s: String) = Regex("[\u00C2-\u00F4][\u0080-\u00BF\u0100-\u0143]{1,3}").replace(s) { m ->
            val n = length(m.value[0])
            if (m.value.length < n) return@replace m.value
            val bytes = ByteArray(n) { byte(m.value[it]).toByte() }
            runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrNull()?.let { it + m.value.drop(n) } ?: m.value
        }
        /** GPT-2 writes the bytes that show nothing as letters of their own, from U+0100: 0-32, 127-160, then 173. */
        private fun byte(c: Char): Int = c.code.let { k -> when { k < 0x100 -> k; k < 0x121 -> k - 0x100; k < 0x143 -> k - 0x121 + 0x7F; else -> 0xAD } }
    }

    /** The first JSON object of [s] as a call; its missing last braces are added. */
    fun parse(s: String): LocalLlm.ToolUse? {
        val from = s.indexOf('{').takeIf { it >= 0 } ?: return null
        val end = objectEnd(s, from)
        val text = if (end >= 0) s.substring(from, end + 1) else s.substring(from).substringBefore("</tool").trim().removeSuffix("```").trim()
        val j = (0..3).firstNotNullOfOrNull { n -> runCatching { JSONTokener(text + "}".repeat(n)).nextValue() as? JSONObject }.getOrNull() } ?: return null
        val name = listOf("name", "tool", "function").firstNotNullOfOrNull { k -> j.optString(k).takeIf { it.isNotBlank() } } ?: return null
        val args = listOf("arguments", "parameters", "args").firstNotNullOfOrNull { j.optJSONObject(it) }
            ?: JSONObject().apply { j.keys().forEach { k -> if (k !in setOf("name", "tool", "function", "arguments", "parameters", "args")) put(k, j.get(k)) } }
        return LocalLlm.ToolUse("text", name.trim(), args)
    }
}

/** Arithmetic for the assistant: models, small ones above all, are wrong too often. + - * / % ^, brackets, functions. */
object Calculator {
    fun eval(expression: String): Double {
        require(expression.length <= 500) { "too long" }
        val s = expression.replace("×", "*").replace("÷", "/").replace("−", "-").replace("**", "^").replace("√", "sqrt").replace(Regex("\\s+"), "")
        val r = Parser(s).all()
        require(r.isFinite()) { "no finite result" }
        return r
    }

    fun text(v: Double): String = java.math.BigDecimal(v).round(java.math.MathContext(12)).stripTrailingZeros().toPlainString()

    private class Parser(private val s: String) {
        private var i = 0
        private var depth = 0
        fun all(): Double = sum().also { require(i == s.length) { "unexpected \"${s.substring(i).take(10)}\"" } }

        private fun eat(c: Char) = (i < s.length && s[i] == c).also { if (it) i++ }

        private fun sum(): Double {
            var v = product()
            while (true) v = if (eat('+')) v + product() else if (eat('-')) v - product() else return v
        }
        private fun product(): Double {
            var v = signed()
            while (true) v = if (eat('*')) v * signed() else if (eat('/')) v / signed()
                // "20%" is 0.20; "7%3" the remainder.
                else if (i < s.length && s[i] == '%' && i + 1 < s.length && (s[i + 1].isLetterOrDigit() || s[i + 1] == '(')) { i++; v % signed() } else return v
        }
        private fun signed(): Double {
            require(++depth < 200) { "too deep" }
            return (if (eat('-')) -signed() else if (eat('+')) signed() else power()).also { depth-- }
        }
        private fun power(): Double { val v = percent(); return if (eat('^')) Math.pow(v, signed()) else v }
        private fun percent(): Double {
            var v = atom()
            while (i < s.length && s[i] == '%' && (i + 1 == s.length || !(s[i + 1].isLetterOrDigit() || s[i + 1] == '('))) { i++; v /= 100 }
            return v
        }
        private fun atom(): Double {
            if (eat('(')) return sum().also { require(eat(')')) { "missing )" } }
            val from = i
            if (i < s.length && s[i].isLetter()) {
                while (i < s.length && s[i].isLetterOrDigit()) i++
                val name = s.substring(from, i).lowercase()
                if (name == "pi") return Math.PI
                if (name == "e") return Math.E
                require(eat('(')) { "unknown \"$name\"" }
                val v = sum().also { require(eat(')')) { "missing )" } }
                return when (name) {
                    "sqrt" -> Math.sqrt(v); "abs" -> Math.abs(v); "round" -> Math.rint(v); "floor" -> Math.floor(v); "ceil" -> Math.ceil(v)
                    "sin" -> Math.sin(v); "cos" -> Math.cos(v); "tan" -> Math.tan(v); "ln" -> Math.log(v); "log" -> Math.log10(v); "exp" -> Math.exp(v)
                    else -> error("unknown \"$name\"")
                }
            }
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            return s.substring(from, i).toDoubleOrNull() ?: error(if (from < s.length) "unexpected \"${s.substring(from).take(10)}\"" else "incomplete")
        }
    }
}
