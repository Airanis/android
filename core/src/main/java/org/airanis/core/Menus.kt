package org.airanis.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * What the menus hold, read from assets/airanis/menus.json: the library ships a default, an app replaces it with its
 * own file (the example app copies branding/menus.json). Every entry names an [action]; built-in actions have their
 * own label and icon, which an entry may change. Generic actions let an app add entries without code:
 *  - "prompt": puts [Entry.text] in the composer (sent at once with "send": true);
 *  - "miniapp": opens the mini-app [Entry.target];
 *  - "url": opens [Entry.target] in the browser.
 * A label is a string resource ("@airanis_photos", translated by Android), plain text, or {"en": "…", "fr": "…"}.
 * An icon is a drawable name, with or without the "airanis_ic_" prefix. "profiles" limits an entry to some profiles.
 */
object Menus {
    class Entry(val action: String, private val label: Any?, val icon: String, val profiles: Set<String>,
                val target: String, private val textValue: Any?, val send: Boolean) {
        fun label(c: Context, default: String = action): String = text(c, label) ?: default
        fun text(c: Context): String = text(c, textValue).orEmpty()
        fun visibleFor(profile: String) = profiles.isEmpty() || profile in profiles
    }

    class Section(private val title: Any?, val items: List<Entry>) {
        fun title(c: Context): String? = text(c, title)
    }

    class Tab(val id: String, private val title: Any?, val groups: List<String>) {
        fun title(c: Context): String = text(c, title) ?: id
    }

    @Volatile private var cached: JSONObject? = null
    @Volatile private var cachedLocal = false

    private fun root(c: Context): JSONObject = cached?.takeIf { cachedLocal == Airanis.config.local } ?: runCatching {
        cachedLocal = Airanis.config.local
        // Local mode has menus of its own (what works without a server): menus-local.json, which an app may replace.
        val name = if (Airanis.config.local) "airanis/menus-local.json" else "airanis/menus.json"
        JSONObject(c.assets.open(name).bufferedReader().use { it.readText() })
    }.getOrElse { JSONObject() }.also { cached = it }

    fun entries(c: Context, path: String): List<Entry> {
        var node: Any? = root(c)
        for (key in path.split('.')) node = (node as? JSONObject)?.opt(key)
        return (node as? JSONArray).entries()
    }

    /** [path] may go down into objects: "composer", "drawer.sections". */
    fun sections(c: Context, path: String): List<Section> {
        var node: Any? = root(c)
        for (key in path.split('.')) node = (node as? JSONObject)?.opt(key)
        val arr = node as? JSONArray ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { Section(it.opt("title"), it.optJSONArray("items").entries()) }
    }

    /** The tabs of menus.json, then the one the server describes (AiranisConfig.settingsTab), for administrators. */
    fun settingsTabs(c: Context): List<Tab> {
        val arr = root(c).optJSONObject("settings")?.optJSONArray("tabs")
        val tabs = if (arr == null) listOf(
            Tab("general", "@airanis_tab_general", listOf("chat", "messages", "notifications", "app", "parental", "account", "about")),
            Tab("model", "@airanis_tab_model", listOf("models", "phone_model")), Tab("tools", "@airanis_tab_tools", emptyList()),
            Tab("assistant", "@airanis_assistant", emptyList()), Tab("miniapps", "@airanis_mini_apps", emptyList()))
        else (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { t ->
            val g = t.optJSONArray("groups") ?: JSONArray()
            Tab(t.optString("id"), t.opt("title"), (0 until g.length()).map { g.optString(it) })
        }.filter { it.id !in listOf("people", "installation") || Auth(c).profile?.profile == "admin" }       // the server refuses the others anyway
        val server = Airanis.config.settingsTab?.takeIf { Auth(c).profile?.profile == "admin" }
        return if (server == null) tabs else tabs + Tab("server", server.title, emptyList())
    }

    private fun JSONArray?.entries(): List<Entry> {
        if (this == null) return emptyList()
        return (0 until length()).mapNotNull { optJSONObject(it) }.map { e ->
            val p = e.optJSONArray("profiles")
            Entry(e.optString("action"), e.opt("label"), e.optString("icon"),
                p?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }.orEmpty(),
                e.optString("target"), e.opt("text"), e.optBoolean("send"))
        }
    }

    /** "@name" → string resource; {"en": …} → the device language, then English, then the first one. */
    fun text(c: Context, value: Any?): String? = when (value) {
        null, JSONObject.NULL -> null
        is JSONObject -> {
            val lang = Locale.getDefault().language
            value.optString(lang).ifEmpty { value.optString("en") }.ifEmpty { value.keys().asSequence().firstOrNull()?.let(value::optString).orEmpty() }.ifEmpty { null }
        }
        is String -> if (value.startsWith("@")) {
            val id = c.resources.getIdentifier(value.drop(1), "string", c.packageName)
            if (id != 0) c.getString(id) else value.drop(1)
        } else value
        else -> value.toString()
    }

    /** Drawable for an icon name ("image", "airanis_ic_image" or an app drawable), or [default]. */
    fun icon(c: Context, name: String, default: Int): Int {
        if (name.isBlank()) return default
        for (n in listOf(name, "airanis_ic_$name")) {
            val id = c.resources.getIdentifier(n, "drawable", c.packageName)
            if (id != 0) return id
        }
        return default
    }
}
