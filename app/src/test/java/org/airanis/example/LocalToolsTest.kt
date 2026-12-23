package org.airanis.example

import org.airanis.core.Airanis
import org.airanis.core.Event
import org.airanis.core.EventStore
import org.airanis.core.LocalCalendar
import org.airanis.core.LocalTools
import org.airanis.core.NoteStore
import org.airanis.core.ReminderStore
import org.airanis.core.TaskStore
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.text.SimpleDateFormat
import java.util.Locale

/** Local mode's planner tools (on the phone's own stores) and the calendar's repetitions expanded on the phone. */
@RunWith(RobolectricTestRunner::class)
class LocalToolsTest {
    private val c get() = Airanis.context
    private val f = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    private fun ms(s: String) = f.parse(s)!!.time

    @Before fun setUp() { Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "", local = true)) }
    @After fun tearDown() { Airanis.reconfigure(Airanis.config.copy(local = false)) }

    private fun run(name: String, vararg args: Pair<String, Any>) = LocalTools.run(c, name, JSONObject().apply { args.forEach { (k, v) -> put(k, v) } }, "conv")!!

    @Test fun tasksNotesEventsReminders() {
        assertTrue(run("task_add", "title" to "Buy bread", "category" to "Shopping").startsWith("Added"))
        assertTrue(run("tasks_list").contains("- [ ] Buy bread (Shopping)"))
        run("task_done", "task" to "bread")
        assertTrue(TaskStore(c).list().single().done)
        assertEquals("No task.", run("tasks_list"))

        val id = run("note_write", "title" to "Books", "text" to "Dune, Hyperion").substringAfter("id ").substringBefore(")")
        run("note_write", "id" to id, "text" to "Solaris")
        assertTrue(run("notes_search", "query" to "hyperion").contains("Books"))
        assertTrue(run("note_read", "id" to id).endsWith("Dune, Hyperion\n\nSolaris"))
        assertEquals(1, NoteStore(c).list().size)

        run("event_add", "title" to "Dentist", "start" to "2030-03-04T09:30", "location" to "Lyon")
        run("event_add", "title" to "Yoga", "start" to "2030-03-01T18:00", "repeat" to "weekly")
        val week = run("calendar_list", "start" to "2030-03-01", "days" to 14)
        assertTrue(week, week.contains("2030-03-04 09:30–10:30 Dentist @ Lyon"))
        assertEquals(week, 2, Regex("Yoga").findAll(week).count())
        assertEquals(2, EventStore(c).list().size)

        assertTrue(run("reminder_add", "text" to "Call mum", "at" to "2031-01-01T08:00").startsWith("Set for"))
        assertEquals("Call mum", ReminderStore(c).list().single().text)
    }

    @Test fun repetitions() {
        fun e(rule: String, start: String) = Event(title = "x", start = ms(start), end = ms(start) + 3600_000L, rrule = rule)
        fun days(rule: String, start: String, from: String, to: String) =
            LocalCalendar.expand(e(rule, start), ms(from), ms(to)).map { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(it.start) }
        // Mondays and Thursdays every other week, from a Monday.
        assertEquals(listOf("2030-01-07", "2030-01-10", "2030-01-21", "2030-01-24"),
            days("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,TH", "2030-01-07 10:00", "2030-01-01 00:00", "2030-02-01 00:00"))
        // The 31st: only in months that have one.
        assertEquals(listOf("2030-01-31", "2030-03-31", "2030-05-31"), days("FREQ=MONTHLY", "2030-01-31 10:00", "2030-01-01 00:00", "2030-06-15 00:00"))
        // COUNT and UNTIL.
        assertEquals(3, days("FREQ=DAILY;COUNT=3", "2030-01-01 08:00", "2029-12-01 00:00", "2030-02-01 00:00").size)
        assertEquals(listOf("2030-01-01", "2030-01-02"), days("FREQ=DAILY;UNTIL=20300102", "2030-01-01 08:00", "2029-12-01 00:00", "2030-02-01 00:00"))
        // An occurrence already begun at the window's start is in it.
        assertEquals(listOf("2030-01-05"), days("FREQ=DAILY", "2030-01-01 23:30", "2030-01-06 00:10", "2030-01-06 00:20"))
    }

    /** A page's redirect (or a name that changes its mind) never reaches the phone or the home network. */
    @Test fun webReadNeverReachesTheHomeNetwork() {
        java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            var received = 0
            val t = Thread { runCatching { server.accept().use { received = it.getInputStream().read() } } }.apply { isDaemon = true; start() }
            val e = runCatching { org.airanis.core.LocalTools.publicHttp.newBuilder().proxy(java.net.Proxy.NO_PROXY).build()
                .newCall(okhttp3.Request.Builder().url("http://127.0.0.1:${server.localPort}/").build()).execute() }.exceptionOrNull()
            t.join(3000)
            org.junit.Assert.assertEquals("not a public address", e?.message)
            org.junit.Assert.assertTrue("$received", received <= 0)         // nothing was sent
        }
    }
}
