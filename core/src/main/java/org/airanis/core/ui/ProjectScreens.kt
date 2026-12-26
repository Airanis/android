package org.airanis.core.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.ConversationStore
import org.airanis.core.HarnessApi
import org.airanis.core.LibraryStore
import org.airanis.core.Project
import org.airanis.core.ProjectStore
import org.airanis.core.Airanis
import org.airanis.core.R

/** Small round color mark of a project, in lists and the drawer. */
internal fun projectDot(c: Context, color: String): View = View(c).apply {
    background = Ui.oval(runCatching { Color.parseColor(color) }.getOrDefault(Ui.accent(c)))
    layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 10), Ui.dp(c, 10)).apply { marginEnd = Ui.dp(c, 12) }
}

/**
 * A project's label at the head of a chat title (drawer): a pill tinted with its color, a dot, its name cut to fit.
 * The title wraps after it and is ellipsized like any other.
 */
internal class ProjectChipSpan(private val c: Context, color: String, name: String) : android.text.style.ReplacementSpan() {
    private val tint = runCatching { Color.parseColor(color) }.getOrDefault(Ui.accent(c))
    private val label = if (name.length > MAX) name.take(MAX - 1).trimEnd() + "…" else name
    private val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Ui.dpf(c, 12f); typeface = Ui.sansSemi(c); this.color = Ui.fg(c)
    }
    private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.color = (tint and 0x00FFFFFF) or 0x38000000 }
    private val dot = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.color = tint }
    private val pad = Ui.dpf(c, 7f); private val dotR = Ui.dpf(c, 3.5f); private val gap = Ui.dpf(c, 5f); private val after = Ui.dpf(c, 6f)

    override fun getSize(paint: android.graphics.Paint, text: CharSequence?, start: Int, end: Int, fm: android.graphics.Paint.FontMetricsInt?): Int {
        fm?.let { paint.getFontMetricsInt(it) }
        return (pad + dotR * 2 + gap + textPaint.measureText(label) + pad + after).toInt()
    }

    override fun draw(canvas: android.graphics.Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: android.graphics.Paint) {
        val w = pad + dotR * 2 + gap + textPaint.measureText(label) + pad
        val fmText = textPaint.fontMetrics
        val h = (fmText.descent - fmText.ascent) + Ui.dpf(c, 4f)
        val cy = y + (paint.fontMetrics.ascent + paint.fontMetrics.descent) / 2f
        canvas.drawRoundRect(android.graphics.RectF(x, cy - h / 2, x + w, cy + h / 2), h / 2, h / 2, fill)
        canvas.drawCircle(x + pad + dotR, cy, dotR, dot)
        canvas.drawText(label, x + pad + dotR * 2 + gap, cy - (fmText.ascent + fmText.descent) / 2f, textPaint)
    }

    companion object { private const val MAX = 18 }
}

