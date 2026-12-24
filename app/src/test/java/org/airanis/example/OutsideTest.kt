package org.airanis.example

import org.airanis.core.Airanis
import org.airanis.core.ChatOptions
import org.airanis.core.CloudApi
import org.airanis.core.ConnectionsApi
import org.airanis.core.HarnessApi
import org.airanis.core.LocalHarness
import org.airanis.core.McpClient
import org.airanis.core.Message
import org.airanis.core.Outgoing
import org.airanis.core.RunCode
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL

/** Outside services without a server: a sign-in in the browser, a call from the chat, what is hidden kept hidden, the
 *  access renewed; against tools/e2e/outside.py (needs python3). */
@RunWith(RobolectricTestRunner::class)
class OutsideTest {
    private var stand: Process? = null
    private var model = 0
    private var garden = 0

    @Before fun setUp() {
        FakeKeyStore.install()
        Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "", local = true))
        val (a, b) = List(2) { ServerSocket(0) }.map { s -> s.localPort.also { s.close() } }
        model = a; garden = b
        val script = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "tools/e2e/outside.py") }.firstOrNull { it.isFile }
        stand = script?.let { runCatching { ProcessBuilder("python3", "-B", it.path, "$a", "$b", "no-cors").redirectErrorStream(true).start() }.getOrNull() }
        assumeTrue("python3 is needed", stand?.inputStream?.bufferedReader()?.readLine() == "ready")
    }

    @After fun tearDown() {
        stand?.destroy()
        ConnectionsApi.list()?.items?.forEach { ConnectionsApi.remove(it.id) }
        Airanis.reconfigure(Airanis.config.copy(local = false))
    }

    private fun add() = ConnectionsApi.add(JSONObject().put("url", "http://127.0.0.1:$garden/mcp"))

    /** The browser: the service's page sends it back to the phone. */
    private fun signIn(page: String): String = (URL(page).openConnection() as HttpURLConnection).inputStream.bufferedReader().readText()

    private fun connected(): ConnectionsApi.Connection {
        val c = add()
        assertEquals("authorize", c.state)
        assertTrue(c.authorize, c.authorize.contains("code_challenge_method=S256"))
        assertTrue(signIn(c.authorize).contains(Airanis.context.getString(org.airanis.core.R.string.airanis_connection_back)))
        for (n in 0 until 50) { ConnectionsApi.list()!!.items.single().let { if (!it.waiting) return it }; Thread.sleep(100) }
        error("still waiting")
    }

    private fun say(text: String): Pair<String, org.airanis.core.ToolCall?> {
        val events = mutableListOf<HarnessApi.Event>()
        LocalHarness.chat(listOf(Message("user", text)), ChatOptions(), emptyList(), "", "c1", "", false, onCall = {}) { events += it }
        assertTrue(events.toString(), events.last() is HarnessApi.Event.Done)
        return events.filterIsInstance<HarnessApi.Event.Text>().joinToString("") { it.text } to events.filterIsInstance<HarnessApi.Event.Called>().singleOrNull()?.call
    }

    @Test fun signInCallHiddenDataAndRenewal() {
        val c = Airanis.context
        val one = connected()
        assertEquals("connected", one.state); assertEquals("The garden", one.label); assertEquals(listOf("water"), one.tools)
        val kept = c.getSharedPreferences("airanis_connections", 0).all.toString()
        assertFalse("the keys are sealed", kept.contains("refresh") || kept.contains("t-3"))

        CloudApi.setUrl(c, "http://127.0.0.1:$model/v1"); CloudApi.setModel(c, "stand-in"); CloudApi.setEnabled(c, true)
        LocalHarness.setAnonymize(c, true); LocalHarness.setLearn(c, false); Outgoing.clear(c)
        assertEquals("Told: Watered for nobody", say("water the garden").first)
        // Hidden from the model, refused to the service.
        val (_, refused) = say("water the garden for lea@example.org")
        assertFalse(refused!!.ok); assertEquals("The garden", refused.group)
        assertFalse(Outgoing.entries(c).toString().contains("lea@example.org"))
        // Unless the person says so.
        McpClient.setReal(c, one.id, true)
        val (text, real) = say("water the garden for lea@example.org")
        assertEquals("Watered for lea@example.org", real!!.result); assertEquals("Told: Watered for lea@example.org", text)
        // Each access works for four calls: renewed by itself.
        repeat(6) { assertTrue(say("water the garden").second!!.ok) }
        ConnectionsApi.remove(one.id)
        assertTrue(ConnectionsApi.list()!!.items.isEmpty())
        assertFalse(c.getSharedPreferences("airanis_connections", 0).all.keys.any { it.startsWith("s:") })
    }

    @Test fun refusedAddressesAndAnswers() {
        for (url in listOf("http://example.org/mcp", "ftp://example.org", "https://me:secret@example.org/mcp", "nothing"))
            assertTrue(url, runCatching { ConnectionsApi.add(JSONObject().put("url", url)) }.isFailure)
        // Not an MCP server: nothing kept.
        assertTrue(runCatching { ConnectionsApi.add(JSONObject().put("url", "http://127.0.0.1:$model/v1/chat")) }.isFailure)
        assertTrue(ConnectionsApi.list()!!.items.isEmpty())
        // A state that nobody asked for changes nothing.
        val c = add()
        val back = Regex("redirect_uri=([^&]+)").find(c.authorize)!!.groupValues[1].let { java.net.URLDecoder.decode(it, "UTF-8") }
        assertEquals(404, (URL("$back?code=x&state=other").openConnection() as HttpURLConnection).responseCode)
        assertTrue(ConnectionsApi.list()!!.items.single().waiting)
    }

    @Test fun filesForTheCode() {
        val m = Message("user", "count", documents = "<document name=\"runs.csv\">\nday,km\nMon,5\n</document>\n\n<document name=\"b.txt\">\nhi\n</document>")
        assertEquals(mapOf("runs.csv" to "day,km\nMon,5", "b.txt" to "hi"), RunCode.filesOf(listOf(m)))
    }
}
