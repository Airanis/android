package org.airanis.core.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.AgentApi
import org.airanis.core.AgentTask
import org.airanis.core.Auth
import org.airanis.core.ConversationStore
import org.airanis.core.HelpApi
import org.airanis.core.R

/** Messages pinned in any conversation (long press on a message › Pin), the most recent conversations first. */
class PinnedMessagesActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private val store by lazy { ConversationStore(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_pinned_messages)))
    }

    override fun onResume() { super.onResume(); render() }

    private fun render() {
        val c = this
        page.removeAllViews()
        val rows = store.list().filter { !it.temporary }.flatMap { conv ->
            conv.messages.withIndex().filter { it.value.pinned }.map { Triple(conv, it.index, it.value) }
        }
        if (rows.isEmpty()) { page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_pinned_messages_none))), Ui.lp()); return }
        page.addView(Ui.text(c, getString(R.string.airanis_pinned_messages_hint), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6), Ui.dp(c, 8)) })
        page.addView(Ui.group(c, *rows.map { (conv, index, m) ->
            val who = getString(if (m.role == "user") R.string.airanis_you else R.string.airanis_assistant_label)
            Ui.listRow(c, "$who : " + m.content.replace(Regex("[*_`#>]+"), "").replace('\n', ' ').take(160),
                conv.title.ifBlank { getString(R.string.airanis_new_chat) }) { ChatActivity.open(c, conv.id) }.apply {
                setOnLongClickListener {
                    Sheet.show(c, conv.title, listOf(Sheet.item(getString(R.string.airanis_unpin), R.drawable.airanis_ic_pin) {
                        store.save(conv.copy(messages = conv.messages.mapIndexed { i, x -> if (i == index) x.copy(pinned = false) else x }))
                        lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }
                        render()
                    }))
                    true
                }
            }
        }.toTypedArray()), Ui.lp())
    }
}

/**
 * Help: what the assistant can do for this person, one section per tool group the server offers them (so a server
 * added later shows up by itself), with sentences to try. A touch puts the sentence in a new chat, unsent; a long
 * press does the same in a temporary chat. Sections are folded; a search opens those that match.
 */
class HelpActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private var help: HelpApi.Help? = null
    private var failed = false
    private var filter = ""
    private val open = mutableSetOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.column(this).apply {
            addView(Ui.topBar(this@HelpActivity, getString(R.string.airanis_help)), Ui.lp())
            addView(Ui.field(context, getString(R.string.airanis_help_search)).apply {
                isSingleLine = true
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, d: Int) {}
                    override fun afterTextChanged(s: Editable?) { filter = s?.toString().orEmpty().trim().lowercase(); render() }
                })
            }, Ui.lp().apply { setMargins(Ui.dp(context, Ui.GUTTER), 0, Ui.dp(context, Ui.GUTTER), Ui.dp(context, 4)) })
        })
        load()
    }

    private fun load() {
        if (!Auth(this).isSignedIn) { render(); return }
        lifecycleScope.launch(Dispatchers.IO) {
            val got = runCatching { HelpApi.get() }.getOrNull()
            withContext(Dispatchers.Main) {
                failed = got == null; if (got != null) help = got; render()
                // Examples the server is still writing: look again a little later.
                if (got != null && got.pending > 0) page.postDelayed({ if (!isFinishing) load() }, 8_000)
            }
        }
    }

    private fun render() {
        val c = this
        page.removeAllViews()
        page.addView(Ui.text(c, getString(R.string.airanis_help_intro), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6), Ui.dp(c, 6)) })
        val basics = listOf(
            getString(R.string.airanis_help_basics_title) to listOf(getString(R.string.airanis_help_basic_1),
                getString(R.string.airanis_help_basic_2), getString(R.string.airanis_help_basic_3), getString(R.string.airanis_help_basic_4),
                getString(R.string.airanis_help_basic_5), getString(R.string.airanis_help_basic_6)))
        section("basics", basics[0].first, "", basics[0].second, examples = false)
        val h = help
        when {
            !Auth(c).isSignedIn -> page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_sign_in_first))), Ui.lp())
            h == null -> page.addView(Ui.group(c, Ui.listRow(c, getString(if (failed) R.string.airanis_unavailable else R.string.airanis_loading))), Ui.lp())
            else -> {
                page.addView(Ui.section(c, getString(R.string.airanis_help_tools)))
                h.groups.forEach { g -> section(g.id, g.label, g.description, g.examples,
                    pendingNote = g.examples.isEmpty() && h.pending > 0) }
            }
        }
    }

    private fun section(id: String, title: String, description: String, lines: List<String>, examples: Boolean = true,
                        pendingNote: Boolean = false) {
        val c = this
        val matches = filter.isEmpty() || title.lowercase().contains(filter) || description.lowercase().contains(filter) ||
            lines.any { it.lowercase().contains(filter) }
        if (!matches) return
        val isOpen = id in open || filter.isNotEmpty()
        val rows = mutableListOf<View>(Ui.listRow(c, (if (isOpen) "− " else "+ ") + title, description) {
            if (id in open) open.remove(id) else open.add(id); render()
        })
        if (isOpen) {
            if (pendingNote) rows += Ui.listRow(c, getString(R.string.airanis_help_writing), color = Ui.muted(c))
            lines.forEach { line ->
                rows += Ui.listRow(c, if (examples) "« $line »" else line, color = if (examples) Ui.fg(c) else Ui.muted(c),
                    onClick = if (examples) ({ ChatActivity.write(c, line); finish() }) else null).apply {
                    if (examples) setOnLongClickListener { ChatActivity.write(c, line, temporary = true); finish(); true }
                }
            }
        }
        page.addView(Ui.group(c, *rows.toTypedArray()), Ui.lp().apply { bottomMargin = Ui.dp(c, 8) })
    }
}

