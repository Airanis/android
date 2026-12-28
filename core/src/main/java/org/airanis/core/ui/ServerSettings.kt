package org.airanis.core.ui

import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.R
import org.airanis.core.ServerPanel
import org.airanis.core.ServerWake
import org.json.JSONObject

/** The tab of Settings the server describes ([ServerPanel]); [changed] redraws the page when something new came. */
class ServerSettingsPanel(private val host: AppCompatActivity, private val visible: () -> Boolean, private val changed: () -> Unit) {
    private var panel: JSONObject? = null
    private var failed = false
    private var loading = false
    private val notes = mutableMapOf<String, String>()     // row id → what the phone did (a wake sent…)
    private val waking = mutableMapOf<String, String>()    // wake row id → "busy" while waiting, "error" after 3 min
    private val main = Handler(Looper.getMainLooper())

    fun load() {
        if (loading) return
        loading = true
        if (panel == null) panel = ServerPanel.cached(host)
        host.lifecycleScope.launch(Dispatchers.IO) {
            val fresh = runCatching { ServerPanel.load(host) }.getOrNull()
            withContext(Dispatchers.Main) {
                loading = false
                failed = fresh == null
                if (fresh != null) panel = fresh
                if (visible()) changed()
                val again = fresh?.optInt("refresh") ?: 0
                if (again > 0) main.postDelayed({ if (visible()) load() }, again * 1000L)
            }
        }
    }

