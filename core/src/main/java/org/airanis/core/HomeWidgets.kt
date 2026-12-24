package org.airanis.core

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * A home screen widget the assistant composed: a [title] and [blocks], described and never coded. The description is
 * checked ([check]) and what it does not know refused. Kept on this phone. Blocks:
 *  {"type": "text", "text"}                              a line of text
 *  {"type": "tasks", "category"?, "max"?}                open tasks, ticked from the widget
 *  {"type": "calendar", "days"?, "max"?}                 the next events
 *  {"type": "reminders", "max"?}                         the next reminders
 *  {"type": "note", "note"}                              a note, by its title or its id
 *  {"type": "weather", "place", "days"?}                 the forecast (Open-Meteo, asked by the phone)
 *  {"type": "countdown", "date", "label"}                days until a date
 *  {"type": "button", "label", "action", "prompt"?}      opens "chat" (with a prompt ready), "assistant", "tasks", "calendar" or "notes"
 * Nothing of the vault, the messages or the memory can be put in one: the home screen is seen by others.
 */
data class HomeWidget(val id: String, val title: String, val blocks: List<JSONObject>, val updatedAt: Long = System.currentTimeMillis()) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("blocks", JSONArray(blocks)).put("updatedAt", updatedAt)

    companion object {
        const val MAX_BLOCKS = 8
        val ACTIONS = setOf("chat", "assistant", "tasks", "calendar", "notes")

        fun from(j: JSONObject): HomeWidget? = runCatching { check(j).copy(id = j.getString("id"), updatedAt = j.optLong("updatedAt")) }.getOrNull()

        /** The widget [j] describes, cleaned; throws with a message the model can read. */
        fun check(j: JSONObject): HomeWidget {
            val title = j.optString("title").trim().take(60)
            require(title.isNotBlank()) { "title missing" }
            val raw = j.optJSONArray("blocks") ?: JSONArray()
            require(raw.length() in 1..MAX_BLOCKS) { "blocks: 1 to $MAX_BLOCKS" }
            return HomeWidget(UUID.randomUUID().toString(), title, (0 until raw.length()).map { i ->
                val b = raw.optJSONObject(i) ?: error("block ${i + 1}: an object")
                val type = b.optString("type")
                val out = JSONObject().put("type", type)
                fun text(key: String, max: Int, needed: Boolean = true) {
                    val v = b.optString(key).trim().take(max)
                    require(!needed || v.isNotBlank()) { "block ${i + 1} ($type): $key missing" }
                    if (v.isNotBlank()) out.put(key, v)
                }
                fun number(key: String, default: Int, max: Int) { out.put(key, b.optInt(key, default).coerceIn(1, max)) }
                when (type) {
                    "text" -> text("text", 300)
                    "tasks" -> { text("category", 60, needed = false); number("max", 8, 30) }
                    "calendar" -> { number("days", 7, 31); number("max", 6, 30) }
                    "reminders" -> number("max", 5, 20)
                    "note" -> text("note", 200)
                    "weather" -> { text("place", 80); number("days", 3, 7) }
                    "countdown" -> { text("label", 80); text("date", 10); requireNotNull(day(out.optString("date"))) { "block ${i + 1} ($type): date YYYY-MM-DD" } }
                    "button" -> { text("label", 40); text("action", 20); text("prompt", 500, needed = false)
                        require(out.optString("action") in ACTIONS) { "block ${i + 1} ($type): action ${ACTIONS.joinToString("|")}" } }
                    else -> error("block ${i + 1}: unknown type \"$type\"")
                }
                out
            })
        }

        fun day(s: String): Long? = if (!Regex("""\d{4}-\d{2}-\d{2}""").matches(s)) null
            else runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }.parse(s)?.time }.getOrNull()
    }
}

/** A line of a widget. [act]: what a touch does ({"do": "tick", "id"} or {"do": "open", "screen", …}). */
data class WidgetLine(val text: String, val sub: String = "", val kind: Kind = Kind.TEXT, val act: JSONObject? = null) {
    enum class Kind { HEAD, TEXT, TASK, BUTTON }
}