/** [title] after the label of project [p]. */
internal fun withProjectChip(c: Context, p: Project, title: CharSequence): CharSequence =
    android.text.SpannableStringBuilder(" ").append(title).apply {
        setSpan(ProjectChipSpan(c, p.color, p.name.ifBlank { c.getString(R.string.airanis_untitled) }), 0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

internal fun projectRow(c: Context, p: Project, subtitle: String, depth: Int = 0, onClick: () -> Unit): View = Ui.row(c).apply {
    setPadding(Ui.dp(c, 16 + depth * 18), Ui.dp(c, 14), Ui.dp(c, 16), Ui.dp(c, 14))
    addView(projectDot(c, p.color))
    addView(Ui.column(c).apply {
        addView(Ui.text(c, p.name.ifBlank { c.getString(R.string.airanis_untitled) }, Ui.T.BODY, lines = 1))
        if (subtitle.isNotBlank()) addView(Ui.text(c, subtitle, Ui.T.SMALL, Ui.muted(c), 1))
    }, LinearLayout.LayoutParams(0, -2, 1f))
    background = Ui.ripple()
    setOnClickListener { onClick() }
}

/** Every project: pinned ones first, sub-projects under their parent; archived ones behind a row at the end. */
class ProjectsActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private val store by lazy { ProjectStore(this) }
    private var showArchived = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_projects),
            actions = listOf(Ui.Action(R.drawable.airanis_ic_add, getString(R.string.airanis_new_project)) { ProjectEditActivity.create(this) })))
    }

    override fun onResume() {
        super.onResume()
        render()
        lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() }; runCatching { ConversationStore(this@ProjectsActivity).sync() }; withContext(Dispatchers.Main) { render() } }
    }

    private fun render() {
        page.removeAllViews()
        val all = store.list()
        val active = all.filter { !it.archived }
        if (active.isEmpty()) {
            page.addView(Ui.text(this, getString(R.string.airanis_no_projects), Ui.T.SMALL, Ui.muted(this)).apply { setPadding(Ui.dp(context, 6), Ui.dp(context, 16), 0, 0) })
        }
        val pinned = active.filter { it.pinned }
        if (pinned.isNotEmpty()) {
            page.addView(Ui.section(this, getString(R.string.airanis_pinned)))
            page.addView(Ui.group(this, *pinned.map { row(it, 0) }.toTypedArray()), Ui.lp())
        }
        val rows = mutableListOf<View>()
        fun add(p: Project, depth: Int) {
            rows += row(p, depth)
            active.filter { it.parentId == p.id }.sortedBy { it.name.lowercase() }.forEach { add(it, depth + 1) }
        }
        active.filter { it.parentId == null || active.none { a -> a.id == it.parentId } }.sortedBy { it.name.lowercase() }.forEach { add(it, 0) }
        if (rows.isNotEmpty()) {
            page.addView(Ui.section(this, getString(R.string.airanis_all_projects)))
            page.addView(Ui.group(this, *rows.toTypedArray()), Ui.lp())
        }
        sharedWithMe()
        val archived = all.filter { it.archived }
        if (archived.isNotEmpty()) {
            page.addView(Ui.section(this, getString(R.string.airanis_archived)))
            page.addView(Ui.group(this, *(if (showArchived) archived.map { row(it, 0) }
                else listOf(Ui.listRow(this, getString(R.string.airanis_show_archived, archived.size)) { showArchived = true; render() })).toTypedArray()), Ui.lp())
        }
    }

    private fun sharedWithMe() {
        val shared = org.airanis.core.Sharing.projects(this)
        if (shared.isEmpty()) return
        page.addView(Ui.section(this, getString(R.string.airanis_shared_with_me)))
        page.addView(Ui.group(this, *shared.map { s ->
            projectRow(this, s.project, getString(R.string.airanis_shared_by, s.ownerName)) { ProjectActivity.open(this, s.project.id) }
        }.toTypedArray()), Ui.lp())
    }

    private fun row(p: Project, depth: Int): View {
        val chats = ConversationStore(this).list().count { it.projectId == p.id }
        return projectRow(this, p, resources.getQuantityString(R.plurals.airanis_conversations, chats, chats), depth) { ProjectActivity.open(this, p.id) }
            // Long press: a new chat in this project (its menu is in the project's page, top bar).
            .apply { setOnLongClickListener { ChatActivity.open(this@ProjectsActivity, projectId = p.id); true } }
    }
}

/**
 * What can be done with a project, from the list and from the project: settings, a sub-project, move under another
 * project, add conversations, pin, archive, delete (keeping its conversations or not). [done]: true when it is gone.
 */
