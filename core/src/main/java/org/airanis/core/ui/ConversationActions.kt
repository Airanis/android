package org.airanis.core.ui

import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.airanis.core.Conversation
import org.airanis.core.ConversationFiles
import org.airanis.core.ConversationStore
import org.airanis.core.Project
import org.airanis.core.ProjectStore
import org.airanis.core.R

/**
 * What can be done with a conversation, the same from the drawer, a project, the archives and the chat's "⋯" menu:
 * pin, move to a project (or out of it), make a project of it, rename, archive, delete. [done] receives the
 * conversation as it now is, or null when it was deleted.
 */
object ConversationActions {
    fun menu(a: AppCompatActivity, conv: Conversation, done: (Conversation?) -> Unit) {
        if (conv.isTheirs) {           // its owner's to name, move and delete
            android.widget.Toast.makeText(a, a.getString(R.string.airanis_shared_by, conv.sharedOwnerName), android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val project = ProjectStore(a).project(conv.projectId)
        Sheet.show(a, conv.title.ifBlank { a.getString(R.string.airanis_new_chat) }, listOf(
            Sheet.item(a.getString(if (conv.pinned) R.string.airanis_unpin else R.string.airanis_pin), R.drawable.airanis_ic_pin, active = conv.pinned) {
                done(save(a, conv.copy(pinned = !conv.pinned, archived = if (!conv.pinned) false else conv.archived)))
            },
            Sheet.item(a.getString(R.string.airanis_move_to_project), R.drawable.airanis_ic_move) { move(a, listOf(conv)) { done(it.firstOrNull()) } },
            Sheet.item(a.getString(R.string.airanis_make_project), R.drawable.airanis_ic_folder) { toProject(a, conv) { done(it) } },
            if (org.airanis.core.Airanis.config.local) null
            else Sheet.item(a.getString(R.string.airanis_share_with), R.drawable.airanis_ic_person) { share(a, conv) { done(ConversationStore(a).get(conv.id) ?: conv) } },
            Sheet.item(a.getString(R.string.airanis_rename), R.drawable.airanis_ic_edit) { rename(a, conv, done) },
            Sheet.item(a.getString(if (conv.archived) R.string.airanis_unarchive else R.string.airanis_archive), R.drawable.airanis_ic_archive) {
                done(save(a, conv.copy(archived = !conv.archived, pinned = if (!conv.archived) false else conv.pinned)))
            },
            if (org.airanis.core.Seal.canSeal(a, conv)) Sheet.item(a.getString(R.string.airanis_seal_do), R.drawable.airanis_ic_lock) {
                SealUi.seal(a, conv.title, { org.airanis.core.Seal.conversation(a, conv) }) { done(null) }
            } else null,
            Sheet.item(a.getString(R.string.airanis_delete), R.drawable.airanis_ic_delete, danger = true) { delete(a, conv) { done(null) } },
        ).filterNotNull(), project?.let { a.getString(R.string.airanis_in_project, it.name) } ?: "")
    }

    /** Saves a change that should not move the conversation in the lists: updatedAt goes up by 1 ms only, enough for
     *  the other phones to take this copy. */
    fun save(a: AppCompatActivity, c: Conversation): Conversation {
        val changed = c.copy(updatedAt = c.updatedAt + 1)
        val store = ConversationStore(a)
        store.save(changed)
        a.lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }
        return changed
    }

    /** Projects as a tree (sub-projects under their parent, indented), archived ones left out. */
    fun tree(store: ProjectStore, except: Set<String> = emptySet()): List<Pair<Project, Int>> {
        val active = store.list().filter { !it.archived && it.id !in except }
        val out = mutableListOf<Pair<Project, Int>>()
        fun add(p: Project, depth: Int) {
            out += p to depth
            active.filter { it.parentId == p.id }.sortedBy { it.name.lowercase() }.forEach { add(it, depth + 1) }
        }
        active.filter { it.parentId == null || active.none { x -> x.id == it.parentId } }.sortedBy { it.name.lowercase() }.forEach { add(it, 0) }
        return out
    }

    /** Moves conversations into a project, or out of any. */
    fun move(a: AppCompatActivity, convs: List<Conversation>, done: (List<Conversation>) -> Unit) {
        val store = ProjectStore(a)
        val choices = tree(store)
        val current = convs.map { it.projectId }.distinct().singleOrNull()
        val labels = listOf(a.getString(R.string.airanis_no_project)) + choices.map { (p, depth) -> "    ".repeat(depth) + p.name }
        val checked = if (current == null) 0 else choices.indexOfFirst { it.first.id == current } + 1
        AlertDialog.Builder(a).setTitle(R.string.airanis_move_to_project)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { d, i ->
                d.dismiss()
                val target = if (i == 0) null else choices[i - 1].first.id
                val moved = convs.map { save(a, it.copy(projectId = target)) }
                android.widget.Toast.makeText(a, if (target == null) a.getString(R.string.airanis_moved_out)
                    else a.getString(R.string.airanis_moved_to, choices[i - 1].first.name), android.widget.Toast.LENGTH_SHORT).show()
                done(moved)
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    /** A new project named after the conversation, the conversation in it; then its settings, to write its instructions. */
    fun toProject(a: AppCompatActivity, conv: Conversation, done: (Conversation) -> Unit) {
        val field = Ui.field(a, a.getString(R.string.airanis_project_name), conv.title.take(60))
        AlertDialog.Builder(a).setTitle(R.string.airanis_make_project).setMessage(R.string.airanis_make_project_hint)
            .setView(FrameLayout(a).apply { setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0); addView(field) })
            .setPositiveButton(R.string.airanis_create) { _, _ ->
                val name = field.text.toString().trim().ifBlank { a.getString(R.string.airanis_untitled) }
                val projects = ProjectStore(a)
                val p = Project(name = name, parentId = conv.projectId,
                    color = ProjectEditActivity.COLORS[(name.hashCode() and 0x7fffffff) % ProjectEditActivity.COLORS.size])
                projects.save(p)
                a.lifecycleScope.launch(Dispatchers.IO) { runCatching { projects.sync() } }
                done(save(a, conv.copy(projectId = p.id)))
                ProjectEditActivity.edit(a, p.id)
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    fun share(a: AppCompatActivity, conv: Conversation, done: () -> Unit) =
        ShareWith.show(a, "conversation", conv.id, conv.title.ifBlank { a.getString(R.string.airanis_new_chat) },
            app = conv.app != null, before = { ConversationStore(a).sync() }, done = done)

    fun rename(a: AppCompatActivity, conv: Conversation, done: (Conversation) -> Unit) {
        val field = Ui.field(a, a.getString(R.string.airanis_title), conv.title)
        AlertDialog.Builder(a).setTitle(R.string.airanis_rename)
            .setView(FrameLayout(a).apply { setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0); addView(field) })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val t = field.text.toString().trim()
                if (t.isNotEmpty()) done(save(a, conv.copy(title = t)))
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    fun delete(a: AppCompatActivity, conv: Conversation, done: () -> Unit) {
        AlertDialog.Builder(a).setMessage(if (org.airanis.core.Sharing.isShared(a, conv)) R.string.airanis_delete_shared_confirm else R.string.airanis_delete_confirm)
            .setPositiveButton(R.string.airanis_delete) { _, _ ->
                val store = ConversationStore(a)
                store.delete(conv.id)
                ConversationFiles.delete(a, conv.id); org.airanis.core.ChatMedia.delete(a, conv.id)
                a.lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }
                done()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }
}
