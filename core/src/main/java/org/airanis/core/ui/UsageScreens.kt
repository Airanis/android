package org.airanis.core.ui

import android.os.Bundle
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.Auth
import org.airanis.core.Background
import org.airanis.core.R
import org.airanis.core.SyncHealth
import org.airanis.core.UsageApi
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat

/**
 * Usage of the assistant over a day, 7, 30 or 90 days, from the harness's log (Settings › Usage, or on its own):
 * - Summary: answers, tokens, the model's time, time to the first word; by day, model, project and origin;
 * - Tools: each tool (built-in or MCP) with its calls, failures, mean and 95th-percentile time, last use; groups
 *   never called over the period;
 * - Mini-apps: answers and tool calls each mini-app made;
 * - Accounts (administrators): answers, failures, mean time and last activity of each account.
 * Metadata only: the log never holds what was said.
 */
class UsagePanel(private val host: AppCompatActivity) {
    val view: LinearLayout = Ui.column(host)
    private var days = 30
    private var everyone = false
    private var part = "summary"
    private var data: JSONObject? = null
    private var failed = false
    private var names: Map<String, String> = emptyMap()      // mini-app id → its name
    private val admin get() = Auth(host).profile?.profile == "admin"

    private fun s(id: Int, vararg args: Any) = host.getString(id, *args)
    private fun q(id: Int, n: Int) = host.resources.getQuantityString(id, n, n)

    /** Reads the log for the period chosen, then draws. */
    fun load() {
        data = null; failed = false; draw()
        host.lifecycleScope.launch(Dispatchers.IO) {
            val got = runCatching { UsageApi.summary(days, everyone) }.getOrNull()
            if (names.isEmpty()) names = runCatching { MiniApps.available(host).associate { it.id to it.label.toString() } }.getOrDefault(emptyMap()) +
                org.airanis.core.Airanis.miniApps.associate { it.id to it.label.toString() }
            withContext(Dispatchers.Main) { data = got; failed = got == null; draw() }
        }
    }

