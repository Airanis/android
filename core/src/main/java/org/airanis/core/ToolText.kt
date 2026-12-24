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

    /** Reads an answer as it comes: [feed] gives what may be shown (never a call), [finish] the rest and the calls. */
    class Reader(private val names: Set<String>) {
        private val all = StringBuilder()
        private var shown = 0
        private var opened = -1
        /** The call is whole: what the model would add after it is not wanted. */
        val complete: Boolean get() = opened >= 0 && all.indexOf(CLOSE, opened) >= 0

        fun feed(piece: String): String {
            all.append(piece)
            if (opened >= 0) return ""
            val at = all.indexOf(OPEN)
            if (at >= 0) { opened = at; return show(at) }
            // Perhaps a call without its tags: kept until the end, which tells.
            val start = all.trimStart()
            if (start.isEmpty() || start.startsWith("{") || start.startsWith("```") || "```".startsWith(start)) return ""
            val held = (OPEN.length - 1 downTo 1).firstOrNull { all.endsWith(OPEN.take(it)) } ?: 0
            return show(all.length - held)
        }

        private fun show(to: Int): String = if (to <= shown) "" else all.substring(shown, to).also { shown = to }

        fun finish(): Pair<String, LocalLlm.ToolUse?> {
            if (opened >= 0) {
                val body = all.substring(opened + OPEN.length).substringBefore(CLOSE)
                // Unreadable: a call all the same, so that the model is told and tries again.
                return "" to (parse(body) ?: LocalLlm.ToolUse("text", "unreadable", JSONObject()))
            }
            val bare = parse(all.toString())?.takeIf { shown == 0 && it.name in names }
            return if (bare != null) "" to bare else show(all.length) to null
        }
    }

    /** The first JSON object of [s] as a call; its missing last braces are added. */
    fun parse(s: String): LocalLlm.ToolUse? {
        val from = s.indexOf('{').takeIf { it >= 0 } ?: return null
        val text = s.substring(from).trim().removeSuffix("```").trim()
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
