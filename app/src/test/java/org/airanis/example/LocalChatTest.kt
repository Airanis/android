package org.airanis.example

import android.os.Looper
import org.airanis.core.Airanis
import org.airanis.core.CloudApi
import org.airanis.core.ConversationStore
import org.airanis.core.Menus
import org.airanis.core.ui.ChatActivity
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration

/** The chat screen of local mode, a message sent to an OpenAI-compatible API: the answer shows, nothing crashes. */
@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [34])
class LocalChatTest {
    @Test fun sendHello() {
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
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
                    fun d(t: String) = "data: " + JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("delta", JSONObject().put("content", t)))) + "\n\n"
                    val out = (d("") + d("Hello") + d(" there!") + "data: [DONE]\n\n").toByteArray()
                    s.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(out); flush()
                    }
                }
            }
        }.apply { isDaemon = true }.start()
        Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "", local = true))
        val cached = Menus::class.java.getDeclaredField("cached").apply { isAccessible = true }
        cached.set(Menus, null)
        try {
            val c = Airanis.context
            CloudApi.setUrl(c, "http://127.0.0.1:${server.localPort}/v1"); CloudApi.setModel(c, "gemma4:26b"); CloudApi.setEnabled(c, true)
            org.airanis.core.LocalHarness.setLearn(c, false)
            val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
            val send = ChatActivity::class.java.getDeclaredMethod("sendMessage", String::class.java).apply { isAccessible = true }
            send.invoke(a, "hello")
            val until = System.currentTimeMillis() + 15_000
            var answer = ""
            while (System.currentTimeMillis() < until) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)); Thread.sleep(50)
                answer = ConversationStore(c).list().flatMap { it.messages }.lastOrNull { it.role == "assistant" }?.content.orEmpty()
                if (answer.isNotBlank()) break
            }
            assertTrue("answer: '$answer'", answer.contains("Hello there!"))
        } finally {
            server.close(); Airanis.reconfigure(Airanis.config.copy(local = false)); cached.set(Menus, null)
        }
    }
}
