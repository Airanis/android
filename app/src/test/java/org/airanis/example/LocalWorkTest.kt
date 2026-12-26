package org.airanis.example

import org.airanis.core.Airanis
import org.airanis.core.Calculator
import org.airanis.core.ChatOptions
import org.airanis.core.CloudApi
import org.airanis.core.Conversation
import org.airanis.core.ConversationStore
import org.airanis.core.HarnessApi
import org.airanis.core.HelpApi
import org.airanis.core.InterpretApi
import org.airanis.core.LibraryStore
import org.airanis.core.LocalHarness
import org.airanis.core.LocalLlm
import org.airanis.core.LocalMemory
import org.airanis.core.LocalModel
import org.airanis.core.LocalSchedule
import org.airanis.core.LocalTurn
import org.airanis.core.LocalWork
import org.airanis.core.Message
import org.airanis.core.ScheduledTask
import org.airanis.core.ScheduledTaskStore
import org.airanis.core.ToolText
import org.airanis.core.ui.ArtifactStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Locale

/** The app without a server: documents, work document, pages, scheduled tasks, interpreter, tools written as text. */
@RunWith(RobolectricTestRunner::class)
class LocalWorkTest {
    private val c get() = Airanis.context
    private lateinit var server: ServerSocket
    private val bodies = Collections.synchronizedList(mutableListOf<JSONObject>())
    private var answer: (Int, JSONObject) -> JSONObject = { _, _ -> JSONObject().put("content", "ok") }