object HomeWidgets {
    private const val STALE = 50 * 60_000L
    const val ACTION_PLACED = "org.airanis.WIDGET_PLACED"
    const val EXTRA_WIDGET = "widget"
    /** Documents whose change shows in a widget. */
    private val SHOWN = setOf("task", "event", "note", "reminder")

    // On this phone only: a widget belongs to a home screen. Its own file, not an EntityStore, whose documents are sent.
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("airanis_widgets", Context.MODE_PRIVATE)

    fun list(c: Context): List<HomeWidget> = prefs(c).all.filterKeys { it.startsWith("def:") }.values
        .mapNotNull { v -> runCatching { JSONObject(v as String) }.getOrNull()?.let(HomeWidget::from) }.sortedByDescending { it.updatedAt }

    fun get(c: Context, id: String): HomeWidget? = prefs(c).getString("def:$id", null)?.let { HomeWidget.from(JSONObject(it)) }
    private fun put(c: Context, w: HomeWidget) = prefs(c).edit().putString("def:${w.id}", w.toJson().toString()).apply()

    fun delete(c: Context, id: String) {
        prefs(c).edit().remove("def:$id").apply()
        refresh(c)
    }

    // ---- the widgets on the home screen ------------------------------------------------------------------------------

    private fun manager(c: Context): AppWidgetManager? = AppWidgetManager.getInstance(c.applicationContext)
    private fun provider(c: Context) = ComponentName(c.applicationContext, HomeWidgetProvider::class.java)
    fun placed(c: Context): IntArray = runCatching { manager(c)?.getAppWidgetIds(provider(c)) }.getOrNull() ?: IntArray(0)

    fun shownBy(c: Context, appWidgetId: Int): HomeWidget? = prefs(c).getString("on:$appWidgetId", null)?.let { get(c, it) }
    fun isPlaced(c: Context, id: String) = placed(c).any { prefs(c).getString("on:$it", null) == id }

    fun bind(c: Context, appWidgetId: Int, id: String) {
        prefs(c).edit().putString("on:$appWidgetId", id).remove("asked").apply()
        refresh(c)
    }

    fun removed(c: Context, ids: IntArray) = prefs(c).edit().apply { ids.forEach { remove("on:$it") } }.apply()

    /**
     * Keeps the widget [spec] describes; one of the same title is replaced (and changes at once where it is placed).
     * A new one is offered to the home screen: Android shows it and asks. Returns what to tell the person.
     */
    fun offer(c: Context, spec: JSONObject): String {
        val w = HomeWidget.check(spec).let { n -> list(c).firstOrNull { it.title.equals(n.title, true) }?.let { n.copy(id = it.id) } ?: n }
        put(c, w)
        if (isPlaced(c, w.id)) { refresh(c); return c.getString(R.string.airanis_widget_changed, w.title) }
        return if (place(c, w.id)) c.getString(R.string.airanis_widget_confirm) else c.getString(R.string.airanis_widget_by_hand)
    }

    /** Asks the home screen to take it; false when it cannot be asked (the person then places it by hand). */
    fun place(c: Context, id: String): Boolean {
        val m = manager(c) ?: return false
        if (!runCatching { m.isRequestPinAppWidgetSupported }.getOrDefault(false)) return false
        // Home screens that place it without saying so: the next new widget is this one ([adopt]).
        prefs(c).edit().putString("asked", "$id ${System.currentTimeMillis()}").apply()
        val done = PendingIntent.getBroadcast(c, id.hashCode(), Intent(c, HomeWidgetProvider::class.java).setAction(ACTION_PLACED).putExtra(EXTRA_WIDGET, id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)          // Android adds the widget's number
        return runCatching { m.requestPinAppWidget(provider(c), get(c, id)?.let { preview(c, it) }, done) }.getOrDefault(false)
    }

    /** What Android shows when it asks: the title and the first lines. */
    private fun preview(c: Context, w: HomeWidget) = Bundle().apply {
        putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW, RemoteViews(c.packageName, R.layout.airanis_widget).apply {
            setTextViewText(R.id.airanis_widget_title, w.title)
            setTextViewText(R.id.airanis_widget_empty, lines(c, w).take(8).joinToString("\n") { it.text })
        })
    }