/** Action mode: the objectives given to the assistant, the running ones first. */
class AgentTasksActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private var tasks: List<AgentTask>? = null
    private var failed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_actions)))
    }

    override fun onResume() {
        super.onResume()
        render()
        if (Auth(this).isSignedIn) lifecycleScope.launch(Dispatchers.IO) {
            val got = runCatching { AgentApi.list() }.getOrNull()
            withContext(Dispatchers.Main) { failed = got == null; tasks = got; render() }
        }
    }

    private fun render() {
        val c = this
        page.removeAllViews()
        page.addView(Ui.text(c, getString(R.string.airanis_actions_hint), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6), Ui.dp(c, 8)) })
        val list = tasks
        when {
            !Auth(c).isSignedIn -> page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_sign_in_first))), Ui.lp())
            list == null -> page.addView(Ui.group(c, Ui.listRow(c, getString(if (failed) R.string.airanis_unavailable else R.string.airanis_loading))), Ui.lp())
            list.isEmpty() -> page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_actions_none))), Ui.lp())
            else -> page.addView(Ui.group(c, *list.sortedWith(compareBy<AgentTask> { it.ended }.thenByDescending { it.updatedAt }).map { t ->
                Ui.listRow(c, t.objective.take(120), listOf(AgentTaskActivity.statusLabel(c, t),
                    DateUtils.getRelativeTimeSpanString(t.updatedAt).toString()).joinToString(" · ")) { AgentTaskActivity.open(c, t.id) }
            }.toTypedArray()), Ui.lp())
        }
    }
}

