package org.airanis.core.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.Airanis
import org.airanis.core.Assistant
import org.airanis.core.AssistantStore
import org.airanis.core.EmailApi
import org.airanis.core.LibraryDoc
import org.airanis.core.LibraryStore
import org.airanis.core.MemoryApi
import org.airanis.core.ProjectStore
import org.airanis.core.R
import org.json.JSONObject
import java.io.File

private fun Activity.toast(text: CharSequence) = Notice.makeText(this, text, Toast.LENGTH_LONG).show()

private fun note(a: Activity, text: CharSequence): View = Ui.text(a, text, Ui.T.SMALL, Ui.muted(a)).apply {
    setPadding(Ui.dp(a, 6), Ui.dp(a, 10), Ui.dp(a, 6), Ui.dp(a, 6))
}

/**
 * The library: documents whose text the assistant reads in the conversations of their place. Opened from a
 * project, it holds that project's documents; otherwise the general ones (read by every chat outside projects),
 * followed by each project's.
 */
class LibraryActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private val store by lazy { LibraryStore(this) }
    private var projectId: String? = null
    private var assistant: Assistant? = null            // one kept apart: its documents only
    private var busy = 0
    private lateinit var selection: Selection

    private val pick = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        val memory = assistant?.memoryName ?: ProjectStore(this).project(projectId)?.memoryName ?: Airanis.config.documentsMemory
        busy += uris.size; render()
        for (uri in uris) lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching { store.add(uri, projectId, memory, assistant?.id) }
            withContext(Dispatchers.Main) {
                busy--
                result.exceptionOrNull()?.let { e ->
                    toast(getString(if (e is IllegalArgumentException) R.string.airanis_library_unsupported else R.string.airanis_library_failed, e.message.orEmpty()))
                }
                render()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        projectId = intent.getStringExtra(ProjectActivity.EXTRA_PROJECT)
        assistant = intent.getStringExtra(EXTRA_ASSISTANT)?.let { runCatching { Assistant.from(JSONObject(it)) }.getOrNull() }?.takeIf { it.memoryName.isNotEmpty() }
        page = Ui.scrollScreen(this, Ui.column(this).apply {
            addView(Ui.topBar(this@LibraryActivity, getString(R.string.airanis_library),
                actions = listOf(Ui.Action(R.drawable.airanis_ic_check, getString(R.string.airanis_select)) { selection.action().onClick() }, FileGallery.switcher(this@LibraryActivity) { render() },
                    Ui.Action(R.drawable.airanis_ic_add, getString(R.string.airanis_add_documents)) { pick.launch(arrayOf("*/*")) })), Ui.lp())
            // Documents of a project stay on their own; the account's library has its tabs: Creations, Vault.
            if (projectId == null && assistant == null) addView(libraryTabs(this@LibraryActivity, "documents") { sync(asked = true) }, Ui.lp())
        })
        fun doc(f: GalleryFile) = store.everything().first { "doc:${it.id}" == f.key }
        selection = Selection(this, page, vault = false, remove = { store.remove(doc(it)); runCatching { store.sync() } },
            toVault = { f -> org.airanis.core.Vault.add(org.airanis.core.Files.Picked(f.name, f.type, f.load()), "android") }, menu = null,
            seal = if (!org.airanis.core.Seal.offered(this)) null else { files -> SealUi.seal(this, files.joinToString("\n") { it.name }, { files.forEach { org.airanis.core.Seal.document(this, doc(it)) } }) { selection.end(); render() } }) { render() }
    }

    override fun onResume() {
        super.onResume()
        render()
        sync()
    }

    private fun sync(asked: Boolean = false) {
        lifecycleScope.launch(Dispatchers.IO) {
            val done = runCatching { store.sync() }
            withContext(Dispatchers.Main) { render(); if (asked && done.isFailure) refreshFailed(this@LibraryActivity) }
        }
    }

    private fun render() {
        page.removeAllViews()
        selection.fresh()
        val projects = ProjectStore(this)
        val here = projects.project(projectId)
        page.addView(note(this, if (assistant != null) getString(R.string.airanis_library_assistant_hint, assistant!!.name) else if (here != null) getString(R.string.airanis_library_project_hint, here.name) else getString(R.string.airanis_library_hint)))
        if (busy > 0) page.addView(Ui.group(this, Ui.listRow(this, resources.getQuantityString(R.plurals.airanis_library_adding, busy, busy))), Ui.lp())
        section(null, store.list(projectId, assistant?.id))
        if (projectId == null && assistant == null) store.everything().filter { it.projectId != null }.groupBy { it.projectId }.forEach { (pid, docs) ->
            section(projects.project(pid)?.name ?: getString(R.string.airanis_project), docs)
        }
        if (projectId == null && assistant == null) {
            val names = AssistantStore(this).list().associate { it.id to it.name }
            store.everything().filter { it.assistantId != null }.groupBy { it.assistantId }.forEach { (id, docs) -> section(names[id] ?: getString(R.string.airanis_assistants), docs) }
        }
        selection.settle()
    }

    private fun section(title: String?, docs: List<LibraryDoc>) {
        if (title != null) page.addView(Ui.section(this, title))
        if (docs.isEmpty()) {
            if (title == null && busy == 0) page.addView(Ui.group(this, Ui.listRow(this, getString(R.string.airanis_library_empty), getString(R.string.airanis_add_documents)) { pick.launch(arrayOf("*/*")) }), Ui.lp().apply { topMargin = Ui.dp(this@LibraryActivity, 8) })
            return
        }
        page.addView(FileGallery.view(this, docs.sortedByDescending { it.createdAt }.map {
            GalleryFile.of(store, it, resources.getQuantityString(R.plurals.airanis_passages, it.passages, it.passages))
        }, selection), Ui.lp().apply { topMargin = Ui.dp(this@LibraryActivity, 8) })
    }

    companion object {
        private const val EXTRA_ASSISTANT = "assistant"
        fun open(a: Activity, x: Assistant) = a.startActivity(Intent(a, LibraryActivity::class.java).putExtra(EXTRA_ASSISTANT, x.toJson().toString()))
        fun open(a: Activity, projectId: String? = null) = a.startActivity(Intent(a, LibraryActivity::class.java).putExtra(ProjectActivity.EXTRA_PROJECT, projectId))
    }
}