    private fun adopt(c: Context, appWidgetId: Int) {
        val (id, at) = prefs(c).getString("asked", null)?.split(' ')?.takeIf { it.size == 2 } ?: return
        if (System.currentTimeMillis() - (at.toLongOrNull() ?: 0) < 120_000 && get(c, id) != null) bind(c, appWidgetId, id)
    }

    /** Draws every placed widget again, and has the forecasts they need brought up to date. */
    fun refresh(c: Context) {
        val m = manager(c) ?: return
        val ids = placed(c)
        if (ids.isEmpty()) return
        for (id in ids) {
            if (!prefs(c).contains("on:$id")) adopt(c, id)
            runCatching { m.updateAppWidget(id, views(c, id)) }
        }
        runCatching { m.notifyAppWidgetViewDataChanged(ids, R.id.airanis_widget_list) }
        // Asked at most once in [STALE] for a place, answered or not: WorkManager's first job makes Android update the
        // widgets again, which would otherwise go round for ever for a town that does not exist.
        val now = System.currentTimeMillis()
        val wanted = places(c).filter { (p, d) -> stale(c, p, d) && now - prefs(c).getLong("tried:$d:$p", 0) > STALE }
        if (wanted.isNotEmpty()) runCatching {
            prefs(c).edit().apply { wanted.forEach { (p, d) -> putLong("tried:$d:$p", now) } }.apply()
            WorkManager.getInstance(c).enqueueUniqueWork("airanis-widgets", ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<HomeWidgetWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        }
    }

    /** A document of [kind] changed (EntityStore): the widgets that may show it are read again. */
    fun changed(c: Context, kind: String) {
        if (kind !in SHOWN) return
        val ids = placed(c)
        if (ids.isNotEmpty()) runCatching { manager(c)?.notifyAppWidgetViewDataChanged(ids, R.id.airanis_widget_list) }
    }

    private fun views(c: Context, appWidgetId: Int) = RemoteViews(c.packageName, R.layout.airanis_widget).apply {
        val w = shownBy(c, appWidgetId)
        setTextViewText(R.id.airanis_widget_title, w?.title ?: c.getString(R.string.airanis_app_name))
        setTextViewText(R.id.airanis_widget_empty, c.getString(if (w == null) R.string.airanis_widget_choose else R.string.airanis_widget_nothing))
        val choose = PendingIntent.getActivity(c, appWidgetId, Intent(c, org.airanis.core.ui.HomeWidgetsActivity::class.java)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(c, 0, act(c, JSONObject().put("do", "open").put("screen", "chat")), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        setOnClickPendingIntent(R.id.airanis_widget_title, if (w == null) choose else open)
        setOnClickPendingIntent(R.id.airanis_widget_empty, if (w == null) choose else open)
        // The data makes the intent of each widget its own: Android compares them without their extras.
        setRemoteAdapter(R.id.airanis_widget_list, Intent(c, HomeWidgetService::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            .setData(Uri.parse("airanis-widget://$appWidgetId")))
        setEmptyView(R.id.airanis_widget_list, R.id.airanis_widget_empty)
        // Each line fills in what it does: mutable, and aimed at the app's own screen by its name.
        setPendingIntentTemplate(R.id.airanis_widget_list, PendingIntent.getActivity(c, 1, Intent(c, org.airanis.core.ui.HomeWidgetActActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE))
    }

    private fun act(c: Context, a: JSONObject) = Intent(c, org.airanis.core.ui.HomeWidgetActActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(EXTRA_ACT, a.toString())
    const val EXTRA_ACT = "act"

    // ---- what they show ------------------------------------------------------------------------------------------------

    private fun open(screen: String, id: String = "") = JSONObject().put("do", "open").put("screen", screen).put("id", id)

    /** The lines of [w], from what the phone keeps: no network. */
    fun lines(c: Context, w: HomeWidget, now: Long = System.currentTimeMillis()): List<WidgetLine> {
        if (!Auth(c).isSignedIn) return listOf(WidgetLine(c.getString(R.string.airanis_sign_in_first), act = open("chat")))
        return w.blocks.flatMap { b -> runCatching { block(c, b, now, alone = w.blocks.size == 1) }.getOrElse { emptyList() } }
    }

    /** The lines of one block (a mini-app's). */
    internal fun linesOf(c: Context, b: JSONObject): List<WidgetLine> = block(c, b, System.currentTimeMillis(), alone = true)

    private fun block(c: Context, b: JSONObject, now: Long, alone: Boolean): List<WidgetLine> {
        fun head(label: Int, screen: String) = if (alone) emptyList() else listOf(WidgetLine(c.getString(label), kind = WidgetLine.Kind.HEAD, act = open(screen)))
        fun nothing(label: Int, screen: String) = listOf(WidgetLine(c.getString(label), act = open(screen)))
        val max = b.optInt("max", 8)
        return when (b.optString("type")) {
            "text" -> listOf(WidgetLine(b.optString("text")))
            "tasks" -> {
                val category = b.optString("category")
                val all = TaskStore(c).list().filter { !it.done && (category.isBlank() || it.category.equals(category, true)) }
                (if (category.isBlank()) head(R.string.airanis_tasks, "tasks") else listOf(WidgetLine(category, kind = WidgetLine.Kind.HEAD, act = open("tasks")))) +
                    all.take(max).map { t ->
                        val steps = if (t.subtasks.isEmpty()) "" else "${t.subtasks.count { it.done }} / ${t.subtasks.size}"
                        WidgetLine(t.title, steps, WidgetLine.Kind.TASK, JSONObject().put("do", "tick").put("id", t.id))
                    }.ifEmpty { nothing(R.string.airanis_widget_no_task, "tasks") } +
                    (if (all.size > max) listOf(WidgetLine(c.getString(R.string.airanis_widget_more, all.size - max), act = open("tasks"))) else emptyList())
            }
            "calendar" -> {
                val from = Calendar.getInstance().apply { timeInMillis = now; for (f in listOf(Calendar.HOUR_OF_DAY, Calendar.MINUTE, Calendar.SECOND, Calendar.MILLISECOND)) set(f, 0) }
                val to = (from.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, b.optInt("days", 7)) }
                head(R.string.airanis_calendar, "calendar") + CalendarApi.kept(c, from.timeInMillis, to.timeInMillis)
                    .filter { it.end >= now }.take(max).map { o ->
                        WidgetLine(o.title, listOf(day(c, maxOf(o.start, from.timeInMillis), now) + (if (o.allDay) "" else " " + time(o.start)), o.location).filter { it.isNotBlank() }.joinToString(" · "), act = open("calendar"))
                    }.ifEmpty { nothing(R.string.airanis_widget_no_event, "calendar") }
            }
            "reminders" -> head(R.string.airanis_reminders, "reminders") + ReminderStore(c).list().filter { !it.done && it.at >= now }.take(max)
                .map { WidgetLine(it.text, day(c, it.at, now) + " " + time(it.at), act = open("reminders")) }
                .ifEmpty { nothing(R.string.airanis_widget_no_reminder, "reminders") }
            "note" -> {
                val key = b.optString("note")
                val n = NoteStore(c).list().let { l -> l.firstOrNull { it.id == key } ?: l.firstOrNull { it.heading().equals(key, true) } }
                if (n == null) listOf(WidgetLine(c.getString(R.string.airanis_widget_no_note, key), act = open("notes")))
                else (if (alone) emptyList() else listOf(WidgetLine(n.heading(), kind = WidgetLine.Kind.HEAD, act = open("note", n.id)))) +
                    n.text.trim().lines().let { if (n.title.isBlank()) it.drop(1) else it }.filter { it.isNotBlank() }.take(30).map { WidgetLine(it.trim().take(300), act = open("note", n.id)) }
            }
            "weather" -> {
                val place = b.optString("place")
                val f = forecast(c, place, b.optInt("days", 3))
                if (f == null) listOf(WidgetLine(place, c.getString(R.string.airanis_widget_weather_wait)))
                else listOf(WidgetLine("${f.place} · ${degrees(f.now)}, ${sky(c, f.code)}",
                    // An old forecast says when it is from.
                    if (now - f.at > 3 * 3600_000L) c.getString(R.string.airanis_widget_weather_at, day(c, f.at, now) + " " + time(f.at)) else "")) +
                    f.days.filter { (HomeWidget.day(it.date) ?: 0) >= now - 86_400_000L }.map { d ->
                        WidgetLine("${day(c, HomeWidget.day(d.date)!!, now)} · ${degrees(d.min)} / ${degrees(d.max)}", sky(c, d.code) + if (d.rain > 0) " · ${d.rain} %" else "") }
            }
            "countdown" -> {
                fun midnight(t: Long) = Calendar.getInstance().apply { timeInMillis = t; set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
                val days = Math.round((midnight(HomeWidget.day(b.optString("date"))!!) - midnight(now)) / 86_400_000.0).toInt()
                listOf(WidgetLine(b.optString("label"), when {
                    days == 0 -> c.getString(R.string.airanis_widget_today)
                    days > 0 -> c.resources.getQuantityString(R.plurals.airanis_widget_in_days, days, days)
                    else -> c.resources.getQuantityString(R.plurals.airanis_widget_days_ago, -days, -days)
                }))
            }
            "button" -> listOf(WidgetLine(b.optString("label"), kind = WidgetLine.Kind.BUTTON, act = open(b.optString("action")).put("prompt", b.optString("prompt"))))
            else -> emptyList()
        }
    }

    private fun degrees(v: Double) = "${Math.round(v)}°"
    private fun time(at: Long) = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))
    private fun day(c: Context, at: Long, now: Long): String {
        fun key(t: Long) = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(t))
        val tomorrow = Calendar.getInstance().apply { timeInMillis = now; add(Calendar.DAY_OF_MONTH, 1) }.timeInMillis
        return when (key(at)) {
            key(now) -> c.getString(R.string.airanis_widget_today)
            key(tomorrow) -> c.getString(R.string.airanis_widget_tomorrow)
            else -> SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEE d MMM"), Locale.getDefault()).format(Date(at))
        }
    }

    private fun sky(c: Context, code: Int) = c.getString(when (code) {
        0, 1 -> R.string.airanis_sky_clear; 2 -> R.string.airanis_sky_cloudy; 3 -> R.string.airanis_sky_overcast; 45, 48 -> R.string.airanis_sky_fog
        in 51..57 -> R.string.airanis_sky_drizzle; 71, 73, 75, 77, 85, 86 -> R.string.airanis_sky_snow; 80, 81, 82 -> R.string.airanis_sky_showers
        in 95..99 -> R.string.airanis_sky_storm; else -> R.string.airanis_sky_rain
    })

    // ---- forecasts (the last one kept, shown offline) --------------------------------------------------------------------

    private fun stale(c: Context, place: String, days: Int) = forecast(c, place, days).let { it == null || System.currentTimeMillis() - it.at > STALE }

    /** None in local mode when the settings forbid the web. */
    private fun places(c: Context): Set<Pair<String, Int>> = if (Airanis.config.local && !LocalTools.web(c)) emptySet() else placed(c).toList().mapNotNull { shownBy(c, it) }.flatMap { it.blocks }
        .filter { it.optString("type") == "weather" }.map { it.optString("place") to it.optInt("days", 3) }.toSet()

    private fun forecast(c: Context, place: String, days: Int): Forecast? =
        prefs(c).getString("weather:$days:$place", null)?.let { runCatching { Forecast.from(JSONObject(it)) }.getOrNull() }

    fun keep(c: Context, place: String, days: Int, f: Forecast) = prefs(c).edit().putString("weather:$days:$place", f.toJson().toString()).apply()

    /** Blocking (network): the forecasts of the placed widgets, those no longer shown forgotten. True when all came. */
    fun fetch(c: Context): Boolean {
        val wanted = places(c)
        prefs(c).edit().apply { prefs(c).all.keys.filter { k -> (k.startsWith("weather:") || k.startsWith("tried:")) && wanted.none { (p, d) -> k.substringAfter(':') == "$d:$p" } }.forEach { remove(it) } }.apply()
        val ok = wanted.filter { (p, d) -> stale(c, p, d) }.map { (p, d) -> runCatching { keep(c, p, d, LocalTools.forecast(c, p, d)) }.isSuccess }.all { it }
        placed(c).takeIf { it.isNotEmpty() }?.let { manager(c)?.notifyAppWidgetViewDataChanged(it, R.id.airanis_widget_list) }
        return ok
    }
}

/** The widget as Android knows it: one kind, each placed one showing the description chosen for it. */
class HomeWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = HomeWidgets.refresh(c)
    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, options: Bundle?) = HomeWidgets.refresh(c)
    override fun onDeleted(c: Context, ids: IntArray) = HomeWidgets.removed(c, ids)

    override fun onReceive(c: Context, i: Intent) {
        super.onReceive(c, i)
        if (i.action != HomeWidgets.ACTION_PLACED) return
        val id = i.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (id != AppWidgetManager.INVALID_APPWIDGET_ID) HomeWidgets.bind(c, id, i.getStringExtra(HomeWidgets.EXTRA_WIDGET).orEmpty())
    }
}

class HomeWidgetWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        // A town that does not exist would be asked for ever: a few times, then at the next hourly update.
        if (HomeWidgets.fetch(applicationContext) || runAttemptCount >= 3) Result.success() else Result.retry()
    }
}

