package org.airanis.core.ui

import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.Airanis
import org.airanis.core.Push
import org.airanis.core.R
import org.airanis.core.StoreApi

/**
 * Settings › Notifications: what this phone shows, then the person's other devices (the store's devices.py; the web app has
 * the same, js/devices.js). This phone's choices also hold for what it finds by itself, without instant notifications.
 */
class DevicesPanel(private val a: AppCompatActivity, private val redraw: () -> Unit) {
    private var devices: List<StoreApi.PushDevice> = emptyList()
    private var types: List<String> = listOf("message", "mention", "notification")

    fun load() {
        if (Airanis.config.local) return
        a.lifecycleScope.launch(Dispatchers.IO) {
            val got = runCatching { StoreApi.pushDevices() }.getOrNull() ?: return@launch         // an older store: this phone's own choices only
            Push.learn(a, got.second)
            withContext(Dispatchers.Main) { show(got.first, got.second); redraw() }
        }
    }
    internal fun show(t: List<String>, d: List<StoreApi.PushDevice>) { types = t; devices = d }

    private fun s(id: Int) = a.getString(id)
    private fun name(type: String) = when (type) {
        "message" -> R.string.airanis_push_type_message; "mention" -> R.string.airanis_push_type_mention; "reminder" -> R.string.airanis_push_type_reminder
        "server" -> R.string.airanis_push_type_server; else -> R.string.airanis_push_type_notification
    }
    private fun kind(k: String) = when (k) {
        "browser" -> R.string.airanis_device_browser; "desktop" -> R.string.airanis_device_desktop; "ios" -> R.string.airanis_device_ios
        "android" -> R.string.airanis_device_android; else -> R.string.airanis_device_push
    }
    private fun said(off: Set<String>, hidden: Boolean) = (off.filter { it in types }.map { a.getString(R.string.airanis_push_without, s(name(it))) } +
        if (hidden) listOf(s(R.string.airanis_push_hidden_short)) else emptyList()).joinToString(" · ")

    fun render(page: LinearLayout) {
        val here = Push.device(a)
        val rows = mutableListOf(Ui.listRow(a, s(R.string.airanis_push_this), said(Push.off(a), Push.hidden(a)).ifEmpty { s(R.string.airanis_push_all) }) {
            choices(s(R.string.airanis_push_this), if (Airanis.config.local) listOf("notification") else types.filter { it != "reminder" }, Push.off(a), Push.hidden(a), here,
                { off, hidden -> Push.choose(a, off, hidden) })
        })
        for (d in devices) if (d.id != here) rows += Ui.listRow(a, d.label.ifBlank { s(kind(d.kind)) }, said(d.off, d.hidden)) {
            choices(d.label.ifBlank { s(kind(d.kind)) }, types.filter { it != "reminder" || d.browser }, d.off, d.hidden, d.id, { off, hidden -> StoreApi.setPushDevice(d.id, off, hidden) }) { StoreApi.removePushDevice(d.id) }
        }
        page.addView(Ui.section(a, s(R.string.airanis_push_devices)))
        page.addView(Ui.group(a, *rows.toTypedArray()), Ui.lp())
    }

    /** What one device is told; [save] and [remove] run off the main thread. */
    private fun choices(title: String, kinds: List<String>, was: Set<String>, wasHidden: Boolean, id: String, save: (Set<String>, Boolean) -> Unit, remove: (() -> Unit)? = null) {
        var off = was; var hidden = wasHidden
        fun act(job: () -> Unit, done: () -> Unit = {}) { a.lifecycleScope.launch(Dispatchers.IO) {
            val e = runCatching(job).exceptionOrNull()
            withContext(Dispatchers.Main) { if (e == null) done() else Notice.makeText(a, e.message ?: s(R.string.airanis_unavailable), Toast.LENGTH_LONG).show(); redraw(); load() }
        } }
        Sheet.open(a, title) { sheet ->
            val rows = kinds.map { t -> Ui.switchRow(a, s(name(t)), "", t !in off) { on -> off = if (on) off - t else off + t; val now = off; act({ save(now, hidden) }) } }.toMutableList()
            rows += Ui.switchRow(a, s(R.string.airanis_push_hidden), "", hidden) { hidden = it; val now = off; act({ save(now, it) }) }
            if (id.isNotEmpty()) rows += Ui.listRow(a, s(R.string.airanis_push_test)) {
                act({ if (!StoreApi.testPushDevice(id)) error(s(R.string.airanis_push_test_failed)) }) { Notice.makeText(a, R.string.airanis_push_test_sent, Toast.LENGTH_SHORT).show() }
            }
            if (remove != null) rows += Ui.listRow(a, s(R.string.airanis_device_remove), color = Ui.danger(a)) { sheet.dismiss(); act(remove) }
            addView(Ui.group(a, *rows.toTypedArray()), Ui.lp().apply { topMargin = Ui.dp(a, 12) })
        }
    }
}