/** What the assistant remembers in one memory (the chat's or a project's): search, correct, forget, add. */
class MemoryActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private lateinit var list: LinearLayout
    private lateinit var memory: String
    private var query = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        memory = intent.getStringExtra(EXTRA_MEMORY) ?: Airanis.config.memoryName
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_memory),
            actions = listOf(Ui.Action(R.drawable.airanis_ic_add, getString(R.string.airanis_memory_add)) { add() })))
        intent.getStringExtra(EXTRA_TITLE)?.let { page.addView(note(this, getString(R.string.airanis_memory_of, it))) }
        val search = Ui.field(this, getString(R.string.airanis_memory_search)).apply {
            imeOptions = EditorInfo.IME_ACTION_SEARCH; isSingleLine = true
            setOnEditorActionListener { v, _, _ -> query = v.text.toString().trim(); load(); true }
        }
        page.addView(search, Ui.lp().apply { topMargin = Ui.dp(this@MemoryActivity, 8) })
        // The main memory: its documents apart, and what comes up from the projects.
        if (memory == Airanis.config.memoryName && intent.getStringExtra(EXTRA_TITLE) == null) {
            extras = Ui.column(this)
            page.addView(extras, Ui.lp())
            drawExtras(null)
            lifecycleScope.launch(Dispatchers.IO) {
                val state = MemoryApi.synthesis()
                withContext(Dispatchers.Main) { drawExtras(state) }
            }
        }
        list = Ui.column(this)
        page.addView(list, Ui.lp())
        load()
    }

    private var extras: LinearLayout? = null

    private fun drawExtras(state: org.json.JSONObject?) {
        val box = extras ?: return
        box.removeAllViews()
        val rows = mutableListOf<android.view.View>(
            Ui.listRow(this, getString(R.string.airanis_memory_documents), getString(R.string.airanis_memory_documents_hint)) {
                open(this, Airanis.config.documentsMemory, getString(R.string.airanis_memory_documents))
            })
        if (state != null) {
            val last = state.optLong("last")
            val detail = when {
                state.optBoolean("running") -> getString(R.string.airanis_memory_synthesis_running)
                last > 0 -> getString(R.string.airanis_memory_synthesis_last,
                    android.text.format.DateUtils.getRelativeTimeSpanString(last).toString(), state.optInt("facts"))
                else -> getString(R.string.airanis_memory_synthesis_never)
            }
            rows += Ui.listRow(this, getString(R.string.airanis_memory_synthesis), detail) {
                lifecycleScope.launch(Dispatchers.IO) {
                    val ok = runCatching { MemoryApi.synthesizeNow() }.isSuccess
                    withContext(Dispatchers.Main) {
                        toast(getString(if (ok) R.string.airanis_memory_synthesis_started else R.string.airanis_unavailable))
                        drawExtras(state.put("running", ok))
                    }
                }
            }
        }
        box.addView(Ui.group(this, *rows.toTypedArray()), Ui.lp().apply { topMargin = Ui.dp(this@MemoryActivity, 8) })
    }

    private fun load() {
        list.removeAllViews()
        list.addView(note(this, getString(R.string.airanis_loading)))
        lifecycleScope.launch(Dispatchers.IO) {
            val items = runCatching { if (query.isBlank()) MemoryApi.items(memory) else MemoryApi.search(memory, query, 20) }
            withContext(Dispatchers.Main) {
                list.removeAllViews()
                val shown = items.getOrNull()?.filter { it.kind !in setOf("bulk", "signature") }
                when {
                    shown == null -> list.addView(note(this@MemoryActivity, getString(R.string.airanis_unavailable)))
                    shown.isEmpty() -> list.addView(note(this@MemoryActivity, getString(if (query.isBlank()) R.string.airanis_memory_empty else R.string.airanis_no_results)))
                    else -> {
                        list.addView(note(this@MemoryActivity, resources.getQuantityString(R.plurals.airanis_memories, shown.size, shown.size)))
                        list.addView(Ui.group(this@MemoryActivity, *shown.map { m ->
                            Ui.listRow(this@MemoryActivity, m.text, if (m.kind == "synthesis" && m.projectTitle.isNotBlank())
                                getString(R.string.airanis_memory_from_project, m.projectTitle, m.timestamp.take(10)) else m.timestamp.take(10)) { menu(m) }
                        }.toTypedArray()), Ui.lp())
                    }
                }
            }
        }
    }

    private fun menu(m: MemoryApi.Item) {
        Sheet.show(this, getString(R.string.airanis_memory), listOf(
            Sheet.item(getString(R.string.airanis_correct), R.drawable.airanis_ic_edit) { edit(m) },
            Sheet.item(getString(R.string.airanis_forget), R.drawable.airanis_ic_delete, danger = true) {
                background { MemoryApi.delete(memory, m.id) }
            }), m.text.take(160))
    }

    private fun edit(m: MemoryApi.Item) = textDialog(R.string.airanis_correct, m.text) { t -> background { MemoryApi.edit(memory, m.id, t) } }

    private fun add() = textDialog(R.string.airanis_memory_add, "") { t -> background { MemoryApi.remember(memory, t) } }

    private fun textDialog(title: Int, value: String, onOk: (String) -> Unit) {
        val field = Ui.field(this, getString(R.string.airanis_memory_text), value).apply { minLines = 3; gravity = Gravity.TOP }
        Popup(this).setTitle(title).setView(FrameLayout(this).apply {
            setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), 0); addView(field)
        }).setPositiveButton(android.R.string.ok) { _, _ -> field.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onOk) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun background(work: () -> Unit) {
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = runCatching(work).isSuccess
            withContext(Dispatchers.Main) { if (!ok) toast(getString(R.string.airanis_unavailable)); load() }
        }
    }

    companion object {
        const val EXTRA_MEMORY = "memory"
        const val EXTRA_TITLE = "title"
        fun open(a: Activity, memory: String? = null, title: String? = null) =
            a.startActivity(Intent(a, MemoryActivity::class.java).putExtra(EXTRA_MEMORY, memory).putExtra(EXTRA_TITLE, title))
    }
}

