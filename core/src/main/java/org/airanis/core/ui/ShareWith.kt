package org.airanis.core.ui

import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.MessagesApi
import org.airanis.core.R
import org.airanis.core.Sharing

/** Shares a conversation or a project ([kind], [id]) with people and groups of the server, one switch each: those this
 *  person may write to (the store refuses the others). [before]: runs first, off the main thread (the store must have
 *  what is shared). [done] when the sheet closes. */
object ShareWith {
    fun show(a: AppCompatActivity, kind: String, id: String, name: String, before: () -> Unit = {}, done: () -> Unit = {}) {
        a.lifecycleScope.launch(Dispatchers.IO) {
            val got = runCatching { before(); Sharing.refreshMine(a); MessagesApi.contacts() }
            withContext(Dispatchers.Main) {
                val contacts = got.getOrNull() ?: run { Toast.makeText(a, R.string.airanis_unavailable, Toast.LENGTH_SHORT).show(); return@withContext }
                val with = Sharing.mine(a).filter { it.kind == kind && it.id == id }.associate { it.member to it.memberName }
                // Those it is shared with already stay in the list, to be able to stop.
                val all = (contacts.groups + contacts.people).associate { it.id to it.name }.let { it + with.filterKeys { k -> k !in it } }
                sheet(a, kind, id, name, all, with.keys, done)
            }
        }
    }

    internal fun sheet(a: AppCompatActivity, kind: String, id: String, name: String, all: Map<String, String>, with: Set<String>, done: () -> Unit) {
        Sheet.open(a, a.getString(R.string.airanis_share_with_title, name),
            a.getString(if (kind == "project") R.string.airanis_share_project_explain else R.string.airanis_share_chat_explain)) {
            val rows = all.map { (member, label) -> Ui.switchRow(a, label, "", member in with) { on -> change(a, kind, id, member, label, on) } }
            addView(Ui.group(a, *rows.ifEmpty { listOf(Ui.listRow(a, a.getString(R.string.airanis_share_nobody))) }.toTypedArray()),
                Ui.lp().apply { topMargin = Ui.dp(a, 14) })
        }.setOnDismissListener { done() }
    }

    private fun change(a: AppCompatActivity, kind: String, id: String, member: String, label: String, on: Boolean) {
        a.lifecycleScope.launch(Dispatchers.IO) {
            val failed = runCatching { Sharing.set(a, kind, id, member, label, on) }.exceptionOrNull() ?: return@launch
            withContext(Dispatchers.Main) {
                Toast.makeText(a, a.getString(R.string.airanis_share_failed, failed.message.orEmpty()), Toast.LENGTH_LONG).show()
            }
        }
    }
}