/** One objective in action mode: its steps, what it waits for (confirm or refuse), its report. Live while open. */
class AgentTaskActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private var task: AgentTask? = null
    private var poll: Job? = null
    private val id by lazy { intent.getStringExtra(EXTRA_ID).orEmpty() }
    private val jobId by lazy { intent.getStringExtra(EXTRA_JOB).orEmpty() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_action_mode)))
    }

    override fun onResume() {
        super.onResume()
        poll = lifecycleScope.launch(Dispatchers.IO) {
            while (isActive) {
                val got = runCatching {
                    if (id.isNotBlank()) AgentApi.get(id) else AgentApi.list().firstOrNull { it.jobId == jobId }
                }.getOrNull()
                withContext(Dispatchers.Main) { if (got != null) task = got; render(got == null && task == null) }
                if (got?.ended == true || got?.status == "waiting") break
                delay(3_000)
            }
        }
    }

    override fun onPause() { super.onPause(); poll?.cancel() }

    private fun act(work: () -> AgentTask) {
        lifecycleScope.launch(Dispatchers.IO) {
            val got = runCatching(work).getOrNull()
            withContext(Dispatchers.Main) {
                if (got == null) Toast.makeText(this@AgentTaskActivity, R.string.airanis_unavailable, Toast.LENGTH_SHORT).show()
                else { task = got; render(false); poll?.cancel(); onResume() }
            }
        }
    }

    private fun render(error: Boolean) {
        val c = this
        page.removeAllViews()
        val t = task ?: run {
            page.addView(Ui.group(c, Ui.listRow(c, getString(if (error) R.string.airanis_unavailable else R.string.airanis_loading))), Ui.lp()); return
        }
        page.addView(Ui.text(c, t.objective, Ui.T.TITLE).apply { setPadding(Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6), Ui.dp(c, 2)) })
        page.addView(Ui.text(c, statusLabel(c, t), Ui.T.SMALL, if (t.status == "failed") Ui.danger(c) else Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), 0, Ui.dp(c, 6), Ui.dp(c, 8)) })
        t.waiting?.let { w ->
            page.addView(Ui.section(c, getString(R.string.airanis_action_confirm_title)))
            page.addView(Ui.group(c, Ui.listRow(c, w.label, w.arguments.take(1200))), Ui.lp())
            page.addView(Ui.row(c).apply {
                addView(Ui.button(c, getString(R.string.airanis_action_approve)) { act { AgentApi.decide(t.id, true) } }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(View(c), LinearLayout.LayoutParams(Ui.dp(c, 10), 1))
                addView(Ui.button(c, getString(R.string.airanis_action_refuse), primaryStyle = false) { act { AgentApi.decide(t.id, false) } }, LinearLayout.LayoutParams(0, -2, 1f))
            }, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
        }
        if (t.steps.isNotEmpty()) {
            page.addView(Ui.section(c, getString(R.string.airanis_action_steps)))
            page.addView(Ui.group(c, *t.steps.mapIndexed { i, s ->
                val mark = when (s.state) { "done" -> "✓"; "failed" -> "✗"; "skipped" -> "–"; "running" -> "…"; else -> "${i + 1}." }
                Ui.listRow(c, "$mark  ${s.title}", s.result.lines().firstOrNull().orEmpty().take(200)) {
                    if (s.result.isNotBlank()) AlertDialog.Builder(c).setTitle(s.title).setMessage(s.result).setPositiveButton(android.R.string.ok, null).show()
                }
            }.toTypedArray()), Ui.lp())
        }
        if (t.result.isNotBlank()) {
            page.addView(Ui.section(c, getString(R.string.airanis_action_report)))
            page.addView(Ui.group(c, Ui.listRow(c, t.result)), Ui.lp())
            if (t.status == "done") page.addView(Ui.button(c, getString(R.string.airanis_open_conversation), primaryStyle = false) {
                lifecycleScope.launch(Dispatchers.IO) {
                    runCatching { ConversationStore(c).sync() }
                    withContext(Dispatchers.Main) { ChatActivity.open(c, t.conversationId) }
                }
            }, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
        }
        if (!t.ended) page.addView(Ui.button(c, getString(R.string.airanis_action_cancel), primaryStyle = false) {
            AlertDialog.Builder(c).setMessage(R.string.airanis_action_cancel_confirm)
                .setPositiveButton(R.string.airanis_action_cancel) { _, _ -> act { AgentApi.cancel(t.id) } }
                .setNegativeButton(android.R.string.cancel, null).show()
        }, Ui.lp().apply { topMargin = Ui.dp(c, 16) })
        if (t.log.isNotEmpty()) {
            page.addView(Ui.section(c, getString(R.string.airanis_action_log)))
            page.addView(Ui.text(c, t.log.takeLast(15).joinToString("\n"), Ui.T.SMALL, Ui.muted(c)).apply {
                setPadding(Ui.dp(c, 6), 0, Ui.dp(c, 6), 0) })
        }
    }

    companion object {
        private const val EXTRA_ID = "task"
        private const val EXTRA_JOB = "job"

        fun open(c: Context, id: String) = c.startActivity(Intent(c, AgentTaskActivity::class.java).putExtra(EXTRA_ID, id))
        fun openForJob(c: Context, jobId: String) = c.startActivity(Intent(c, AgentTaskActivity::class.java).putExtra(EXTRA_JOB, jobId))

        fun statusLabel(c: Context, t: AgentTask): String = c.getString(when (t.status) {
            "planning" -> R.string.airanis_action_planning
            "running" -> R.string.airanis_action_running
            "waiting" -> R.string.airanis_action_waiting
            "done" -> R.string.airanis_job_done
            "cancelled" -> R.string.airanis_action_cancelled
            else -> R.string.airanis_action_failed
        }) + if (t.status == "running" && t.steps.isNotEmpty()) " · ${minOf(t.step + 1, t.steps.size)}/${t.steps.size}" else ""
    }
}
