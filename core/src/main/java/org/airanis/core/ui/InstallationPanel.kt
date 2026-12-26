package org.airanis.core.ui

import android.text.format.Formatter
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.R
import org.airanis.core.ServerAdmin
import org.airanis.core.ServerAdmin.Group
import org.airanis.core.ServerAdmin.Limits
import org.airanis.core.ServerAdmin.Models
import org.airanis.core.ServerAdmin.Rule
import org.json.JSONArray
import org.json.JSONObject

/**
 * Settings › This server, for administrators: the models, who may use each group of tools, the limits (ServerAdmin). A
 * change applies at once for everyone; a part the server does not offer is not shown. The web app has the same (js/server.js).
 */
class InstallationPanel(private val a: AppCompatActivity, private val categoryLabel: (String) -> String, private val redraw: () -> Unit) {
    private var models: Models? = null
    private var groups: List<Group>? = null
    private var limits: Limits? = null
    private var state: List<ServerAdmin.Check>? = null
    private var care: ServerAdmin.Care? = null
    private var following = false
    private var allChecks = false
    private var loading = true
    private var failed: String? = null
    private var watching = false
    private val open = mutableSetOf<String>()

    fun load() {
        a.lifecycleScope.launch(Dispatchers.IO) {
            val m = runCatching { ServerAdmin.models() }; val l = runCatching { ServerAdmin.limits() }
            withContext(Dispatchers.Main) { models = m.getOrNull(); limits = l.getOrNull(); failed = m.exceptionOrNull()?.message; loading = false; redraw(); watch() }
            val c = runCatching { ServerAdmin.state() }.getOrNull()
            withContext(Dispatchers.Main) { state = c?.first; care = c?.second; redraw(); follow() }
            // Last: the server asks every group whether it answers.
            val g = runCatching { ServerAdmin.groups() }.getOrNull()
            withContext(Dispatchers.Main) { groups = g; redraw() }
        }
    }

    internal fun show(m: Models?, g: List<Group>?, l: Limits?, c: List<ServerAdmin.Check>? = null) { models = m; groups = g; limits = l; state = c; loading = false }

    internal fun showCare(c: ServerAdmin.Care?) { care = c }

    /** Until the machine says how it went; the gateway itself stops for a while. */
    private fun follow() {
        if (following || care?.last?.busy != true) return
        following = true
        a.lifecycleScope.launch(Dispatchers.IO) {
            while (care?.last?.busy == true && !a.isFinishing) {
                delay(5000)
                val c = runCatching { ServerAdmin.state() }.getOrNull() ?: continue
                withContext(Dispatchers.Main) { state = c.first; care = c.second; redraw() }
            }
            following = false
        }
    }

    private fun careRows(page: LinearLayout, c: ServerAdmin.Care) {
        val update = c.last?.what == "update"
        c.last?.let { l -> hint(page, s(if (update) R.string.airanis_care_update else R.string.airanis_care_backup) + " : " + s(when (l.state) {
            "asked" -> R.string.airanis_care_asked; "running" -> R.string.airanis_care_running; "done" -> R.string.airanis_care_done; else -> R.string.airanis_care_failed }) + " " + l.text) }
        if (!c.on) { hint(page, s(R.string.airanis_care_off)); return }
        if (c.last?.busy == true) return
        fun row(what: String, label: Int, confirm: Int) = Ui.listRow(a, s(label), color = Ui.accent(a)) {
            AlertDialog.Builder(a).setTitle(label).setMessage(confirm).setNegativeButton(android.R.string.cancel, null).setPositiveButton(label) { _, _ ->
                act({ ServerAdmin.state()?.let { state = it.first; care = it.second } }) { ServerAdmin.care(what) }
            }.show()
        }
        page.addView(Ui.group(a, *listOfNotNull(row("backup", R.string.airanis_care_backup, R.string.airanis_care_backup_confirm),
            if (c.update) row("update", R.string.airanis_care_update, R.string.airanis_care_update_confirm) else null).toTypedArray()), Ui.lp())
    }

    /** Follows a download while the screen is there. */
    private fun watch() {
        if (watching || models?.pull?.state != "running") return
        watching = true
        a.lifecycleScope.launch(Dispatchers.IO) {
            while (models?.pull?.state == "running" && !a.isFinishing) {
                delay(2000)
                val m = runCatching { ServerAdmin.models() }.getOrNull() ?: continue
                withContext(Dispatchers.Main) { val before = models; models = m; if (before != m) redraw() }
            }
            watching = false
        }
    }

