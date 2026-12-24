package org.airanis.core.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Bundle
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job as Coroutine
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.Auth
import org.airanis.core.ConversationStore
import org.airanis.core.Job
import org.airanis.core.JobsApi
import org.airanis.core.R
import org.airanis.core.ScheduledTask
import org.airanis.core.ScheduledTaskStore
import java.text.DateFormatSymbols
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Work in progress: every tool call of the account and the long jobs of MCP servers (video, music, research…),
 * followed by the harness even when the chat that started them is closed. Refreshed every few seconds.
 */
class JobsActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private var poll: Coroutine? = null
    private var jobs: List<Job>? = null
    private var error = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_jobs),
            actions = listOf(Ui.Action(R.drawable.airanis_ic_refresh, getString(R.string.airanis_refresh)) { refresh() },
                Ui.Action(R.drawable.airanis_ic_delete, getString(R.string.airanis_jobs_clear)) { clear("") })))
    }

    override fun onResume() {
        super.onResume()
        render()
        poll = lifecycleScope.launch(Dispatchers.IO) {
            while (isActive) {
                val got = if (Auth(this@JobsActivity).isSignedIn) runCatching { JobsApi.list() }.getOrNull() else null
                withContext(Dispatchers.Main) { error = got == null; if (got != null) jobs = got; render() }
                delay(if (got?.any { it.running } == true) 2_000 else 6_000)
            }
        }
    }

    override fun onPause() { super.onPause(); poll?.cancel() }

    /** Now, without waiting for the next poll. */
    private fun refresh() {
        jobs = null; error = false; render()
        lifecycleScope.launch(Dispatchers.IO) {
            val got = if (Auth(this@JobsActivity).isSignedIn) runCatching { JobsApi.list() }.getOrNull() else null
            withContext(Dispatchers.Main) { error = got == null; if (got != null) jobs = got; render() }
        }
    }

    private fun clear(id: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { JobsApi.clear(id) }
            val got = runCatching { JobsApi.list() }.getOrNull()
            withContext(Dispatchers.Main) { if (got != null) jobs = got; render() }
        }
    }

    private fun render() {
        val c = this
        page.removeAllViews()
        val list = jobs
        if (!Auth(c).isSignedIn) { page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_sign_in_first))), Ui.lp()); return }
        if (list == null) { page.addView(Ui.group(c, Ui.listRow(c, getString(if (error) R.string.airanis_unavailable else R.string.airanis_loading))), Ui.lp()); return }
        page.addView(Ui.text(c, getString(R.string.airanis_jobs_hint), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6), Ui.dp(c, 4)) })
        val running = list.filter { it.running }
        val ended = list.filter { !it.running }
        if (list.isEmpty()) page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_jobs_none))), Ui.lp())
        if (running.isNotEmpty()) {
            page.addView(Ui.section(c, getString(R.string.airanis_jobs_running)))
            page.addView(Ui.group(c, *running.map(::row).toTypedArray()), Ui.lp())
        }
        if (ended.isNotEmpty()) {
            page.addView(Ui.section(c, getString(R.string.airanis_jobs_ended)))
            page.addView(Ui.group(c, *ended.map(::row).toTypedArray()), Ui.lp())
        }
    }

    private fun row(j: Job): View {
        val c = this
        val when_ = DateUtils.getRelativeTimeSpanString(if (j.running) j.startedAt else j.updatedAt).toString()
        val state = when (j.status) {
            "running" -> listOfNotNull(j.progress?.let { "${(it * 100).toInt()} %" }, j.message.ifBlank { null }, when_)
                .joinToString(" · ")
            "failed" -> getString(R.string.airanis_job_failed, j.message.ifBlank { j.result.lines().firstOrNull().orEmpty() }
                .ifBlank { getString(R.string.airanis_job_no_detail) })
            else -> listOf(getString(R.string.airanis_job_done), when_).joinToString(" · ")
        }
        val about = listOf(j.groupLabel, j.subject).filter { it.isNotBlank() }.joinToString(" · ")
        return Ui.row(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(c, 12), Ui.dp(c, 12), Ui.dp(c, 8), Ui.dp(c, 12))
            addView(statusIcon(j), LinearLayout.LayoutParams(Ui.dp(c, 28), Ui.dp(c, 28)).apply { marginEnd = Ui.dp(c, 12) })
            addView(Ui.column(c).apply {
                addView(Ui.text(c, j.heading, Ui.T.BODY, lines = 2))
                if (about.isNotBlank()) addView(Ui.text(c, about, Ui.T.SMALL, Ui.fg(c), 1))
                addView(Ui.text(c, state, Ui.T.SMALL, if (j.failed) Ui.danger(c) else Ui.muted(c), 2))
                if (j.running) addView(ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal).apply {
                    isIndeterminate = j.progress == null
                    max = 100; progress = ((j.progress ?: 0.0) * 100).toInt()
                }, Ui.lp().apply { topMargin = Ui.dp(c, 6) })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (chatKnown(j)) addView(Ui.iconButton(c, R.drawable.airanis_ic_message, getString(R.string.airanis_job_open_chat), 38) {
                ChatActivity.open(c, j.conversation) }, LinearLayout.LayoutParams(Ui.dp(c, 38), Ui.dp(c, 38)).apply { marginStart = Ui.dp(c, 8) })
            background = Ui.ripple()
            setOnClickListener { open(j) }
        }
    }

    /** Running: a turning wheel; done: a green tick; failed: a red cross. */
    private fun statusIcon(j: Job): View {
        val c = this
        if (j.running) return ProgressBar(c, null, android.R.attr.progressBarStyleSmall).apply {
            isIndeterminate = true; contentDescription = getString(R.string.airanis_job_running) }
        return android.widget.FrameLayout(c).apply {
            val color = if (j.failed) Ui.danger(c) else Ui.ok(c)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(color) }
            contentDescription = getString(if (j.failed) R.string.airanis_jobs_failed_short else R.string.airanis_job_done)
            addView(android.widget.ImageView(c).apply {
                setImageResource(if (j.failed) R.drawable.airanis_ic_close else R.drawable.airanis_ic_check)
                setColorFilter(0xFFFFFFFF.toInt())
            }, android.widget.FrameLayout.LayoutParams(Ui.dp(c, 18), Ui.dp(c, 18), Gravity.CENTER))
        }
    }

    private fun chatKnown(j: Job) = j.conversation.isNotBlank() && ConversationStore(this).get(j.conversation) != null

    private fun open(j: Job) {
        if (j.group == "agent") { AgentTaskActivity.openForJob(this, j.id); return }   // action mode: its own screen
        val c = this
        val started = DateUtils.formatDateTime(c, j.startedAt, DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
        val head = listOfNotNull(j.groupLabel.ifBlank { null }, getString(R.string.airanis_job_started, started),
            if (j.running) null else getString(R.string.airanis_job_took, DateUtils.formatElapsedTime(maxOf(1, (j.updatedAt - j.startedAt) / 1000))))
        val text = android.text.SpannableStringBuilder()
        fun section(name: String, body: String) {
            if (body.isBlank()) return
            if (text.isNotEmpty()) text.append("\n\n")
            if (name.isNotBlank()) {
                val s = text.length
                text.append(name)
                text.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), s, text.length, 0)
                text.append("\n")
            }
            text.append(body.trim())
        }
        text.append(head.joinToString(" · "))
        section(getString(R.string.airanis_job_request), j.fields.joinToString("\n") { (k, v) -> "$k : $v" })
        if (j.failed) section(getString(R.string.airanis_job_error), listOf(j.message, j.result).filter { it.isNotBlank() }.distinct().joinToString("\n"))
        else section(getString(R.string.airanis_job_result), listOf(j.message, j.result).filter { it.isNotBlank() }.distinct().joinToString("\n\n"))
        if (j.conversation.isNotBlank() && !chatKnown(j)) section("", getString(R.string.airanis_job_chat_gone))
        val b = AlertDialog.Builder(c).setTitle(listOf(j.heading, j.subject).filter { it.isNotBlank() }.joinToString(" — "))
            .setMessage(text).setPositiveButton(android.R.string.ok, null)
        if (chatKnown(j)) b.setNeutralButton(R.string.airanis_job_open_chat) { _, _ -> ChatActivity.open(c, j.conversation) }
        if (!j.running) b.setNegativeButton(R.string.airanis_jobs_forget) { _, _ -> clear(j.id) }
        b.show()
    }
}

