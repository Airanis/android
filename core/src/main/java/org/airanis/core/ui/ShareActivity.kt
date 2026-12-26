package org.airanis.core.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.format.DateUtils
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.Auth
import org.airanis.core.ConversationStore
import org.airanis.core.LibraryStore
import org.airanis.core.ProjectStore
import org.airanis.core.R
import org.airanis.core.Airanis
import org.airanis.core.Task
import org.airanis.core.TaskStore
import org.airanis.core.Background
import java.io.File

/**
 * What another app shares (Android's Share menu): a text, a link, photos, files. Nothing is done before the person
 * chooses where it goes: a new chat (in a project or not), an existing conversation, the library, the tasks. In a
 * chat, it is attached to the message field, not sent.
 */
class ShareActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private var text = ""
    private var files = listOf<File>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_share_title)))
        if (!Auth(this).isSignedIn) { Toast.makeText(this, R.string.airanis_sign_in_first, Toast.LENGTH_LONG).show(); ChatActivity.open(this, back = false); finish(); return }
        page.addView(Ui.group(this, Ui.listRow(this, getString(R.string.airanis_loading))), Ui.lp())
        val i = intent
        lifecycleScope.launch(Dispatchers.IO) {
            File(cacheDir, FOLDER).listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 3_600_000 }?.forEach { it.deleteRecursively() }
            text = listOfNotNull(i.getStringExtra(Intent.EXTRA_SUBJECT), i.getStringExtra(Intent.EXTRA_TEXT))
                .map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n")
            files = streams(i).mapNotNull { copy(it) }
            withContext(Dispatchers.Main) { render() }
        }
    }

    @Suppress("DEPRECATION")
    private fun streams(i: Intent): List<Uri> = when (i.action) {
        Intent.ACTION_SEND -> listOfNotNull(if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableExtra(Intent.EXTRA_STREAM))
        Intent.ACTION_SEND_MULTIPLE -> (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java) else i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)).orEmpty()
        else -> emptyList()
    }.take(MAX_FILES)

    /** A copy in the app's cache, under its own name: the permission to read what was shared ends with this screen. */
    private fun copy(uri: Uri): File? = runCatching {
        val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment ?: "file"
        val dir = File(cacheDir, "$FOLDER/${System.nanoTime()}").apply { mkdirs() }
        val out = File(dir, name.replace('/', '_').take(120))
        contentResolver.openInputStream(uri)!!.use { input -> out.outputStream().use { input.copyTo(it) } }
        out.takeIf { it.length() > 0 }
    }.getOrNull()

    private fun render() {
        val c = this
        page.removeAllViews()
        if (text.isBlank() && files.isEmpty()) {
            page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_share_nothing))), Ui.lp()); return
        }
        val what = (files.map { it.name } + listOfNotNull(text.takeIf { it.isNotBlank() }?.replace('\n', ' ')?.take(140))).joinToString("\n")
        page.addView(Ui.text(c, what, Ui.T.SMALL, Ui.muted(c)).apply { setPadding(Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6), Ui.dp(c, 12)) })

        val rows = mutableListOf(
            Ui.listRow(c, getString(R.string.airanis_share_new_chat), getString(R.string.airanis_share_new_chat_hint)) { toChat(null, null) },
        )
        val projects = ConversationActions.tree(ProjectStore(c))
        if (projects.isNotEmpty()) rows += Ui.listRow(c, getString(R.string.airanis_share_in_project)) {
            android.app.AlertDialog.Builder(c).setTitle(R.string.airanis_share_in_project)
                .setItems(projects.map { (p, d) -> "    ".repeat(d) + p.name }.toTypedArray()) { _, i -> toChat(null, projects[i].first.id) }.show()
        }
        val recent = ConversationStore(c).list().filter { !it.archived }.take(30)
        if (recent.isNotEmpty()) rows += Ui.listRow(c, getString(R.string.airanis_share_in_conversation)) {
            android.app.AlertDialog.Builder(c).setTitle(R.string.airanis_share_in_conversation)
                .setItems(recent.map { "${it.title.ifBlank { getString(R.string.airanis_new_chat) }} · ${DateUtils.getRelativeTimeSpanString(it.updatedAt)}" }.toTypedArray()) { _, i ->
                    toChat(recent[i].id, null)
                }.show()
        }
        if (files.isNotEmpty()) rows += Ui.listRow(c, getString(R.string.airanis_add_to_library), getString(R.string.airanis_share_library_hint)) { toLibrary() }
        if (text.isNotBlank() && files.isEmpty()) rows += Ui.listRow(c, getString(R.string.airanis_share_as_task)) { toTask() }
        page.addView(Ui.group(c, *rows.toTypedArray()), Ui.lp())
    }

    private fun toChat(conversationId: String?, projectId: String?) {
        ChatActivity.share(this, text, files.map { it.path }, conversationId, projectId)
        finish()
    }

    private fun toTask() {
        val store = TaskStore(this)
        store.save(Task(title = text.lineSequence().first().take(300), description = text.lineSequence().drop(1).joinToString("\n").trim()))
        Background.syncSoon(this)
        Toast.makeText(this, R.string.airanis_share_task_added, Toast.LENGTH_SHORT).show()
        finish()
    }

    /** Into the library (the general one, or a project's): read, kept and indexed by the server. */
    private fun toLibrary() {
        val projects = ConversationActions.tree(ProjectStore(this))
        val labels = listOf(getString(R.string.airanis_library)) + projects.map { (p, d) -> "    ".repeat(d) + p.name }
        android.app.AlertDialog.Builder(this).setTitle(R.string.airanis_add_to_library).setItems(labels.toTypedArray()) { _, i ->
            val project = if (i == 0) null else projects[i - 1].first
            page.removeAllViews()
            page.addView(Ui.group(this, Ui.listRow(this, getString(R.string.airanis_loading))), Ui.lp())
            lifecycleScope.launch(Dispatchers.IO) {
                val lib = LibraryStore(this@ShareActivity)
                val memory = project?.memoryName ?: Airanis.config.documentsMemory
                val failed = files.count { f -> runCatching { lib.add(Uri.fromFile(f), project?.id, memory) }.isFailure }
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@ShareActivity, if (failed == 0) getString(R.string.airanis_share_library_done, files.size)
                        else getString(R.string.airanis_share_library_failed, failed), Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }.show()
    }

    companion object { const val MAX_FILES = 10; const val FOLDER = "airanis-shared" }
}
