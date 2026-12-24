package org.airanis.core.ui

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.airanis.core.Auth
import org.airanis.core.Background
import org.airanis.core.HomeWidget
import org.airanis.core.HomeWidgets
import org.airanis.core.R
import org.airanis.core.TaskStore
import org.json.JSONObject

/**
 * The home screen widgets the assistant made: place one, have it changed, delete it. Opened by Android for a widget
 * placed by hand (its configuration), it chooses the one to show there.
 */
class HomeWidgetsActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private val target get() = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
    private val choosing get() = target != AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (choosing) setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, target))
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_widgets),
            actions = listOf(Ui.Action(R.drawable.airanis_ic_add, getString(R.string.airanis_widget_new)) { ask("") })))
    }

    override fun onResume() { super.onResume(); render() }

    private fun render() {
        val c = this
        page.removeAllViews()
        page.addView(Ui.text(c, getString(if (choosing) R.string.airanis_widget_choose else R.string.airanis_widgets_hint), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6), Ui.dp(c, 8)) })
        val all = HomeWidgets.list(c)
        val rows = all.map { w ->
            Ui.listRow(c, w.title, listOfNotNull(if (HomeWidgets.isPlaced(c, w.id)) getString(R.string.airanis_widget_placed) else null, summary(w)).joinToString(" · ")) {
                if (choosing) choose(w) else menu(w) }
        }.ifEmpty { listOf(Ui.listRow(c, getString(R.string.airanis_widgets_none), getString(R.string.airanis_widget_new)) { ask("") }) }
        page.addView(Ui.group(c, *rows.toTypedArray()), Ui.lp())
        if (all.any { w -> w.blocks.any { it.optString("type") == "weather" } }) page.addView(Ui.text(c, getString(R.string.airanis_widget_weather_note), Ui.T.CAPTION, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), Ui.dp(c, 8), Ui.dp(c, 6), 0) })
    }

    private fun summary(w: HomeWidget) = w.blocks.map { b -> when (b.optString("type")) {
        "tasks" -> b.optString("category").ifBlank { getString(R.string.airanis_tasks) }
        "calendar" -> getString(R.string.airanis_calendar)
        "reminders" -> getString(R.string.airanis_reminders)
        "note" -> getString(R.string.airanis_notes)
        "weather" -> getString(R.string.airanis_widget_weather, b.optString("place"))
        else -> b.optString("label").ifBlank { b.optString("text").take(30) }
    } }.distinct().joinToString(", ")

    private fun choose(w: HomeWidget) {
        HomeWidgets.bind(this, target, w.id)
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, target))
        finish()
    }

    private fun menu(w: HomeWidget) = Sheet.show(this, w.title, listOf(
        Sheet.item(getString(R.string.airanis_widget_place), R.drawable.airanis_ic_add) {
            if (!HomeWidgets.place(this, w.id)) Toast.makeText(this, R.string.airanis_widget_by_hand, Toast.LENGTH_LONG).show() },
        Sheet.item(getString(R.string.airanis_modify), R.drawable.airanis_ic_edit) { ask(w.title, w) },
        Sheet.item(getString(R.string.airanis_delete), R.drawable.airanis_ic_delete, danger = true) {
            AlertDialog.Builder(this).setMessage(getString(R.string.airanis_widget_delete_confirm, w.title))
                .setPositiveButton(R.string.airanis_delete) { _, _ -> HomeWidgets.delete(this, w.id); render() }
                .setNegativeButton(android.R.string.cancel, null).show()
        }))

    /** A chat with the sentence begun; to change one, with what it is made of (the assistant gives it back whole). */
    private fun ask(title: String, w: HomeWidget? = null) {
        if (!Auth(this).isSignedIn) { Toast.makeText(this, R.string.airanis_sign_in_first, Toast.LENGTH_SHORT).show(); return }
        if (w == null) ChatActivity.write(this, getString(R.string.airanis_widget_new_prompt))
        else ChatActivity.discuss(this, JSONObject().put("title", title).put("tools", org.json.JSONArray().put("phone"))
            .put("context", getString(R.string.airanis_widget_change_context, JSONObject().put("title", w.title).put("blocks", org.json.JSONArray(w.blocks)).toString())),
            getString(R.string.airanis_widget_change_prompt, title))
        finish()
    }
}

/** What a touch on a line of a widget does: a task ticked, a screen opened. Shows nothing itself. */
class HomeWidgetActActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val a = runCatching { JSONObject(intent.getStringExtra(HomeWidgets.EXTRA_ACT).orEmpty()) }.getOrNull()
        when (a?.optString("do")) {
            "tick" -> {
                val store = TaskStore(this)
                store.task(a.optString("id"))?.let { store.save(it.copy(done = true)); Background.syncSoon(this) }
                Toast.makeText(this, R.string.airanis_widget_ticked, Toast.LENGTH_SHORT).show()
            }
            "open" -> open(a)
        }
        finish()
    }

    private fun open(a: JSONObject) {
        val prompt = a.optString("prompt")
        fun show(k: Class<*>) = startActivity(Intent(this, k).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        when (a.optString("screen")) {
            "tasks" -> show(TasksActivity::class.java)
            "calendar" -> show(CalendarActivity::class.java)
            "reminders" -> show(RemindersActivity::class.java)
            "notes" -> show(NotesActivity::class.java)
            "note" -> NoteActivity.open(this, a.optString("id"))
            "assistant" -> show(AssistantActivity::class.java)
            else -> if (prompt.isNotBlank()) ChatActivity.write(applicationContext, prompt) else ChatActivity.home(applicationContext)
        }
    }
}