    private fun s(id: Int, vararg args: Any) = a.getString(id, *args)
    private fun hint(page: LinearLayout, text: String) =
        page.addView(Ui.text(a, text, Ui.T.SMALL, Ui.muted(a)).apply { setPadding(Ui.dp(a, 6), Ui.dp(a, 8), Ui.dp(a, 6), Ui.dp(a, 8)) })

    fun render(page: LinearLayout) {
        hint(page, s(R.string.airanis_server_hint))
        if (loading) { page.addView(Ui.group(a, Ui.listRow(a, s(R.string.airanis_loading))), Ui.lp()); return }
        if (models == null && groups == null && limits == null && state == null) {
            page.addView(Ui.group(a, Ui.listRow(a, failed ?: s(R.string.airanis_unavailable))), Ui.lp()); return
        }
        state?.let { stateRows(page, it) }
        care?.let { careRows(page, it) }
        models?.let { modelRows(page, it) }
        groups?.let { toolRows(page, it) }
        limits?.let { limitRows(page, it) }
    }

    /** Runs [call], says what was refused, and reads again what [again] reads. */
    private fun act(again: () -> Unit, call: () -> Unit) {
        a.lifecycleScope.launch(Dispatchers.IO) {
            val done = runCatching(call)
            runCatching(again)
            withContext(Dispatchers.Main) {
                done.onFailure { Toast.makeText(a, it.message ?: s(R.string.airanis_unavailable), Toast.LENGTH_LONG).show() }
                redraw(); watch(); follow()
            }
        }
    }
    private fun choose(title: String, choices: List<Pair<String, String>>, now: String, done: (String) -> Unit) =
        Sheet.show(a, title, choices.map { (value, label) -> Sheet.item(label, R.drawable.airanis_ic_check, active = value == now) { if (value != now) done(value) } })
    private fun backRow(run: () -> Unit) = Ui.listRow(a, s(R.string.airanis_server_back), color = Ui.accent(a), onClick = run)
    private fun field(param: String, label: Int, hint: String = "", value: String = "") =
        JSONObject().put("param", param).put("label", s(label)).put("hint", hint).put("value", value)

    // Its state -------------------------------------------------------------------------------------------------------

    /** What needs a look first; the rest behind one row. */
    private fun stateRows(page: LinearLayout, checks: List<ServerAdmin.Check>) {
        val (well, wrong) = checks.partition { it.state == "ok" }
        page.addView(Ui.section(a, s(R.string.airanis_state)))
        val rows = wrong.map { Ui.listRow(a, it.title + " · " + s(if (it.state == "bad") R.string.airanis_state_bad else R.string.airanis_state_warn), it.text,
            color = if (it.state == "bad") Ui.danger(a) else Ui.fg(a)) }.toMutableList()
        if (well.isNotEmpty()) rows += Ui.listRow(a, if (wrong.isEmpty()) s(R.string.airanis_state_all, well.size) else s(R.string.airanis_state_rest, well.size)) { allChecks = !allChecks; redraw() }
        if (allChecks) rows += well.map { Ui.listRow(a, it.title, it.text) }
        page.addView(Ui.group(a, *rows.toTypedArray()), Ui.lp())
    }

    // Models ----------------------------------------------------------------------------------------------------------

    private fun modelAct(call: () -> Unit) = act({ ServerAdmin.models()?.let { models = it } }, call)