/** Requests by email: the assistant's address, who may write to it, and the messages received. */
class EmailActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_email)))
    }

    override fun onResume() { super.onResume(); load() }

    private fun load() {
        page.removeAllViews()
        page.addView(note(this, getString(R.string.airanis_loading)))
        lifecycleScope.launch(Dispatchers.IO) {
            val settings = runCatching { EmailApi.settings() }.getOrNull()
            val mails = if (settings == null) null else runCatching { EmailApi.messages() }.getOrNull()
            withContext(Dispatchers.Main) { render(settings, mails) }
        }
    }

    private fun render(settings: EmailApi.Settings?, mails: List<EmailApi.Mail>?) {
        page.removeAllViews()
        if (settings == null || settings.address.isBlank()) { page.addView(note(this, getString(R.string.airanis_email_off))); return }
        page.addView(note(this, getString(R.string.airanis_email_hint, settings.address, settings.trigger)))
        page.addView(Ui.section(this, getString(R.string.airanis_email_senders)))
        val rows = settings.senders.map { s ->
            Ui.switchRow(this, s.email, s.label, s.enabled) { on -> saveSenders(settings.senders.map { if (it.email == s.email) it.copy(enabled = on) else it }) }
                .apply { setOnLongClickListener { saveSenders(settings.senders - s); true } }
        } + Ui.listRow(this, getString(R.string.airanis_email_add_sender), getString(R.string.airanis_email_remove_hint)) { addSender(settings) }
        page.addView(Ui.group(this, *rows.toTypedArray()), Ui.lp())

        page.addView(Ui.section(this, getString(R.string.airanis_email_received)))
        if (mails.isNullOrEmpty()) { page.addView(note(this, getString(if (mails == null) R.string.airanis_unavailable else R.string.airanis_email_none))); return }
        page.addView(Ui.group(this, *mails.map { m ->
            Ui.listRow(this, m.subject.ifBlank { getString(R.string.airanis_no_subject) },
                listOf(m.sender, statusLabel(m.status), DateUtils.getRelativeTimeSpanString((m.receivedAt * 1000).toLong()).toString()).joinToString(" · ")) { detail(m.id) }
        }.toTypedArray()), Ui.lp())
    }

    private fun statusLabel(s: String) = when (s) {
        "processed" -> getString(R.string.airanis_email_answered)
        "quarantined" -> getString(R.string.airanis_email_quarantined)
        "error" -> getString(R.string.airanis_email_failed)
        "ignored" -> getString(R.string.airanis_email_ignored)
        else -> getString(R.string.airanis_email_waiting)
    }

    private fun detail(id: String) {
        lifecycleScope.launch(Dispatchers.IO) {
            val m = runCatching { EmailApi.message(id) }.getOrNull()
            withContext(Dispatchers.Main) {
                if (m == null) { toast(getString(R.string.airanis_unavailable)); return@withContext }
                val items = mutableListOf<Sheet.Item>()
                if (m.conversationId.isNotBlank()) items += Sheet.item(getString(R.string.airanis_open_conversation), R.drawable.airanis_ic_new_chat) {
                    ChatActivity.open(this@EmailActivity, conversationId = m.conversationId)
                }
                items += Sheet.item(getString(R.string.airanis_email_retry), R.drawable.airanis_ic_refresh) { act { EmailApi.retry(m.id) } }
                items += Sheet.item(getString(R.string.airanis_delete), R.drawable.airanis_ic_delete, danger = true) { act { EmailApi.delete(m.id) } }
                val text = listOf(m.body.take(600), m.response.takeIf { it.isNotBlank() }?.let { "\n" + getString(R.string.airanis_email_reply) + "\n" + it.take(600) },
                    m.error.takeIf { it.isNotBlank() }).filterNotNull().joinToString("\n")
                Sheet.show(this@EmailActivity, m.subject.ifBlank { getString(R.string.airanis_no_subject) }, items, m.sender + "\n\n" + text)
            }
        }
    }

    private fun addSender(settings: EmailApi.Settings) {
        val field = Ui.field(this, "name@example.org").apply { inputType = android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or android.text.InputType.TYPE_CLASS_TEXT }
        Popup(this).setTitle(R.string.airanis_email_add_sender).setView(FrameLayout(this).apply {
            setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), 0); addView(field)
        }).setPositiveButton(android.R.string.ok) { _, _ ->
            val e = field.text.toString().trim()
            if (e.contains('@')) saveSenders(settings.senders + EmailApi.Sender(e, "", true))
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun saveSenders(list: List<EmailApi.Sender>) = act { EmailApi.saveSenders(list) }

    private fun act(work: () -> Unit) {
        lifecycleScope.launch(Dispatchers.IO) {
            val error = runCatching(work).exceptionOrNull()
            withContext(Dispatchers.Main) { error?.let { toast(it.message ?: getString(R.string.airanis_unavailable)) }; load() }
        }
    }
}
