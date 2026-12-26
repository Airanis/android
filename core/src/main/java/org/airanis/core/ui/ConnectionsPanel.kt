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
import org.airanis.core.Airanis
import org.airanis.core.CloudApi
import org.airanis.core.ConnectionsApi
import org.airanis.core.ConnectionsApi.Connection
import org.airanis.core.McpClient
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
    private val local get() = Airanis.config.local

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
        val l = listing ?: (if (local) ConnectionsApi.list() else null) ?: return
        page.addView(Ui.section(a, a.getString(R.string.airanis_connections)))
        page.addView(Ui.text(a, a.getString(if (local) R.string.airanis_connections_hint_local else R.string.airanis_connections_hint), Ui.T.SMALL, Ui.muted(a)).apply { setPadding(Ui.dp(a, 6), 0, Ui.dp(a, 6), Ui.dp(a, 8)) })
        page.addView(Ui.group(a, *(l.items.map { c -> Ui.listRow(a, c.label, about(c)) { open(c) } } +
            Ui.listRow(a, a.getString(if (busy) R.string.airanis_connection_working else R.string.airanis_connection_add), color = Ui.accent(a)) { if (!busy) choose(l) }).toTypedArray()), Ui.lp())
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
        // Without a server the names hidden from the model stay hidden from the service too, unless the person says so.
        if (local) items += Sheet.item(a.getString(R.string.airanis_connection_real, c.label), R.drawable.airanis_ic_person, active = c.real) {
            if (c.real) act { McpClient.setReal(a, c.id, false); null }
            else AlertDialog.Builder(a).setMessage(a.getString(R.string.airanis_connection_real_confirm, c.label))
                .setPositiveButton(R.string.airanis_connection_real_do) { _, _ -> act { McpClient.setReal(a, c.id, true); null } }.setNegativeButton(android.R.string.cancel, null).show()
        }
        items += Sheet.item(a.getString(R.string.airanis_connection_remove), R.drawable.airanis_ic_delete, danger = true) {
            AlertDialog.Builder(a).setTitle(c.label).setMessage(if (local) R.string.airanis_connection_remove_local else R.string.airanis_connection_remove_hint)
                .setPositiveButton(R.string.airanis_connection_remove) { _, _ -> act { ConnectionsApi.remove(c.id); null } }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
        Sheet.show(a, c.label, items, c.tools.joinToString(", ").take(300))
    }

    /** The known services not added yet, and any other by its address. */
    private fun choose(l: ConnectionsApi.Listing) {
        val known = ConnectionsApi.known(a).filter { k -> (l.signIn || !k.signIn || k.key.isNotEmpty()) && l.items.none { it.url == k.url } }
        Sheet.show(a, a.getString(R.string.airanis_connection_add), listOf(Sheet.item(a.getString(R.string.airanis_connector_other), R.drawable.airanis_ic_add) { add(l.signIn) }) +
            known.map { k -> Sheet.item("${k.label} · ${k.text}", R.drawable.airanis_ic_share) { connect(k) } }, a.getString(R.string.airanis_connectors_hint))
    }

    private fun connect(k: ConnectionsApi.Known) {
        AlertDialog.Builder(a).setTitle(k.label).setMessage(Uri.parse(k.url).host + "\n\n" + a.getString(if (local) R.string.airanis_connection_warning_local else R.string.airanis_connection_warning) +
            when { k.key.isNotEmpty() -> "\n\n" + a.getString(R.string.airanis_connector_key_hint); k.signIn -> "\n\n" + a.getString(R.string.airanis_connector_account); else -> "" })
            .apply { if (k.key.isNotEmpty()) setNeutralButton(R.string.airanis_connector_key_get) { _, _ -> runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(k.key))) } } }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.airanis_connection_go_on) { _, _ ->
                val body = JSONObject().put("url", k.url).put("label", k.label)
                if (k.key.isEmpty()) act { ConnectionsApi.add(body) }
                else Forms.ask(a, k.label, listOf(JSONObject().put("param", "token").put("label", a.getString(R.string.airanis_connection_key)).put("hint", "")), JSONObject()) { form ->
                    if (form.optString("token").isNotBlank()) act { ConnectionsApi.add(body.put("token", form.optString("token").trim())) }
                }
            }.show()
    }

    private fun add(signIn: Boolean) {
        fun field(param: String, label: Int, hint: String = "") = JSONObject().put("param", param).put("label", a.getString(label)).put("hint", hint)
        val fields = listOf(field("url", R.string.airanis_connection_url, "https://mcp.example.org/mcp"), field("label", R.string.airanis_connection_name),
            field("token", R.string.airanis_connection_key)) +
            if (signIn) listOf(field("client_id", R.string.airanis_connection_client, if (local) a.getString(R.string.airanis_connection_redirect, McpClient.REDIRECT) else ""), field("client_secret", R.string.airanis_connection_secret)) else emptyList()
        AlertDialog.Builder(a).setTitle(R.string.airanis_connection_add).setMessage(if (local) R.string.airanis_connection_warning_local else R.string.airanis_connection_warning)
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
                // https only (or the home network, without a server): the address comes from the service.
                done.getOrNull()?.authorize?.takeIf { it.startsWith("https://") || (local && CloudApi.homeHttp(it)) }?.let { page ->
                    runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) }
                }
                load()
            }
        }
    }
}