    fun render(page: LinearLayout) {
        val c = host
        val p = panel
        if (p == null) {
            page.addView(Ui.group(c, Ui.listRow(c, c.getString(if (failed) R.string.airanis_unavailable else R.string.airanis_loading))), Ui.lp())
            return
        }
        if (failed) page.addView(Ui.text(c, c.getString(R.string.airanis_server_panel_offline), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), Ui.dp(c, 12), Ui.dp(c, 6), 0) })
        val sections = p.optJSONArray("sections") ?: return
        for (i in 0 until sections.length()) {
            val s = sections.optJSONObject(i) ?: continue
            page.addView(Ui.section(c, s.optString("title")))
            s.optString("text").takeIf { it.isNotBlank() }?.let {
                page.addView(Ui.text(c, it, Ui.T.SMALL, Ui.muted(c)).apply { setPadding(Ui.dp(c, 6), 0, Ui.dp(c, 6), Ui.dp(c, 8)) })
            }
            val rows = s.optJSONArray("rows") ?: continue
            val views = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.map(::row)
            if (views.isNotEmpty()) page.addView(Ui.group(c, *views.toTypedArray()), Ui.lp())
        }
    }

    private fun row(r: JSONObject): View {
        val c = host
        val id = r.optString("id")
        val action = r.optJSONObject("action")
        val wake = r.optJSONObject("wake")
        r.optJSONObject("choice")?.let { return choice(r, it) }
        // A "wake" row stands for the server itself: the phone knows its state best. It answers (a fresh panel): on,
        // unless the server says otherwise; it does not: asleep or unreachable, or failing to wake. Other rows read
        // from the last panel kept are stale: no state shown.
        val state = when {
            wake != null && waking[id] != null -> waking[id]!!
            wake != null && failed -> ""
            wake != null -> r.optString("state").ifBlank { "ok" }
            failed -> ""
            else -> r.optString("state")
        }
        val serverSubtitle = if (wake != null && failed) c.getString(R.string.airanis_wake_asleep) else r.optString("subtitle")
        val subtitle = listOf(serverSubtitle, notes[id].orEmpty(),
            action?.optString("label")?.takeIf { it.isNotBlank() && state != "busy" }?.let { "› $it" }.orEmpty())
            .filter(String::isNotBlank).joinToString(" · ")
        val color = when (state) { "error" -> Ui.danger(c); "busy" -> Ui.muted(c); else -> Ui.fg(c) }
        val onClick: (() -> Unit)? = when {
            wake != null -> { -> wake(id, wake) }
            action != null -> { -> act(action) }
            else -> null
        }
        val line = Ui.listRow(c, r.optString("title"), subtitle, color, onClick)
        if (!r.has("state") && wake == null) return line
        // The status dot: on (green), under way (amber), failed (red), asleep or unknown (grey).
        val dot = when (state) { "ok" -> Ui.ok(c); "busy" -> Ui.busy(c); "error" -> Ui.danger(c); else -> Ui.muted(c) }
        return Ui.row(c).apply {
            setPadding(Ui.dp(c, 16), 0, 0, 0)
            addView(View(c).apply { background = Ui.oval(dot) }, LinearLayout.LayoutParams(Ui.dp(c, 10), Ui.dp(c, 10)))
            addView(line.apply { setPadding(Ui.dp(c, 12), paddingTop, paddingRight, paddingBottom) }, LinearLayout.LayoutParams(0, -2, 1f))
            if (onClick != null) { background = Ui.ripple(); setOnClickListener { onClick() }; line.isClickable = false; line.background = null }
        }
    }

    /** A row whose value is chosen in a menu; the one in use is written under its title. Not to be changed offline. */
    private fun choice(r: JSONObject, ch: JSONObject): View {
        val c = host
        val options = ch.optJSONArray("options")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
        val now = options.firstOrNull { it.optString("id") == ch.optString("value") }?.optString("label").orEmpty()
        lateinit var line: View
        val open: (() -> Unit)? = if (failed || options.isEmpty()) null else { ->
            PopupMenu(c, line).apply {
                options.forEachIndexed { i, o -> menu.add(1, i, i, o.optString("label")).isChecked = o.optString("id") == ch.optString("value") }
                menu.setGroupCheckable(1, true, true)
                setOnMenuItemClickListener { m ->
                    val id = options[m.itemId].optString("id")
                    if (id != ch.optString("value")) send(ch.optString("post"), JSONObject().put("value", id))
                    true
                }
            }.show()
        }
        line = Ui.listRow(c, r.optString("title"), listOf("$now ▾", r.optString("subtitle")).filter(String::isNotBlank).joinToString("\n"), onClick = open)
        return line
    }

    private fun send(post: String, body: JSONObject = JSONObject()) {
        host.lifecycleScope.launch(Dispatchers.IO) {
            val ok = runCatching { ServerPanel.act(post, body) }.isSuccess
            withContext(Dispatchers.Main) {
                if (!ok) Notice.makeText(host, R.string.airanis_unavailable, Toast.LENGTH_LONG).show()
                load()
            }
        }
    }

    private fun act(action: JSONObject) {
        val go = { send(action.optString("post")) }
        val confirm = action.optString("confirm")
        if (confirm.isBlank()) go()
        else Popup(host).setMessage(confirm).setPositiveButton(action.optString("label").ifBlank { "OK" }) { _, _ -> go() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /** Sends the packet, then reads the panel every 5 s for up to 3 min: the server answers once it is awake. */
    private fun wake(id: String, w: JSONObject) {
        val lan = w.optJSONArray("lan")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        host.lifecycleScope.launch(Dispatchers.IO) {
            val sent = ServerWake.send(host, w.optString("mac"), lan)
            withContext(Dispatchers.Main) {
                notes[id] = host.getString(if (sent) R.string.airanis_wake_sent else R.string.airanis_wake_no_network)
                if (sent) waking[id] = "busy" else waking[id] = "error"
                changed()
            }
            if (!sent) return@launch
            val end = System.currentTimeMillis() + 180_000
            while (System.currentTimeMillis() < end) {
                Thread.sleep(5_000)
                if (runCatching { ServerPanel.load(host) }.isSuccess) {
                    withContext(Dispatchers.Main) {
                        notes[id] = host.getString(R.string.airanis_wake_done); waking.remove(id); failed = false; panel = ServerPanel.cached(host); changed()
                    }
                    return@launch
                }
            }
            withContext(Dispatchers.Main) { notes[id] = host.getString(R.string.airanis_wake_timeout); waking[id] = "error"; changed() }
        }
    }
}