/** Gives the home screen the lines of a widget. */
class HomeWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        Lines(applicationContext, intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID))

    class Lines(private val c: Context, private val appWidgetId: Int) : RemoteViewsFactory {
        private var lines = emptyList<WidgetLine>()
        override fun onCreate() {}
        override fun onDestroy() {}
        override fun onDataSetChanged() {
            // Called by the home screen: the app's own rights are needed to read its files.
            val caller = android.os.Binder.clearCallingIdentity()
            try { lines = HomeWidgets.shownBy(c, appWidgetId)?.let { HomeWidgets.lines(c, it) }.orEmpty() } finally { android.os.Binder.restoreCallingIdentity(caller) }
        }
        override fun getCount() = lines.size
        override fun getItemId(position: Int) = position.toLong()
        override fun hasStableIds() = false
        override fun getViewTypeCount() = 1
        override fun getLoadingView(): RemoteViews? = null

        override fun getViewAt(position: Int): RemoteViews {
            val l = lines.getOrNull(position) ?: return RemoteViews(c.packageName, R.layout.airanis_widget_line)
            return RemoteViews(c.packageName, R.layout.airanis_widget_line).apply {
                fun show(id: Int, on: Boolean) = setViewVisibility(id, if (on) View.VISIBLE else View.GONE)
                show(R.id.airanis_widget_box, l.kind == WidgetLine.Kind.TASK)
                val target = when (l.kind) { WidgetLine.Kind.HEAD -> R.id.airanis_widget_head; WidgetLine.Kind.BUTTON -> R.id.airanis_widget_button; else -> R.id.airanis_widget_text }
                for (id in listOf(R.id.airanis_widget_head, R.id.airanis_widget_button, R.id.airanis_widget_text)) show(id, id == target)
                setTextViewText(target, l.text)
                show(R.id.airanis_widget_sub, l.sub.isNotBlank())
                setTextViewText(R.id.airanis_widget_sub, l.sub)
                if (l.kind == WidgetLine.Kind.TASK) setContentDescription(R.id.airanis_widget_box, c.getString(R.string.airanis_widget_tick, l.text))
                setOnClickFillInIntent(R.id.airanis_widget_line, Intent().apply { l.act?.let { putExtra(HomeWidgets.EXTRA_ACT, it.toString()) } })
            }
        }
    }
}
