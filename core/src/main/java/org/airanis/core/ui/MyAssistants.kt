package org.airanis.core.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.Airanis
import org.airanis.core.Assistant
import org.airanis.core.AssistantStore
import org.airanis.core.ConversationStore
import org.airanis.core.HarnessApi
import org.airanis.core.R
import org.airanis.core.Sharing
import org.json.JSONObject

/** The person's assistants and those shared with them: read, start a chat with one, share it, send it as a file. */
class AssistantsActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private val store by lazy { AssistantStore(this) }
    private var leaving: Assistant? = null

    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) bring(uri) }
    private val target = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val x = leaving; leaving = null
        if (uri != null && x != null) lifecycleScope.launch(Dispatchers.IO) {
            val ok = runCatching { contentResolver.openOutputStream(uri, "wt")!!.use { it.write(x.toFile().toByteArray()) } }.isSuccess
            withContext(Dispatchers.Main) { say(if (ok) R.string.airanis_assistant_saved else R.string.airanis_unavailable) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_assistants),
            actions = listOf(Ui.Action(R.drawable.airanis_ic_add, getString(R.string.airanis_assistant_new)) { AssistantEditActivity.open(this) })))
    }

    override fun onResume() {
        super.onResume()
        render()
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { store.sync() }
            if (!Airanis.config.local) runCatching { ConversationStore(this@AssistantsActivity).sync() }         // reads what is shared too
            withContext(Dispatchers.Main) { render() }
        }
    }

    private fun say(text: Int) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun render() {
        page.removeAllViews()
        page.addView(Ui.text(this, getString(R.string.airanis_assistants_hint), Ui.T.SMALL, Ui.muted(this)).apply { setPadding(Ui.dp(context, 6), Ui.dp(context, 8), Ui.dp(context, 6), Ui.dp(context, 12)) })
        val mine = store.list()
        page.addView(Ui.group(this, *(mine.map { x -> Ui.listRow(this, x.name, x.description) { open(x, null) } } +
            Ui.listRow(this, getString(R.string.airanis_assistant_open_file), color = Ui.accent(this)) { pick.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }).toTypedArray()), Ui.lp())
        val theirs = Sharing.assistants(this)
        if (theirs.isEmpty()) return
        page.addView(Ui.section(this, getString(R.string.airanis_shared_with_me)))
        page.addView(Ui.group(this, *theirs.map { s -> Ui.listRow(this, s.assistant.name, listOf(getString(R.string.airanis_shared_by, s.ownerName), s.assistant.description)
            .filter { it.isNotBlank() }.joinToString(" · ")) { open(s.assistant, s.ownerName) } }.toTypedArray()), Ui.lp())
    }

    /** What it is told is always readable before it is used: someone else may have written it. */
    private fun open(x: Assistant, from: String?) {
        Sheet.show(this, x.name, listOfNotNull(
            Sheet.item(getString(R.string.airanis_new_chat), R.drawable.airanis_ic_new_chat) { ChatActivity.openWith(this, x) },
            Sheet.item(getString(R.string.airanis_assistant_instructions), R.drawable.airanis_ic_notes) {
                AlertDialog.Builder(this).setTitle(x.name).setMessage(x.instructions + if (x.tools.isEmpty()) "" else "\n\n" + getString(R.string.airanis_assistant_tools, x.tools.joinToString(", ")))
                    .setPositiveButton(android.R.string.ok, null).show() },
            if (x.memoryName.isEmpty()) null else Sheet.item(getString(R.string.airanis_library), R.drawable.airanis_ic_library) { LibraryActivity.open(this, x) },
            if (x.memoryName.isEmpty()) null else Sheet.item(getString(R.string.airanis_memory), R.drawable.airanis_ic_person) { MemoryActivity.open(this, x.memoryName, x.name) },
            if (from != null) Sheet.item(getString(R.string.airanis_assistant_copy), R.drawable.airanis_ic_add) {
                store.save(x.copy(id = java.util.UUID.randomUUID().toString(), createdAt = System.currentTimeMillis())); onResume() }
            else Sheet.item(getString(R.string.airanis_edit), R.drawable.airanis_ic_edit) { AssistantEditActivity.open(this, x.id) },
            if (from != null || Airanis.config.local) null else Sheet.item(getString(R.string.airanis_share_with), R.drawable.airanis_ic_person) {
                ShareWith.show(this, "assistant", x.id, x.name, before = { store.sync() }) },
            Sheet.item(getString(R.string.airanis_assistant_to_file), R.drawable.airanis_ic_share) {
                leaving = x; target.launch(x.name.replace(Regex("[^\\p{L}\\p{N} _-]"), "").ifBlank { "assistant" } + ".airanis-assistant.json") },
            if (from != null) null else Sheet.item(getString(R.string.airanis_delete), R.drawable.airanis_ic_delete, danger = true) {
                AlertDialog.Builder(this).setMessage(getString(if (x.memoryName.isEmpty()) R.string.airanis_assistant_delete else R.string.airanis_assistant_delete_apart, x.name)).setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.airanis_delete) { _, _ -> erase(x) }.show() }),
            listOfNotNull(from?.let { getString(R.string.airanis_shared_by, it) }, x.description.ifBlank { null }).joinToString(" · "))
    }

    /** With what it alone remembers and reads; kept when that cannot be erased (no network), to try again. */
    private fun erase(x: Assistant) {
        if (x.memoryName.isEmpty()) { store.delete(x.id); onResume(); return }
        lifecycleScope.launch(Dispatchers.IO) {
            val r = runCatching {
                val library = org.airanis.core.LibraryStore(this@AssistantsActivity)
                library.everything().filter { it.assistantId == x.id }.forEach(library::remove)
                org.airanis.core.MemoryApi.forgetAll(x.memoryName)
                store.delete(x.id)
            }
            withContext(Dispatchers.Main) { if (r.isFailure) say(R.string.airanis_unavailable); onResume() }
        }
    }

    /** A file is read by the person, in the editor, before it is kept. */
    private fun bring(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            val x = runCatching { contentResolver.openInputStream(uri)!!.use { s -> val b = ByteArray(100_001); var n = 0
                while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }
                if (n > 100_000) null else Assistant.fromFile(String(b, 0, n)) } }.getOrNull()
            withContext(Dispatchers.Main) { if (x == null) say(R.string.airanis_assistant_not_one) else AssistantEditActivity.open(this@AssistantsActivity, from = x) }
        }
    }
}

