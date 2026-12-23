package org.airanis.core.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Bundle
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.CalendarApi
import org.airanis.core.Event
import org.airanis.core.EventStore
import org.airanis.core.Occurrence
import org.airanis.core.R
import org.airanis.core.Task
import org.airanis.core.TaskStore
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Things to do: the person's own tasks, grouped by category, then each list shared with others (a space of the store:
 * the household…), where everyone sees and ticks the same tasks. A touch on the circle ticks a task, a touch on the
 * text opens it ([TaskActivity]: its checklist…), a long press offers to delete it.
 */
class TasksActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private lateinit var list: LinearLayout
    private val mine by lazy { TaskStore(this) }
    private var shared: List<Pair<org.airanis.core.StoreApi.Space, TaskStore>> = emptyList()
    private var showDone = false
    private val prefs by lazy { getSharedPreferences("airanis_tasks", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_tasks)))
        page.addView(Ui.field(this, getString(R.string.airanis_task_add)).apply {
            imeOptions = EditorInfo.IME_ACTION_DONE; isSingleLine = true
            setOnEditorActionListener { v, _, _ ->
                val t = v.text.toString().trim()
                if (t.isNotEmpty()) {
                    v.text = ""
                    val task = Task(title = t, category = prefs.getString("last_category", "").orEmpty())
                    mine.save(task); changed(mine)
                    TaskActivity.open(this@TasksActivity, task.id, "")
                }
                true
            }
        }, Ui.lp().apply { topMargin = Ui.dp(this@TasksActivity, 4) })
        list = Ui.column(this)
        page.addView(list, Ui.lp())
        shared = org.airanis.core.SharedLists.cached(this).map { it to TaskStore(this, it.name) }
    }

    override fun onResume() {
        super.onResume()
        render()
        lifecycleScope.launch(Dispatchers.IO) {
            val spaces = org.airanis.core.SharedLists.refresh(this@TasksActivity)
            val stores = spaces.map { it to TaskStore(this@TasksActivity, it.name) }
            runCatching { mine.sync() }
            stores.forEach { (_, st) -> runCatching { st.sync() } }
            withContext(Dispatchers.Main) { shared = stores; render() }
        }
    }

    private fun changed(st: TaskStore) { render(); lifecycleScope.launch(Dispatchers.IO) { runCatching { st.sync() } } }

    private fun render() {
        list.removeAllViews()
        val all = mine.list()
        val open = all.filter { !it.done }
        if (open.isEmpty() && shared.isEmpty()) list.addView(Ui.text(this, getString(R.string.airanis_tasks_empty), Ui.T.SMALL, Ui.muted(this)).apply { setPadding(Ui.dp(context, 6), Ui.dp(context, 16), 0, 0) })
        else open.groupBy { it.category }.entries.sortedWith(compareBy({ it.key.isBlank() }, { it.key.lowercase() })).forEach { (category, tasks) ->
            // Folded by default (the choice remembered): the screen opens on the categories, each with its colour.
            val unfolded = prefs.getBoolean("open_cat_$category", false)
            list.addView(categoryHeader(category, tasks.size, unfolded), Ui.lp())
            if (unfolded) list.addView(Ui.group(this, *tasks.map { row(it, mine) }.toTypedArray()), Ui.lp())
        }
        // Each shared list: its unfinished tasks, then the finished ones when shown.
        for ((space, st) in shared) {
            val tasks = st.list()
            list.addView(Ui.section(this, space.label))
            val rows = tasks.filter { !it.done }.map { row(it, st) } + (if (showDone) tasks.filter { it.done }.map { row(it, st) } else emptyList()) +
                Ui.listRow(this, getString(R.string.airanis_task_add), color = Ui.muted(this)) { addTo(st) }
            list.addView(Ui.group(this, *rows.toTypedArray()), Ui.lp())
        }
        val done = all.filter { it.done }.sortedByDescending { it.updatedAt }
        if (done.isNotEmpty() || (shared.isNotEmpty() && !showDone)) {
            list.addView(Ui.section(this, getString(R.string.airanis_tasks_done, done.size)))
            list.addView(Ui.group(this, *(if (showDone) done.map { row(it, mine) } + Ui.listRow(this, getString(R.string.airanis_tasks_clear_done), color = Ui.danger(this)) {
                done.forEach { mine.delete(it.id) }; changed(mine) }
            else listOf(Ui.listRow(this, getString(R.string.airanis_show)) { showDone = true; render() })).toTypedArray()), Ui.lp())
        }
    }

    /**
     * A category's title line: its colour, its name (a touch adds a task to it), how many tasks and the fold sign (a
     * touch folds or unfolds it).
     */
    private fun categoryHeader(category: String, count: Int, unfolded: Boolean): View {
        val c = this
        val name = category.ifBlank { getString(R.string.airanis_task_no_category) }
        val toggle = { prefs.edit().putBoolean("open_cat_$category", !unfolded).apply(); render() }
        return Ui.row(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, Ui.dp(c, 10), 0, Ui.dp(c, 4))
            addView(Ui.row(c).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dp(c, 6), Ui.dp(c, 8), Ui.dp(c, 8), Ui.dp(c, 8))
                addView(View(c).apply { background = Ui.oval(categoryColor(category)) }, LinearLayout.LayoutParams(Ui.dp(c, 12), Ui.dp(c, 12)))
                addView(Ui.text(c, name, Ui.T.HEADLINE, Ui.fg(c), 1).apply { setPadding(Ui.dp(c, 10), 0, 0, 0) })
                contentDescription = getString(R.string.airanis_task_add_in, name)
                background = Ui.ripple()
                setOnClickListener { quickAdd(category) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Ui.text(c, "$count  " + if (unfolded) "−" else "+", Ui.T.HEADLINE, Ui.muted(c)).apply {
                setPadding(Ui.dp(c, 14), Ui.dp(c, 8), Ui.dp(c, 12), Ui.dp(c, 8))
                contentDescription = getString(if (unfolded) R.string.airanis_fold else R.string.airanis_unfold, name)
                background = Ui.ripple()
                setOnClickListener { toggle() }
            })
        }
    }

    /** A colour per category, drawn at random the first time and kept. */
    private fun categoryColor(category: String): Int {
        val key = "color_cat_$category"
        val i = prefs.getInt(key, -1).takeIf { it in CATEGORY_COLORS.indices }
            ?: kotlin.random.Random.nextInt(CATEGORY_COLORS.size).also { prefs.edit().putInt(key, it).apply() }
        return CATEGORY_COLORS[i]
    }

    /** A task added to [category] in one line: its title, and the category unfolds to show it. */
    private fun quickAdd(category: String) {
        val field = Ui.field(this, getString(R.string.airanis_title)).apply {
            isSingleLine = true; imeOptions = EditorInfo.IME_ACTION_DONE
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val dialog = AlertDialog.Builder(this).setTitle(getString(R.string.airanis_task_add_in, category.ifBlank { getString(R.string.airanis_task_no_category) }))
            .setView(FrameLayout(this).apply { setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), 0); addView(field) })
            .setPositiveButton(R.string.airanis_add) { _, _ -> addIn(category, field.text.toString()) }
            .setNegativeButton(android.R.string.cancel, null).create()
        field.setOnEditorActionListener { _, _, _ -> addIn(category, field.text.toString()); dialog.dismiss(); true }
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        field.requestFocus()
    }

    private fun addIn(category: String, title: String) {
        val t = title.trim().ifEmpty { return }
        prefs.edit().putBoolean("open_cat_$category", true).apply()
        mine.save(Task(title = t, category = category)); changed(mine)
    }

    /** A new task in a shared list: its title asked, then opened. */
    private fun addTo(st: TaskStore) {
        val field = Ui.field(this, getString(R.string.airanis_title)).apply { isSingleLine = true }
        AlertDialog.Builder(this).setTitle(R.string.airanis_task_new)
            .setView(FrameLayout(this).apply { setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), 0); addView(field) })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val name = field.text.toString().trim().ifEmpty { return@setPositiveButton }
                val task = Task(title = name); st.save(task); changed(st); TaskActivity.open(this, task.id, st.space)
            }.setNegativeButton(android.R.string.cancel, null).show()
        field.requestFocus()
    }

    private fun row(t: Task, st: TaskStore): View = Ui.row(this).apply {
        setPadding(Ui.dp(context, 6), Ui.dp(context, 4), Ui.dp(context, 16), Ui.dp(context, 4))
        addView(tick(this@TasksActivity, t.done, getString(if (t.done) R.string.airanis_task_undo else R.string.airanis_task_tick)) {
            st.save(t.copy(done = !t.done)); changed(st)
        })
        addView(Ui.column(context).apply {
            setPadding(Ui.dp(context, 8), Ui.dp(context, 9), 0, Ui.dp(context, 9))
            addView(Ui.text(context, t.title, Ui.T.BODY, if (t.done) Ui.muted(context) else Ui.fg(context)).apply {
                if (t.done) paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
            })
            val sub = listOfNotNull(
                t.subtasks.takeIf { it.isNotEmpty() }?.let { s -> getString(R.string.airanis_task_checklist_progress, s.count { it.done }, s.size) },
                t.description.takeIf { it.isNotBlank() }).joinToString(" · ")
            if (sub.isNotBlank()) addView(Ui.text(context, sub, Ui.T.SMALL, Ui.muted(context), 2).apply { setPadding(0, Ui.dp(context, 2), 0, 0) })
            background = Ui.ripple()
            setOnClickListener { TaskActivity.open(this@TasksActivity, t.id, st.space) }
            setOnLongClickListener { menu(t, st); true }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        setOnLongClickListener { menu(t, st); true }
    }

    private fun menu(t: Task, st: TaskStore) {
        Sheet.show(this, t.title, listOf(
            Sheet.item(getString(R.string.airanis_task_open), R.drawable.airanis_ic_edit) { TaskActivity.open(this, t.id, st.space) },
            Sheet.item(getString(R.string.airanis_delete), R.drawable.airanis_ic_delete, danger = true) { st.delete(t.id); changed(st) }))
    }

    companion object {
        /** Colours of the categories: distinct, readable in light and dark. */
        private val CATEGORY_COLORS = intArrayOf(0xFFE57373.toInt(), 0xFFF06292.toInt(), 0xFFBA68C8.toInt(), 0xFF7986CB.toInt(),
            0xFF4FC3F7.toInt(), 0xFF4DB6AC.toInt(), 0xFF81C784.toInt(), 0xFFDCE775.toInt(), 0xFFFFB74D.toInt(), 0xFFA1887F.toInt(),
            0xFF90A4AE.toInt(), 0xFFFF8A65.toInt())

        /** The round tick of a task or of a checklist item. */
        fun tick(c: android.content.Context, done: Boolean, description: String, onClick: () -> Unit): View = FrameLayout(c).apply {
            setPadding(Ui.dp(c, 8), Ui.dp(c, 9), Ui.dp(c, 8), Ui.dp(c, 9))
            addView(FrameLayout(c).apply {
                background = if (done) Ui.oval(Ui.accent(c)) else Ui.round(0, 50f, c, Ui.muted(c))
                if (done) addView(ImageView(c).apply { setImageResource(R.drawable.airanis_ic_check); setColorFilter(Ui.onPrimary(c)) },
                    FrameLayout.LayoutParams(Ui.dp(c, 16), Ui.dp(c, 16), Gravity.CENTER))
            }, FrameLayout.LayoutParams(Ui.dp(c, 22), Ui.dp(c, 22)))
            contentDescription = description
            background = Ui.ripple()
            setOnClickListener { onClick() }
        }
    }
}

/**
 * One task: title, list (own or shared), category, description and its checklist. Every change is saved at once (a
 * tick, an item added or removed; the text fields when leaving), so nothing is lost by leaving the screen.
 */
class TaskActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private lateinit var store: TaskStore
    private lateinit var task: Task
    private lateinit var title: android.widget.EditText
    private lateinit var category: android.widget.EditText
    private lateinit var description: android.widget.EditText
    private lateinit var listBox: LinearLayout
    private lateinit var checklist: LinearLayout
    private val prefs by lazy { getSharedPreferences("airanis_tasks", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = TaskStore(this, intent.getStringExtra(EXTRA_SPACE).orEmpty())
        task = store.task(intent.getStringExtra(EXTRA_ID).orEmpty()) ?: run { finish(); return }
        val c = this
        page = Ui.scrollScreen(this, Ui.topBar(this, task.title.ifBlank { getString(R.string.airanis_task_new) }))
        // Opened to tick items: no keyboard until a field is touched.
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        page.isFocusableInTouchMode = true; page.requestFocus()
        title = Ui.field(c, getString(R.string.airanis_title), task.title).apply { isSingleLine = true }
        category = Ui.field(c, getString(R.string.airanis_task_category_hint), task.category).apply { isSingleLine = true }
        description = Ui.field(c, getString(R.string.airanis_task_description), task.description).apply {
            minLines = 2; gravity = Gravity.TOP or Gravity.START
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        page.addView(title, Ui.lp().apply { topMargin = Ui.dp(c, 4) })

        // The checklist first: it is what the screen is used for most.
        page.addView(Ui.section(c, getString(R.string.airanis_task_checklist)))
        checklist = Ui.column(c)
        page.addView(checklist, Ui.lp())
        val addField = Ui.field(c, getString(R.string.airanis_task_item_add)).apply {
            imeOptions = EditorInfo.IME_ACTION_DONE
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 6
            setHorizontallyScrolling(false)
        }
        fun addItems() {
            val lines = addField.text.toString().lines().map { it.trim().trimStart('-', '*', '•', ' ').trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) return
            val have = task.subtasks.map { it.title.lowercase() }.toMutableSet()
            update { it.copy(subtasks = it.subtasks + lines.filter { l -> have.add(l.lowercase()) }.map { l -> org.airanis.core.CheckItem(title = l) }) }
            addField.setText("")
        }
        addField.setOnEditorActionListener { _, _, _ -> addItems(); true }
        page.addView(Ui.row(c).apply {
            addView(addField, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Ui.iconButton(c, R.drawable.airanis_ic_add, getString(R.string.airanis_add)) { addItems() }.apply {
                (layoutParams as LinearLayout.LayoutParams).marginStart = Ui.dp(c, 8)
            })
        }, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
        page.addView(FlowLayout(c).apply {
            addView(Ui.chip(c, getString(R.string.airanis_task_copy_from), false) { copyFrom() })
            addView(Ui.chip(c, getString(R.string.airanis_task_uncheck_all), false) { update { t -> t.copy(subtasks = t.subtasks.map { it.copy(done = false) }) } })
            addView(Ui.chip(c, getString(R.string.airanis_task_remove_checked), false) { update { t -> t.copy(subtasks = t.subtasks.filter { !it.done }) } })
        }, Ui.lp().apply { topMargin = Ui.dp(c, 10) })

        // Which list: own, or one shared with others (moving it takes it out of the other).
        listBox = Ui.column(c)
        page.addView(listBox, Ui.lp())
        renderLists(org.airanis.core.SharedLists.cached(c))
        lifecycleScope.launch(Dispatchers.IO) {
            val spaces = org.airanis.core.SharedLists.refresh(c)
            withContext(Dispatchers.Main) { renderLists(spaces) }
        }

        page.addView(Ui.text(c, getString(R.string.airanis_task_category), Ui.T.LABEL, Ui.muted(c)).apply { setPadding(Ui.dp(c, 4), Ui.dp(c, 18), 0, Ui.dp(c, 6)) })
        val chips = FlowLayout(c)
        fun fillChips() {
            chips.removeAllViews()
            store.categories().forEach { name ->
                chips.addView(Ui.chip(c, name, category.text.toString().trim() == name) { category.setText(name); fillChips() })
            }
        }
        fillChips()
        page.addView(chips, Ui.lp())
        page.addView(category, Ui.lp().apply { topMargin = Ui.dp(c, 6) })
        page.addView(Ui.text(c, getString(R.string.airanis_task_description), Ui.T.LABEL, Ui.muted(c)).apply { setPadding(Ui.dp(c, 4), Ui.dp(c, 18), 0, Ui.dp(c, 6)) })
        page.addView(description, Ui.lp())
        renderChecklist()
    }

    override fun onResume() {
        super.onResume()
        // Someone else may have ticked items of a shared list meanwhile.
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { store.sync() }
            withContext(Dispatchers.Main) {
                store.task(task.id)?.takeIf { it.updatedAt > task.updatedAt }?.let { task = it; renderChecklist() }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        saveFields()
    }

    /** The text fields, when they changed. */
    private fun saveFields() {
        if (!::task.isInitialized) return
        val name = title.text.toString().trim().ifEmpty { task.title }
        val cat = category.text.toString().trim().take(60)
        val desc = description.text.toString().trim()
        if (name == task.title && cat == task.category && desc == task.description) return
        prefs.edit().putString("last_category", cat).apply()
        update { it.copy(title = name, category = cat, description = desc) }
    }

    /** Applies [change] to the newest copy of the task (another phone may have written it), saves and syncs. */
    private fun update(change: (Task) -> Task) {
        val base = store.task(task.id)?.takeIf { it.updatedAt > task.updatedAt } ?: task
        task = change(base).copy(updatedAt = System.currentTimeMillis())
        store.save(task)
        renderChecklist()
        val st = store
        lifecycleScope.launch(Dispatchers.IO) { runCatching { st.sync() } }
    }

    private fun renderChecklist() {
        val c = this
        checklist.removeAllViews()
        if (task.subtasks.isEmpty()) {
            checklist.addView(Ui.text(c, getString(R.string.airanis_task_checklist_empty), Ui.T.SMALL, Ui.muted(c)).apply { setPadding(Ui.dp(c, 6), 0, 0, 0) })
            return
        }
        checklist.addView(Ui.group(c, *task.subtasks.map { item ->
            Ui.row(c).apply {
                setPadding(Ui.dp(c, 6), Ui.dp(c, 2), Ui.dp(c, 16), Ui.dp(c, 2))
                val toggle = { update { t -> t.copy(subtasks = t.subtasks.map { if (it.id == item.id) it.copy(done = !it.done) else it }) } }
                addView(TasksActivity.tick(c, item.done, item.title) { toggle() })
                addView(Ui.text(c, item.title, Ui.T.BODY, if (item.done) Ui.muted(c) else Ui.fg(c)).apply {
                    if (item.done) paintFlags = paintFlags or android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
                    setPadding(Ui.dp(c, 8), Ui.dp(c, 10), 0, Ui.dp(c, 10))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                // The whole row ticks; a long press takes the item out.
                background = Ui.ripple()
                setOnClickListener { toggle() }
                setOnLongClickListener {
                    Sheet.show(this@TaskActivity, item.title, listOf(
                        Sheet.item(getString(R.string.airanis_delete), R.drawable.airanis_ic_delete, danger = true) {
                            update { t -> t.copy(subtasks = t.subtasks.filter { it.id != item.id }) }
                        }))
                    true
                }
            }
        }.toTypedArray()), Ui.lp())
    }

    private fun renderLists(spaces: List<org.airanis.core.StoreApi.Space>) {
        val c = this
        listBox.removeAllViews()
        if (spaces.isEmpty()) return
        listBox.addView(Ui.text(c, getString(R.string.airanis_task_list), Ui.T.LABEL, Ui.muted(c)).apply { setPadding(Ui.dp(c, 4), Ui.dp(c, 18), 0, Ui.dp(c, 6)) })
        listBox.addView(FlowLayout(c).apply {
            (listOf("" to getString(R.string.airanis_tasks_mine)) + spaces.map { it.name to it.label }).forEach { (name, label) ->
                addView(Ui.chip(c, label, store.space == name) { if (store.space != name) moveTo(name, spaces) })
            }
        }, Ui.lp())
    }

    private fun moveTo(space: String, spaces: List<org.airanis.core.StoreApi.Space>) {
        saveFields()
        val from = store
        val to = TaskStore(this, space)
        task = task.copy(updatedAt = System.currentTimeMillis())
        to.save(task)
        from.delete(task.id)
        store = to
        intent.putExtra(EXTRA_SPACE, space)
        renderLists(spaces)
        lifecycleScope.launch(Dispatchers.IO) { runCatching { to.sync() }; runCatching { from.sync() } }
    }

    /** Another task's checklist (own or shared lists), added unticked and without the items already there. */
    private fun copyFrom() {
        val stores = listOf(TaskStore(this)) + org.airanis.core.SharedLists.cached(this).map { TaskStore(this, it.name) }
        val others = stores.flatMap { st -> st.list().filter { it.subtasks.isNotEmpty() && !(it.id == task.id && st.space == store.space) } }
            .sortedByDescending { it.updatedAt }
        if (others.isEmpty()) { android.widget.Toast.makeText(this, R.string.airanis_task_copy_none, android.widget.Toast.LENGTH_SHORT).show(); return }
        Sheet.show(this, getString(R.string.airanis_task_copy_from), others.take(30).map { other ->
            Sheet.item("${other.title} (${other.subtasks.size})", R.drawable.airanis_ic_copy) {
                update { t ->
                    val have = t.subtasks.map { it.title.lowercase() }.toMutableSet()
                    t.copy(subtasks = t.subtasks + other.subtasks.filter { have.add(it.title.lowercase()) }.map { org.airanis.core.CheckItem(title = it.title) })
                }
            }
        })
    }

    companion object {
        private const val EXTRA_ID = "task"
        private const val EXTRA_SPACE = "space"

        fun open(a: android.app.Activity, id: String, space: String) {
            a.startActivity(android.content.Intent(a, TaskActivity::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_SPACE, space))
        }
    }
}

/** A month with a mark on the days that have events, and the events of the chosen day; add, edit, delete. */
class CalendarActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private val store by lazy { EventStore(this) }
    private val month = Calendar.getInstance().apply { set(Calendar.DAY_OF_MONTH, 1); startOfDay(this) }
    private val day = Calendar.getInstance().apply { startOfDay(this) }
    // Occurrences of the month shown, series expanded by the harness; null offline (local events are shown instead).
    private var occurrences: List<Occurrence>? = null
    private var loadedMonth = -1L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_calendar),
            actions = listOf(Ui.Action(R.drawable.airanis_ic_add, getString(R.string.airanis_event_new)) { edit(null) })))
    }

    override fun onResume() {
        super.onResume()
        render()
        refresh(sync = true)
    }

    private fun changed() { render(); refresh(sync = true) }

    /** Syncs the local copy if asked, then fetches the occurrences of the month shown (with a week on each side). */
    private fun refresh(sync: Boolean = false) {
        val shown = month.timeInMillis
        val iso = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val from = (month.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, -7) }
        val to = (month.clone() as Calendar).apply { add(Calendar.MONTH, 1); add(Calendar.DAY_OF_MONTH, 7) }
        lifecycleScope.launch(Dispatchers.IO) {
            if (sync) runCatching { store.sync() }
            val got = runCatching { CalendarApi.occurrences(iso.format(from.time), iso.format(to.time)) }.getOrNull()
            withContext(Dispatchers.Main) {
                if (month.timeInMillis == shown) { occurrences = got; loadedMonth = if (got != null) shown else -1L }
                render()
            }
        }
    }

    private fun move(months: Int) { month.add(Calendar.MONTH, months); occurrences = null; render(); refresh() }


    private fun render() {
        val c = this
        page.removeAllViews()
        val events = occurrences?.takeIf { loadedMonth == month.timeInMillis } ?: store.list().map(Occurrence::of)
        page.addView(Ui.row(c).apply {
            setPadding(0, Ui.dp(c, 4), 0, Ui.dp(c, 8))
            addView(Ui.chip(c, "‹", false) { move(-1) })
            addView(Ui.text(c, SimpleDateFormat("LLLL yyyy", Locale.getDefault()).format(month.time).replaceFirstChar { it.titlecase() }, Ui.T.HEADLINE).apply {
                gravity = Gravity.CENTER }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Ui.chip(c, "›", false) { move(1) })
        }, Ui.lp())

        // Seven columns of equal weight: they share whatever width the screen gives.
        fun cellLp(h: Int = -2) = GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply { width = 0; height = h }
        val grid = GridLayout(c).apply { columnCount = 7 }
        val first = Calendar.getInstance().firstDayOfWeek
        val names = DateFormatSymbols.getInstance().shortWeekdays
        for (i in 0 until 7) grid.addView(Ui.text(c, names[(first - 1 + i) % 7 + 1].take(2), Ui.T.CAPTION, Ui.muted(c)).apply {
            gravity = Gravity.CENTER; layoutParams = cellLp() })
        val cursor = (month.clone() as Calendar)
        val offset = (cursor.get(Calendar.DAY_OF_WEEK) - first + 7) % 7
        repeat(offset) { grid.addView(View(c), cellLp(Ui.dp(c, 46))) }
        val today = Calendar.getInstance().apply { startOfDay(this) }
        while (cursor.get(Calendar.MONTH) == month.get(Calendar.MONTH)) {
            val d = cursor.clone() as Calendar
            val selected = sameDay(d, day)
            val busy = events.any { on(it, d) }
            grid.addView(Ui.column(c).apply {
                gravity = Gravity.CENTER
                addView(Ui.text(c, d.get(Calendar.DAY_OF_MONTH).toString(), Ui.T.LABEL, if (selected) Ui.onPrimary(c) else Ui.fg(c)).apply {
                    gravity = Gravity.CENTER
                    background = when { selected -> Ui.oval(Ui.primary(c)); sameDay(d, today) -> Ui.round(0, 50f, c, Ui.accent(c)); else -> null }
                }, LinearLayout.LayoutParams(Ui.dp(c, 34), Ui.dp(c, 34)))
                addView(View(c).apply { background = Ui.oval(if (busy) Ui.accent(c) else 0) }, LinearLayout.LayoutParams(Ui.dp(c, 5), Ui.dp(c, 5)).apply { topMargin = Ui.dp(c, 2) })
                setOnClickListener { day.timeInMillis = d.timeInMillis; render() }
                layoutParams = cellLp(Ui.dp(c, 46))
            })
            cursor.add(Calendar.DAY_OF_MONTH, 1)
        }
        page.addView(grid, Ui.lp())

        page.addView(Ui.section(c, DateFormat.getLongDateFormat(c).format(day.time)))
        val list = events.filter { on(it, day) }
        page.addView(Ui.group(c, *(if (list.isEmpty()) listOf(Ui.listRow(c, getString(R.string.airanis_events_none), getString(R.string.airanis_event_new)) { edit(null) })
            else list.map { o -> Ui.listRow(c, o.title, label(o)) { open(o) } }).toTypedArray()), Ui.lp())
    }

    private fun label(o: Occurrence): String = listOfNotNull(
        if (o.allDay) getString(R.string.airanis_all_day) else DateFormat.getTimeFormat(this).let { f -> "${f.format(Date(o.start))} – ${f.format(Date(o.end))}" },
        o.location.ifBlank { null }, o.notes.ifBlank { null },
        if (o.recurrent) getString(R.string.airanis_event_repeats) else null,
        if (o.readOnly) getString(R.string.airanis_event_read_only) else null).joinToString(" · ")

    /** Own events open in the editor (a series is edited as a whole); imported ones are only shown. */
    private fun open(o: Occurrence) {
        val own = store.list().firstOrNull { it.id == o.eventId }
        if (own != null && !own.readOnly && own.source.isBlank()) return edit(own)
        AlertDialog.Builder(this).setTitle(o.title)
            .setMessage(listOf(DateFormat.getLongDateFormat(this).format(Date(o.start)), label(o)).joinToString("\n"))
            .setPositiveButton(android.R.string.ok, null).show()
    }

    private fun timeLabel(e: Event): String = if (e.allDay) getString(R.string.airanis_all_day) else {
        val f = DateFormat.getTimeFormat(this)
        "${f.format(Date(e.start))} – ${f.format(Date(e.end))}" + if (e.rrule.isNotBlank()) " · " + getString(R.string.airanis_event_repeats) else ""
    }

    private fun on(e: Occurrence, d: Calendar): Boolean {
        val start = d.timeInMillis
        val end = (d.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1) }.timeInMillis
        return e.start < end && maxOf(e.end, e.start + 1) > start
    }

    /** Creates ([e] null, on the chosen day) or edits an event. */
    private fun edit(e: Event?) {
        val c = this
        val base = (day.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 9) }
        var ev = e ?: Event(start = base.timeInMillis, end = base.timeInMillis + 3600_000L)
        val title = Ui.field(c, getString(R.string.airanis_title), ev.title)
        val notes = Ui.field(c, getString(R.string.airanis_event_notes), ev.notes)
        val whenRow = Ui.listRow(c, "", "") {}
        val box = Ui.column(c).apply { setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0) }
        fun refresh() {
            ((whenRow as LinearLayout).getChildAt(0) as android.widget.TextView).text = DateFormat.getLongDateFormat(c).format(Date(ev.start))
            whenRow.getChildAt(1)?.let { (it as android.widget.TextView).text = timeLabel(ev) }
                ?: whenRow.addView(Ui.text(c, timeLabel(ev), Ui.T.SMALL, Ui.muted(c)))
        }
        whenRow.setOnClickListener {
            val cal = Calendar.getInstance().apply { timeInMillis = ev.start }
            DatePickerDialog(c, { _, y, m, dd ->
                val shift = Calendar.getInstance().apply { timeInMillis = ev.start; set(y, m, dd) }.timeInMillis - ev.start
                ev = ev.copy(start = ev.start + shift, end = ev.end + shift); refresh()
                if (!ev.allDay) pickTime(ev.start) { s ->
                    ev = ev.copy(start = s, end = s + (ev.end - ev.start)); refresh()
                    pickTime(ev.end) { en -> ev = ev.copy(end = maxOf(en, ev.start)); refresh() }
                }
            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
        }
        box.addView(title, Ui.lp())
        box.addView(Ui.group(c, whenRow, Ui.switchRow(c, getString(R.string.airanis_all_day), "", ev.allDay) { ev = ev.copy(allDay = it); refresh() }),
            Ui.lp().apply { topMargin = Ui.dp(c, 10) })
        box.addView(notes, Ui.lp().apply { topMargin = Ui.dp(c, 10) })
        refresh()
        val dialog = AlertDialog.Builder(c).setTitle(if (e == null) R.string.airanis_event_new else R.string.airanis_event_edit).setView(box)
            .setPositiveButton(R.string.airanis_save) { _, _ ->
                val t = title.text.toString().trim()
                if (t.isNotEmpty()) {
                    val s = if (ev.allDay) Calendar.getInstance().apply { timeInMillis = ev.start; startOfDay(this) }.timeInMillis else ev.start
                    store.save(ev.copy(title = t, notes = notes.text.toString().trim(), start = s, end = if (ev.allDay) s + 86_400_000L - 1 else ev.end))
                    changed()
                }
            }.setNegativeButton(android.R.string.cancel, null)
        if (e != null) dialog.setNeutralButton(R.string.airanis_delete) { _, _ -> store.delete(e.id); changed() }
        dialog.show()
    }

    private fun pickTime(at: Long, onPick: (Long) -> Unit) {
        val cal = Calendar.getInstance().apply { timeInMillis = at }
        TimePickerDialog(this, { _, h, m -> cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, m); onPick(cal.timeInMillis) },
            cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), DateFormat.is24HourFormat(this)).show()
    }

    private fun sameDay(a: Calendar, b: Calendar) = a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)

    private fun startOfDay(c: Calendar) { c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0) }
}