    private fun modelRows(page: LinearLayout, m: Models) {
        val here = m.installed.associateBy { it.name }
        fun label(n: String) = n + (here[n]?.size?.takeIf { it > 0 }?.let { " (${Formatter.formatShortFileSize(a, it)})" } ?: "")
        fun put(default: String = m.default, offered: List<String> = m.offered, context: Int? = m.context) = modelAct { ServerAdmin.setModels(default, offered, context) }
        val names = (here.keys + m.offered).sorted()
        val rows = mutableListOf(
            Ui.listRow(a, s(R.string.airanis_server_default), m.default + if (here[m.default]?.tools == false) " · " + s(R.string.airanis_server_no_tools) else "") {
                choose(s(R.string.airanis_server_default), names.map { it to label(it) }, m.default) { put(default = it) }
            },
            Ui.listRow(a, s(R.string.airanis_server_offered), m.offered.joinToString(", ")) { offered(m, names, ::label) { put(offered = it) } })
        m.context?.let { now ->
            rows += Ui.listRow(a, s(R.string.airanis_server_context), "%,d · %s".format(now, s(R.string.airanis_server_context_hint))) {
                choose(s(R.string.airanis_server_context), (listOf(4096, 8192, 16384, 32768, 65536, 131072) + now).distinct().sorted().map { "$it" to "%,d".format(it) }, "$now") { put(context = it.toInt()) }
            }
        }
        if (m.canPull) rows += pullRow(m)
        if (m.changed) rows += backRow { modelAct { ServerAdmin.resetModels() } }
        page.addView(Ui.section(a, s(R.string.airanis_server_models)))
        if (!m.local) hint(page, s(R.string.airanis_server_remote))
        page.addView(Ui.group(a, *rows.toTypedArray()), Ui.lp())
    }