class AssistantEditActivity : AppCompatActivity() {
    private val store by lazy { AssistantStore(this) }
    private var tools = listOf<String>()
    private var apart = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = this
        val known = store.assistant(intent.getStringExtra(EXTRA_ID))
        val x = known ?: intent.getStringExtra(EXTRA_FROM)?.let { Assistant.from(JSONObject(it)) } ?: Assistant()
        tools = savedInstanceState?.getStringArray("tools")?.toList() ?: x.tools
        apart = savedInstanceState?.getBoolean("apart") ?: x.apart
        val page = Ui.scrollScreen(this, Ui.topBar(this, getString(if (known == null) R.string.airanis_assistant_new else R.string.airanis_edit)))
        // Ids: what is being typed survives a rotation.
        fun field(id: Int, title: Int, hint: Int, value: String, lines: Int = 1) = Ui.field(c, getString(hint), value).also { f ->
            f.id = id
            if (lines == 1) f.isSingleLine = true else { f.minLines = lines; f.gravity = Gravity.TOP }
            page.addView(Ui.section(c, getString(title))); page.addView(f, Ui.lp())
        }
        val name = field(1001, R.string.airanis_my_assistant_name, R.string.airanis_my_assistant_name_hint, x.name)
        val description = field(1002, R.string.airanis_assistant_description, R.string.airanis_assistant_description_hint, x.description)
        val instructions = field(1003, R.string.airanis_assistant_instructions, R.string.airanis_assistant_instructions_hint, x.instructions, 6)
        val starters = field(1004, R.string.airanis_assistant_starters, R.string.airanis_assistant_starters_hint, x.starters.joinToString("\n"), 3)
        page.addView(Ui.group(c, Ui.switchRow(c, getString(R.string.airanis_assistant_apart), getString(R.string.airanis_assistant_apart_hint), apart) { apart = it }), Ui.lp().apply { topMargin = Ui.dp(c, 16) })
        val box = Ui.column(c)
        page.addView(box, Ui.lp())
        lifecycleScope.launch(Dispatchers.IO) {
            val groups = runCatching { HarnessApi.toolGroups() }.getOrNull().orEmpty()
            withContext(Dispatchers.Main) {
                if (groups.isEmpty()) return@withContext
                box.addView(Ui.section(c, getString(R.string.airanis_project_defaults)))
                box.addView(Ui.group(c, *groups.map { g -> Ui.switchRow(c, g.label, g.description, g.id in tools) { on -> tools = if (on) tools + g.id else tools - g.id } }.toTypedArray()), Ui.lp())
            }
        }
        page.addView(Ui.button(c, getString(R.string.airanis_save)) {
            // Through from(): the same lengths whoever wrote it.
            val done = Assistant.from(x.copy(name = name.text.toString(), description = description.text.toString(), instructions = instructions.text.toString(),
                tools = tools, apart = apart, starters = starters.text.toString().split("\n")).toJson())
            if (done.name.isEmpty()) { name.error = getString(R.string.airanis_assistant_needs); return@button }
            if (done.instructions.isEmpty()) { instructions.error = getString(R.string.airanis_assistant_needs); return@button }
            store.save(done)
            finish()                                // the list sends it to the store
        }, Ui.lp().apply { topMargin = Ui.dp(c, 24) })
    }

    override fun onSaveInstanceState(out: Bundle) { super.onSaveInstanceState(out); out.putStringArray("tools", tools.toTypedArray()); out.putBoolean("apart", apart) }

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_FROM = "from"
        fun open(a: AppCompatActivity, id: String? = null, from: Assistant? = null) =
            a.startActivity(Intent(a, AssistantEditActivity::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_FROM, from?.toJson()?.toString()))
    }
}
