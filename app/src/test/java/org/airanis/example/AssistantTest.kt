package org.airanis.example

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Airanis
import org.airanis.core.Assistant
import org.airanis.core.AssistantStore
import org.airanis.core.ChatOptions
import org.airanis.core.ChatTurn
import org.airanis.core.Conversation
import org.airanis.core.Message
import org.airanis.core.R
import org.airanis.core.ui.AssistantEditActivity
import org.airanis.core.ui.AssistantsActivity
import org.airanis.core.ui.ChatActivity
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/** Assistants: written, read from a file, kept by the chats started with them. SHOTS_DIR: their pictures (assistant-*.png). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class AssistantTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val before = Airanis.config
    private val chef = Assistant(name = "Chef", description = "What to cook tonight", instructions = "You are a cook.", tools = listOf("weather"), starters = listOf("In 20 minutes"))

    @Before fun start() {
        Airanis.reconfigure(before.copy(local = true))
        for (n in listOf("airanis_legal", "airanis_about")) c.getSharedPreferences(n, 0).edit().putInt("seen", 99).commit()
        if (System.getenv("SHOTS_LANG") == "fr") org.robolectric.RuntimeEnvironment.setQualifiers("+fr")
        AssistantStore(c).let { s -> s.list().forEach { s.delete(it.id) } }
    }
    @After fun end() { Airanis.reconfigure(before) }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun texts(v: View) = views(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
    private fun shot(v: View, name: String) {
        val dir = System.getenv("SHOTS_DIR")?.takeIf { it.isNotBlank() } ?: return
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    @Test fun theFileIsTheWebAppsAndNothingElse() {
        val back = Assistant.fromFile(chef.toFile())!!
        assertEquals(chef.copy(id = "", createdAt = 0, updatedAt = 0), back.copy(id = "", createdAt = 0, updatedAt = 0))
        assertNotEquals(chef.id, back.id)
        for (bad in listOf("", "[]", "{}", """{"airanis_assistant":1,"name":"x"}""", """{"airanis_assistant":2,"name":"x","instructions":"y"}""")) assertNull(bad, Assistant.fromFile(bad))
        val long = Assistant.fromFile("""{"airanis_assistant":1,"id":"../x","name":"${"n".repeat(99)}","instructions":"${"i".repeat(9000)}","starters":["a","b","c","d","e"]}""")!!
        assertEquals(listOf(60, 8000, 4), listOf(long.name.length, long.instructions.length, long.starters.size)); assertNotEquals("../x", long.id)
    }

    @Test fun theChatKeepsWhatItWasStartedWith() {
        val conv = Conversation(messages = listOf(Message("user", "hello")), extra = JSONObject().put("assistant", chef.kept()))
        val again = Conversation.from(JSONObject(conv.toJson().toString()))
        val turn = ChatTurn.prepare(c, again, ChatOptions())
        assertTrue("You are a cook." in turn.instructions && "weather" in turn.options.tools)
        assertEquals("Chef", again.branch(0, false, "").assistant?.name)
        assertEquals("Chef", again.from("bob", "Bob").assistant?.name)
        assertNull(Conversation().assistant)
    }

    @Test fun keptApartItHasItsOwnMemory() {
        val diary = chef.copy(name = "Diary", apart = true)
        fun memories(x: Assistant, o: ChatOptions = ChatOptions()) = ChatTurn.prepare(c, Conversation(messages = listOf(Message("user", "hello")), extra = JSONObject().put("assistant", x.kept())), o).memories
        assertEquals(listOf("a-${diary.id}"), memories(diary))
        assertEquals(ChatTurn.prepare(c, Conversation(), ChatOptions()).memories, memories(chef))
        assertTrue(memories(diary, ChatOptions(memory = false)).isEmpty())
        assertTrue(Assistant.fromFile(diary.toFile())!!.apart && !Assistant.fromFile(chef.toFile())!!.apart)
        assertEquals("an id from elsewhere is not a memory's name", "", diary.copy(id = "../chat").memoryName)

        AssistantStore(c).save(diary)
        org.airanis.core.LocalMemory.clear()             // another test may have left something
        org.airanis.core.LocalMemory.remember(diary.memoryName, "Slept well"); org.airanis.core.LocalMemory.remember("chat", "Likes tea")
        org.airanis.core.MemoryApi.forgetAll(diary.memoryName)
        assertEquals(listOf(0, 1), listOf(diary.memoryName, "chat").map(org.airanis.core.LocalMemory::count))
        org.airanis.core.LibraryStore(c).run { save(org.airanis.core.LibraryDoc(name = "n.txt", assistantId = diary.id).toJson())
            assertTrue(list(null).isEmpty()); assertEquals("n.txt", list(null, diary.id).single().name) }
    }

    @Test fun writtenThenListedThenUsed() {
        val edit = Robolectric.buildActivity(AssistantEditActivity::class.java).setup().get(); settle()
        val fields = views(edit.window.decorView).filterIsInstance<EditText>()
        val save = views(edit.window.decorView).first { it.hasOnClickListeners() && texts(it).contains(c.getString(R.string.airanis_save)) }
        save.performClick(); assertTrue("a name is needed", AssistantStore(c).list().isEmpty() && fields[0].error != null)
        fields[0].setText("Chef"); fields[1].setText("What to cook tonight"); fields[2].setText("You are a cook."); fields[3].setText("In 20 minutes\n\nFor six")
        shot(edit.window.decorView, "assistant-edit"); save.performClick()
        assertEquals(listOf("In 20 minutes", "For six"), AssistantStore(c).list().single().starters)

        val list = Robolectric.buildActivity(AssistantsActivity::class.java).setup().get(); settle()
        assertTrue("What to cook tonight" in texts(list.window.decorView)); shot(list.window.decorView, "assistant-list")

        ChatActivity.openWith(list, AssistantStore(c).list().single())
        val chat = Robolectric.buildActivity(ChatActivity::class.java, shadowOf(list).nextStartedActivity).setup().get(); settle()
        assertTrue(texts(chat.window.decorView).toString(), "Chef" in texts(chat.window.decorView)); shot(chat.window.decorView, "assistant-chat")
        views(chat.window.decorView).first { it.hasOnClickListeners() && texts(it) == listOf("For six") }.performClick()
        assertTrue(views(chat.window.decorView).filterIsInstance<EditText>().any { it.text.toString() == "For six" })
    }
}
