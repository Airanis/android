package org.airanis.core.ui

import android.content.Intent
import android.net.Uri
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.ConnectionsApi
import org.airanis.core.ConnectionsApi.Connection
import org.airanis.core.R
import org.json.JSONObject

/**
 * Settings › Tools › Connections: the MCP servers a person adds for themselves. Nothing is shown when the server does not
 * offer it. A service that wants a sign-in opens its page in the browser; the state is read again when the person comes
 * back. [redraw] when something changed; its argument: the tools changed too.
 */
class ConnectionsPanel(private val a: AppCompatActivity, private val redraw: (Boolean) -> Unit) {
    private var listing: ConnectionsApi.Listing? = null
    private var busy = false

    /** Read again, for a moment while a sign-in is waited for. */
    fun load() {
        a.lifecycleScope.launch(Dispatchers.IO) {
            var before: ConnectionsApi.Listing?
            for (attempt in 0 until 5) {
                val got = runCatching { ConnectionsApi.list() }.getOrNull() ?: return@launch
                withContext(Dispatchers.Main) {
                    before = listing; listing = got
                    if (before != got) redraw(before != null)
                }
                if (got.items.none { it.waiting }) return@launch
                delay(2000)
            }
        }
    }

    internal fun show(l: ConnectionsApi.Listing) { listing = l }

    fun render(page: LinearLayout) {
        val l = listing ?: return
        page.addView(Ui.section(a, a.getString(R.string.airanis_connections)))
        page.addView(Ui.text(a, a.getString(R.string.airanis_connections_hint), Ui.T.SMALL, Ui.muted(a)).apply { setPadding(Ui.dp(a, 6), 0, Ui.dp(a, 6), Ui.dp(a, 8)) })
        page.addView(Ui.group(a, *(l.items.map { c -> Ui.listRow(a, c.label, about(c)) { open(c) } } +
            Ui.listRow(a, a.getString(if (busy) R.string.airanis_connection_working else R.string.airanis_connection_add), color = Ui.accent(a)) { if (!busy) add(l.signIn) }).toTypedArray()), Ui.lp())
    }

    private fun about(c: Connection) = when {
        c.state == "connected" -> a.resources.getQuantityString(R.plurals.airanis_connection_tools, c.tools.size, c.tools.size)
        c.state == "failed" -> c.error
        c.waiting -> a.getString(R.string.airanis_connection_waiting)
        else -> a.getString(R.string.airanis_connection_signed_out)
    } + " · " + (Uri.parse(c.url).host ?: "")

    private fun open(c: Connection) {
        val items = mutableListOf<Sheet.Item>()
        if (c.state != "connected") items += Sheet.item(a.getString(R.string.airanis_connection_again), R.drawable.airanis_ic_refresh) { act { ConnectionsApi.again(c.id) } }
        items += Sheet.item(a.getString(R.string.airanis_connection_remove), R.drawable.airanis_ic_delete, danger = true) {
            AlertDialog.Builder(a).setTitle(c.label).setMessage(R.string.airanis_connection_remove_hint)
                .setPositiveButton(R.string.airanis_connection_remove) { _, _ -> act { ConnectionsApi.remove(c.id); null } }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
        Sheet.show(a, c.label, items, c.tools.joinToString(", ").take(300))
    }

    private fun add(signIn: Boolean) {
        fun field(param: String, label: Int, hint: String = "") = JSONObject().put("param", param).put("label", a.getString(label)).put("hint", hint)
        val fields = listOf(field("url", R.string.airanis_connection_url, "https://mcp.example.org/mcp"), field("label", R.string.airanis_connection_name),
            field("token", R.string.airanis_connection_key)) +
            if (signIn) listOf(field("client_id", R.string.airanis_connection_client), field("client_secret", R.string.airanis_connection_secret)) else emptyList()
        AlertDialog.Builder(a).setTitle(R.string.airanis_connection_add).setMessage(R.string.airanis_connection_warning)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.airanis_connection_go_on) { _, _ ->
                Forms.ask(a, a.getString(R.string.airanis_connection_add), fields, JSONObject()) { form ->
                    if (form.optString("url").isNotBlank()) act { ConnectionsApi.add(form) }
                }
            }.show()
    }

    /** Runs [call]; opens the service's sign-in page when it gives one. What was refused is said. */
    private fun act(call: () -> Connection?) {
        busy = true; redraw(false)
        a.lifecycleScope.launch(Dispatchers.IO) {
            val done = runCatching(call)
            withContext(Dispatchers.Main) {
                busy = false
                if (a.isFinishing) return@withContext
                done.onFailure { Toast.makeText(a, it.message ?: a.getString(R.string.airanis_unavailable), Toast.LENGTH_LONG).show() }
                redraw(true)
                // https only: the address comes from the service.
                done.getOrNull()?.authorize?.takeIf { it.startsWith("https://") }?.let { page ->
                    runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) }
                }
                load()
            }
        }
    }
}