object ProjectActions {
    fun menu(a: AppCompatActivity, p: Project, done: (Boolean) -> Unit) {
        val store = ProjectStore(a)
        fun sync() = a.lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }
        Sheet.show(a, p.name, listOfNotNull(
            Sheet.item(a.getString(R.string.airanis_project_settings), R.drawable.airanis_ic_settings) { ProjectEditActivity.edit(a, p.id) },
            Sheet.item(a.getString(R.string.airanis_new_sub_project), R.drawable.airanis_ic_add) { ProjectEditActivity.create(a, parentId = p.id) },
            Sheet.item(a.getString(R.string.airanis_move_project), R.drawable.airanis_ic_move) { moveUnder(a, p) { done(false) } },
            Sheet.item(a.getString(R.string.airanis_add_conversations), R.drawable.airanis_ic_new_chat) { addConversations(a, p) { done(false) } },
            if (org.airanis.core.Airanis.config.local) null else Sheet.item(a.getString(R.string.airanis_share_with), R.drawable.airanis_ic_person) {
                ShareWith.show(a, "project", p.id, p.name, before = { store.sync() }) { done(false) } },
            Sheet.item(a.getString(if (p.pinned) R.string.airanis_unpin else R.string.airanis_pin), R.drawable.airanis_ic_pin, active = p.pinned) {
                store.save(p.copy(pinned = !p.pinned)); sync(); done(false) },
            Sheet.item(a.getString(if (p.archived) R.string.airanis_unarchive else R.string.airanis_archive), R.drawable.airanis_ic_archive) {
                store.save(p.copy(archived = !p.archived)); sync(); done(!p.archived) },
            Sheet.item(a.getString(R.string.airanis_delete), R.drawable.airanis_ic_delete, danger = true) { delete(a, p) { done(true) } }))
    }

    /** Under another project (not itself nor one of its own sub-projects), or at the top. */
    fun moveUnder(a: AppCompatActivity, p: Project, done: () -> Unit) {
        val store = ProjectStore(a)
        val all = store.list()
        val below = mutableSetOf(p.id)
        var grew = true
        while (grew) { grew = false; all.filter { it.parentId in below && below.add(it.id) }.forEach { _ -> grew = true } }
        val choices = ConversationActions.tree(store, except = below)
        val labels = listOf(a.getString(R.string.airanis_top_level)) + choices.map { (x, depth) -> "    ".repeat(depth) + x.name }
        val checked = if (p.parentId == null) 0 else choices.indexOfFirst { it.first.id == p.parentId } + 1
        Popup(a).setTitle(R.string.airanis_move_project)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { d, i ->
                d.dismiss()
                store.save(p.copy(parentId = if (i == 0) null else choices[i - 1].first.id))
                a.lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }
                done()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    /** Conversations outside this project, ticked to bring them in. */
    fun addConversations(a: AppCompatActivity, p: Project, done: () -> Unit) {
        val names = ProjectStore(a).list().associate { it.id to it.name }
        val outside = ConversationStore(a).list().filter { it.projectId != p.id && !it.archived && !it.temporary && !it.isTheirs }
        if (outside.isEmpty()) { Notice.makeText(a, R.string.airanis_no_conversations, android.widget.Toast.LENGTH_SHORT).show(); return }
        val picked = BooleanArray(outside.size)
        val labels = outside.map { c -> c.title.ifBlank { a.getString(R.string.airanis_new_chat) } + (names[c.projectId]?.let { " · $it" } ?: "") }
        Popup(a).setTitle(a.getString(R.string.airanis_add_conversations_to, p.name))
            .setMultiChoiceItems(labels.toTypedArray(), picked) { _, i, on -> picked[i] = on }
            .setPositiveButton(R.string.airanis_add) { _, _ ->
                outside.filterIndexed { i, _ -> picked[i] }.forEach { ConversationActions.save(a, it.copy(projectId = p.id)) }
                done()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    /** Its conversations stay (out of any project) or go with it; its sub-projects move up to its parent. */
    fun delete(a: AppCompatActivity, p: Project, done: () -> Unit) {
        val store = ProjectStore(a)
        val conversations = ConversationStore(a)
        val chats = conversations.list().filter { it.projectId == p.id }
        fun remove(withChats: Boolean) {
            chats.forEach { c ->
                if (withChats) { conversations.delete(c.id); org.airanis.core.ConversationFiles.delete(a, c.id); org.airanis.core.ChatMedia.delete(a, c.id) }
                else ConversationActions.save(a, c.copy(projectId = p.parentId))
            }
            store.list().filter { it.parentId == p.id }.forEach { store.save(it.copy(parentId = p.parentId)) }
            store.delete(p.id)
            a.lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() }; runCatching { conversations.sync() } }
            done()
        }
        val b = Popup(a, danger = true).setTitle(a.getString(R.string.airanis_delete_project_named, p.name))
        if (chats.isEmpty()) b.setMessage(R.string.airanis_delete_project_confirm).setPositiveButton(R.string.airanis_delete) { _, _ -> remove(false) }
        else b.setMessage(a.resources.getQuantityString(R.plurals.airanis_delete_project_chats, chats.size, chats.size))
            .setPositiveButton(R.string.airanis_delete_keep_chats) { _, _ -> remove(false) }
            .setNeutralButton(R.string.airanis_delete_with_chats) { _, _ ->
                Popup(a, danger = true).setMessage(a.resources.getQuantityString(R.plurals.airanis_delete_chats_confirm, chats.size, chats.size))
                    .setPositiveButton(R.string.airanis_delete) { _, _ -> remove(true) }.setNegativeButton(android.R.string.cancel, null).show()
            }
        b.setNegativeButton(android.R.string.cancel, null).show()
    }
}

