package org.airanis.example

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.airanis.core.Airanis
import org.airanis.core.DeviceActions
import org.airanis.core.Event
import org.airanis.core.EventStore
import org.airanis.core.Forecast
import org.airanis.core.HomeWidget
import org.airanis.core.HomeWidgetProvider
import org.airanis.core.HomeWidgetService
import org.airanis.core.HomeWidgets
import org.airanis.core.Note
import org.airanis.core.NoteStore
import org.airanis.core.Reminder
import org.airanis.core.ReminderStore
import org.airanis.core.Task
import org.airanis.core.TaskStore
import org.airanis.core.WidgetLine
import org.airanis.core.ui.HomeWidgetActActivity
import org.airanis.core.ui.HomeWidgetsActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.text.SimpleDateFormat
import java.time.Duration
import java.util.Date
import java.util.Locale

/** Home screen widgets: what is refused, what each block shows, placing one, ticking a task, the screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class HomeWidgetTest {
    private val c get() = Airanis.context
    private val hour = 3600_000L
    private fun b(vararg p: Pair<String, Any>) = JSONObject().apply { p.forEach { (k, v) -> put(k, v) } }
    private fun spec(title: String, vararg blocks: JSONObject) = JSONObject().put("title", title).put("blocks", JSONArray(blocks.toList()))
    private fun day(at: Long) = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(at))

    @Before fun setUp() {
        if (System.getenv("SHOTS_LANG") == "fr") { org.robolectric.RuntimeEnvironment.setQualifiers("+fr"); Locale.setDefault(Locale.FRANCE) }
        Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "", local = true))
    }
    @After fun tearDown() { Airanis.reconfigure(Airanis.config.copy(local = false)) }

    private fun placed(): Int = shadowOf(AppWidgetManager.getInstance(c)).createWidget(HomeWidgetProvider::class.java, org.airanis.core.R.layout.airanis_widget)

    @Test fun onlyKnownBlocks() {
        fun refused(j: JSONObject) = assertTrue(j.toString(), runCatching { HomeWidget.check(j) }.isFailure)
        refused(spec("x")); refused(spec("", b("type" to "tasks"))); refused(spec("x", b("type" to "html", "text" to "<b>")))
        refused(spec("x", b("type" to "weather"))); refused(spec("x", b("type" to "countdown", "label" to "x", "date" to "2027-02-30")))
        refused(spec("x", b("type" to "button", "label" to "x", "action" to "vault"))); refused(spec("x", *Array(9) { b("type" to "tasks") }))
        val w = HomeWidget.check(spec("x", b("type" to "tasks", "max" to 900, "script" to "y")))
        assertEquals("""{"type":"tasks","max":30}""", w.blocks.single().toString())
        assertTrue(DeviceActions.run(Robolectric.buildActivity(HomeWidgetsActivity::class.java).setup().get(), b("type" to "widget", "title" to "x", "blocks" to JSONArray())).contains("blocks"))
        assertTrue(HomeWidgets.list(c).isEmpty())
    }

    @Test fun placedDrawnAndTicked() {
        val now = System.currentTimeMillis()
        val tasks = TaskStore(c); val events = EventStore(c)
        tasks.save(Task(title = "Buy bread", category = "Shopping")); tasks.save(Task(title = "Call the garage")); tasks.save(Task(title = "Old", done = true))
        events.save(Event(title = "Dentist", start = now + 26 * hour, end = now + 27 * hour, location = "Main street"))
        events.save(Event(title = "Far away", start = now + 900 * hour, end = now + 901 * hour))
        ReminderStore(c).save(Reminder(text = "Take the parcel", at = now + 30 * hour))
        NoteStore(c).save(Note(title = "Wi-Fi", text = "Box under the stairs\n\nSecond line"))
        HomeWidgets.keep(c, "Quimper", 2, Forecast("Quimper", "", now, 11.6, 10.0, 61, 12.0, 0.0,
            listOf(Forecast.Day(day(now), 61, 8.0, 13.0, 2.0, 80), Forecast.Day(day(now + 24 * hour), 1, 7.0, 14.0, 0.0, 0))))
        val id = placed()
        // Not chosen yet: a touch chooses.
        HomeWidgets.refresh(c)
        assertNull(HomeWidgets.shownBy(c, id))
        HomeWidgets.offer(c, spec("My day", b("type" to "weather", "place" to "Quimper", "days" to 2), b("type" to "tasks"), b("type" to "calendar"), b("type" to "reminders"),
            b("type" to "note", "note" to "wi-fi"), b("type" to "countdown", "label" to "Holidays", "date" to day(now + 240 * hour)), b("type" to "text", "text" to "Have a good day"),
            b("type" to "button", "label" to "Add to my list", "action" to "chat", "prompt" to "Add to my tasks: ")))
        val w = HomeWidgets.list(c).single()
        c.sendBroadcast(Intent(c, HomeWidgetProvider::class.java).setAction(HomeWidgets.ACTION_PLACED).putExtra(HomeWidgets.EXTRA_WIDGET, w.id).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(w.id, HomeWidgets.shownBy(c, id)?.id); assertTrue(HomeWidgets.isPlaced(c, w.id))

        val lines = HomeWidgets.lines(c, w)
        val texts = lines.map { it.text + " / " + it.sub }
        for (t in listOf("Quimper · 12°", "Buy bread", "Call the garage", "Dentist", "Main street", "Take the parcel", "Box under the stairs", "Holidays", "10", "Have a good day", "Add to my list"))
            assertTrue("$t in $texts", texts.any { t in it })
        assertTrue(texts.none { "Old" in it || "Far away" in it })
        shot(id, "widget-1")

        // The same title: changed where it is, not a second one.
        HomeWidgets.offer(c, spec("my day", b("type" to "tasks", "category" to "shopping")))
        assertEquals(1, HomeWidgets.list(c).size)
        val only = HomeWidgets.lines(c, HomeWidgets.shownBy(c, id)!!)
        assertEquals(listOf("shopping", "Buy bread"), only.map { it.text })
        // A touch on a task ticks it.
        val line = only.single { it.kind == WidgetLine.Kind.TASK }
        Robolectric.buildActivity(HomeWidgetActActivity::class.java, Intent().putExtra(HomeWidgets.EXTRA_ACT, line.act.toString())).create()
        assertTrue(tasks.list().single { it.title == "Buy bread" }.done)
        assertEquals(1, HomeWidgets.lines(c, HomeWidgets.shownBy(c, id)!!).count { it.kind != WidgetLine.Kind.HEAD })
        // A button opens the chat with its words.
        val button = Robolectric.buildActivity(HomeWidgetActActivity::class.java, Intent().putExtra(HomeWidgets.EXTRA_ACT, b("do" to "open", "screen" to "tasks").toString())).create().get()
        assertEquals("org.airanis.core.ui.TasksActivity", shadowOf(button).nextStartedActivity.component?.className)

        HomeWidgets.delete(c, w.id)
        assertNull(HomeWidgets.shownBy(c, id))
    }

    @Test fun chosenByHandAndTheList() {
        HomeWidgets.offer(c, spec("Shopping", b("type" to "tasks", "category" to "Shopping"), b("type" to "weather", "place" to "Quimper")))
        val list = Robolectric.buildActivity(HomeWidgetsActivity::class.java).setup().get()
        idle(); save(list.window.decorView, 1080, 1400, "widget-2-list")
        assertTrue(all(list.window.decorView).any { it == "Shopping" })
        val id = placed()
        val choose = Robolectric.buildActivity(HomeWidgetsActivity::class.java, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)).setup().get()
        fun find(v: View): View? = if (v is TextView && v.text.toString() == "Shopping") v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        var row: View = find(choose.window.decorView)!!
        while (!row.hasOnClickListeners()) row = row.parent as View
        row.performClick()
        assertEquals("Shopping", HomeWidgets.shownBy(c, id)?.title)
        assertEquals(android.app.Activity.RESULT_OK, shadowOf(choose).resultCode)
        assertTrue(choose.isFinishing)
        // Its forecast has not come: said, and nothing breaks.
        assertTrue(HomeWidgets.lines(c, HomeWidgets.shownBy(c, id)!!).any { it.text == "Quimper" && it.sub.isNotBlank() })
        shadowOf(AppWidgetManager.getInstance(c)).let { HomeWidgetProvider().onDeleted(c, intArrayOf(id)) }
        assertNull(HomeWidgets.shownBy(c, id)); assertFalse(HomeWidgets.list(c).isEmpty())
    }

    private fun idle() = repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)); Thread.sleep(40) }
    private fun all(v: View): List<String> = when (v) { is TextView -> listOf(v.text.toString()); is ViewGroup -> (0 until v.childCount).flatMap { all(v.getChildAt(it)) }; else -> emptyList() }

    /** The widget as the home screen draws it: its frame, then each line from the service. */
    private fun shot(id: Int, name: String) {
        val lines = HomeWidgetService.Lines(c, id).apply { onDataSetChanged() }
        assertTrue(lines.count > 10)
        val themed = android.view.ContextThemeWrapper(c, android.R.style.Theme_DeviceDefault)
        val frame = shadowOf(AppWidgetManager.getInstance(c)).getViewFor(id) as ViewGroup
        assertNotNull(frame.findViewById<View>(org.airanis.core.R.id.airanis_widget_list))
        val box = LinearLayout(themed).apply { orientation = LinearLayout.VERTICAL; background = c.getDrawable(org.airanis.core.R.drawable.airanis_widget_background); setPadding(40, 40, 40, 40) }
        for (i in 0 until lines.count) box.addView(lines.getViewAt(i).apply(themed, FrameLayout(themed)))
        save(box, 900, 1900, name)
    }

    private fun save(v: View, w: Int, h: Int, name: String) {
        val dir = System.getenv("SHOTS_DIR").orEmpty().ifBlank { return }
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)); v.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); v.draw(Canvas(bmp))
        File(dir).mkdirs(); File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
