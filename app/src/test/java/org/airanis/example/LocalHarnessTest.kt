package org.airanis.example

import org.airanis.core.Airanis
import org.airanis.core.ChatOptions
import org.airanis.core.CloudApi
import org.airanis.core.HarnessApi
import org.airanis.core.LocalCall
import org.airanis.core.LocalHarness
import org.airanis.core.LocalLlm
import org.airanis.core.LocalMemory
import org.airanis.core.Message
import org.airanis.core.Outgoing
import org.airanis.core.UserLocation
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections

/** Local mode end to end against fake APIs: the tool loop, the memory, the anonymizer, learning, Claude's stream. */
@RunWith(RobolectricTestRunner::class)
class LocalHarnessTest {
    private lateinit var server: ServerSocket
    private val bodies = Collections.synchronizedList(mutableListOf<JSONObject>())
    private var answer: (Int, JSONObject) -> String = { _, _ -> "" }
    private val url get() = "http://127.0.0.1:${server.localPort}"

    @Before fun setUp() {
        Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "", local = true))
        server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        // A tiny HTTP server: one request per connection, the answer an SSE stream given by [answer].
        Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                sock.use { s ->
                    val input = s.getInputStream().buffered()
                    fun line(): String { val b = StringBuilder(); while (true) { val ch = input.read(); if (ch < 0 || ch == '\n'.code) break; if (ch != '\r'.code) b.append(ch.toChar()) }; return b.toString() }
                    val path = line().split(' ').getOrElse(1) { "" }
                    var length = 0
                    while (true) { val h = line(); if (h.isEmpty()) break; if (h.lowercase().startsWith("content-length:")) length = h.substringAfter(':').trim().toInt() }
                    val raw = ByteArray(length); var got = 0
                    while (got < length) { val n = input.read(raw, got, length - got); if (n < 0) break; got += n }
                    // A GET (no body) is recorded as {"path": …}.
                    val body = if (length == 0) JSONObject().put("path", path) else JSONObject(raw.toString(Charsets.UTF_8))
                    val n = synchronized(bodies) { bodies += body; bodies.size }
                    val out = answer(n, body).toByteArray()
                    s.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(out); flush()
                    }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    @After fun tearDown() { server.close(); Airanis.reconfigure(Airanis.config.copy(local = false)) }

    private fun sse(vararg data: String) = data.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n"
    private fun delta(d: JSONObject) = JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("delta", d))).toString()

    @Test fun toolLoopMemoryAnonymizerAndLearning() {
        val c = Airanis.context
        CloudApi.setUrl(c, "$url/v1"); CloudApi.setModel(c, "test-model"); CloudApi.setEnabled(c, true)
        LocalHarness.setAnonymize(c, true); LocalHarness.setLearn(c, true)
        LocalMemory.clear(); Outgoing.clear(c)
        LocalMemory.remember("chat", "The person's sister is called Claire")
        answer = { n, body ->
            when (n) {
                // 1: the model saves a fact (arguments cut in two pieces, as streams do).
                1 -> sse(delta(JSONObject().put("tool_calls", org.json.JSONArray().put(JSONObject().put("index", 0).put("id", "call_1")
                        .put("function", JSONObject().put("name", "memory_save").put("arguments", "{\"text\": \"The dog is ")) ))),
                    delta(JSONObject().put("tool_calls", org.json.JSONArray().put(JSONObject().put("index", 0)
                        .put("function", JSONObject().put("arguments", "called Rex\"}")) ))))
                // 2: it answers, quoting the token it was given for the e-mail address.
                2 -> {
                    val user = body.getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) } }.last { it.optString("role") == "user" }
                    val token = Regex("\\b[A-Z]+_\\d+\\b").find(user.optString("content"))?.value ?: "none"
                    sse(delta(JSONObject().put("content", "Noted. I will write to ")), delta(JSONObject().put("content", token.take(3))),
                        delta(JSONObject().put("content", token.drop(3) + ".")))
                }
                // 3: learning after the answer.
                else -> sse(delta(JSONObject().put("content", "- The person likes hiking in the Alps\n- x")))
            }
        }
        val events = mutableListOf<HarnessApi.Event>()
        LocalHarness.chat(listOf(Message("user", "My dog is Rex. Mail me at jean.dupont@example.org, what about Claire?")), ChatOptions(),
            listOf("chat"), "", "conv-1", "", false, onCall = {}) { events += it }

        assertTrue(events.toString(), events.last() is HarnessApi.Event.Done)
        val text = events.filterIsInstance<HarnessApi.Event.Text>().joinToString("") { it.text }
        assertEquals("Noted. I will write to jean.dupont@example.org.", text)
        val called = events.filterIsInstance<HarnessApi.Event.Called>().single().call
        assertEquals("memory_save", called.tool); assertTrue(called.ok)
        assertTrue(LocalMemory.items("chat").any { it.text == "The dog is called Rex" })
        // Nothing left the phone in clear, the memory was given to the model, the tool's result went back.
        val first = bodies[0].toString()
        assertFalse(first, first.contains("jean.dupont@example.org"))
        assertTrue(first, first.contains("sister"))
        assertEquals("memory_save", bodies[0].getJSONArray("tools").getJSONObject(1).getJSONObject("function").getString("name"))
        assertTrue(bodies[1].toString().contains("\"role\":\"tool\""))
        assertTrue(Outgoing.entries(c).isNotEmpty())
        // The answer's "sent" button: the last round, as it left (the token, not the address; the memory in the instructions).
        val request = org.airanis.core.SentRequest.parse(events.filterIsInstance<HarnessApi.Event.Status>().last { it.status == "sent" }.detail)
        val sent = request.asText()
        assertEquals("My dog is Rex. Mail me at EMAIL_1, what about Claire?", request.message)
        assertEquals("jean.dupont@example.org", request.originals["EMAIL_1"])
        assertEquals(listOf("call", "result"), request.toolTurns.map { it.kind })
        // The list in the settings keeps what left, never what was hidden.
        assertTrue(Outgoing.entries(c).none { it.toString().contains("jean.dupont") })
        assertEquals(request.message, org.airanis.core.SentRequest.of(Outgoing.entries(c).last()).message)
        assertFalse(sent, sent.contains("jean.dupont@example.org"))
        assertTrue(sent, sent.contains("EMAIL_1") && sent.contains("sister") && sent.contains("memory_save"))
        // Learning runs after the answer.
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until && LocalMemory.items("chat").none { it.text.contains("hiking") }) Thread.sleep(50)
        assertTrue(LocalMemory.items("chat").map { it.text }.toString(), LocalMemory.items("chat").any { it.text == "The person likes hiking in the Alps" })
        assertTrue(LocalMemory.items("chat").none { it.text == "x" })
        // Search finds by words, accents and case aside.
        assertEquals("The person likes hiking in the Alps", LocalMemory.search("chat", "HIKING alps?").first().text)
    }

    /** Answers kept by an earlier version, as plain text, still open in their parts. */
    @Test fun sentOfAnEarlierVersion() {
        val old = org.airanis.core.SentRequest.parse("To api.example.org, anonymized (1 hidden).\n\n— Instructions (with the memories used) —\nBe brief.\n\n" +
            "— Conversation (› you, ‹ the model, = a tool) —\n› Hello\n\n‹ Hi!\n\n› Write to EMAIL_1\n\nThanks\n\n= done")
        assertEquals("Write to EMAIL_1\n\nThanks", old.message)
        assertEquals("Be brief.", old.instructions)
        assertEquals(listOf("user", "assistant"), old.earlier.map { it.kind })
        assertEquals(listOf("result"), old.toolTurns.map { it.kind })
        assertEquals(listOf("EMAIL_1"), old.tokens(old.message).map { it.value })
        assertEquals("To api.example.org, anonymized (1 hidden).", old.header)
    }

    /** Without a server, the position is not sent until the person turns it on, and then only to about a kilometre. */
    @Test fun positionOffThenRough() {
        val c = Airanis.context
        CloudApi.setUrl(c, "$url/v1"); CloudApi.setModel(c, "test-model"); CloudApi.setEnabled(c, true)
        LocalHarness.setLearn(c, false); answer = { _, _ -> sse(delta(JSONObject().put("content", "ok"))) }
        org.robolectric.Shadows.shadowOf(c as android.app.Application).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = c.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager
        org.robolectric.Shadows.shadowOf(lm).setLastKnownLocation("gps", android.location.Location("gps").apply {
            latitude = 48.123456; longitude = 2.654321; time = System.currentTimeMillis() })
        fun sent(): String { bodies.clear(); LocalHarness.chat(listOf(Message("user", "Hello")), ChatOptions(), listOf(), "", "conv-9", "", false, onCall = {}) { }; return bodies.first().toString() }
        assertFalse(UserLocation.usePhone(c)); assertFalse(sent().contains("48.12"))
        UserLocation.setUsePhone(c, true)
        try { sent().let { assertTrue(it, it.contains("48.12, 2.65") && !it.contains("48.123")) } } finally { UserLocation.setUsePhone(c, false) }
    }

    @Test fun noModelSaysSo() {
        val c = Airanis.context
        CloudApi.setEnabled(c, false)
        val events = mutableListOf<HarnessApi.Event>()
        LocalHarness.chat(listOf(Message("user", "hi")), ChatOptions(), listOf("chat"), "", "", "", false, onCall = {}) { events += it }
        assertTrue(events.single() is HarnessApi.Event.Failed)
    }

    /** An empty model takes the first one GET /models lists, and keeps it; an API filled in but off says so. */
    @Test fun emptyModelPicksTheListedOne() {
        val c = Airanis.context
        CloudApi.setUrl(c, "$url/v1"); CloudApi.setModel(c, ""); CloudApi.setKey(c, ""); CloudApi.setEnabled(c, false)
        val off = mutableListOf<HarnessApi.Event>()
        LocalHarness.chat(listOf(Message("user", "hi")), ChatOptions(), listOf("chat"), "", "", "", false, onCall = {}) { off += it }
        assertEquals(c.getString(org.airanis.core.R.string.airanis_local_api_off), (off.single() as HarnessApi.Event.Failed).message)
        CloudApi.setEnabled(c, true)
        answer = { _, b -> if (b.optString("path").endsWith("/models")) """{"data":[{"id":"gemma4:26b"}]}"""
            else sse(delta(JSONObject().put("content", "bonjour"))) }
        val events = mutableListOf<HarnessApi.Event>()
        LocalHarness.chat(listOf(Message("user", "hi")), ChatOptions(), listOf("chat"), "", "", "", false, onCall = {}) { events += it }
        assertTrue(events.toString(), events.none { it is HarnessApi.Event.Failed })
        assertEquals("/v1/models", bodies.first().optString("path"))
        assertEquals("gemma4:26b", bodies[1].optString("model"))
        assertEquals("gemma4:26b", CloudApi.model(c))
    }

    /** A web tool never receives a hidden value: arguments with a token are refused before anything leaves. */
    @Test fun webToolRefusesTokens() {
        val c = Airanis.context
        CloudApi.setUrl(c, "$url/v1"); CloudApi.setModel(c, "m"); CloudApi.setEnabled(c, true); LocalHarness.setAnonymize(c, true)
        answer = { n, b -> if (n == 1) {
                val user = b.getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) } }.last { it.optString("role") == "user" }
                val token = Regex("\\bEMAIL_\\d+\\b").find(user.optString("content"))!!.value
                sse(delta(JSONObject().put("tool_calls", org.json.JSONArray().put(JSONObject().put("index", 0).put("id", "w1")
                    .put("function", JSONObject().put("name", "web_search").put("arguments", JSONObject().put("query", token).toString()))))))
            } else sse(delta(JSONObject().put("content", "ok"))) }
        val events = mutableListOf<HarnessApi.Event>()
        LocalHarness.chat(listOf(Message("user", "Who is jean.dupont@example.org?")), ChatOptions(), listOf("chat"), "", "", "", false, onCall = {}) { events += it }
        val called = events.filterIsInstance<HarnessApi.Event.Called>().single().call
        assertEquals("web_search", called.tool); assertFalse(called.ok)
        assertFalse(called.arguments, called.arguments.contains("jean.dupont"))
        assertTrue(org.airanis.core.Outgoing.entries(c).none { it.optString("to").contains("duckduckgo") })
    }

    @Test fun claudeStream() {
        answer = { _, _ ->
            listOf(
                "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{}}\n\n",
                "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}\n\n",
                "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"Setting it.\"}}\n\n",
                "event: content_block_start\ndata: {\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"phone_action\",\"input\":{}}}\n\n",
                "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"type\\\": \\\"timer\\\", \"}}\n\n",
                "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":1,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\"\\\"seconds\\\": 300}\"}}\n\n",
                "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"}}\n\n",
                "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n").joinToString("")
        }
        val claude = LocalLlm.Claude(url, "claude-test", "k")
        val got = StringBuilder()
        val reply = claude.round("sys", listOf(LocalLlm.Turn.Assistant("earlier"), LocalLlm.Turn.User("a 5 minute timer")),
            listOf(LocalLlm.ToolSpec("phone_action", "d", JSONObject().put("type", "object"))), null, LocalCall()) { got.append(it) }
        assertEquals("Setting it.", got.toString())
        assertEquals("phone_action", reply.calls.single().name)
        assertEquals(300, reply.calls.single().arguments.getInt("seconds"))
        val sent = bodies.single()
        assertEquals("user", sent.getJSONArray("messages").getJSONObject(0).getString("role"))    // the answer before the person dropped
        assertEquals("sys", sent.getString("system"))
        assertEquals("object", sent.getJSONArray("tools").getJSONObject(0).getJSONObject("input_schema").getString("type"))
    }
}
