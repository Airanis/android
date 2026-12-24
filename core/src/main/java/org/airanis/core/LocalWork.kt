package org.airanis.core

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import org.airanis.core.ui.ArtifactStore
import org.airanis.core.ui.WorkDocActivity
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.UUID

/** What a tool of local mode needs besides its arguments. */
class LocalTurn(val conversation: String = "", val memories: List<String> = emptyList(), val projectId: String = "",
                val files: Map<String, String> = emptyMap(), val call: LocalCall? = null, val onEvent: (HarnessApi.Event) -> Unit = {})

/**
 * Local mode's documents, work document, pages and scheduled tasks, for the assistant: the same entities as the
 * harness's extensions (builtin/documents, workdoc, artifacts, schedule), kept on the phone.
 */
object LocalWork {
    private const val PART = 6000
    private const val PAGE_MAX = 200_000

    /** The tools a small model does badly (a whole page of code to write): left out for the phone's own. */
    val heavy = setOf("page_create", "page_edit", "page_read", "run_code")

    private fun obj(vararg props: Pair<String, JSONObject>, required: List<String> = emptyList()) = JSONObject().put("type", "object")
        .put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } }).put("required", JSONArray(required))
    private fun str(desc: String) = JSONObject().put("type", "string").put("description", desc)
    private fun int(desc: String) = JSONObject().put("type", "integer").put("description", desc)
    private fun list(desc: String, item: JSONObject) = JSONObject().put("type", "array").put("description", desc).put("items", item)

    fun specs(c: Context, turn: LocalTurn, unattended: Boolean): List<LocalLlm.ToolSpec> = buildList {
        if (documents(c, turn).isNotEmpty()) {
            add(LocalLlm.ToolSpec("documents_list", "The person's documents (files of their library), with their ids.", obj()))
            add(LocalLlm.ToolSpec("document_read", "The text of a document of the library, part by part. To find a passage, use memory_search first.",
                obj("document" to str("Its id or its name"), "part" to int("Which part, from 1 (default 1)"), required = listOf("document"))))
        }
        if (turn.projectId.isNotBlank()) {
            add(LocalLlm.ToolSpec("workdoc_read", "The project's work document (Markdown).", obj()))
            add(LocalLlm.ToolSpec("workdoc_write", "Writes the project's work document: adds to its end, or replaces it all. The earlier version is kept.",
                obj("text" to str("Markdown"), "mode" to JSONObject().put("type", "string").put("enum", JSONArray(listOf("add", "replace"))).put("description", "Default add"),
                    required = listOf("text"))))
        }
        if (turn.conversation.isNotBlank() && !unattended) {
            add(LocalLlm.ToolSpec("checklist", "Makes a small app attached to this conversation: a list to tick; items like [{title: Socks}, {title: Passport}]. For things to find, steps, luggage…; you give the items, the page is made for you.",
                obj("title" to str("Short title"), "intro" to str("Optional sentence above the list"),
                    "items" to list("In order", obj("title" to str("What to find or do"), "hint" to str("Optional: where or how"),
                        "explanation" to str("Optional: shown once ticked"), "group" to str("Optional: place or theme"), required = listOf("title"))),
                    required = listOf("title", "items"))))
            add(LocalLlm.ToolSpec("page_create", "Makes a page the person opens from the conversation: a small app, a game, a visualisation, an SVG picture. " +
                "HTML: one self-contained page (CSS and JS inline, no network call, no localStorage), readable on a phone; to keep what the person does, read " +
                "window.airanis?.state when it loads (null the first time) and call window.airanis?.save(object) at each change. Never copy the code into your answer.",
                obj("title" to str("Short title"), "content" to str("The whole code"),
                    "type" to JSONObject().put("type", "string").put("enum", JSONArray(listOf("html", "svg", "markdown"))).put("description", "Default html"),
                    required = listOf("title", "content"))))
            add(LocalLlm.ToolSpec("page_read", "The current code of a page made with page_create or checklist, to prepare a change.",
                obj("id" to str("Its id; empty: the last one of this conversation"))))
            add(LocalLlm.ToolSpec("page_edit", "Changes a page by exact replacements (a new version of it).",
                obj("id" to str("Its id; empty: the last one of this conversation"),
                    "replacements" to list("The changes", obj("find" to str("Exact and unique passage of the current code"), "replace" to str("New text"), required = listOf("find", "replace"))),
                    required = listOf("replacements"))))
            add(LocalLlm.ToolSpec("schedule_add", "Schedules an instruction you will carry out alone on this phone, once or regularly; the answer comes as a notification. For a simple reminder, use reminder_add.",
                obj("title" to str("Short title"), "prompt" to str("The instruction, complete on its own"),
                    "frequency" to JSONObject().put("type", "string").put("enum", JSONArray(listOf("once", "daily", "weekly"))).put("description", "How often"),
                    "time" to str("HH:MM"), "date" to str("YYYY-MM-DD, for once"), "weekdays" to str("For weekly: MO,TU,WE,TH,FR,SA,SU"),
                    required = listOf("title", "prompt", "frequency", "time"))))
            add(LocalLlm.ToolSpec("schedule_list", "The scheduled instructions, with their ids.", obj()))
            add(LocalLlm.ToolSpec("schedule_delete", "Deletes a scheduled instruction.", obj("id" to str("Its id or its title"), required = listOf("id"))))
        }
    }

    /** Those of this conversation's place: its memories hold their passages. */
    private fun documents(c: Context, turn: LocalTurn) = LibraryStore(c).everything().filter { it.memory in turn.memories }

    fun run(c: Context, name: String, a: JSONObject, turn: LocalTurn): String? = when (name) {
        "documents_list" -> documents(c, turn).joinToString("\n") { "- ${it.name} · ${it.chars} characters · id ${it.id}" }.ifBlank { "No document." }
        "document_read" -> {
            val key = a.optString("document").trim().also { require(it.isNotBlank()) { "document missing" } }
            val all = documents(c, turn)
            val d = all.firstOrNull { it.id == key } ?: all.firstOrNull { it.name.equals(key, true) } ?: all.firstOrNull { it.name.contains(key, true) } ?: error("no document \"$key\"")
            val text = TextExtract.text(c, d.name, d.mime, LibraryStore(c).file(d)).orEmpty().trim()
            val parts = ((text.length + PART - 1) / PART).coerceAtLeast(1)
            val n = a.optInt("part", 1).also { require(it in 1..parts) { "part: 1 to $parts" } }
            "${d.name}, part $n of $parts\n\n" + text.drop((n - 1) * PART).take(PART)
        }
        "workdoc_read" -> StoreApi.list(WorkDocActivity.KIND).firstOrNull { it.id == turn.projectId }?.data?.optString("content").orEmpty().ifBlank { "The work document is empty." }
        "workdoc_write" -> {
            require(turn.projectId.isNotBlank()) { "this conversation is in no project" }
            val text = a.optString("text").trim().also { require(it.isNotBlank()) { "text missing" } }
            val before = StoreApi.list(WorkDocActivity.KIND).firstOrNull { it.id == turn.projectId }?.data?.optString("content").orEmpty()
            writeDoc(turn.projectId, before, if (a.optString("mode") == "replace" || before.isBlank()) text else before.trimEnd() + "\n\n" + text)
            "Written."
        }
        "checklist" -> {
            val title = a.optString("title").trim().take(120).also { require(it.isNotBlank()) { "title missing" } }
            val html = checklistPage(c, title, a.optString("intro").trim(), a.optJSONArray("items") ?: JSONArray())
            keep(c, turn, title, "html", html)
        }
        "page_create" -> {
            val content = a.optString("content")
            require(content.isNotBlank()) { "content missing" }
            require(content.length <= PAGE_MAX) { "too long: $PAGE_MAX characters at most" }
            keep(c, turn, a.optString("title").trim().take(120).ifBlank { "Page" }, a.optString("type").takeIf { it in setOf("html", "svg", "markdown") } ?: "html", content)
        }
        "page_read" -> page(c, a, turn).let { "${it.optString("title")} (id ${it.optString("id")})\n\n${latest(it).optString("content")}" }
        "page_edit" -> {
            val p = page(c, a, turn)
            var code = latest(p).optString("content")
            val changes = a.optJSONArray("replacements") ?: JSONArray()
            require(changes.length() > 0) { "replacements missing" }
            for (i in 0 until changes.length()) {
                val r = changes.optJSONObject(i) ?: continue
                val find = r.optString("find")
                val n = if (find.isEmpty()) 0 else code.windowedCount(find)
                require(n == 1) { "nothing changed: \"${find.take(60)}\" is there $n times, it must be exactly once" }
                code = code.replaceFirst(find, r.optString("replace"))
            }
            require(code.length <= PAGE_MAX) { "too long" }
            ArtifactStore(c).addVersion(p, code, c.getString(R.string.airanis_local_page_changed))
            show(p, turn)
            "Changed."
        }
        "schedule_add" -> {
            val task = ScheduledTask(title = a.optString("title").trim().take(80), prompt = a.optString("prompt").trim(), frequency = a.optString("frequency"),
                time = Regex("""^(\d{1,2}):(\d{2})$""").matchEntire(a.optString("time").trim())?.let { "%02d:%s".format(Locale.ROOT, it.groupValues[1].toInt(), it.groupValues[2]) } ?: error("time: HH:MM"),
                date = a.optString("date").trim(), weekdays = ScheduledTask.DAYS.filter { it in a.optString("weekdays").uppercase() })
            require(task.prompt.isNotBlank() && task.title.isNotBlank()) { "title and prompt are needed" }
            require(task.frequency in setOf("once", "daily", "weekly")) { "frequency: once, daily or weekly" }
            require(task.frequency != "weekly" || task.weekdays.isNotEmpty()) { "weekdays missing" }
            val next = LocalSchedule.next(task, System.currentTimeMillis()) ?: error("that time is past, or the date is not YYYY-MM-DD")
            ScheduledTaskStore(c).save(task)
            LocalSchedule.schedule(c)
            "Scheduled (id ${task.id}), next run ${SimpleDateFormat("EEE yyyy-MM-dd HH:mm", Locale.ENGLISH).format(next)}."
        }
        "schedule_list" -> ScheduledTaskStore(c).list().joinToString("\n") {
            "- ${it.title} · ${it.frequency} ${it.date.takeIf { _ -> it.frequency == "once" }.orEmpty()} ${it.weekdays.joinToString(",")} ${it.time}${if (it.enabled) "" else " (paused)"} · id ${it.id}"
        }.ifBlank { "Nothing scheduled." }
        "schedule_delete" -> {
            val key = a.optString("id").trim().also { require(it.isNotBlank()) { "id missing" } }
            val store = ScheduledTaskStore(c)
            val t = store.list().let { l -> l.firstOrNull { it.id == key } ?: l.firstOrNull { it.title.equals(key, true) } } ?: error("no scheduled task \"$key\"")
            store.delete(t.id)
            LocalSchedule.schedule(c)
            "Deleted: ${t.title}."
        }
        else -> null
    }

    private fun String.windowedCount(find: String): Int { var n = 0; var at = indexOf(find); while (at >= 0) { n++; at = indexOf(find, at + 1) }; return n }

    /** As the harness: the content before goes to the history (the last 30). */
    private fun writeDoc(project: String, before: String, text: String) {
        val now = System.currentTimeMillis()
        if (before.isNotBlank() && before != text) {
            val id = UUID.randomUUID().toString().replace("-", "").take(12)
            StoreApi.put(WorkDocActivity.VERSION_KIND, id, JSONObject().put("id", id).put("project", project).put("content", before).put("at", now)
                .put("by", "assistant").put("note", ""))
            StoreApi.list(WorkDocActivity.VERSION_KIND).filter { it.data?.optString("project") == project }.sortedByDescending { it.data!!.optLong("at") }
                .drop(30).forEach { StoreApi.delete(WorkDocActivity.VERSION_KIND, it.id) }
        }
        StoreApi.put(WorkDocActivity.KIND, project, JSONObject().put("id", project).put("project", project).put("content", text).put("updatedAt", now).put("by", "assistant"))
    }

    // ---- pages ------------------------------------------------------------------------------------------------------

    private fun latest(p: JSONObject): JSONObject = p.optJSONArray("versions")?.let { it.optJSONObject(it.length() - 1) } ?: error("empty page")

    private fun page(c: Context, a: JSONObject, turn: LocalTurn): JSONObject {
        val id = a.optString("id").trim()
        val all = ArtifactStore(c).all()
        return if (id.isNotBlank()) all.firstOrNull { it.optString("id") == id } ?: error("no page \"$id\"")
            else all.firstOrNull { it.optString("conversation") == turn.conversation } ?: error("no page in this conversation yet")
    }

    private fun keep(c: Context, turn: LocalTurn, title: String, type: String, content: String): String {
        val store = ArtifactStore(c)
        val p = store.get(store.create(title, type, content, c.getString(R.string.airanis_local_page_made)))!!.put("conversation", turn.conversation)
        store.save(p)
        show(p, turn)
        return "Made (id ${p.optString("id")}): the person opens it from the conversation. Say in one sentence what it is."
    }

    /** Its card under the answer (the harness's "artifact" widget). */
    private fun show(p: JSONObject, turn: LocalTurn) {
        val v = latest(p)
        turn.onEvent(HarnessApi.Event.Shown(Widget(UUID.randomUUID().toString().take(12), "artifact", p.optString("title"), JSONObject().put("id", p.optString("id"))
            .put("type", p.optString("type")).put("version", v.optInt("n")).put("lines", v.optString("content").count { it == '\n' } + 1))))
    }

    /** The harness's page (builtin/checklist_page.py; assets/airanis/checklist.html is its PAGE) with these items. */
    fun checklistPage(c: Context, title: String, intro: String, raw: JSONArray): String {
        val used = mutableSetOf<String>()
        val items = (0 until minOf(raw.length(), 200)).mapNotNull { i ->
            val r = raw.optJSONObject(i) ?: JSONObject().put("title", raw.optString(i))
            val name = r.optString("title").trim().ifBlank { return@mapNotNull null }
            val base = Normalizer.normalize(name, Normalizer.Form.NFKD).replace(Regex("[^\\x00-\\x7F]"), "").lowercase()
                .replace(Regex("[^a-z0-9]+"), "-").trim('-').take(60).ifBlank { "item" }
            val id = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { used.add(it) }
            JSONObject().put("id", id).put("title", name).apply {
                for (k in listOf("hint", "explanation", "group")) r.optString(k).trim().takeIf { it.isNotBlank() }?.let { put(k, it) } }
        }
        require(items.isNotEmpty()) { "items missing" }
        fun json(o: Any) = o.toString().replace("<", "\\u003c")
        val labels = JSONObject().put("found", c.getString(R.string.airanis_local_checklist_found)).put("all", c.getString(R.string.airanis_local_checklist_all))
        val values = mapOf("@TITLE@" to android.text.Html.escapeHtml(title), "@INTRO@" to android.text.Html.escapeHtml(intro),
            "@LABELS@" to json(labels), "@ITEMS@" to "[\n" + items.joinToString(",\n") { json(it) } + "\n]")
        // In one pass: a title holding "@ITEMS@" stays a title.
        return Regex("@(TITLE|INTRO|LABELS|ITEMS)@").replace(c.assets.open("airanis/checklist.html").bufferedReader().use { it.readText() }) { values.getValue(it.value) }
    }
}