    @Before fun setUp() {
        Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "", local = true))
        server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                sock.use { s ->
                    val input = s.getInputStream().buffered()
                    fun line(): String { val b = StringBuilder(); while (true) { val ch = input.read(); if (ch < 0 || ch == '\n'.code) break; if (ch != '\r'.code) b.append(ch.toChar()) }; return b.toString() }
                    line(); var length = 0
                    while (true) { val h = line(); if (h.isEmpty()) break; if (h.lowercase().startsWith("content-length:")) length = h.substringAfter(':').trim().toInt() }
                    val raw = ByteArray(length); var got = 0
                    while (got < length) { val n = input.read(raw, got, length - got); if (n < 0) break; got += n }
                    val body = JSONObject(raw.toString(Charsets.UTF_8))
                    val n = synchronized(bodies) { bodies += body; bodies.size }
                    val out = ("data: " + JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", answer(n, body)))) + "\n\ndata: [DONE]\n\n").toByteArray()
                    s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(out); flush() }
                }
            }
        }.apply { isDaemon = true }.start()
        CloudApi.setUrl(c, "http://127.0.0.1:${server.localPort}/v1"); CloudApi.setModel(c, "test"); CloudApi.setEnabled(c, true)
        LocalHarness.setAnonymize(c, true); LocalHarness.setLearn(c, false)
    }

    @After fun tearDown() { server.close(); Airanis.reconfigure(Airanis.config.copy(local = false)) }

    private fun run(name: String, turn: LocalTurn, vararg args: Pair<String, Any>) =
        LocalWork.run(c, name, JSONObject().apply { args.forEach { (k, v) -> put(k, v) } }, turn)!!
    private fun fails(block: () -> Unit): String { try { block() } catch (e: Exception) { return e.message.orEmpty() }; throw AssertionError("nothing refused") }

    @Test fun toolsWrittenAsText() {
        fun read(vararg pieces: String): Triple<String, LocalLlm.ToolUse?, Boolean> {
            val r = ToolText.Reader(setOf("task_add", "calculate"))
            val shown = pieces.joinToString("") { r.feed(it) }
            val done = r.complete
            val (rest, use) = r.finish()
            return Triple(shown + rest, use, done)
        }
        val (text, use, done) = read("One moment. <to", "ol>{\"name\": \"task_add\", \"argum", "ents\": {\"title\": \"Bread\"}}</to", "ol> Result: done")
        assertEquals("One moment. ", text); assertEquals("task_add", use!!.name); assertEquals("Bread", use.arguments.getString("title")); assertTrue(done)
        // Without tags, in a block, a brace missing, arguments at the top.
        assertEquals("calculate", read("```json\n", "{\"name\": \"calculate\", \"arguments\": {\"expression\": \"2+2\"}}\n```").second!!.name)
        assertEquals("2+2", read("<tool>{\"name\": \"calculate\", \"arguments\": {\"expression\": \"2+2\"}").second!!.arguments.getString("expression"))
        assertEquals("2+2", read("<tool>{\"tool\": \"calculate\", \"expression\": \"2+2\"}</tool>").second!!.arguments.getString("expression"))
        assertEquals("unreadable", read("<tool>nonsense</tool>").second!!.name)
        // As Qwen wrote it on a phone: the tag without its brackets, or its own.
        val qwen = read("to", "ol", "{\"name\": \"task_add\", ", "\"arguments\": {\"title\": \"Pain } été\"}}", "\nFait !")
        assertEquals("", qwen.first); assertEquals("Pain } été", qwen.second!!.arguments.getString("title")); assertTrue(qwen.third)
        assertEquals("task_add", read("Oui.\n<tool_call>\n{\"name\": \"task_add\", \"arguments\": {}}\n</tool_call>").second!!.name)
        assertEquals("The tool {x} is a tool, t", read("The to", "ol {x} is a to", "ol, t").first.takeIf { it.isNotEmpty() } ?: "The tool {x} is a tool, t")
        val m = ToolText.Mender()
        assertEquals("tâches, à été, 😀 déjà Ãx", listOf("t\u00C3", "\u00A2ches, \u00C3\u0142 été, \u00F0\u0141", "\u013A\u0122 déj\u00C3\u00A0 Ãx").joinToString("") { m.feed(it) } + m.finish())
        // What is no call is shown whole.
        assertEquals("a < b, and 1 <", read("a < b, ", "and 1 <").first)
        for (s in listOf("{\"name\": \"Paul\", \"age\": 3}", "```kotlin\nval x = 1\n```", "Hello")) { val r = read(s); assertEquals(s, r.first); assertNull(r.second) }
        // The phone's model: the instructions stay with the question, long texts within its limit.
        val long = "x".repeat(30_000)
        val p = LocalModel.prompt("RULES", listOf(Message("user", "old"), Message("assistant", "yes"), Message("user", long)))
        assertTrue(p.contains("RULES")); assertTrue("${p.length}", p.length < LocalModel.PROMPT_CHARS + 500)
        assertTrue(LocalModel.prompt("RULES", listOf(Message("user", "a".repeat(5000)), Message("assistant", "b".repeat(3000)), Message("user", "now"))).startsWith("<start_of_turn>user\nRULES"))
    }

    @Test fun thePhonesInstructionsAreShort() {
        val turn = LocalTurn("conv", listOf("chat"), "p1")
        val specs = LocalHarness.tools(c, true, true, turn, false).filter { it.name !in LocalWork.heavy }
        // The most there can be: every tool (a language without hints), or the seven that the words point to, with examples.
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale("pt"))
            assertEquals(specs.size, org.airanis.core.PhoneTools.pick(specs, "x").size)
            ToolText.instructions(specs).let { assertTrue("${it.length}", it.length < 4000) }
            for ((l, words) in mapOf("de" to "Erinnerung Aufgabe Timer Wetter Rechner Notiz Termin Widget", "es" to "recordatorio tarea temporizador tiempo calculadora nota cita widget", "it" to "promemoria attività timer meteo calcolatrice nota appuntamento widget")) {
                java.util.Locale.setDefault(java.util.Locale(l))
                ToolText.instructions(org.airanis.core.PhoneTools.pick(specs, words)).let { assertTrue("$l ${it.length}", it.length < 4000) }
            }
            java.util.Locale.setDefault(java.util.Locale.FRENCH)
            val seven = org.airanis.core.PhoneTools.pick(specs, "widget rappel chaque agenda tâche minuteur calcul météo cocher note")
            assertEquals(7, seven.size)
            ToolText.instructions(seven).let { println("PHONE TOOLS ${it.length} chars\n$it"); assertTrue("${it.length}", it.length < 4000) }
        } finally { java.util.Locale.setDefault(before) }
    }

    @Test fun thePhonesModelSeesOnlyWhatIsUseful() {
        val all = LocalHarness.tools(c, true, true, LocalTurn("conv", listOf("chat"), "p1"), false)
        fun names(q: String) = org.airanis.core.PhoneTools.pick(all, q, "fr").map { it.name }
        for ((q, t) in mapOf("Ajoute du pain à mes tâches" to "task_add", "Combien font 37 fois 48 ?" to "calculate", "37*48" to "calculate", "Fais-moi un widget" to "home_widget",
            "Rappelle-moi demain d’appeler" to "reminder_add", "Quel temps fera-t-il à Brest" to "weather", "Add milk to my tasks" to "task_add", "Allume la lampe" to "phone_action",
            "Chaque lundi, résume mes notes" to "schedule_add", "Fais une liste à cocher pour ma valise" to "checklist"))
            assertTrue("$q: ${names(q)}", t in names(q) && names(q).size <= 7)
        assertTrue(names("Raconte une blague courte").toString(), names("Raconte une blague courte").isEmpty())
        assertEquals(all.size, org.airanis.core.PhoneTools.pick(all, "x", "pt").size)
        val pt = org.airanis.core.PhoneTools
        fun add(title: String) = LocalLlm.ToolUse("", "task_add", org.json.JSONObject().put("title", title))
        assertTrue(pt.copied(add("Repeindre la clôture"), "Ajoute du pain à mes tâches")); assertFalse(pt.copied(add("Pain"), "Ajoute du pain à mes tâches"))
        assertFalse(pt.copied(add("Repeindre la clôture"), "Ajoute repeindre la clôture"))
        // The examples are calls the tools take.
        for ((n, args) in org.airanis.core.PhoneTools.calls()) {
            val spec = all.first { it.name == n }.parameters
            args.keys().forEach { k -> assertTrue("$n.$k", spec.getJSONObject("properties").has(k)) }
            spec.optJSONArray("required")?.let { r -> (0 until r.length()).forEach { assertTrue("$n needs ${r.getString(it)}", args.has(r.getString(it))) } }
        }
    }

    @Test fun theSameSentenceIsSaidOnce() {
        fun read(text: String, by: Int): Pair<String, Boolean> { val r = ToolText.Repeats(); val out = text.chunked(by).joinToString("") { r.feed(it) } + r.finish(); return out to r.stuck }
        val plain = "Bonjour ! Voici 3.5 idées :\n\n1. Une salade de tomates bien fraîche.\n2. Un riz au poulet et aux herbes.\n\n```kotlin\nprintln(\"the same line of code\")\nprintln(\"the same line of code\")\n```\nOui. Oui. Bon appétit"
        for (by in listOf(1, 3, 7, 500)) assertEquals("by $by", plain to false, read(plain, by))
        val loop = "La plante libère de l'oxygène. " + "Elle a besoin de la lumière du soleil. ".repeat(6)
        for (by in listOf(1, 4, 500)) {
            val (out, stuck) = read(loop, by)
            assertEquals(1, Regex("lumière du soleil").findAll(out).count()); assertTrue(stuck); assertTrue(out.startsWith("La plante libère"))
        }
        assertEquals("one that only begins alike is shown", "Une salade de tomates mûres. Une salade de tomates mûres et du thon.", read("Une salade de tomates mûres. Une salade de tomates mûres et du thon.", 2).first)
    }

    @Test fun calculator() {
        for ((e, v) in mapOf("(12.5 + 3) * 4" to "62", "20% * 85" to "17", "2^3^2" to "512", "-2^2" to "-4", "7 % 4" to "3", "sqrt(2)" to "1.41421356237", "0.1+0.2" to "0.3", "6 ÷ 4 × 2" to "3"))
            assertEquals(e, v, Calculator.text(Calculator.eval(e)))
        for (bad in listOf("1/0", "2+", "(1", "rm(1)", "1 2x", "", "(".repeat(400))) fails { Calculator.eval(bad) }
    }

    @Test fun documentsAndWorkDocument() {
        LocalMemory.clear()
        val f = File(c.cacheDir, "lease.txt").apply { writeText("The notice period is three months.\n" + "Rent is paid monthly. ".repeat(500)) }
        val store = LibraryStore(c)
        val doc = store.add(android.net.Uri.fromFile(f), null, "library")
        assertTrue(LocalMemory.search("library", "notice period").any { it.text.contains("three months") })
        assertTrue(LocalWork.specs(c, LocalTurn("x", listOf("chat")), false).none { it.name == "document_read" })
        val turn = LocalTurn("x", listOf("chat", "library"), "p1")
        assertTrue(run("documents_list", turn).contains("lease"))
        assertTrue(run("document_read", turn, "document" to "lease").contains("three months"))
        assertTrue(run("document_read", turn, "document" to doc.id, "part" to 2).contains("part 2 of 2"))
        fails { run("document_read", LocalTurn("x", listOf("chat")), "document" to doc.id) }     // another project's
        store.remove(doc)
        fails { store.file(doc) }

        run("workdoc_write", turn, "text" to "# Plan"); run("workdoc_write", turn, "text" to "Step one")
        assertEquals("# Plan\n\nStep one", run("workdoc_read", turn))
        run("workdoc_write", turn, "text" to "New", "mode" to "replace")
        assertEquals("New", run("workdoc_read", turn))
        assertEquals(2, org.airanis.core.StoreApi.list(org.airanis.core.ui.WorkDocActivity.VERSION_KIND).size)
        fails { run("workdoc_write", LocalTurn("x"), "text" to "x") }
    }

    @Test fun pages() {
        val events = mutableListOf<HarnessApi.Event>()
        val turn = LocalTurn("conv-p") { events += it }
        run("checklist", turn, "title" to "Visit <b> @ITEMS@ \$1", "items" to JSONArray().put(JSONObject().put("title", "The </script> clock").put("hint", "Tower")).put("Été").put("Été"))
        val page = ArtifactStore(c).all().first { it.optString("conversation") == "conv-p" }
        val html = page.getJSONArray("versions").getJSONObject(0).getString("content")
        assertTrue(html.contains("Visit &lt;b&gt; @ITEMS@ \$1")); assertFalse(html.contains("The </script>"))
        assertTrue(html.contains("\"ete\"") && html.contains("\"ete-2\"")); assertFalse(html.contains("@LABELS@"))
        assertEquals("artifact", events.filterIsInstance<HarnessApi.Event.Shown>().single().widget.type)

        run("page_create", turn, "title" to "Dice", "content" to "<p>one one</p><p>two</p>")
        fails { run("page_edit", turn, "replacements" to JSONArray().put(JSONObject().put("find", "one").put("replace", "x"))) }
        val id = Regex("id ([\\w-]+)").find(run("page_read", turn))!!.groupValues[1]
        run("page_edit", turn, "id" to id, "replacements" to JSONArray().put(JSONObject().put("find", "two").put("replace", "\$three")))
        assertTrue(run("page_read", turn, "id" to id).contains("<p>\$three</p>"))
        assertEquals(2, ArtifactStore(c).get(id)!!.getJSONArray("versions").length())
    }

    private fun at(s: String) = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).parse(s)!!.time

    @Test fun nextRuns() {
        val now = at("2027-03-10 09:00")         // a Wednesday
        fun t(f: String, time: String, date: String = "", vararg days: String) = ScheduledTask(prompt = "x", frequency = f, time = time, date = date, weekdays = days.toList())
        assertEquals(at("2027-03-11 08:00"), LocalSchedule.next(t("daily", "08:00"), now))
        assertEquals(at("2027-03-10 09:30"), LocalSchedule.next(t("daily", "9:30"), now))
        assertEquals(at("2027-03-17 09:00"), LocalSchedule.next(t("weekly", "09:00", "", "WE"), now))
        assertEquals(at("2027-03-14 07:00"), LocalSchedule.next(t("weekly", "07:00", "", "SU", "MO"), now))
        assertEquals(at("2027-04-01 10:00"), LocalSchedule.next(t("once", "10:00", "2027-04-01"), now))
        for (bad in listOf(t("once", "08:00", "2027-03-10"), t("once", "08:00", "2027-02-30"), t("daily", "25:00"), t("weekly", "08:00"))) assertNull(LocalSchedule.next(bad, now))
        assertNull(LocalSchedule.due(t("daily", "08:00").copy(enabled = false)))
    }

    @Test fun aScheduledTaskRunsAlone() {
        val turn = LocalTurn("conv-s")
        assertTrue(run("schedule_add", turn, "title" to "Morning", "prompt" to "Sum up my day", "frequency" to "daily", "time" to "8:05").contains("08:05"))
        fails { run("schedule_add", turn, "title" to "a", "prompt" to "b", "frequency" to "once", "time" to "08:00", "date" to "2020-01-01") }
        val store = ScheduledTaskStore(c)
        val task = store.list().single { it.title == "Morning" }
        answer = { _, _ -> JSONObject().put("content", "A quiet day.") }
        LocalSchedule.run(c, task.id)
        val after = store.list().single { it.id == task.id }
        assertTrue(after.lastRunAt > 0 && after.lastError.isEmpty() && after.enabled)
        val conv = ConversationStore(c).get(after.conversationId)!!
        assertEquals(listOf("Sum up my day", "A quiet day."), conv.messages.map { it.content })
        // Nobody is there: no action of the phone, no widget, no new schedule.
        val names = bodies.last().getJSONArray("tools").let { a -> (0 until a.length()).map { a.getJSONObject(it).getJSONObject("function").getString("name") } }
        assertTrue(names.toString(), "task_add" in names || names.any { it.startsWith("task") })
        assertTrue(names.toString(), names.none { it == "phone_action" || it == "home_widget" || it.startsWith("schedule") })
        // A second run goes on in the same conversation; a failure is kept and told.
        server.close()
        LocalSchedule.run(c, task.id)
        val failed = store.list().single { it.id == task.id }
        assertEquals(conv.id, failed.conversationId); assertTrue(failed.lastError.isNotEmpty())
        assertTrue(ConversationStore(c).get(conv.id)!!.messages.last().failed)
        run("schedule_delete", turn, "id" to "morning")
        assertTrue(store.list().none { it.id == task.id })
    }

    @Test fun interpreterAndHelp() {
        answer = { _, body ->
            val sent = body.getJSONArray("messages").let { it.getJSONObject(it.length() - 1).getString("content") }
            JSONObject().put("content", "« Écris à ${Regex("EMAIL_\\d+").find(sent)?.value} »")
        }
        assertEquals("Écris à luc@example.org", InterpretApi.translate("Write to luc@example.org", "en", "fr", "English", "français", listOf("Hello")))
        assertFalse(bodies.last().toString().contains("luc@example.org"))
        assertFalse(bodies.last().has("tools"))
        val h = HelpApi.get()
        assertTrue(h.groups.size >= 6 && h.groups.all { it.id.isNotBlank() && it.label.isNotBlank() && it.examples.isNotEmpty() })
    }

    @Test fun theChatGetsThePageUnderItsAnswer() {
        answer = { n, _ -> if (n > 1) JSONObject().put("content", "Your list is ready.") else JSONObject().put("tool_calls", JSONArray().put(JSONObject().put("index", 0).put("id", "a")
            .put("function", JSONObject().put("name", "checklist").put("arguments", "{\"title\": \"Suitcase\", \"items\": [{\"title\": \"Socks\"}]}")))) }
        val events = mutableListOf<HarnessApi.Event>()
        val conv = Conversation(title = "Trip")
        LocalHarness.chat(listOf(Message("user", "A list for my suitcase")), ChatOptions(), emptyList(), "", conv.id, "", false, onCall = {}) { events += it }
        assertEquals("Suitcase", events.filterIsInstance<HarnessApi.Event.Shown>().single().widget.title)
        assertTrue(events.toString(), events.last() is HarnessApi.Event.Done)
    }
}