    private fun draw() {
        val c = host
        view.removeAllViews()
        val parts = listOfNotNull("summary" to R.string.airanis_usage_summary, "tools" to R.string.airanis_usage_by_tool,
            "miniapps" to R.string.airanis_mini_apps, if (admin) "accounts" to R.string.airanis_usage_by_user else null)
        chips(parts.map { (k, label) -> Triple(s(label), part == k) {
            if (part != k) { part = k; if (k == "accounts" && !everyone) { everyone = true; load() } else draw() }
        } })
        chips(listOf(1, 7, 30, 90).map { d -> Triple(if (d == 1) s(R.string.airanis_usage_day) else s(R.string.airanis_usage_days, d), d == days) {
            days = d; load()
        } } + if (admin && part != "accounts") listOf(Triple(s(R.string.airanis_usage_everyone), everyone) { everyone = !everyone; load() }) else emptyList())
        val d = data
        when {
            failed -> view.addView(Ui.group(c, Ui.listRow(c, s(R.string.airanis_unavailable))), Ui.lp())
            d == null -> view.addView(Ui.group(c, Ui.listRow(c, s(R.string.airanis_loading))), Ui.lp())
            else -> when (part) {
                "tools" -> tools(d)
                "miniapps" -> miniApps(d)
                "accounts" -> accounts(d)
                else -> summary(d)
            }
        }
        view.addView(Ui.text(c, s(R.string.airanis_usage_private), Ui.T.CAPTION, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 20), Ui.dp(c, 12), Ui.dp(c, 20), Ui.dp(c, 24))
        })
    }

    private fun chips(items: List<Triple<String, Boolean, () -> Unit>>) {
        val c = host
        val row = Ui.row(c).apply { setPadding(Ui.dp(c, 4), Ui.dp(c, 8), Ui.dp(c, 4), Ui.dp(c, 4)) }
        for ((label, on, act) in items) row.addView(Ui.chip(c, label, on, act), Ui.lp(-2).apply { marginEnd = Ui.dp(c, 8) })
        view.addView(HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(row) }, Ui.lp())
    }

    private fun section(title: String, rows: List<View>) {
        if (rows.isEmpty()) return
        view.addView(Ui.section(host, title))
        view.addView(Ui.group(host, *rows.toTypedArray()), Ui.lp())
    }

    private fun n(v: Long) = NumberFormat.getIntegerInstance().format(v)

    /** 12 345 → "12 k", 3 456 789 → "3,5 M". */
    private fun short(v: Long) = when {
        v >= 1_000_000 -> String.format("%.1f M", v / 1e6)
        v >= 10_000 -> "${v / 1000} k"
        else -> n(v)
    }

    private fun duration(seconds: Double) = when {
        seconds < 60 -> s(R.string.airanis_usage_seconds, seconds.toInt())
        seconds < 3600 -> s(R.string.airanis_usage_minutes, (seconds / 60).toInt())
        else -> s(R.string.airanis_usage_hours, seconds / 3600)
    }

    private fun ms(v: Long) = if (v < 1000) "$v ms" else String.format("%.1f s", v / 1000.0)

    private fun ago(ts: Long) = DateUtils.getRelativeTimeSpanString(ts * 1000, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()

    private fun line(b: JSONObject) = listOfNotNull(
        q(R.plurals.airanis_usage_answers, b.optInt("answers")),
        s(R.string.airanis_usage_line, short(b.optLong("prompt_tokens") + b.optLong("output_tokens")), duration(b.optDouble("seconds", 0.0))),
        b.optInt("failed").takeIf { it > 0 }?.let { q(R.plurals.airanis_usage_failed, it) }).joinToString(" · ")

    private fun list(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }

    /** Big figures, two by two. */
    private fun tiles(items: List<Triple<String, String, String>>) {
        val c = host
        items.chunked(2).forEach { pair ->
            val row = Ui.row(c).apply { gravity = Gravity.TOP; setPadding(0, Ui.dp(c, 10), 0, 0) }
            pair.forEachIndexed { i, (label, value, sub) ->
                row.addView(Ui.column(c).apply {
                    background = Ui.round(Ui.surface(c), 16f, c)
                    setPadding(Ui.dp(c, 14), Ui.dp(c, 12), Ui.dp(c, 14), Ui.dp(c, 12))
                    addView(Ui.text(c, label, Ui.T.CAPTION, Ui.muted(c), 1))
                    addView(Ui.text(c, value, Ui.T.TITLE, Ui.fg(c), 1).apply { setPadding(0, Ui.dp(c, 2), 0, Ui.dp(c, 2)) })
                    addView(Ui.text(c, sub, Ui.T.CAPTION, Ui.muted(c), 2))
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply { if (i == 0) marginEnd = Ui.dp(c, 10) })
            }
            if (pair.size == 1) row.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f))
            view.addView(row, Ui.lp())
        }
    }

    private fun summary(d: JSONObject) {
        val t = d.optJSONObject("total") ?: JSONObject()
        val answers = t.optInt("answers")
        if (answers == 0 && t.optInt("tool_calls") == 0) {
            view.addView(Ui.group(host, Ui.listRow(host, s(R.string.airanis_usage_nothing))), Ui.lp()); return
        }
        val read = t.optLong("prompt_tokens"); val written = t.optLong("output_tokens")
        fun opt(k: String) = if (t.isNull(k) || !t.has(k)) null else t.optLong(k)
        tiles(listOf(
            Triple(s(R.string.airanis_usage_tokens), short(read + written), s(R.string.airanis_usage_tokens_detail, short(read), short(written))),
            Triple(s(R.string.airanis_usage_model_time), duration(t.optDouble("seconds", 0.0)),
                opt("avg_ms")?.let { s(R.string.airanis_usage_per_answer, ms(it)) } ?: ""),
            Triple(s(R.string.airanis_usage_first_word), opt("avg_ttft_ms")?.let(::ms) ?: "—",
                opt("p90_ttft_ms")?.let { s(R.string.airanis_usage_p90, ms(it)) } ?: s(R.string.airanis_usage_mean)),
            Triple(s(R.string.airanis_usage_answers_title), n(answers.toLong()), listOfNotNull(
                q(R.plurals.airanis_usage_tool_calls, t.optInt("tool_calls")),
                t.optInt("failed").takeIf { it > 0 }?.let { q(R.plurals.airanis_usage_failed, it) }).joinToString(" · ")),
        ))
        val daily = list(d.optJSONArray("daily"))
        if (days > 1 && daily.isNotEmpty()) {
            view.addView(Ui.section(host, s(R.string.airanis_usage_by_day)))
            view.addView(Ui.group(host, chart(daily)), Ui.lp())
        }
        section(s(R.string.airanis_usage_by_model), list(d.optJSONArray("models")).take(12).map { Ui.listRow(host, it.optString("name").ifBlank { "?" }, line(it)) })
        val projects = org.airanis.core.ProjectStore(host)
        section(s(R.string.airanis_usage_by_project), list(d.optJSONArray("projects")).take(12).map {
            val id = it.optString("name")
            val name = if (id.isBlank()) s(R.string.airanis_usage_no_project) else projects.project(id)?.name ?: s(R.string.airanis_usage_project_gone)
            Ui.listRow(host, name, line(it))
        })
        section(s(R.string.airanis_usage_by_origin), list(d.optJSONArray("provenances")).take(12).map { Ui.listRow(host, origin(it.optString("name")), line(it)) })
    }

    private fun tools(d: JSONObject) {
        val c = host
        val stats = list(d.optJSONArray("tool_stats"))
        if (stats.isEmpty()) view.addView(Ui.group(c, Ui.listRow(c, s(R.string.airanis_usage_no_tools))), Ui.lp())
        section(s(R.string.airanis_usage_by_group), list(d.optJSONArray("groups")).take(30).map {
            Ui.listRow(c, it.optString("name"), listOfNotNull(q(R.plurals.airanis_usage_tool_calls, it.optInt("calls")),
                it.optInt("failed").takeIf { f -> f > 0 }?.let { f -> q(R.plurals.airanis_usage_failed, f) }).joinToString(" · "),
                if (failing(it)) Ui.danger(c) else Ui.fg(c))
        })
        section(s(R.string.airanis_usage_each_tool), stats.take(60).map {
            val sub = listOfNotNull(q(R.plurals.airanis_usage_tool_calls, it.optInt("calls")),
                it.optInt("failed").takeIf { f -> f > 0 }?.let { f -> q(R.plurals.airanis_usage_failed, f) },
                s(R.string.airanis_usage_mean_time, ms(it.optLong("avg_ms"))),
                if (it.isNull("p95_ms")) null else s(R.string.airanis_usage_p95, ms(it.optLong("p95_ms"))),
                ago(it.optLong("last"))).joinToString(" · ")
            Ui.listRow(c, it.optString("group") + " · " + it.optString("tool"), sub, if (failing(it)) Ui.danger(c) else Ui.fg(c))
        })
        val unused = d.optJSONArray("unused_groups")
        if (unused != null && unused.length() > 0) {
            view.addView(Ui.section(c, s(R.string.airanis_usage_unused)))
            view.addView(Ui.group(c, Ui.listRow(c, (0 until unused.length()).joinToString(", ") { unused.optString(it) },
                s(R.string.airanis_usage_unused_hint, days))), Ui.lp())
        }
    }

    /** A tool or group that fails a quarter of the time or more: shown in red. */
    private fun failing(j: JSONObject) = j.optInt("calls") > 0 && j.optInt("failed") * 4 >= j.optInt("calls")

    private fun miniApps(d: JSONObject) {
        val apps = list(d.optJSONArray("miniapps"))
        if (apps.isEmpty()) { view.addView(Ui.group(host, Ui.listRow(host, s(R.string.airanis_usage_no_miniapps))), Ui.lp()); return }
        section(s(R.string.airanis_mini_apps), apps.map {
            val id = it.optString("name")
            Ui.listRow(host, names[id] ?: id.ifBlank { s(R.string.airanis_usage_miniapp_unknown) }, listOfNotNull(
                it.optInt("answers").takeIf { a -> a > 0 }?.let { _ -> line(it) },
                it.optInt("tool_calls").takeIf { k -> k > 0 }?.let { k -> q(R.plurals.airanis_usage_tool_calls, k) }).joinToString(" · "))
        })
    }

    private fun accounts(d: JSONObject) {
        val users = list(d.optJSONArray("users"))
        if (users.isEmpty()) { view.addView(Ui.group(host, Ui.listRow(host, s(R.string.airanis_usage_nothing))), Ui.lp()); return }
        section(s(R.string.airanis_usage_by_user), users.map {
            val answers = it.optInt("answers").coerceAtLeast(1)
            Ui.listRow(host, it.optString("name").substringAfter(':'), listOfNotNull(line(it),
                s(R.string.airanis_usage_per_answer, ms((it.optDouble("seconds", 0.0) * 1000 / answers).toLong())),
                it.optLong("last").takeIf { l -> l > 0 }?.let(::ago)).joinToString(" · "))
        })
    }

    private fun origin(p: String): String {
        if (p == "miniapp" || p.startsWith("miniapp:")) return s(R.string.airanis_usage_origin_miniapp, names[p.substringAfter(':', "")] ?: p.substringAfter(':', "").ifBlank { "?" })
        return when (p) {
            "android", "chat", "" -> s(R.string.airanis_usage_origin_chat)
            "voice" -> s(R.string.airanis_usage_origin_voice)
            "capture" -> s(R.string.airanis_usage_origin_capture)
            "scheduler" -> s(R.string.airanis_usage_origin_scheduler)
            "agent" -> s(R.string.airanis_usage_origin_agent)
            else -> p
        }
    }

    /** Answers per day, as bars (the highest day fills the width). */
    private fun chart(daily: List<JSONObject>): View {
        val c = host
        val box = Ui.column(c).apply { setPadding(Ui.dp(c, 16), Ui.dp(c, 12), Ui.dp(c, 16), Ui.dp(c, 12)) }
        val top = daily.maxOf { it.optInt("answers") }.coerceAtLeast(1)
        for (d in daily.takeLast(31)) {
            val day = d.optString("day"); val answers = d.optInt("answers")
            val row = Ui.row(c).apply { setPadding(0, Ui.dp(c, 2), 0, Ui.dp(c, 2)) }
            row.addView(Ui.text(c, if (day.length >= 10) day.substring(8, 10) + "/" + day.substring(5, 7) else day, Ui.T.CAPTION, Ui.muted(c), 1),
                LinearLayout.LayoutParams(Ui.dp(c, 48), LinearLayout.LayoutParams.WRAP_CONTENT))
            row.addView(View(c).apply { background = Ui.round(Ui.accent(c), 3f, c) }, LinearLayout.LayoutParams(0, Ui.dp(c, 10), answers.toFloat()))
            row.addView(View(c), LinearLayout.LayoutParams(0, Ui.dp(c, 10), (top - answers).toFloat() + 0.001f))
            row.addView(Ui.text(c, answers.toString(), Ui.T.CAPTION, Ui.muted(c), 1).apply { setPadding(Ui.dp(c, 8), 0, 0, 0) },
                LinearLayout.LayoutParams(Ui.dp(c, 40), LinearLayout.LayoutParams.WRAP_CONTENT))
            box.addView(row, Ui.lp())
        }
        return box
    }
}

