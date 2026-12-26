package org.airanis.example

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.airanis.core.Airanis
import org.airanis.core.Conversation
import org.airanis.core.ConversationStore
import org.airanis.core.Gateway
import org.airanis.core.Message
import org.airanis.core.ui.ChatActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.IOException
import java.time.Duration

/** A chat whose screen goes away before its answer ends: the question is kept at once, the answer read afterwards, and
 *  the chat opened meanwhile is left alone. The server is played behind the app's own HTTP client. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class AnswerKeptTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val before = Airanis.config
    @Volatile private var chats = 0
    @Volatile private var over = false                   // the test is finished: nothing waits any more

    @Before fun server() {
        FakeKeyStore.install(); forgetFileProvider()
        Airanis.reconfigure(before.copy(gatewayUrl = "https://stand.invalid", local = false))
        // A network that reaches the internet: without one, the message would wait instead of going.
        app.getSystemService(ConnectivityManager::class.java).let { cm ->
            shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, ShadowNetworkCapabilities.newInstance().also {
                shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET); shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) })
        }
        val client = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            if (path.endsWith("/chat")) {
                chats++
                while (!over && !chain.call().isCanceled()) Thread.sleep(10)        // an answer that takes its time
                throw IOException("closed")
            }
            val said = if ("/chat/turns/" in path) """{"done":true,"text":"Blue","creations":[],"widgets":[],"error":""}""" else "{}"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("x")
                .body(said.toResponseBody("application/json".toMediaType())).build()
        }.build()
        real = http.get(lazy); http.set(lazy, client)
    }
    @After fun back() {
        over = true
        // The answers still read end here: with the real client they would go on, and hold the service the other tests look at.
        val held = org.airanis.core.KeepAliveService::class.java.getDeclaredField("count").apply { isAccessible = true }
        repeat(800) { if (held.getInt(null) > 0) Thread.sleep(10) }
        http.set(lazy, real); Airanis.reconfigure(before)
    }

    // The app's HTTP client, put back afterwards: the other tests share it.
    private val lazy = Gateway::class.java.getDeclaredField("http\$delegate").apply { isAccessible = true }.get(Gateway)
    private val http = lazy.javaClass.getDeclaredField("_value").apply { isAccessible = true }
    private var real: Any? = null

    private fun until(what: String, ok: () -> Boolean) {
        repeat(150) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); if (runCatching(ok).getOrDefault(false)) return; Thread.sleep(20) }
        throw AssertionError("never: $what")
    }
    private fun <T> field(a: ChatActivity, name: String): T {
        @Suppress("UNCHECKED_CAST")
        return ChatActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(a) as T
    }
    private fun shown(a: ChatActivity) = field<Conversation>(a, "conversation")
    private fun kept(id: String) = ConversationStore(app).get(id)?.messages?.map { it.role to it.content }
    private fun chat(id: String? = null) = Robolectric.buildActivity(ChatActivity::class.java,
        Intent(app, ChatActivity::class.java).apply { if (id != null) putExtra(ChatActivity.EXTRA_CONVERSATION, id) }).setup()

    private val question = listOf("user" to "Which colour?")
    private val answered = question + ("assistant" to "Blue")

    private fun ask(a: ChatActivity): String {
        val n = chats
        ChatActivity::class.java.getDeclaredMethod("deliver", String::class.java).apply { isAccessible = true }.invoke(a, "Which colour?")
        until("the question sent") { chats > n }
        return shown(a).id
    }

    @Test fun theScreenGoneBeforeTheAnswerLosesNothing() {
        val first = chat()
        val id = ask(first.get())
        assertEquals(question, kept(id))
        first.pause().stop().destroy()
        val again = chat(id)
        until("the answer read") { kept(id) == answered }
        assertEquals(answered, shown(again.get()).messages.map { it.role to it.content })
        assertEquals("asked once only", 1, chats)
        again.pause().stop().destroy()
    }

    @Test fun anotherChatOpenedMeanwhileIsLeftAlone() {
        val other = Conversation(id = "other", title = "Other", messages = listOf(Message("user", "Hello"), Message("assistant", "Good morning")))
        ConversationStore(app).save(other)
        val a = chat()
        val id = ask(a.get())
        a.newIntent(Intent(app, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_CONVERSATION, "other"))
        repeat(10) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Thread.sleep(20) }
        val hello = listOf("user" to "Hello", "assistant" to "Good morning")
        assertEquals(hello, shown(a.get()).messages.map { it.role to it.content })
        assertEquals(hello, kept("other"))
        assertEquals(question, kept(id))
        a.newIntent(Intent(app, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_CONVERSATION, id))
        until("the answer read") { kept(id) == answered }
        a.pause().stop().destroy()
    }

    @Test fun closedByAndroidItOpensOnTheSameChat() {
        val a = chat()
        val id = ask(a.get())
        val state = android.os.Bundle()
        a.pause().stop().saveInstanceState(state).destroy()
        val b = Robolectric.buildActivity(ChatActivity::class.java, Intent(app, ChatActivity::class.java)).setup(state)
        assertEquals(id, shown(b.get()).id)
        until("the answer read") { kept(id) == answered }
        b.pause().stop().destroy()
    }

    @Test fun stoppedByThePersonItIsNotAskedForAgain() {
        val a = chat()
        val id = ask(a.get())
        ChatActivity::class.java.getDeclaredMethod("stop", Boolean::class.java).apply { isAccessible = true }.invoke(a.get(), true)
        repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Thread.sleep(20) }
        assertTrue(kept(id) == question)
        a.pause().stop().destroy()
    }
}