/** Scheduled tasks: what the assistant does on its own, once or every day/week; each run lands in a conversation. */
class ScheduledTasksActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private val store by lazy { ScheduledTaskStore(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_scheduled),
            actions = listOf(Ui.Action(R.drawable.airanis_ic_add, getString(R.string.airanis_scheduled_new)) { edit(null) })))
    }

    override fun onResume() {
        super.onResume()
        render()
        lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() }; withContext(Dispatchers.Main) { render() } }
    }

    private fun changed() { render(); org.airanis.core.LocalSchedule.schedule(this); lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() }; withContext(Dispatchers.Main) { render() } } }

    private fun render() {
        val c = this
        page.removeAllViews()
        page.addView(Ui.text(c, getString(R.string.airanis_scheduled_hint), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6), Ui.dp(c, 8)) })
        val list = store.list()
        if (list.isEmpty()) { page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_scheduled_none), getString(R.string.airanis_scheduled_new)) { edit(null) }), Ui.lp()); return }
        page.addView(Ui.group(c, *list.map { t ->
            Ui.listRow(c, t.title.ifBlank { t.prompt.take(40) }, summary(t)) { actions(t) }
        }.toTypedArray()), Ui.lp())
    }

    private fun summary(t: ScheduledTask): String {
        val days = DateFormatSymbols.getInstance().shortWeekdays
        val calDay = mapOf("MO" to Calendar.MONDAY, "TU" to Calendar.TUESDAY, "WE" to Calendar.WEDNESDAY, "TH" to Calendar.THURSDAY,
            "FR" to Calendar.FRIDAY, "SA" to Calendar.SATURDAY, "SU" to Calendar.SUNDAY)
        val whenText = when (t.frequency) {
            "daily" -> getString(R.string.airanis_every_day_at, t.time)
            "weekly" -> getString(R.string.airanis_every_week_at, t.weekdays.mapNotNull { calDay[it]?.let { d -> days[d] } }.joinToString(", "), t.time)
            else -> getString(R.string.airanis_once_at, t.date, t.time)
        }
        val state = when {
            !t.enabled -> getString(R.string.airanis_paused)
            t.lastError.isNotBlank() -> getString(R.string.airanis_job_failed, t.lastError)
            t.lastRunAt > 0 -> getString(R.string.airanis_last_run, DateUtils.getRelativeTimeSpanString(t.lastRunAt).toString())
            else -> null
        }
        return listOfNotNull(whenText, state).joinToString(" · ")
    }

    private fun actions(t: ScheduledTask) {
        val items = mutableListOf(
            Sheet.item(getString(R.string.airanis_modify), R.drawable.airanis_ic_edit) { edit(t) },
            Sheet.item(getString(R.string.airanis_run_now), R.drawable.airanis_ic_send) {
                lifecycleScope.launch(Dispatchers.IO) {
                    val ok = runCatching { store.sync(); ScheduledTaskStore.runNow(t.id) }.isSuccess
                    withContext(Dispatchers.Main) { android.widget.Toast.makeText(this@ScheduledTasksActivity,
                        if (ok) R.string.airanis_run_started else R.string.airanis_unavailable, android.widget.Toast.LENGTH_SHORT).show() }
                }
            },
            Sheet.item(getString(if (t.enabled) R.string.airanis_pause else R.string.airanis_resume), R.drawable.airanis_ic_schedule, active = !t.enabled) {
                store.save(t.copy(enabled = !t.enabled)); changed()
            })
        if (t.conversationId.isNotBlank()) items.add(1, Sheet.item(getString(R.string.airanis_open_results), R.drawable.airanis_ic_new_chat) {
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching { ConversationStore(this@ScheduledTasksActivity).sync() }
                withContext(Dispatchers.Main) { ChatActivity.open(this@ScheduledTasksActivity, t.conversationId) }
            }
        })
        items += Sheet.item(getString(R.string.airanis_delete), R.drawable.airanis_ic_delete, danger = true) {
            AlertDialog.Builder(this).setMessage(R.string.airanis_scheduled_delete_confirm)
                .setPositiveButton(R.string.airanis_delete) { _, _ -> store.delete(t.id); changed() }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
        Sheet.show(this, t.title, items, summary(t))
    }

    /** Creates ([t] null) or edits a task: title, instruction, once/daily/weekly, time, day(s). */
    private fun edit(t: ScheduledTask?) {
        val c = this
        var task = t ?: ScheduledTask(date = String.format(Locale.US, "%tF", Date()))
        val title = Ui.field(c, getString(R.string.airanis_title), task.title)
        val prompt = Ui.field(c, getString(R.string.airanis_scheduled_prompt_hint), task.prompt).apply { minLines = 3; gravity = Gravity.TOP }
        val freq = Ui.row(c)
        val whenRow = Ui.column(c)
        val box = Ui.column(c).apply { setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0) }
        fun refresh() {
            freq.removeAllViews()
            listOf("once" to R.string.airanis_once, "daily" to R.string.airanis_daily, "weekly" to R.string.airanis_weekly).forEach { (id, label) ->
                freq.addView(Ui.chip(c, getString(label), task.frequency == id) { task = task.copy(frequency = id); refresh() },
                    Ui.lp(-2).apply { marginEnd = Ui.dp(c, 6) })
            }
            whenRow.removeAllViews()
            val rows = mutableListOf(Ui.listRow(c, getString(R.string.airanis_time), task.time) {
                val (h, m) = task.time.split(":").map { it.toIntOrNull() ?: 0 }
                TimePickerDialog(c, { _, hh, mm -> task = task.copy(time = String.format(Locale.US, "%02d:%02d", hh, mm)); refresh() },
                    h, m, DateFormat.is24HourFormat(c)).show()
            })
            if (task.frequency == "once") rows += Ui.listRow(c, getString(R.string.airanis_day), task.date) {
                val cal = Calendar.getInstance()
                DatePickerDialog(c, { _, y, mo, d -> task = task.copy(date = String.format(Locale.US, "%04d-%02d-%02d", y, mo + 1, d)); refresh() },
                    cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
            }
            whenRow.addView(Ui.group(c, *rows.toTypedArray()), Ui.lp())
            if (task.frequency == "weekly") {
                val names = DateFormatSymbols.getInstance().shortWeekdays
                val order = listOf(Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY, Calendar.SATURDAY, Calendar.SUNDAY)
                whenRow.addView(android.widget.HorizontalScrollView(c).apply {
                    isHorizontalScrollBarEnabled = false
                    addView(Ui.row(c).apply {
                        ScheduledTask.DAYS.forEachIndexed { i, code ->
                            addView(Ui.chip(c, names[order[i]], code in task.weekdays) {
                                task = task.copy(weekdays = if (code in task.weekdays) task.weekdays - code else ScheduledTask.DAYS.filter { it in task.weekdays + code })
                                refresh()
                            }, Ui.lp(-2).apply { marginEnd = Ui.dp(c, 6) })
                        }
                    })
                }, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
            }
        }
        box.addView(title, Ui.lp())
        box.addView(prompt, Ui.lp().apply { topMargin = Ui.dp(c, 10) })
        box.addView(freq, Ui.lp().apply { topMargin = Ui.dp(c, 12) })
        box.addView(whenRow, Ui.lp().apply { topMargin = Ui.dp(c, 10) })
        refresh()
        AlertDialog.Builder(c).setTitle(if (t == null) R.string.airanis_scheduled_new else R.string.airanis_scheduled_edit)
            .setView(android.widget.ScrollView(c).apply { addView(box) })
            .setPositiveButton(R.string.airanis_save) { _, _ ->
                val p = prompt.text.toString().trim()
                if (p.isEmpty() || (task.frequency == "weekly" && task.weekdays.isEmpty())) {
                    android.widget.Toast.makeText(c, R.string.airanis_scheduled_incomplete, android.widget.Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                // A changed schedule starts again from now: lastRunAt is kept, the harness computes the next run.
                store.save(task.copy(title = title.text.toString().trim().ifBlank { p.take(40) }, prompt = p,
                    lastRunAt = if (task.frequency == "once" && t?.let { it.date != task.date || it.time != task.time } == true) 0 else task.lastRunAt))
                changed()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }
}

/** Archived conversations: out of the drawer, still searchable; a touch opens one, a long press restores it. */
class ArchivedActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private val store by lazy { ConversationStore(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_archives)))
    }

    override fun onResume() { super.onResume(); render() }

    private fun render() {
        val c = this
        page.removeAllViews()
        val list = store.list().filter { it.archived && !it.isTheirs }
        if (list.isEmpty()) { page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_archives_none))), Ui.lp()); return }
        page.addView(Ui.text(c, getString(R.string.airanis_archives_hint), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6), Ui.dp(c, 8)) })
        page.addView(Ui.group(c, *list.map { conv ->
            Ui.listRow(c, conv.title.ifBlank { getString(R.string.airanis_new_chat) }, DateUtils.getRelativeTimeSpanString(conv.updatedAt).toString()) {
                ChatActivity.open(c, conv.id)
            }.apply { setOnLongClickListener { ConversationActions.menu(c, conv) { render() }; true } }
        }.toTypedArray()), Ui.lp())
    }

    private fun sync() = lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }
}