/** The usage panel on its own screen. */
class UsageActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_usage)))
        val panel = UsagePanel(this)
        page.addView(panel.view, Ui.lp())
        panel.load()
    }

    companion object {
        /** The "Sync" row's subtitle: nothing waiting, or what is. */
        fun syncLabel(a: AppCompatActivity): String {
            val r = SyncHealth.report(a)
            val parts = mutableListOf<String>()
            if (r.offline) parts += a.getString(R.string.airanis_sync_offline)
            if (r.pending > 0) parts += a.resources.getQuantityString(R.plurals.airanis_sync_pending, r.pending, r.pending)
            if (r.outbox > 0) parts += a.resources.getQuantityString(R.plurals.airanis_sync_outbox, r.outbox, r.outbox)
            if (r.lastError > r.lastOk) parts += a.getString(R.string.airanis_sync_error)
            if (parts.isEmpty()) parts += if (r.lastOk > 0) a.getString(R.string.airanis_sync_ok,
                DateUtils.getRelativeTimeSpanString(r.lastOk, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)) else a.getString(R.string.airanis_sync_never)
            return parts.joinToString(" · ")
        }

        /** Details, and a sync now. */
        fun syncDialog(a: AppCompatActivity, done: () -> Unit) {
            val r = SyncHealth.report(a)
            val text = syncLabel(a) + if (r.lastError > r.lastOk && r.error.isNotBlank()) "\n\n" + r.error else ""
            AlertDialog.Builder(a).setTitle(R.string.airanis_sync).setMessage(text)
                .setPositiveButton(R.string.airanis_sync_now) { _, _ ->
                    a.lifecycleScope.launch(Dispatchers.IO) { Background.syncAll(a); withContext(Dispatchers.Main) { done() } }
                }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
    }
}
