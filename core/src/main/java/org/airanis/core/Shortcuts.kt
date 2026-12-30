package org.airanis.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Shortcuts: a "/" of the person's own, a name and the text it stands for: "/mini the news" is sent as "Summarize in
 * three points: the news". What it stands for may begin with a command of the server ([Commands]) or be an ordinary request. The app writes it
 * out before sending: nothing on the server. Kept in the store (kind "preference", id "shortcuts": {items: [{name, text}]}),
 * the same in the web app (js/shortcuts.js).
 */
class Shortcuts(context: Context) : EntityStore(context, "preference") {
    data class Shortcut(val name: String, val text: String)

    fun list(): List<Shortcut> = get(ID)?.optJSONArray("items")?.let { a ->
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Shortcut(it.optString("name"), it.optString("text")) }.filter { it.name.isNotBlank() && it.text.isNotBlank() }
    }.orEmpty()

    /** Puts [x] in place of the one named [old] ("" for a new one); null takes it away. False: another one has this name. */
    fun change(old: String, x: Shortcut?): Boolean {
        val rest = list().filter { old.isEmpty() || Sharing.fold(it.name) != Sharing.fold(old) }
        if (x != null && rest.any { Sharing.fold(it.name) == Sharing.fold(x.name) }) return false
        val items = JSONArray()
        (rest + listOfNotNull(x)).sortedBy { Sharing.fold(it.name) }.forEach { items.put(JSONObject().put("name", it.name).put("text", it.text)) }
        save(JSONObject().put("id", ID).put("items", items).put("updatedAt", System.currentTimeMillis()))
        return true
    }

    companion object {
        private const val ID = "shortcuts"
        const val NAME = 40
        const val TEXT = 4000
        private val CALLED = Regex("^\\s*/([^\\s/]+)(?=\\s|$)([\\s\\S]*)$")
        private val PLACE = Regex("\\{(?:text|texte|texto|testo)\\}", RegexOption.IGNORE_CASE)      // one of the app's languages, whichever it is in now

        /** The shortcut "/name …" calls, or null. */
        fun called(text: String, all: List<Shortcut>): Shortcut? =
            CALLED.find(text)?.let { m -> all.firstOrNull { Sharing.fold(it.name) == Sharing.fold(m.groupValues[1]) } }

        /** "/mini the news" -> what it stands for, with "the news" in place of {text}, else at the end. Any other text as it is.
         *  Written out once: a shortcut does not call another one. */
        fun expand(text: String, all: List<Shortcut>): String {
            val x = called(text, all) ?: return text
            val said = CALLED.find(text)!!.groupValues[2].trim()
            return (if (PLACE.containsMatchIn(x.text)) PLACE.replace(x.text) { said } else "${x.text.trimEnd()} $said").trim()
        }

        /** The name as it is typed after "/": no space nor "/". */
        fun named(name: String): String = name.trim().trimStart('/').trim().replace(Regex("[\\s/]+"), "-").take(NAME)

        /** As lines of the "/" menu, before the server's commands; one named like a command takes its place. */
        fun withCommands(mine: List<Shortcut>, all: List<Commands.Command>, group: String): List<Commands.Command> {
            val names = mine.map { Sharing.fold(it.name) }.toSet()
            return mine.map { Commands.Command("", it.name, it.text, group) } + all.filter { Sharing.fold(it.name) !in names }
        }
    }
}