/** One project: its conversations, a new chat in it, its library, its memory and its settings. */
class ProjectActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private lateinit var projectId: String
    private val store by lazy { ProjectStore(this) }
    /** Someone else's, shared with this person: its conversations only (its library and memory are its owner's). */
    private val shared get() = if (store.project(projectId) != null) null else org.airanis.core.Sharing.project(this, projectId)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        projectId = intent.getStringExtra(EXTRA_PROJECT).orEmpty()
        val p = store.project(projectId) ?: shared?.project ?: return finish()
        page = Ui.scrollScreen(this, Ui.topBar(this, p.name, actions = listOfNotNull(
            Ui.Action(R.drawable.airanis_ic_new_chat, getString(R.string.airanis_new_chat)) { ChatActivity.open(this, projectId = projectId) },
            if (shared != null) null else Ui.Action(R.drawable.airanis_ic_more, getString(R.string.airanis_project)) { menu() })))
    }

    override fun onResume() { super.onResume(); render() }

    private fun render() {
        shared?.let { renderShared(it); return }
        val p = store.project(projectId) ?: return finish()
        (window.decorView.findViewWithTag<android.widget.TextView>("title"))?.text = p.name
        page.removeAllViews()
        val docs = LibraryStore(this).list(projectId).size
        page.addView(Ui.group(this, *listOfNotNull<View>(
            Ui.listRow(this, getString(R.string.airanis_new_chat), getString(R.string.airanis_new_chat_in_project)) { ChatActivity.open(this, projectId = projectId) },
            Ui.listRow(this, getString(R.string.airanis_library), resources.getQuantityString(R.plurals.airanis_documents, docs, docs)) { LibraryActivity.open(this, projectId) },
            Ui.listRow(this, getString(R.string.airanis_memory), getString(R.string.airanis_project_memory_hint)) { MemoryActivity.open(this, p.memoryName, p.name) },
            // Done by the server, each week.
            if (Airanis.config.local) null else Ui.switchRow(this, getString(R.string.airanis_project_to_main), getString(R.string.airanis_project_to_main_hint), p.toMainMemory) { on ->
                store.project(projectId)?.let { store.save(it.copy(toMainMemory = on)) }
            },
            Ui.listRow(this, getString(R.string.airanis_workdoc), getString(R.string.airanis_workdoc_hint)) { WorkDocActivity.open(this, projectId, p.name) },
            Ui.listRow(this, getString(R.string.airanis_project_settings), p.instructions.ifBlank { getString(R.string.airanis_project_no_instructions) }) { ProjectEditActivity.edit(this, projectId) },
        ).toTypedArray()), Ui.lp().apply { topMargin = Ui.dp(this@ProjectActivity, 8) })
        val subs = store.list().filter { it.parentId == projectId && !it.archived }
        if (subs.isNotEmpty()) {
            page.addView(Ui.section(this, getString(R.string.airanis_sub_projects)))
            page.addView(Ui.group(this, *subs.map { s -> projectRow(this, s, "") { open(this, s.id) }.apply { setOnLongClickListener { ChatActivity.open(this@ProjectActivity, projectId = s.id); true } } }.toTypedArray()), Ui.lp())
        }
        val chats = ConversationStore(this).list().filter { it.projectId == projectId }
        page.addView(Ui.section(this, getString(R.string.airanis_conversations)))
        val rows = chats.map { conv ->
            val sub = listOfNotNull(if (conv.archived) getString(R.string.airanis_archived) else null,
                DateUtils.getRelativeTimeSpanString(conv.updatedAt).toString()).joinToString(" · ")
            Ui.listRow(this, conv.title.ifBlank { getString(R.string.airanis_new_chat) }, sub) {
                ChatActivity.open(this, conversationId = conv.id)
            }.apply { setOnLongClickListener { ConversationActions.menu(this@ProjectActivity, conv) { render() }; true } }
        } + Ui.listRow(this, getString(R.string.airanis_add_conversations), getString(R.string.airanis_add_conversations_hint), Ui.accent(this)) {
            ProjectActions.addConversations(this, p) { render() }
        }
        page.addView(Ui.group(this, *rows.toTypedArray()), Ui.lp())
        if (chats.isNotEmpty()) page.addView(Ui.text(this, getString(R.string.airanis_long_press_hint), Ui.T.SMALL, Ui.muted(this)).apply {
            setPadding(Ui.dp(context, 6), Ui.dp(context, 6), 0, 0) })
    }

    private fun renderShared(s: org.airanis.core.Sharing.SharedProject) {
        page.removeAllViews()
        page.addView(Ui.text(this, getString(R.string.airanis_shared_by, s.ownerName), Ui.T.SMALL, Ui.muted(this)).apply { setPadding(Ui.dp(context, 6), Ui.dp(context, 4), 0, Ui.dp(context, 8)) })
        page.addView(Ui.group(this, Ui.listRow(this, getString(R.string.airanis_new_chat)) { ChatActivity.open(this, projectId = projectId) }), Ui.lp())
        val chats = ConversationStore(this).list().filter { it.projectId == projectId && it.sharedOwner == s.owner }
        if (chats.isEmpty()) return
        page.addView(Ui.section(this, getString(R.string.airanis_conversations)))
        page.addView(Ui.group(this, *chats.map { conv ->
            Ui.listRow(this, conv.title.ifBlank { getString(R.string.airanis_new_chat) }, DateUtils.getRelativeTimeSpanString(conv.updatedAt).toString()) {
                ChatActivity.open(this, conversationId = conv.id) }
        }.toTypedArray()), Ui.lp())
    }

    private fun menu() {
        val p = store.project(projectId) ?: return
        ProjectActions.menu(this, p) { gone -> if (gone) finish() else render() }
    }


    companion object {
        const val EXTRA_PROJECT = "project"
        fun open(a: Activity, id: String) = a.startActivity(Intent(a, ProjectActivity::class.java).putExtra(EXTRA_PROJECT, id))
    }
}

