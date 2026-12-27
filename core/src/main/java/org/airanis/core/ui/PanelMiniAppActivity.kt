package org.airanis.core.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.airanis.core.Auth
import org.airanis.core.HarnessApi
import org.airanis.core.R
import org.airanis.core.StoreApi
import org.airanis.core.Widget
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * A mini-app described instead of coded (a catalog entry whose config has "blocks"): a screen of widgets, each block
 * filled by one tool called directly or by one question to the model, kept on the phone and refreshed on demand.
 *
 *     {"intro": str, "iconPath": "M…" (24×24), "questions": [str],
 *      "chat": {"title": str, "context": str, "tools": [group], "label": str},     the chat button (see below)
 *      "blocks": [{"id": str, "title": str,
 *                  "tool": "group.tool", "args": {…}                        one tool, its widgets as they come
 *                    "search": {"param": "query", "hint": str,             with a search field: its text goes as [param]
 *                               "chips": {"tool": "group.tool", "args": {…},     and choices shown under it (no menu)
 *                                         "param": str, "show": int},
 *                               "filters": [{"label": str, "param": str, "value": str}]}   fixed filters (see below)
 *                  | "ask": str, "widget": "markdown"|"list"|…, "tools": [group],   the model, answering as a widget
 *                    "toolWidgets": bool                                   also the widgets of the tools it used
 *                  | "local": {"type": str, "data": {…}}                   a widget drawn on the phone alone (a tuner,
 *                                                                          a recorder, a metronome): no call, no refresh
 *                  "refresh": "open" | "hourly" | "daily" | "manual" | "night",
 *                  "tab": str}],                                           the tab it is in (see "tabs")
 *      "tabs": [{"id": str, "label": str, "intro": str, "chat": {…}, "questions": [str]}]}
 *
 * Opening shows what is kept at once, then refreshes the blocks that are due (tools all together, questions one
 * after the other: they share the model). The button at the top refreshes everything, a block's own button just it.
 * A failed refresh keeps the last result and says so.
 *
 * Pages: a list or gallery item with "open" ({"title", "tool", "args"} or {"title", "blocks"}, and its own "chat",
 * "intro", "questions") opens a page of the mini-app, drawn the same way (a book, a dive, a chapter…).
 *
 * Search chips: the chips tool answers {"chips": [str | {"label", "value", "count"}]} (tags, kinds…), fetched at most
 * once a day. One chosen at a time goes as its [param] (touching it again drops it); a search runs with the text,
 * the chip or both. The first "show" (24) are shown, a last chip shows all of them.
 *
 * Search filters: chips above the others, each on or off; one on goes as its [param] = [value], with the search
 * (two of the same param exclude each other: "done" or "not done").
 *
 * Tabs: with "tabs", chips at the top show one tab at a time: its blocks (those whose "tab" is its id; a block
 * without one is in the first tab), and its own intro, chat (added to the mini-app's) and questions if it has them.
 * The tab chosen is kept; only the blocks of the tab shown are refreshed, when it is shown.
 *
 * Profiles: a tab, a block or an action with "profiles": [str] shows only to those profiles (admin includes user).
 *
 * Actions: "actions": [{"label": str, "tool": "group.tool", "args": {…}, "fields": [{"param", "label", "hint", "lines",
 * "choices": [str], "value"}], "file": "mime/type,…"}] (on the mini-app, or on a tab): buttons under the intro. One
 * touched asks its fields (a small form), then a file of the device when it has "file" (sent to the tool like a file
 * of a chat; "several": true: up to 5 at once), calls the tool,
 * shows what it answers and refreshes the blocks shown ("quiet": true, only refreshes them:
 * a mark put or taken off, that the page itself shows). To import, create, add… With
 * "prompt" instead of "tool": the mini-app's chat opens with that text, {param} replaced by the fields typed.
 * With "iconPath" (24×24), a round button (its label on a long press); those of the same "row": str share a line that
 * starts with that word. "under": a block's id puts the action under that block's title and search field.
 *
 * Chat: the button at the top right (and the question chips) start a chat that keeps the mini-app's instructions and
 * tool groups (ChatActivity.discuss); on a page, the page's "chat" adds its own context (the book shown…) to the
 * mini-app's. Without "chat", the chat gets the groups the mini-app's blocks and actions call. With
 * "chat": {"only": true}, those groups and no others (no routing, no group added by the words of a message).
 *
 * Settings: "settings": [{"param": str, "label": str, "hint": str, "value": default, "choices": [str | {"label",
 * "value"}] | "tool": "group.tool", "args": {…} (choices given as a search's chips)}] are chosen by the person (the
 * button at the top, or the chips under the intro) and kept on the phone. "{param}" is replaced in the blocks,
 * questions, titles, intro, actions and the chat's instructions: an argument that is only "{param}" gets the value as
 * it is (a choice's value, a list…), a text gets the words (a choice's label). Changing one refreshes the screen.
 *
 * At night: a block with "refresh": "night" is worked out by the server once a day (harness builtin/miniapps.py):
 * the screen registers its blocks (settings put in) and takes what the server has when it is newer than its own; with
 * nothing from the server for more than a day, the block is refreshed here as a "daily" one.
 *
 * Composed by the model: "generate": {"prompt": str, "tools": [group]} and no "blocks": the server's model writes the
 * screen (blocks, intro, questions) once from that description and keeps it; the phone keeps it too and asks again
 * on each opening, in the background (the server answers at once while nothing changed). An administrator may have
 * it composed again (the chip at the bottom).
 */
class PanelMiniAppActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private lateinit var id: String
    private lateinit var config: JSONObject
    private var chat: JSONObject? = null
    private val blocks = mutableListOf<JSONObject>()
    private val holders = mutableMapOf<String, LinearLayout>()
    private val busy = mutableSetOf<String>()
    private val failed = mutableSetOf<String>()
    private val modelTurn = Mutex()
    private var kept = JSONObject()
    private val tabs = mutableListOf<JSONObject>()
    private var tab: JSONObject? = null
    private var baseChat: JSONObject? = null
    private var title = ""
    private val allChips = mutableSetOf<String>()     // search blocks whose chips are all shown
    private var origin = JSONObject()                // {"id", "label", "iconPath"} of the mini-app (MiniApps.origin)
    private var original = JSONObject()              // the config as given, before a composed screen is put in it
    private var composing = false
    private var composeFailed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        id = intent.getStringExtra("id").orEmpty()
        config = runCatching { JSONObject(intent.getStringExtra("config").orEmpty()) }.getOrDefault(JSONObject())
        title = intent.getStringExtra("title").orEmpty()
        val parent = intent.getStringExtra("parentChat")?.let { runCatching { JSONObject(it) }.getOrNull() }
        // Which mini-app the chat comes from: a page keeps its mini-app's (in its parent's chat).
        origin = intent.getStringExtra("app")?.let { runCatching { JSONObject(it) }.getOrNull() } ?: parent?.optJSONObject("app")
            ?: MiniApps.origin(id, title, config.optString("iconPath"))
        chat = merge(parent, config.optJSONObject("chat"), title)?.put("app", origin)
        original = JSONObject(config.toString())
        kept = runCatching { JSONObject(file().readText()) }.getOrDefault(JSONObject())
        if (generate() != null) kept.optJSONObject("_layout")?.optJSONObject("config")?.let(::applyLayout)
        load()
        baseChat = chat
        page = Ui.scrollScreen(this, Ui.topBar(this, title,
            actions = listOfNotNull(Ui.Action(R.drawable.airanis_ic_refresh, getString(R.string.airanis_refresh)) {
                    if (generate() != null && blocks.isEmpty()) compose() else refresh(shown().filter(::callable)) },
                if (settingsSpec().isNotEmpty()) Ui.Action(R.drawable.airanis_ic_tune, getString(R.string.airanis_mini_app_settings)) { openSettings() } else null,
                Ui.Action(R.drawable.airanis_ic_message, getString(R.string.airanis_mini_app_chat)) { openChat() })))
        if (tabs.isNotEmpty()) select(tabs.firstOrNull { it.optString("id") == kept.optString("_tab") } ?: tabs[0], save = false)
        else build()
        // After an update of the app, what is kept may predate what it now does (a chat's buttons…): all refreshed.
        val version = runCatching { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(packageManager.getPackageInfo(packageName, 0)) }.getOrDefault(0L)
        val updated = kept.optLong("_version") != version
        if (updated) {
            for (b in blocks) if (!night(b)) kept.optJSONObject(b.optString("id"))?.put("at", 0L)
            kept.keys().asSequence().filter { it.startsWith("_chips.") }.toList().forEach { kept.remove(it) }
            kept.put("_version", version); save()
        }
        if (Auth(this).isSignedIn) {
            refresh(shown().filter { callable(it) && !night(it) && (due(it) || updated) })
            loadChips()
            // Blocks of the night: what the server worked out first; refreshed here only when it has nothing recent.
            syncNight { refresh(shown().filter { callable(it) && night(it) && due(it) }) }
            compose()
        }
    }

    /** The blocks and tabs of the config, for this profile. */
    private fun load() {
        blocks.clear(); tabs.clear()
        val arr = config.optJSONArray("blocks") ?: JSONArray()
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.forEachIndexed { i, b ->
            if (b.optString("id").isBlank()) b.put("id", "b$i")
            if (forMe(b)) blocks += b
        }
        config.optJSONArray("tabs")?.let { t -> (0 until t.length()).mapNotNull { t.optJSONObject(it) }.filter { it.optString("id").isNotBlank() && forMe(it) }.forEach { tabs += it } }
    }

    // Composed by the model -----------------------------------------------------------------------------------

    /** "generate" of a mini-app without blocks of its own, or null. */
    private fun generate(): JSONObject? = original.optJSONObject("generate")
        ?.takeIf { it.optString("prompt").isNotBlank() && (original.optJSONArray("blocks")?.length() ?: 0) == 0 }

    /** A composed screen put into the config: its blocks (and tabs, actions); its intro and questions when the
     *  mini-app has none of its own. */
    private fun applyLayout(layout: JSONObject) {
        config = JSONObject(original.toString())
        for (k in listOf("blocks", "tabs", "actions")) layout.opt(k)?.let { config.put(k, it) }
        if (original.optString("intro").isBlank()) layout.optString("intro").takeIf { it.isNotBlank() }?.let { config.put("intro", it) }
        if ((original.optJSONArray("questions")?.length() ?: 0) == 0) layout.optJSONArray("questions")?.let { config.put("questions", it) }
    }

    /** Asks the server for the composed screen (at once when it kept it), and shows it when it changed. */
    private fun compose(regenerate: Boolean = false) {
        val g = generate() ?: return
        if (composing || !Auth(this).isSignedIn) return
        composing = true; composeFailed = false
        if (blocks.isEmpty() || regenerate) build()
        val tools = g.optJSONArray("tools") ?: original.optJSONArray("tools") ?: JSONArray()
        val settings = JSONArray(settingsSpec().map { JSONObject().put("param", it.optString("param")).put("label", it.optString("label")) })
        lifecycleScope.launch(Dispatchers.IO) {
            val got = runCatching { HarnessApi.layout(id, title, g.optString("prompt"), tools, settings, regenerate) }.getOrNull()
            withContext(Dispatchers.Main) {
                composing = false
                val layout = got?.optJSONObject("config")
                if (layout == null) { composeFailed = blocks.isEmpty(); build(); return@withContext }
                if (layout.toString() == kept.optJSONObject("_layout")?.optJSONObject("config")?.toString()) {
                    if (regenerate) build()
                    return@withContext
                }
                kept.put("_layout", JSONObject().put("key", got.optString("key")).put("config", layout))
                applyLayout(layout); load()
                for (b in blocks) kept.optJSONObject(b.optString("id"))?.put("at", 0L)    // what was kept may be another block's
                save()
                if (tabs.isNotEmpty()) select(tabs.firstOrNull { it.optString("id") == kept.optString("_tab") } ?: tabs[0], save = false)
                else { tab = null; build() }
                refresh(shown().filter { callable(it) && !night(it) })
                syncNight()
            }
        }
    }

    // Settings ------------------------------------------------------------------------------------------------

    private val placeholder = Regex("""\{([A-Za-z0-9_]+)\}""")

    private fun settingsSpec(): List<JSONObject> = original.optJSONArray("settings")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
        .orEmpty().filter { it.optString("param").isNotBlank() && forMe(it) }

    /** The settings' values: their defaults ("value"), then what the person chose. */
    private fun settingValues(): JSONObject {
        val out = JSONObject()
        settingsSpec().forEach { s -> s.opt("value")?.let { out.put(s.optString("param"), it) } }
        kept.optJSONObject("_settings")?.let { k -> k.keys().forEach { out.put(it, k.opt(it)) } }
        return out
    }

    /** The settings as words in a text: a choice's label ("School"), else the value typed. */
    private fun settingWords(): Map<String, String> = settingValues().let { v ->
        settingsSpec().mapNotNull { s -> v.opt(s.optString("param"))?.takeIf { it.toString().isNotBlank() }?.let { s.optString("param") to shownValue(s, it) } }.toMap()
    }

    private fun fill(text: String): String = if (!text.contains('{')) text else settingWords().let { w ->
        placeholder.replace(text) { m -> w[m.groupValues[1]] ?: m.value }
    }

    /** [j] with the settings put in: a string that is only "{param}" (an argument) gets the value as it is (a
     *  choice's value, a list…); in a text, the setting's words (fill). */
    private fun resolved(j: JSONObject): JSONObject = resolve(j, settingValues(), settingWords()) as JSONObject

    private fun resolve(v: Any?, values: JSONObject, words: Map<String, String>): Any? = when (v) {
        is JSONObject -> JSONObject().also { o -> v.keys().forEach { k -> o.put(k, resolve(v.opt(k), values, words)) } }
        is JSONArray -> JSONArray().also { a -> (0 until v.length()).forEach { a.put(resolve(v.opt(it), values, words)) } }
        is String -> placeholder.matchEntire(v)?.let { values.opt(it.groupValues[1]) }
            ?: if (v.contains('{')) placeholder.replace(v) { m -> words[m.groupValues[1]] ?: m.value } else v
        else -> v
    }

    /** The label of a setting's value: its choice's label when it has one. */
    private fun shownValue(s: JSONObject, value: Any?): String {
        if (value == null || value.toString().isBlank()) return "—"
        val choices = s.optJSONArray("choices") ?: return value.toString()
        return (0 until choices.length()).firstNotNullOfOrNull { i ->
            choices.optJSONObject(i)?.takeIf { it.opt("value")?.toString() == value.toString() }?.optString("label")
        } ?: value.toString()
    }

    /** The settings' form: choices given or asked of a tool (as a search's chips), then the screen refreshed. */
    private fun openSettings() {
        val specs = settingsSpec()
        if (specs.isEmpty()) return
        val values = settingValues()
        val signedIn = Auth(this).isSignedIn
        lifecycleScope.launch(Dispatchers.IO) {
            val fields = specs.map { s ->
                val f = JSONObject().put("param", s.optString("param")).put("label", s.optString("label").ifBlank { s.optString("param") })
                    .put("hint", s.optString("hint"))
                values.opt(s.optString("param"))?.let { f.put("value", it.toString()) }
                val choices = s.optJSONArray("choices") ?: s.optString("tool").takeIf { signedIn && it.contains('.') }?.let { t ->
                    runCatching {
                        val (group, tool) = t.split(".", limit = 2).let { it[0] to it[1] }
                        JSONObject(HarnessApi.toolCall(group, tool, JSONObject((s.optJSONObject("args") ?: JSONObject()).toString()), miniApp = id).first)
                            .optJSONArray("chips")
                    }.getOrNull()?.let { chips ->
                        JSONArray((0 until chips.length()).mapNotNull { i ->
                            chips.optJSONObject(i)?.let { o -> JSONObject().put("label", o.optString("label").ifBlank { o.optString("value") })
                                .put("value", o.opt("value") ?: o.optString("label")) } ?: chips.optString(i).takeIf { it.isNotBlank() }
                        })
                    }
                }
                choices?.let { f.put("choices", it) }
                f
            }
            withContext(Dispatchers.Main) {
                if (isFinishing) return@withContext
                Forms.ask(this@PanelMiniAppActivity, getString(R.string.airanis_mini_app_settings), fields, JSONObject()) { applySettings(it) }
            }
        }
    }

    private fun applySettings(chosen: JSONObject) {
        val before = settingValues().toString()
        kept.put("_settings", chosen)
        if (settingValues().toString() == before) { save(); return }
        for (b in blocks) kept.optJSONObject(b.optString("id"))?.put("at", 0L)
        save()
        build()
        if (Auth(this).isSignedIn) { refresh(shown().filter(::callable)); syncNight(); loadChips() }
    }

    // At night ------------------------------------------------------------------------------------------------

    private fun night(b: JSONObject) = b.optString("refresh") == "night"

    /** The blocks worked out by the server at night, settings put in. */
    private fun nightSpecs(): JSONArray = JSONArray(blocks.filter { night(it) && !local(it) && it.optJSONObject("search") == null }.map { b ->
        val r = resolved(b)
        JSONObject().put("id", r.optString("id")).put("title", r.optString("title")).apply {
            if (r.has("ask")) put("ask", r.optString("ask")).put("widget", r.optString("widget").ifBlank { "markdown" })
                .put("tools", r.optJSONArray("tools") ?: config.optJSONArray("tools") ?: JSONArray()).put("toolWidgets", r.optBoolean("toolWidgets"))
            else put("tool", r.optString("tool")).put("args", r.optJSONObject("args") ?: JSONObject())
        }
    })

    /** Registers the night's blocks with the server (none: forgotten there) and takes what it worked out when it is
     *  newer than what is kept; then [then]. */
    private fun syncNight(then: () -> Unit = {}) {
        val specs = nightSpecs()
        if (specs.length() == 0 && !kept.optBoolean("_night")) { then(); return }
        lifecycleScope.launch(Dispatchers.IO) {
            val got = runCatching { HarnessApi.night(id, specs) }.getOrNull()
            withContext(Dispatchers.Main) {
                if (got != null) {
                    kept.put("_night", specs.length() > 0)
                    got.optJSONObject("blocks")?.let { res ->
                        for (k in res.keys()) {
                            val r = res.optJSONObject(k) ?: continue
                            if (k in busy || r.optLong("at") <= (kept.optJSONObject(k)?.optLong("at") ?: 0L)) continue
                            kept.put(k, JSONObject().put("at", r.optLong("at")).put("widgets", r.optJSONArray("widgets") ?: JSONArray()))
                            failed -= k
                            blocks.firstOrNull { it.optString("id") == k }?.let(::show)
                        }
                    }
                    save()
                }
                then()
            }
        }
    }

    /** The blocks of the tab shown (all of them without tabs); a block without "tab" is in the first one. */
    /** A tab, block or action with "profiles" (["admin", "user"]…) shows only to them; the harness still decides. */
    private fun forMe(j: JSONObject): Boolean {
        val arr = j.optJSONArray("profiles") ?: return true
        val mine = Auth(this).profile?.profile ?: return true
        return (0 until arr.length()).any { arr.optString(it) == mine || (mine == "admin" && arr.optString(it) == "user") }
    }

    private fun shown(): List<JSONObject> = tab?.let { t ->
        val first = tabs.firstOrNull()?.optString("id")
        blocks.filter { (it.optString("tab").ifBlank { first }) == t.optString("id") }
    } ?: blocks

    private fun select(t: JSONObject, save: Boolean = true) {
        tab = t
        chat = if (t.has("chat")) merge(baseChat, t.optJSONObject("chat"), t.optString("label").ifBlank { title })?.put("app", origin) else baseChat
        if (save) { kept.put("_tab", t.optString("id")); save() }
        build()
        if (save && Auth(this).isSignedIn) { refresh(shown().filter { callable(it) && due(it) }); loadChips() }
    }

    private fun file() = File(filesDir, "miniapps/${id.replace(Regex("[^A-Za-z0-9_~-]"), "_")}.json")

    private fun save() = runCatching { file().apply { parentFile?.mkdirs() }.writeText(kept.toString()) }

    override fun onDestroy() {
        if (isFinishing) FileItems.stop()               // a sound playing from this screen stops with it
        super.onDestroy()
    }

    /** A search block waits for something to look for: text or a chip. */
    private fun callable(b: JSONObject) = !local(b) && (b.optJSONObject("search") == null || query(b).isNotBlank() || chip(b).isNotBlank())

    /** A block drawn on the phone alone ("local": a tuner, a recorder…). */
    private fun local(b: JSONObject) = b.optJSONObject("local")?.optString("type")?.isNotBlank() == true

    private fun query(b: JSONObject) = kept.optJSONObject(b.optString("id"))?.optString("query").orEmpty()

    private fun chip(b: JSONObject) = kept.optJSONObject(b.optString("id"))?.optString("chip").orEmpty()

    private fun chipsSpec(b: JSONObject) = b.optJSONObject("search")?.optJSONObject("chips")?.takeIf { it.optString("tool").contains('.') }

    /** The chips of the search blocks shown, fetched again once a day (kept as "_chips.<block>"). */
    private fun loadChips() {
        for (b in shown()) {
            val spec = chipsSpec(b) ?: continue
            val key = "_chips." + b.optString("id")
            val at = kept.optJSONObject(key)?.optLong("at") ?: 0L
            if (System.currentTimeMillis() - at < DateUtils.DAY_IN_MILLIS) continue
            lifecycleScope.launch(Dispatchers.IO) {
                val got = runCatching {
                    val (group, tool) = spec.optString("tool").split(".", limit = 2).let { it[0] to it[1] }
                    JSONObject(HarnessApi.toolCall(group, tool, JSONObject((spec.optJSONObject("args") ?: JSONObject()).toString()), miniApp = id).first)
                        .optJSONArray("chips")
                }.getOrNull() ?: return@launch
                withContext(Dispatchers.Main) {
                    kept.put(key, JSONObject().put("at", System.currentTimeMillis()).put("chips", got))
                    save()
                    build()
                }
            }
        }
    }

    private fun due(b: JSONObject): Boolean {
        val at = kept.optJSONObject(b.optString("id"))?.optLong("at") ?: 0L
        val age = System.currentTimeMillis() - at
        return when (b.optString("refresh").ifBlank { if (b.has("ask")) "daily" else "hourly" }) {
            "manual" -> at == 0L
            "daily" -> age > DateUtils.DAY_IN_MILLIS
            "night" -> age > DateUtils.DAY_IN_MILLIS + 2 * DateUtils.HOUR_IN_MILLIS     // the server's, else here
            "hourly" -> age > DateUtils.HOUR_IN_MILLIS
            else -> true
        }
    }

    /** Buttons of actions: those with a drawing on lines (one by "row"), the others as chips. */
    private fun showActions(acts: List<JSONObject>) {
        val c = this
        val drawn = acts.mapNotNull { a -> a.optString("iconPath").takeIf { it.matches(Regex("[Mm][\\d\\s.,a-zA-Z-]+")) }
            ?.let { p -> runCatching { PathIcon(p) }.getOrNull() }?.let { a to it } }
        drawn.groupBy { (a, _) -> a.optString("row") }.forEach { (word, items) ->
            page.addView(FlowLayout(c).apply {
                if (word.isNotBlank()) addView(Ui.text(c, fill(word), Ui.T.BODY, Ui.muted(c)).apply {
                    gravity = Gravity.CENTER_VERTICAL; minHeight = Ui.dp(c, 44); setPadding(Ui.dp(c, 6), 0, Ui.dp(c, 6), 0) }, Ui.lp(-2))
                items.forEach { (a, icon) -> addView(Ui.iconButton(c, icon, a.optString("label").ifBlank { a.optString("tool") }) { action(a) }) }
            }, Ui.lp().apply { bottomMargin = Ui.dp(c, 6) })
        }
        val plain = acts - drawn.map { it.first }.toSet()
        if (plain.isNotEmpty()) page.addView(FlowLayout(c).apply {
            plain.forEach { a -> addView(Ui.chip(c, a.optString("label").ifBlank { a.optString("tool") }, false) { action(a) }) }
        }, Ui.lp().apply { bottomMargin = Ui.dp(c, 6) })
    }

    private fun build() {
        val c = this
        page.removeAllViews()
        holders.clear()
        var placed = emptyMap<String, List<JSONObject>>()
        if (tabs.size > 1) page.addView(android.widget.HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(Ui.row(c).apply {
                setPadding(Ui.dp(c, 2), Ui.dp(c, 2), Ui.dp(c, 2), Ui.dp(c, 6))
                tabs.forEach { t ->
                    addView(Ui.chip(c, t.optString("label").ifBlank { t.optString("id") }, t === tab) { if (t !== tab) select(t) },
                        Ui.lp(-2).apply { marginEnd = Ui.dp(c, 8) })
                }
            })
        }, Ui.lp())
        (tab?.optString("intro")?.takeIf { it.isNotBlank() } ?: config.optString("intro")).takeIf { it.isNotBlank() }?.let {
            page.addView(Ui.text(c, fill(it), Ui.T.SMALL, Ui.muted(c)).apply { setPadding(Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6), Ui.dp(c, 8)) })
        }
        settingsSpec().takeIf { it.isNotEmpty() }?.let { specs ->
            val values = settingValues()
            page.addView(FlowLayout(c).apply {
                specs.forEach { s -> addView(Ui.chip(c, getString(R.string.airanis_mini_app_setting_value,
                    s.optString("label").ifBlank { s.optString("param") }, shownValue(s, values.opt(s.optString("param")))), false) { openSettings() }) }
            }, Ui.lp().apply { bottomMargin = Ui.dp(c, 6) })
        }
        if (!Auth(c).isSignedIn) page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_sign_in_first))), Ui.lp())
        if (generate() != null && blocks.isEmpty()) page.addView(Ui.group(c, Ui.listRow(c,
            getString(if (composeFailed && !composing) R.string.airanis_mini_app_compose_failed else R.string.airanis_mini_app_composing))), Ui.lp())
        (tab?.optJSONArray("actions") ?: config.optJSONArray("actions"))?.let { list ->
            val acts = (0 until list.length()).mapNotNull { list.optJSONObject(it) }
                .filter { (it.optString("tool").contains('.') || it.optString("prompt").isNotBlank()) && forMe(it) }
            val ids = shown().map { it.optString("id") }
            val (under, above) = acts.partition { it.optString("under").let { u -> u.isNotBlank() && u in ids } }
            showActions(above)
            placed = under.groupBy { it.optString("under") }
        }
        for (b in shown()) {
            val key = b.optString("id")
            if (b.optString("title").isNotBlank()) page.addView(Ui.row(c).apply {
                setPadding(Ui.dp(c, 6), Ui.dp(c, 18), 0, Ui.dp(c, 6))
                addView(Ui.text(c, fill(b.optString("title")), Ui.T.SECTION, Ui.muted(c), 1), LinearLayout.LayoutParams(0, -2, 1f))
                if (b.optJSONObject("search") == null && !local(b)) addView(Ui.iconButton(c, R.drawable.airanis_ic_refresh, getString(R.string.airanis_refresh), sizeDp = 32) { refresh(listOf(b)) },
                    LinearLayout.LayoutParams(Ui.dp(c, 32), Ui.dp(c, 32)))
            }, Ui.lp())
            b.optJSONObject("search")?.let { s -> page.addView(searchField(b, s), Ui.lp().apply { bottomMargin = Ui.dp(c, 8) }) }
            placed[key]?.let(::showActions)
            val holder = Ui.column(c)
            holders[key] = holder
            page.addView(holder, Ui.lp())
            show(b)
        }
        val questions = tab?.optJSONArray("questions") ?: config.optJSONArray("questions") ?: JSONArray()
        if (questions.length() > 0) {
            page.addView(Ui.section(c, getString(R.string.airanis_mini_app_ask)))
            page.addView(FlowLayout(c).apply {
                for (i in 0 until questions.length()) questions.optString(i).takeIf { it.isNotBlank() }?.let(::fill)?.let { q ->
                    addView(Ui.chip(c, q, false) { ChatActivity.discuss(c, chatAbout(), q) })
                }
            }, Ui.lp())
        }
        if (generate() != null && Auth(c).profile?.profile == "admin" && !composing) page.addView(FlowLayout(c).apply {
            setPadding(0, Ui.dp(c, 18), 0, 0)
            addView(Ui.chip(c, getString(R.string.airanis_mini_app_recompose), false) { compose(regenerate = true) })
        }, Ui.lp())
    }

    /** The chat button (top right): a chat with the mini-app's instructions and tool groups (its "chat"), else
     *  one with the groups its blocks, actions and searches call, so it reaches the same data and MCP servers. */
    private fun chatAbout(): JSONObject {
        val tools = linkedSetOf<String>()
        fun add(j: JSONObject?) {
            if (j == null) return
            j.optString("tool").substringBefore('.', "").takeIf { it.isNotBlank() }?.let { tools += it }
            j.optJSONArray("tools")?.let { a -> (0 until a.length()).forEach { a.optString(it).takeIf { g -> g.isNotBlank() }?.let { g -> tools += g } } }
            j.optJSONObject("search")?.optJSONObject("chips")?.let { add(it) }
            j.optJSONObject("open")?.let { add(it) }
        }
        blocks.forEach(::add)
        listOfNotNull(config.optJSONArray("actions"), tab?.optJSONArray("actions")).forEach { a -> (0 until a.length()).forEach { add(a.optJSONObject(it)) } }
        val intro = (tab?.optString("intro")?.takeIf { it.isNotBlank() } ?: config.optString("intro"))
        val about = chat?.let { JSONObject(it.toString()) } ?: JSONObject().put("title", title)
            .put("context", getString(R.string.airanis_mini_app_chat_context, title) + if (intro.isNotBlank()) "\n\n$intro" else "")
        val own = about.optJSONArray("tools")
        if (own != null) (0 until own.length()).forEach { tools += own.optString(it) }
        about.put("context", fill(about.optString("context")))
        return about.put("tools", JSONArray(tools.filter { it.isNotBlank() })).put("app", origin)
    }

    private fun openChat() {
        if (!Auth(this).isSignedIn) { Notice.makeText(this, R.string.airanis_sign_in_first, android.widget.Toast.LENGTH_SHORT).show(); return }
        ChatActivity.discuss(this, chatAbout())
    }

    /** The filters chosen for a search block ({param: value}). */
    private fun filtersOn(b: JSONObject): JSONObject = kept.optJSONObject(b.optString("id"))?.optJSONObject("filters") ?: JSONObject()

    /** The fixed filters of a search block ("filters"), on or off. */
    private fun filtersRow(b: JSONObject, field: EditText): android.view.View? {
        val list = b.optJSONObject("search")?.optJSONArray("filters") ?: return null
        val items = (0 until list.length()).mapNotNull { list.optJSONObject(it) }.filter { it.optString("param").isNotBlank() && it.optString("label").isNotBlank() }
        if (items.isEmpty()) return null
        val key = b.optString("id")
        val on = filtersOn(b)
        return FlowLayout(this).apply {
            setPadding(0, Ui.dp(this@PanelMiniAppActivity, 8), 0, 0)
            items.forEach { f ->
                val p = f.optString("param"); val v = f.optString("value", "true")
                val chosen = on.optString(p) == v
                addView(Ui.chip(this@PanelMiniAppActivity, f.optString("label"), chosen) {
                    val now = JSONObject(on.toString()).apply { if (chosen) remove(p) else put(p, v) }
                    kept.put(key, (kept.optJSONObject(key) ?: JSONObject()).put("filters", now).put("query", field.text.toString().trim()))
                    save()
                    build()
                    if (callable(b)) refresh(listOf(b))
                })
            }
        }
    }

    /** The field of a search block: what is typed goes to the tool as [param], the last search is kept; its chips under it. */
    private fun searchField(b: JSONObject, s: JSONObject): LinearLayout {
        val c = this
        lateinit var field: EditText
        val key = b.optString("id")
        fun go() {
            val q = field.text.toString().trim()
            kept.put(key, (kept.optJSONObject(key) ?: JSONObject()).put("query", q))
            save()
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(field.windowToken, 0)
            if (callable(b)) refresh(listOf(b))
        }
        field = Ui.field(c, s.optString("hint").ifBlank { getString(R.string.airanis_search) }, query(b)).apply {
            isSingleLine = true; imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, action, _ -> if (action == EditorInfo.IME_ACTION_SEARCH) { go(); true } else false }
        }
        val row = Ui.row(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(field, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Ui.iconButton(c, R.drawable.airanis_ic_search, getString(R.string.airanis_search), sizeDp = 40) { go() },
                LinearLayout.LayoutParams(Ui.dp(c, 44), Ui.dp(c, 44)).apply { marginStart = Ui.dp(c, 6) })
        }
        val filters = filtersRow(b, field)
        val spec = chipsSpec(b)
        val arr = kept.optJSONObject("_chips.$key")?.optJSONArray("chips")
        if (spec == null || arr == null || arr.length() == 0) return if (filters == null) row else Ui.column(c).apply { addView(row, Ui.lp()); addView(filters, Ui.lp()) }
        val chips = (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { o -> o.optString("value").ifBlank { o.optString("label") }.takeIf { it.isNotBlank() }?.let { v ->
                Triple(v, o.optString("label").ifBlank { v }, o.optInt("count", 0)) } }
                ?: arr.optString(i).takeIf { it.isNotBlank() }?.let { Triple(it, it, 0) }
        }
        val chosen = chip(b)
        val limit = spec.optInt("show", 24).coerceAtLeast(1)
        val all = key in allChips || chips.size <= limit + 1
        val visible = if (all) chips else chips.take(limit).let { first -> first + chips.filter { it.first == chosen && it !in first } }
        return Ui.column(c).apply {
            addView(row, Ui.lp())
            if (filters != null) addView(filters, Ui.lp())
            addView(FlowLayout(c).apply {
                setPadding(0, Ui.dp(c, 8), 0, 0)
                visible.forEach { (value, label, count) ->
                    addView(Ui.chip(c, if (count > 0) "$label · $count" else label, value == chosen) {
                        kept.put(key, (kept.optJSONObject(key) ?: JSONObject()).put("chip", if (value == chosen) "" else value)
                            .put("query", field.text.toString().trim()))
                        save()
                        build()
                        if (callable(b)) refresh(listOf(b))
                    })
                }
                if (chips.size > limit + 1) addView(Ui.chip(c, if (all) getString(R.string.airanis_mini_app_chips_less)
                    else getString(R.string.airanis_mini_app_chips_all, chips.size), false) {
                    if (all) allChips -= key else allChips += key
                    build()
                })
            }, Ui.lp())
        }
    }

    /** A block as kept: its widgets, when they were made, and whether it is being refreshed or failed to be. */
    private fun show(b: JSONObject) {
        val c = this
        val key = b.optString("id")
        val holder = holders[key] ?: return
        holder.removeAllViews()
        b.optJSONObject("local")?.takeIf { local(b) }?.let { l ->
            holder.addView(Widgets.view(c, Widget("", l.optString("type"), l.optString("title"), l.optJSONObject("data") ?: JSONObject())), Ui.lp())
            return
        }
        val entry = kept.optJSONObject(key)
        val widgets = entry?.optJSONArray("widgets")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map(Widget::from) }.orEmpty()
        val state = when {
            key in busy -> getString(R.string.airanis_loading)
            key in failed -> getString(R.string.airanis_mini_app_failed)
            else -> null
        }
        val at = entry?.optLong("at") ?: 0L
        val line = listOfNotNull(state, at.takeIf { it > 0 }?.let { getString(R.string.airanis_mini_app_updated,
            DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)) }).joinToString(" · ")
        if (widgets.isEmpty()) {
            if (state != null || b.optJSONObject("search") == null)
                holder.addView(Ui.group(c, Ui.listRow(c, state ?: getString(R.string.airanis_mini_app_empty))), Ui.lp())
            return
        }
        widgets.forEachIndexed { i, w ->
            holder.addView(Widgets.view(c, w, { prompt -> ChatActivity.discuss(c, chatAbout(), prompt) },
                { spec -> page(c, id, spec, chat, origin) }, ::menuEntry),
                Ui.lp().apply { if (i > 0) topMargin = Ui.dp(c, 8) })
        }
        if (line.isNotBlank()) holder.addView(Ui.text(c, line, Ui.T.CAPTION, Ui.muted(c)).apply {
            gravity = Gravity.END; setPadding(0, Ui.dp(c, 4), Ui.dp(c, 6), 0)
        }, Ui.lp())
    }

    private fun refresh(which: List<JSONObject>) {
        if (!Auth(this).isSignedIn) { Auth(this).begin(this); return }
        for (b in which) {
            val key = b.optString("id")
            if (!busy.add(key)) continue
            failed -= key
            show(b)
            lifecycleScope.launch(Dispatchers.IO) {
                val got = runCatching {
                    if (b.has("ask")) modelTurn.withLock { ask(b) } else call(b)
                }.getOrNull()
                withContext(Dispatchers.Main) {
                    busy -= key
                    if (got.isNullOrEmpty()) failed += key
                    else {
                        val q = query(b)
                        val ch = chip(b)
                        kept.put(key, JSONObject().put("at", System.currentTimeMillis()).put("widgets", JSONArray(got.map { it.toJson() }))
                            .apply { if (q.isNotBlank()) put("query", q); if (ch.isNotBlank()) put("chip", ch) })
                        save()
                    }
                    show(b)
                }
            }
        }
    }

    /** An entry of an item's menu (long press): confirmed first when it says so ("confirm"), its tool run, what it
     *  answered shown briefly, then the blocks refreshed (the item deleted, renamed…). */
    private fun menuEntry(m: JSONObject) {
        val c = this
        val (group, tool) = m.optString("tool").split(".", limit = 2).let { it.first() to it.getOrElse(1) { "" } }
        if (tool.isBlank()) return
        val run = {
            lifecycleScope.launch(Dispatchers.IO) {
                val got = runCatching { HarnessApi.toolCall(group, tool, JSONObject((m.optJSONObject("args") ?: JSONObject()).toString()), miniApp = id, touched = true) }
                withContext(Dispatchers.Main) {
                    val text = got.getOrNull()?.first ?: got.exceptionOrNull()?.message ?: getString(R.string.airanis_unavailable)
                    if (text.isNotBlank()) Notice.makeText(c, text.lineSequence().first().take(160), android.widget.Toast.LENGTH_SHORT).show()
                    if (got.isSuccess) refresh(shown().filter(::callable))
                }
            }
        }
        val confirm = m.optString("confirm")
        if (confirm.isBlank()) run()
        else Popup(c).setMessage(confirm)
            .setPositiveButton(m.optString("label").ifBlank { getString(android.R.string.ok) }) { _, _ -> run() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    // Actions ---------------------------------------------------------------------------------------------------

    private var pending: Pair<JSONObject, JSONObject>? = null     // the action waiting for its file, with its arguments
    private val pickFile = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        val (a, args) = pending ?: return@registerForActivityResult
        pending = null
        if (uri != null) runAction(a, args, listOf(uri))
    }
    // Several files ("several"): pictures by Android's photo picker, which shows what is ticked; anything else by its files.
    private val pickPictures = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia(MAX_FILES), ::several)
    private val pickFiles = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(), ::several)

    private fun several(uris: List<android.net.Uri>) {
        val (a, args) = pending ?: return
        pending = null
        if (uris.isNotEmpty()) runAction(a, args, uris.take(MAX_FILES))
    }

    private fun action(raw: JSONObject) {
        if (!Auth(this).isSignedIn) { Auth(this).begin(this); return }
        val a = resolved(raw)
        val fields = a.optJSONArray("fields")?.let { f -> (0 until f.length()).mapNotNull { f.optJSONObject(it) } }.orEmpty()
        val args = JSONObject((a.optJSONObject("args") ?: JSONObject()).toString())
        Forms.ask(this, a.optString("label"), fields, args) { afterFields(a, it) }
    }

    private fun afterFields(a: JSONObject, args: JSONObject) {
        a.optString("prompt").takeIf { it.isNotBlank() && !a.optString("tool").contains('.') }?.let { template ->
            // A prompt instead of a tool: the mini-app's chat opens with it, {param} replaced by what was typed.
            val text = Regex("""\{([A-Za-z0-9_]+)\}""").replace(template) { m -> args.optString(m.groupValues[1]) }.trim()
            ChatActivity.discuss(this, chatAbout(), text)
            return
        }
        val types = a.optString("file").split(',').map { it.trim() }.filter { it.isNotBlank() }
        if (a.has("file")) {
            pending = a to args
            if (a.optBoolean("several") && types.isNotEmpty() && types.all { it.startsWith("image/") })
                pickPictures.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly))
            else (types.ifEmpty { listOf("*/*") }).toTypedArray().let { if (a.optBoolean("several")) pickFiles.launch(it) else pickFile.launch(it) }
        } else runAction(a, args, emptyList())
    }

    private fun runAction(a: JSONObject, args: JSONObject, uris: List<android.net.Uri>) {
        val c = this
        val (group, tool) = a.optString("tool").split(".", limit = 2).let { it.first() to it.getOrElse(1) { "" } }
        val quiet = a.optBoolean("quiet")
        val wait = if (quiet) null else Popup(c).setTitle(a.optString("label"))
            .setMessage(R.string.airanis_status_thinking).setCancelable(false).show()
        lifecycleScope.launch(Dispatchers.IO) {
            var asked = false
            // Held in the foreground, like an answer of the chat: leaving the app does not cut a tool that takes its time.
            if (!quiet) org.airanis.core.KeepAliveService.hold(c)
            val got = try { runCatching {
                val files = if (uris.isEmpty()) null else JSONArray(uris.map { u ->
                    val name = contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    } ?: u.lastPathSegment.orEmpty()
                    val bytes = contentResolver.openInputStream(u)!!.use { it.readBytes() }
                    JSONObject().put("name", name).put("type", contentResolver.getType(u).orEmpty())
                        .put("data", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
                })
                asked = true
                HarnessApi.toolCall(group, tool, args, files, miniApp = id, touched = true)
            } } finally { if (!quiet) org.airanis.core.KeepAliveService.release(c) }
            // No answer is not a failure: the server finishes what it received.
            val cut = got.exceptionOrNull()?.takeIf { asked && it is java.io.IOException }?.let {
                getString(if (it is java.net.UnknownHostException || it is java.net.ConnectException) R.string.airanis_not_sent else R.string.airanis_answer_lost) }
            withContext(Dispatchers.Main) {
                wait?.dismiss()
                if (quiet) {
                    if (got.isSuccess) refresh(shown().filter(::callable))
                    else Notice.makeText(c, cut ?: got.exceptionOrNull()?.message ?: getString(R.string.airanis_unavailable), android.widget.Toast.LENGTH_SHORT).show()
                    return@withContext
                }
                val (text, widgets) = got.getOrElse { (cut ?: it.message ?: getString(R.string.airanis_unavailable)) to emptyList() }
                val body = Ui.column(c).apply {
                    setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0)
                    if (widgets.isEmpty()) addView(Widgets.view(c, Widget("", "markdown", "", JSONObject().put("text", text))), Ui.lp())
                    widgets.forEach { w -> addView(Widgets.view(c, w, { p -> ChatActivity.discuss(c, chatAbout(), p) },
                        { spec -> page(c, this@PanelMiniAppActivity.id, spec, chat, origin) }), Ui.lp().apply { topMargin = Ui.dp(c, 8) }) }
                }
                Popup(c).setTitle(a.optString("label"))
                    .setView(android.widget.ScrollView(c).apply { addView(body) })
                    .setPositiveButton(android.R.string.ok, null).show()
                if (got.isSuccess || cut != null) refresh(shown().filter(::callable))
            }
        }
    }

    private fun call(b: JSONObject): List<Widget> {
        val r = resolved(b)
        val (group, tool) = r.optString("tool").split(".", limit = 2).let { it.first() to it.getOrElse(1) { "" } }
        val args = r.optJSONObject("args") ?: JSONObject()
        b.optJSONObject("search")?.let { args.put(it.optString("param").ifBlank { "query" }, query(b)) }
        chipsSpec(b)?.let { spec -> chip(b).takeIf { it.isNotBlank() }?.let { args.put(spec.optString("param").ifBlank { "tag" }, it) } }
        if (b.optJSONObject("search") != null) filtersOn(b).let { f -> f.keys().forEach { k -> args.put(k, f.opt(k)) } }
        val (text, widgets) = HarnessApi.toolCall(group, tool, args, miniApp = id)
        return widgets.ifEmpty { listOf(Widget("", "markdown", "", JSONObject().put("text", text))) }
    }

    private fun ask(b: JSONObject): List<Widget> {
        val tools = (b.optJSONArray("tools") ?: config.optJSONArray("tools") ?: JSONArray()).let { a -> (0 until a.length()).map { a.optString(it) } }
        val widgets = HarnessApi.ask(fill(b.optString("ask")), tools, b.optString("widget").ifBlank { "markdown" }, miniApp = id).second
        return if (b.optBoolean("toolWidgets")) widgets else widgets.take(1)     // the answer; the tools' own on demand
    }

    companion object {
        /** Files of one action, as many as the harness takes. */
        private const val MAX_FILES = 5
        fun intent(c: Context, app: StoreApi.CatalogApp): Intent = Intent(c, PanelMiniAppActivity::class.java)
            .putExtra("id", app.id).putExtra("title", app.label).putExtra("config", app.config.toString())

        /**
         * A page of a mini-app ([appId]; "" for one opened from the chat): [spec] is {"title", "tool", "args"} or
         * {"title", "blocks"}, with "chat", "intro", "questions" as a mini-app's; [parentChat], the mini-app's chat.
         */
        fun page(c: Context, appId: String, spec: JSONObject, parentChat: JSONObject?, app: JSONObject? = null) {
            val config = JSONObject(spec.toString())
            if (!config.has("blocks")) config.put("blocks", JSONArray().put(JSONObject().put("id", "page")
                .put("tool", spec.optString("tool")).put("args", spec.optJSONObject("args") ?: JSONObject())
                .put("refresh", spec.optString("refresh").ifBlank { "open" })))
            val digest = MessageDigest.getInstance("SHA-1").digest(spec.toString().toByteArray()).take(8).joinToString("") { "%02x".format(it) }
            c.startActivity(Intent(c, PanelMiniAppActivity::class.java).putExtra("id", "${appId.ifBlank { "page" }}~$digest")
                .putExtra("title", spec.optString("title")).putExtra("config", config.toString())
                .apply { parentChat?.let { putExtra("parentChat", it.toString()) }; app?.let { putExtra("app", it.toString()) } })
        }

        /** The chat of a page: the mini-app's, with the page's context added (and its tools); null without either. */
        fun merge(parent: JSONObject?, own: JSONObject?, title: String): JSONObject? {
            if (parent == null && own == null) return null
            val tools = linkedSetOf<String>()
            listOfNotNull(parent, own).forEach { j -> j.optJSONArray("tools")?.let { a -> (0 until a.length()).forEach { tools += a.optString(it) } } }
            val context = listOfNotNull(parent?.optString("context"), own?.optString("context")).filter { it.isNotBlank() }.joinToString("\n\n")
            return JSONObject().put("title", own?.optString("title")?.takeIf { it.isNotBlank() } ?: title.ifBlank { parent?.optString("title").orEmpty() })
                .put("context", context).put("tools", JSONArray(tools.filter { it.isNotBlank() }))
                .put("label", own?.optString("label")?.takeIf { it.isNotBlank() } ?: parent?.optString("label").orEmpty())
                // "explicit": the chat reads and keeps nothing in memory unless asked (the stricter of the two wins).
                .apply { if (listOfNotNull(parent, own).any { it.optString("memory") == "explicit" }) put("memory", "explicit") }
                // What the chat starts with and its buttons (ChatActivity.discuss): the page's, else the mini-app's.
                .apply { for (k in listOf("prepare", "greeting", "actions", "responder", "read_aloud", "cast", "app", "only")) (own?.opt(k) ?: parent?.opt(k))?.let { put(k, it) } }
        }
    }
}