    private fun offered(m: Models, names: List<String>, label: (String) -> String, done: (List<String>) -> Unit) {
        if (m.installed.isEmpty()) {           // the server does not say what it has: names are typed
            Forms.ask(a, s(R.string.airanis_server_offered), listOf(field("names", R.string.airanis_server_names, value = m.offered.joinToString(", "))), JSONObject()) { f ->
                done(f.optString("names").split(",").map { it.trim() }.filter { it.isNotEmpty() })
            }
            return
        }
        val on = BooleanArray(names.size) { names[it] in m.offered }
        AlertDialog.Builder(a).setTitle(R.string.airanis_server_offered)
            .setMultiChoiceItems(names.map(label).toTypedArray(), on) { _, i, v -> on[i] = v }
            .setPositiveButton(android.R.string.ok) { _, _ -> done(names.filterIndexed { i, _ -> on[i] }) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun pullRow(m: Models) = m.pull.let { p ->
        if (p?.state == "running") Ui.listRow(a, s(R.string.airanis_server_pulling, p.name, p.percent), s(R.string.airanis_server_pull_stop)) { modelAct { ServerAdmin.stopPull() } }
        else Ui.listRow(a, s(R.string.airanis_server_pull), when (p?.state) {
            "done" -> s(R.string.airanis_server_pulled, p.name); "failed" -> p.error; else -> s(R.string.airanis_server_pull_hint) }) {
            Forms.ask(a, s(R.string.airanis_server_pull), listOf(field("name", R.string.airanis_server_pull_hint, "qwen3:8b")), JSONObject()) { f ->
                f.optString("name").takeIf { it.isNotBlank() }?.let { modelAct { ServerAdmin.pull(it) } }
            }
        }
    }

    // Tools -----------------------------------------------------------------------------------------------------------

    private val who = listOf("" to R.string.airanis_who_nobody, "admin" to R.string.airanis_who_admins, "user" to R.string.airanis_who_adults,
        "user,child" to R.string.airanis_who_adults_children, "child" to R.string.airanis_who_children)

    /** An administrator may use what adults may: "admin" beside "user" says nothing more. */
    private fun key(profiles: List<String>) = (if ("user" in profiles) profiles - "admin" else profiles).joinToString(",")
    private fun whoLabel(key: String) = who.firstOrNull { it.first == key }?.let { s(it.second) } ?: key.replace(",", ", ")
    private fun list(key: String) = key.split(",").filter { it.isNotEmpty() }
    private fun toolAct(call: () -> Unit) = act({ ServerAdmin.groups()?.let { groups = it } }, call)

    private fun toolRows(page: LinearLayout, all: List<Group>) {
        page.addView(Ui.section(a, s(R.string.airanis_server_tools)))
        hint(page, s(R.string.airanis_server_tools_hint))
        val known = listOf("general", "info", "media", "organisation", "communication")
        val by = all.groupBy { it.category }
        val order = known.filter { it in by } + by.keys.filter { it !in known && it != "other" }.sorted() + listOf("other").filter { it in by }
        for (cat in order) {
            val inside = by.getValue(cat)
            val rows = mutableListOf(Ui.listRow(a, (if (cat in open) "▾  " else "▸  ") + categoryLabel(cat),
                a.resources.getQuantityString(R.plurals.airanis_tools_count, inside.size, inside.size)) { if (!open.remove(cat)) open += cat; redraw() })
            if (cat in open) inside.forEach { g ->
                rows += Ui.listRow(a, g.label, whoLabel(key(g.profiles)) + " · " + (g.functions?.let { a.resources.getQuantityString(R.plurals.airanis_functions, it, it) }
                    ?: s(R.string.airanis_server_down)), if (g.profiles.isEmpty()) Ui.muted(a) else Ui.fg(a)) { group(g) }
            }
            page.addView(Ui.group(a, *rows.toTypedArray()), Ui.lp().apply { bottomMargin = Ui.dp(a, 10) })
        }
        page.addView(Ui.group(a, Ui.listRow(a, s(R.string.airanis_server_add), color = Ui.accent(a)) { add() }), Ui.lp())
    }

    private fun group(g: Group) {
        val now = key(g.profiles)
        val items = who.map { (k, label) -> Sheet.item(s(label), R.drawable.airanis_ic_check, active = k == now) { if (k != now) toolAct { ServerAdmin.allow(g.id, list(k)) } } }.toMutableList()
        if (g.added) items += Sheet.item(s(R.string.airanis_connection_remove), R.drawable.airanis_ic_delete, danger = true) {
            AlertDialog.Builder(a).setTitle(s(R.string.airanis_server_remove, g.label))
                .setPositiveButton(R.string.airanis_connection_remove) { _, _ -> toolAct { ServerAdmin.resetGroup(g.id) } }
                .setNegativeButton(android.R.string.cancel, null).show()
        } else if (g.changed) items += Sheet.item(s(R.string.airanis_server_back), R.drawable.airanis_ic_refresh) { toolAct { ServerAdmin.resetGroup(g.id) } }
        Sheet.show(a, g.label, items, g.description)
    }

    private fun choice(param: String, label: Int, choices: List<Pair<String, String>>, now: String) = JSONObject().put("param", param).put("label", s(label)).put("value", now)
        .put("choices", JSONArray(choices.map { (value, text) -> JSONObject().put("label", text).put("value", value) }))

    private fun add() {
        AlertDialog.Builder(a).setTitle(R.string.airanis_server_add).setMessage(R.string.airanis_server_add_hint)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.airanis_connection_go_on) { _, _ ->
                Forms.ask(a, s(R.string.airanis_server_add), listOf(field("url", R.string.airanis_connection_url, "http://127.0.0.1:8412/sse"), field("label", R.string.airanis_connection_name),
                    field("token", R.string.airanis_connection_key), choice("who", R.string.airanis_server_who, who.drop(1).map { it.first to s(it.second) }, "user")), JSONObject()) { f ->
                    val body = JSONObject().put("url", f.optString("url")).put("label", f.optString("label")).put("token", f.optString("token")).put("profiles", JSONArray(list(f.optString("who"))))
                    if (f.optString("url").isNotBlank()) toolAct { ServerAdmin.addServer(body) }
                }
            }.show()
    }

    // Limits ----------------------------------------------------------------------------------------------------------

    private val limitWho = listOf("" to R.string.airanis_limit_everyone, "user" to R.string.airanis_who_adults, "child" to R.string.airanis_limit_kids,
        "user,child" to R.string.airanis_who_adults_children, "admin" to R.string.airanis_who_admins)
    private fun limitAct(call: () -> Unit) = act({ ServerAdmin.limits()?.let { limits = it } }, call)
    private fun questions(l: Limits, r: Rule) = l.harness != null && r.route == l.harness && r.paths == ServerAdmin.QUESTIONS && r.methods == listOf("POST")
    private fun everything(r: Rule) = r.route.isEmpty() && r.paths.isEmpty() && r.methods.isEmpty()
    private fun about(l: Limits, r: Rule) = when {
        questions(l, r) -> s(R.string.airanis_limit_questions); everything(r) -> s(R.string.airanis_limit_everything)
        else -> (listOf(r.name, r.route) + r.paths).filter { it.isNotEmpty() }.joinToString(" ")
    }
    private fun limitWhoLabel(key: String) = limitWho.firstOrNull { it.first == key }?.let { s(it.second) } ?: key.replace(",", ", ")

    private fun limitRows(page: LinearLayout, l: Limits) {
        page.addView(Ui.section(a, s(R.string.airanis_server_limits)))
        hint(page, s(if (l.editable) R.string.airanis_server_limits_hint else R.string.airanis_server_limits_closed))
        val rows = l.rules.map { r ->
            val per = listOfNotNull(r.perMinute.takeIf { it > 0 }?.let { s(R.string.airanis_limit_per_minute, it) }, r.perDay.takeIf { it > 0 }?.let { s(R.string.airanis_limit_per_day, it) },
                r.perMonth.takeIf { it > 0 }?.let { s(R.string.airanis_limit_per_month, it) }).joinToString(", ")
            val title = "${about(l, r)} · ${limitWhoLabel(r.profiles.joinToString(","))}"
            Ui.listRow(a, title, per, onClick = if (!l.editable) null else ({
                Sheet.show(a, title, listOf(Sheet.item(s(R.string.airanis_limit_change), R.drawable.airanis_ic_edit) { edit(l, r) },
                    Sheet.item(s(R.string.airanis_connection_remove), R.drawable.airanis_ic_delete, danger = true) { limitAct { ServerAdmin.setLimits(l.rules - r) } }), per)
            }))
        }.toMutableList()
        if (rows.isEmpty()) rows += Ui.listRow(a, s(R.string.airanis_server_limits_none), color = Ui.muted(a))
        if (l.editable) rows += Ui.listRow(a, s(R.string.airanis_limit_add), color = Ui.accent(a)) { edit(l, null) }
        if (l.changed) rows += backRow { limitAct { ServerAdmin.resetLimits() } }
        page.addView(Ui.group(a, *rows.toTypedArray()), Ui.lp())
    }

    private fun edit(l: Limits, r: Rule?) {
        val kinds = listOfNotNull(l.harness?.let { "questions" to s(R.string.airanis_limit_questions) }, "everything" to s(R.string.airanis_limit_everything),
            r?.takeIf { !questions(l, it) && !everything(it) }?.let { "same" to about(l, it) })
        val kind = when { r == null -> kinds.first().first; questions(l, r) -> "questions"; everything(r) -> "everything"; else -> "same" }
        val now = r?.profiles?.joinToString(",").orEmpty()
        val people = limitWho.map { it.first to s(it.second) } + listOfNotNull((now to limitWhoLabel(now)).takeIf { p -> limitWho.none { it.first == p.first } })
        fun number(param: String, label: Int, n: Int?) = field(param, label, "0", n?.takeIf { it > 0 }?.toString().orEmpty())
        Forms.ask(a, s(if (r == null) R.string.airanis_limit_add else R.string.airanis_limit_change), listOf(choice("what", R.string.airanis_limit_what, kinds, kind), choice("who", R.string.airanis_limit_who, people, now),
            number("minute", R.string.airanis_limit_minute, r?.perMinute), number("day", R.string.airanis_limit_day, r?.perDay), number("month", R.string.airanis_limit_month, r?.perMonth)), JSONObject()) { f ->
            val rule = rule(l, r, kind, f)
            if (rule == null) Toast.makeText(a, R.string.airanis_limit_need, Toast.LENGTH_LONG).show()
            else limitAct { ServerAdmin.setLimits(if (r == null) l.rules + rule else l.rules.map { if (it === r) rule else it }) }
        }
    }

    /** What was typed as a rule, null without a number. The same rule keeps its name, so that its counts go on. */
    internal fun rule(l: Limits, r: Rule?, kind: String, f: JSONObject): Rule? {
        fun n(key: String) = f.optString(key).trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
        val what = f.optString("what"); val profiles = list(f.optString("who"))
        if (n("minute") + n("day").toLong() + n("month") == 0L) return null
        val name = r?.name?.takeIf { what == kind && profiles == r.profiles }.orEmpty()
        return when (what) {
            "questions" -> Rule(name, l.harness.orEmpty(), ServerAdmin.QUESTIONS, listOf("POST"), profiles, n("minute"), n("day"), n("month"))
            "same" -> r!!.copy(name = name, profiles = profiles, perMinute = n("minute"), perDay = n("day"), perMonth = n("month"))
            else -> Rule(name, "", emptyList(), emptyList(), profiles, n("minute"), n("day"), n("month"))
        }
    }
}