/** Creates or edits a project: name, instructions, parent, color, default tools and deep thinking. */
class ProjectEditActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private val store by lazy { ProjectStore(this) }
    private lateinit var project: Project
    private var isNew = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(ProjectActivity.EXTRA_PROJECT)
        isNew = id == null
        project = store.project(id) ?: Project(parentId = intent.getStringExtra(EXTRA_PARENT))
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(if (isNew) R.string.airanis_new_project else R.string.airanis_project_settings)))
        render()
    }

    private fun render() {
        val c = this
        page.removeAllViews()
        val name = Ui.field(c, getString(R.string.airanis_project_name), project.name)
        val instructions = Ui.field(c, getString(R.string.airanis_project_instructions_hint), project.instructions).apply { minLines = 5; gravity = Gravity.TOP }
        page.addView(Ui.section(c, getString(R.string.airanis_project_name)))
        page.addView(name, Ui.lp())
        page.addView(Ui.section(c, getString(R.string.airanis_instructions)))
        page.addView(instructions, Ui.lp())

        page.addView(Ui.section(c, getString(R.string.airanis_color)))
        page.addView(Ui.row(c).apply {
            COLORS.forEachIndexed { i, col ->
                addView(FrameLayout(c).apply {
                    contentDescription = c.getString(R.string.airanis_color_n, i + 1); isSelected = col == project.color; Ui.role(this, Ui.BUTTON); Ui.reach(this)
                    background = Ui.oval(Color.parseColor(col))
                    if (col == project.color) foreground = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL; setStroke(Ui.dp(c, 3), Ui.fg(c)) }
                    setOnClickListener { project = project.copy(name = name.text.toString(), instructions = instructions.text.toString(), color = col); render() }
                }, LinearLayout.LayoutParams(Ui.dp(c, 34), Ui.dp(c, 34)).apply { marginEnd = Ui.dp(c, 10) })
            }
        }, Ui.lp())

        val parents = store.list().filter { it.id != project.id && !it.archived }
        page.addView(Ui.section(c, getString(R.string.airanis_parent_project)))
        page.addView(Ui.group(c, Ui.listRow(c, store.project(project.parentId)?.name ?: getString(R.string.airanis_none)) {
            val names = listOf(getString(R.string.airanis_none)) + parents.map { it.name }
            Popup(c).setItems(names.toTypedArray()) { _, i ->
                project = project.copy(name = name.text.toString(), instructions = instructions.text.toString(), parentId = if (i == 0) null else parents[i - 1].id); render()
            }.show()
        }), Ui.lp())

        page.addView(Ui.section(c, getString(R.string.airanis_project_defaults)))
        val tools = Ui.column(c)
        page.addView(Ui.group(c, Ui.switchRow(c, getString(R.string.airanis_think), getString(R.string.airanis_think_hint), project.think) {
            project = project.copy(think = it) }), Ui.lp())
        page.addView(tools, Ui.lp().apply { topMargin = Ui.dp(c, 10) })
        lifecycleScope.launch(Dispatchers.IO) {
            val groups = runCatching { HarnessApi.toolGroups() }.getOrNull().orEmpty()
            withContext(Dispatchers.Main) {
                if (groups.isNotEmpty()) tools.addView(Ui.group(c, *groups.map { g ->
                    Ui.switchRow(c, g.label, g.description, g.id in project.tools) { on ->
                        project = project.copy(tools = if (on) project.tools + g.id else project.tools - g.id)
                    }
                }.toTypedArray()), Ui.lp())
            }
        }

        page.addView(Ui.button(c, getString(R.string.airanis_save)) {
            val n = name.text.toString().trim()
            if (n.isEmpty()) { name.error = getString(R.string.airanis_project_name); return@button }
            project = project.copy(name = n, instructions = instructions.text.toString().trim())
            store.save(project)
            lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }
            if (isNew) ProjectActivity.open(this, project.id)
            finish()
        }, Ui.lp().apply { topMargin = Ui.dp(c, 24) })
    }

    companion object {
        private const val EXTRA_PARENT = "parent"
        val COLORS = listOf("#9D6CFF", "#4F8CFF", "#2BB673", "#F2A93B", "#EF5B5B", "#E26BC5", "#8A8F98")
        fun create(a: Activity, parentId: String? = null) = a.startActivity(Intent(a, ProjectEditActivity::class.java).putExtra(EXTRA_PARENT, parentId))
        fun edit(a: Activity, id: String) = a.startActivity(Intent(a, ProjectEditActivity::class.java).putExtra(ProjectActivity.EXTRA_PROJECT, id))
    }
}