/**
 * Scheduled tasks without a server: an alarm at the next one's time, then the assistant of the phone (LocalHarness)
 * carries it out in the background, writes the exchange in the task's conversation and notifies. A phone that was off
 * catches up once when it starts again.
 */
object LocalSchedule {
    private const val TAG = "AiranisSchedule"

    /** The first run after [after] (milliseconds), or null: a date that is past, or unreadable. */
    fun next(t: ScheduledTask, after: Long): Long? {
        val (h, m) = Regex("""^(\d{1,2}):(\d{2})$""").matchEntire(t.time)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() } ?: return null
        if (h > 23 || m > 59) return null
        if (t.frequency == "once") {
            val day = runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }.parse(t.date) }.getOrNull() ?: return null
            return Calendar.getInstance().apply { time = day; set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m) }.timeInMillis.takeIf { it > after }
        }
        val codes = listOf("SU", "MO", "TU", "WE", "TH", "FR", "SA")
        for (d in 0..7) {
            val at = Calendar.getInstance().apply { timeInMillis = after; add(Calendar.DAY_OF_MONTH, d)
                set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
            if (at.timeInMillis > after && (t.frequency == "daily" || codes[at.get(Calendar.DAY_OF_WEEK) - 1] in t.weekdays)) return at.timeInMillis
        }
        return null
    }

    /** When a kept task is due: after its last run, and after its last change (a pause ended does not catch up). */
    fun due(t: ScheduledTask): Long? = if (!t.enabled) null else next(t, maxOf(t.lastRunAt, t.updatedAt))

    private fun intent(c: Context) = PendingIntent.getBroadcast(c, 0, Intent(c, LocalScheduleReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** Starts what is due and sets the alarm of the next one. Cheap: call often. */
    fun schedule(c: Context) {
        if (!Airanis.config.local) return
        val app = c.applicationContext
        val am = app.getSystemService(AlarmManager::class.java)
        val now = System.currentTimeMillis()
        val (late, coming) = ScheduledTaskStore(app).list().mapNotNull { t -> due(t)?.let { t to it } }.partition { it.second <= now }
        late.forEach { enqueue(app, it.first.id) }
        val at = coming.minOfOrNull { it.second }
        runCatching {
            when {
                at == null -> am.cancel(intent(app))
                Alarms.canExact(app) -> am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(app))
                else -> am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(app))
            }
        }.onFailure { Log.w(TAG, "alarm", it) }
    }

    /** Now, whatever its time. */
    fun enqueue(c: Context, id: String) {
        val network = Constraints.Builder().setRequiredNetworkType(if (LocalLlm.source(c) == LocalModel.NEVER) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED).build()
        WorkManager.getInstance(c).enqueueUniqueWork("airanis-task-$id", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<LocalScheduleWorker>().setInputData(workDataOf("id" to id)).setConstraints(network)
                // At its time even when the phone sleeps (Android 12+; before, it would need a notification of its own).
                .apply { if (android.os.Build.VERSION.SDK_INT >= 31) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }.build())
    }

    /** Blocking: carries [id] out, keeps the exchange in its conversation, notifies. */
    fun run(c: Context, id: String) {
        val store = ScheduledTaskStore(c)
        val t = store.list().firstOrNull { it.id == id } ?: return
        val conversations = ConversationStore(c)
        val conv = conversations.get(t.conversationId) ?: Conversation(title = t.title)
        val text = StringBuilder()
        val shown = mutableListOf<Widget>()
        var failed = ""
        try {
            val turn = ChatTurn.prepare(c, conv, ChatOptions.load(c))
            KeepAliveService.around(c) {
                LocalHarness.chat(listOf(Message("user", t.prompt)), turn.options, turn.memories, turn.instructions, conv.id, "", false,
                    projectId = conv.projectId.orEmpty(), unattended = true, onCall = {}) { e ->
                    when (e) {
                        is HarnessApi.Event.Text -> text.append(e.text)
                        is HarnessApi.Event.Shown -> shown += e.widget
                        is HarnessApi.Event.Failed -> failed = e.message
                        else -> Unit
                    }
                }
            }
        } catch (e: Exception) { failed = e.message ?: e.javaClass.simpleName }
        val now = System.currentTimeMillis()
        val answer = text.toString().trim().ifBlank { c.getString(R.string.airanis_answer_failed, failed) }
        // Read again: the person may have written in it, changed the task or deleted it meanwhile.
        val latest = conversations.get(conv.id) ?: conv
        conversations.save(latest.copy(messages = latest.messages + Message("user", t.prompt) + Message("assistant", answer, failed = text.isBlank(), widgets = shown), updatedAt = now))
        store.list().firstOrNull { it.id == id }?.let {
            store.save(it.copy(lastRunAt = now, conversationId = conv.id, lastError = failed.take(200), enabled = it.enabled && it.frequency != "once")) }
        Notifier.answer(c, t.title, answer, conv.id)
    }
}

class LocalScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = LocalSchedule.schedule(context)
}

class LocalScheduleWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (Airanis.config.local) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            LocalSchedule.run(applicationContext, inputData.getString("id").orEmpty())
            LocalSchedule.schedule(applicationContext)
        }
        return Result.success()
    }
}
