package org.airanis.example

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Airanis
import org.airanis.core.CalendarApi
import org.airanis.core.Conversation
import org.airanis.core.Creation
import org.airanis.core.HarnessApi
import org.airanis.core.LocalMiniApps
import org.airanis.core.LocalTools
import org.airanis.core.Message
import org.airanis.core.PhoneCalendar
import org.airanis.core.Task
import org.airanis.core.TaskStore
import org.airanis.core.ui.MiniApps
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Without a server: mini-apps from a file, the phone's calendars; and a conversation continued from one of its messages. */
@RunWith(RobolectricTestRunner::class)
class LocalMiniAppsTest {
    private val c get() = Airanis.context
    @Before fun setUp() = Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "", local = true))
    @After fun tearDown() { TimeZone.setDefault(null); Airanis.reconfigure(Airanis.config.copy(local = false)) }

    private val day = """{"id": "My day!", "label": "My day", "config": {"blocks": [{"title": "To do", "tool": "tasks.tasks_list"},
        {"title": "Trains", "tool": "trains.next", "args": {}}, {"ask": "A word for today?"}], "actions": [{"label": "Add", "tool": "tasks.task_add", "fields": [{"param": "title"}]}]}}"""

    @Test fun describedMiniApp() {
        val f = LocalMiniApps.read("x.json", day).single()
        assertEquals("file-my-day", f.id)
        val uses = LocalMiniApps.uses(c, f)
        assertEquals(listOf("tasks.tasks_list", "tasks.task_add"), uses.here); assertEquals(listOf("trains.next"), uses.missing); assertTrue(uses.asks)
        LocalMiniApps.keep(c, f)
        assertEquals("My day", MiniApps.available(c).single { it.id == "file-my-day" }.label)
        TaskStore(c).save(Task(title = "Paint the fence"))
        val (_, widgets) = HarnessApi.toolCall("tasks", "tasks_list")
        assertEquals("Paint the fence", widgets.single().data.getJSONArray("items").getJSONObject(0).getString("title"))
        // By itself it only reads.
        val args = JSONObject().put("title", "Sneaky")
        assertTrue(runCatching { HarnessApi.toolCall("tasks", "task_add", args) }.isFailure)
        assertEquals(1, TaskStore(c).list().size)
        HarnessApi.toolCall("tasks", "task_add", args, touched = true)
        assertEquals(2, TaskStore(c).list().size)
        assertTrue(runCatching { HarnessApi.toolCall("phone", "phone_action", JSONObject(), touched = true) }.isFailure)
        assertEquals(setOf("tasks_list"), LocalMiniApps.offered(c, listOf("tasks", "trains", "phone_action", "task_add")))
        // The file given back is one that can be imported.
        val (name, _, text) = LocalMiniApps.export(c, f.id)!!
        assertEquals("My day.json", name); assertEquals(f.id, LocalMiniApps.read(name, text).single().id)
        LocalMiniApps.remove(c, f.id)
        assertTrue(MiniApps.available(c).none { it.id == f.id })
    }

    @Test fun pageAndRefusedFiles() {
        val f = LocalMiniApps.read("dice.html", "<!doctype html><title>Dice &amp; co</title><script>1</script>").single()
        assertEquals("Dice & co", f.label)
        LocalMiniApps.keep(c, f); LocalMiniApps.keep(c, f.copy(html = "<p>2</p>"))
        val page = LocalMiniApps.kept(c, f.id)!!.getString("page")
        assertEquals(2, org.airanis.core.ui.ArtifactStore(c).get(page)!!.getJSONArray("versions").length())
        LocalMiniApps.remove(c, f.id)
        assertNull(org.airanis.core.ui.ArtifactStore(c).get(page))
        for (t in listOf("", "hello", "{}", "[1]", """{"label": "x", "config": {"url": "http://example.org"}}""", """{"label": "x", "config": {"url": "javascript:alert(1)"}}"""))
            assertTrue(t, runCatching { LocalMiniApps.read("f", t) }.exceptionOrNull() is LocalMiniApps.Unreadable)
        assertTrue((runCatching { LocalMiniApps.read("f", """{"label": "x", "config": {"generate": {"prompt": "p"}}}""") }.exceptionOrNull() as LocalMiniApps.Unreadable).server)
    }

    class Calendars : ContentProvider() {
        override fun onCreate() = true
        override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = MatrixCursor(p!!).apply {
            fun utc(t: String) = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(t)!!.time
            if (u.path!!.startsWith("/calendars")) { addRow(arrayOf<Any>(1, "Work", "sam@example.org")); addRow(arrayOf<Any>(2, "Holidays", "sam@example.org")) }
            else {
                addRow(arrayOf<Any?>(7, "Dentist", utc("2027-03-02 13:00"), utc("2027-03-02 14:00"), 0, "<b>Floor</b> 2", "Main street", null, 1, 1))
                addRow(arrayOf<Any?>(8, "Fair", utc("2027-03-02 00:00"), utc("2027-03-04 00:00"), 1, null, null, "FREQ=YEARLY", 1, 1))
                addRow(arrayOf<Any?>(9, "Cancelled", utc("2027-03-02 10:00"), utc("2027-03-02 11:00"), 0, null, null, null, 1, 2))
                addRow(arrayOf<Any?>(10, "Not chosen", utc("2027-03-02 10:00"), utc("2027-03-02 11:00"), 0, null, null, null, 2, 1))
            }
        }
        override fun getType(u: Uri): String? = null
        override fun insert(u: Uri, v: ContentValues?): Uri? = error("read only")
        override fun delete(u: Uri, s: String?, a: Array<String>?) = error("read only")
        override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = error("read only")
    }

    @Test fun phoneCalendars() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Montreal"))
        Robolectric.buildContentProvider(Calendars::class.java).create(CalendarContract.AUTHORITY)
        PhoneCalendar.choose(c, 1, true)
        assertTrue("nothing without the permission", CalendarApi.occurrences("2027-03-01", "2027-03-08").isEmpty())
        shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).grantPermissions(android.Manifest.permission.READ_CALENDAR)
        assertEquals(listOf("Holidays", "Work"), PhoneCalendar.sources(c).map { it.name })
        val got = CalendarApi.occurrences("2027-03-01", "2027-03-08")
        assertEquals(listOf("Fair", "Dentist"), got.map { it.title })
        val f = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        assertEquals(listOf("2027-03-02 00:00", "2027-03-03 23:59"), got[0].let { listOf(f.format(it.start), f.format(it.end)) })
        assertTrue(got[0].allDay && got[0].recurrent && got.all { it.readOnly })
        assertEquals("Floor 2", got[1].notes)
        val said = LocalTools.run(c, "calendar_list", JSONObject().put("start", "2027-03-02").put("days", 1), "")!!
        assertTrue(said, said.contains("Dentist @ Main street (the phone's calendar, read only)") && !said.contains("Not chosen"))
        PhoneCalendar.choose(c, 1, false)
        assertTrue(CalendarApi.occurrences("2027-03-01", "2027-03-08").isEmpty())
    }

    @Test fun branchOfAConversation() {
        val file = Creation("k1", "Plan", "plan.pdf", "application/pdf", 10, "f-1", "c1", "", 1)
        val conv = Conversation("c1", "Trip", messages = listOf(Message("user", "a", mentions = listOf("x:sam")), Message("assistant", "b", pinned = true, creations = listOf(file)), Message("user", "c")),
            projectId = "p1", pinned = true, extra = JSONObject().put("miniapp", JSONObject().put("title", "M")).put("base", 5).put("storeVersion", 3))
        val own = conv.branch(1, shared = false, me = "x:olga")
        assertEquals(listOf("a", "b"), own.messages.map { it.content }); assertEquals("p1", own.projectId)
        assertFalse(own.id == conv.id || own.pinned || own.messages.any { it.pinned || it.mentions.isNotEmpty() })
        assertEquals("c1", own.extra.getJSONObject("branchOf").getString("id")); assertTrue(own.extra.has("miniapp"))
        assertNull(own.base); assertNull(own.messages[1].creations[0].sharedIn)
        // From someone else's: private, without their mini-app or project; their files read through the original.
        val theirs = Conversation.from(conv.from("x:sam", "Sam").branch(1, shared = true, me = "x:olga").toStore())
        assertFalse(theirs.isTheirs || theirs.extra.has("miniapp")); assertNull(theirs.projectId)
        assertEquals("x:sam", theirs.messages[1].creations[0].sharedIn!!.getString("owner"))
        assertEquals("x:olga", conv.branch(1, shared = true, me = "x:olga").messages[1].creations[0].sharedIn!!.getString("owner"))
        assertEquals(3, conv.messages.size)
    }
}
