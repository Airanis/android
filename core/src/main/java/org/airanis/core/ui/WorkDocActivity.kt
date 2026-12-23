package org.airanis.core.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.format.DateUtils
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import io.noties.markwon.Markwon
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.R
import org.airanis.core.StoreApi
import org.json.JSONObject
import java.util.UUID

/**
 * The work document of a project: one Markdown document the assistant writes in the project's conversations
 * (harness builtin/workdoc.py), read here, edited, and restored from its history. Same entities as the harness:
 * "workdoc" (id = the project's) and "workdoc_version" (the content before each change, the last 30).
 */
class WorkDocActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private lateinit var projectId: String
    private var content = ""
    private var updatedAt = 0L
    private var versions = listOf<JSONObject>()
    private var editor: EditText? = null
    private var loaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        projectId = intent.getStringExtra("project").orEmpty()
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_workdoc), actions = listOf(
            Ui.Action(R.drawable.airanis_ic_schedule, getString(R.string.airanis_workdoc_history)) { history() },
            Ui.Action(R.drawable.airanis_ic_share, getString(R.string.airanis_share)) { share() },
            Ui.Action(R.drawable.airanis_ic_edit, getString(R.string.airanis_edit)) { if (editor == null) edit() else save() })))
    }

    override fun onResume() { super.onResume(); if (editor == null) load() }

    private fun load() {
        lifecycleScope.launch(Dispatchers.IO) {
            val doc = runCatching { StoreApi.list(KIND).firstOrNull { it.id == projectId && !it.deleted }?.data }
            val vs = runCatching { StoreApi.list(VERSION_KIND).filter { !it.deleted && it.data?.optString("project") == projectId }
                .mapNotNull { it.data }.sortedByDescending { it.optLong("at") } }.getOrNull()
            withContext(Dispatchers.Main) {
                if (doc.isSuccess) {
                    content = doc.getOrNull()?.optString("content").orEmpty()
                    updatedAt = doc.getOrNull()?.optLong("updatedAt") ?: 0L
                    loaded = true
                }
                vs?.let { versions = it }
                render(failed = doc.isFailure && !loaded)
            }
        }
    }

    private fun render(failed: Boolean = false) {
        val c = this
        page.removeAllViews()
        editor = null
        intent.getStringExtra("title")?.takeIf { it.isNotBlank() }?.let {
            page.addView(Ui.text(c, it, Ui.T.SMALL, Ui.muted(c)).apply { setPadding(Ui.dp(c, 6), 0, Ui.dp(c, 6), Ui.dp(c, 8)) })
        }
        when {
            failed -> page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_unavailable))), Ui.lp())
            !loaded -> page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_loading))), Ui.lp())
            content.isBlank() -> page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_workdoc_empty),
                getString(R.string.airanis_workdoc_empty_hint))), Ui.lp())
            else -> {
                page.addView(Ui.column(c).apply {
                    background = Ui.round(Ui.surface(c), 18f, c)
                    setPadding(Ui.dp(c, 16), Ui.dp(c, 14), Ui.dp(c, 16), Ui.dp(c, 14))
                    addView(Ui.text(c, "").apply { setTextIsSelectable(true); Markwon.create(c).setMarkdown(this, content) })
                }, Ui.lp())
                if (updatedAt > 0) page.addView(Ui.text(c, getString(R.string.airanis_mini_app_updated,
                    DateUtils.getRelativeTimeSpanString(updatedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)), Ui.T.CAPTION, Ui.muted(c)).apply {
                    gravity = Gravity.END; setPadding(0, Ui.dp(c, 6), Ui.dp(c, 6), 0)
                }, Ui.lp())
            }
        }
    }

    private fun edit() {
        if (!loaded) return
        val c = this
        page.removeAllViews()
        val field = Ui.field(c, getString(R.string.airanis_workdoc_empty), content).apply {
            typeface = Typeface.MONOSPACE; textSize = 14f; gravity = Gravity.TOP; minLines = 16
        }
        editor = field
        page.addView(field, Ui.lp())
        page.addView(Ui.row(c).apply {
            setPadding(0, Ui.dp(c, 12), 0, 0)
            addView(Ui.button(c, getString(android.R.string.cancel), false) { render() }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Ui.button(c, getString(R.string.airanis_save)) { save() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(c, 10) })
        }, Ui.lp())
    }

    private fun save() {
        val text = editor?.text?.toString() ?: return
        write(text, getString(R.string.airanis_workdoc_edited))
    }

    /** Saves [text] as the document, keeping the content before it in the history (as the harness does). */
    private fun write(text: String, note: String) {
        val before = content
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = runCatching {
                if (before.isNotBlank() && before != text) {
                    val id = UUID.randomUUID().toString().replace("-", "").take(12)
                    StoreApi.put(VERSION_KIND, id, JSONObject().put("id", id).put("project", projectId).put("content", before)
                        .put("at", System.currentTimeMillis()).put("by", "person").put("note", note))
                }
                val now = System.currentTimeMillis()
                StoreApi.put(KIND, projectId, JSONObject().put("id", projectId).put("project", projectId).put("content", text)
                    .put("updatedAt", now).put("by", "person"))
            }.isSuccess
            withContext(Dispatchers.Main) {
                if (ok) { content = text; updatedAt = System.currentTimeMillis(); render(); load() }
                else android.widget.Toast.makeText(this@WorkDocActivity, R.string.airanis_unavailable, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun history() {
        if (versions.isEmpty()) { android.widget.Toast.makeText(this, R.string.airanis_workdoc_no_history, android.widget.Toast.LENGTH_SHORT).show(); return }
        val labels = versions.map { v ->
            val by = if (v.optString("by") == "assistant") getString(R.string.airanis_workdoc_by_assistant) else getString(R.string.airanis_workdoc_by_person)
            listOf(DateUtils.getRelativeTimeSpanString(v.optLong("at"), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(),
                by, v.optString("note")).filter { it.isNotBlank() }.joinToString(" · ")
        }.toTypedArray()
        AlertDialog.Builder(this).setTitle(R.string.airanis_workdoc_history).setItems(labels) { _, i -> preview(versions[i]) }.show()
    }

    private fun preview(v: JSONObject) {
        val c = this
        val view = android.widget.ScrollView(c).apply {
            setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0)
            addView(Ui.text(c, "").apply { Markwon.create(c).setMarkdown(this, v.optString("content")) })
        }
        AlertDialog.Builder(c).setTitle(R.string.airanis_workdoc_version).setView(view)
            .setPositiveButton(R.string.airanis_workdoc_restore) { _, _ -> write(v.optString("content"), getString(R.string.airanis_workdoc_restored)) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun share() {
        if (content.isBlank()) return
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/markdown")
            .putExtra(Intent.EXTRA_SUBJECT, intent.getStringExtra("title").orEmpty()).putExtra(Intent.EXTRA_TEXT, content),
            getString(R.string.airanis_share)))
    }

    companion object {
        const val KIND = "workdoc"
        const val VERSION_KIND = "workdoc_version"

        fun open(a: Activity, projectId: String, title: String) =
            a.startActivity(Intent(a, WorkDocActivity::class.java).putExtra("project", projectId).putExtra("title", title))
    }
}
