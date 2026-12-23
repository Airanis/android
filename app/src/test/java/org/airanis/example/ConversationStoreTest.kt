package org.airanis.example

import org.airanis.core.Conversation
import org.airanis.core.ConversationStore
import org.airanis.core.Message

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ConversationStoreTest {
    private val app = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun listIsCachedAndFollowsTheFiles() {
        val store = ConversationStore(app)
        store.save(Conversation(id = "a", title = "A", updatedAt = 1, messages = listOf(Message("user", "salut"))))
        store.save(Conversation(id = "b", title = "B", updatedAt = 2))
        assertTrue(store.warm)
        assertEquals(listOf("b", "a"), store.list().map { it.id })
        assertEquals("salut", store.get("a")!!.messages.single().content)

        // Written by something else (another copy of the app's code, a restore): seen at the next call.
        val file = File(app.filesDir, "conversations").walk().first { it.name == "a.json" }
        file.writeText(Conversation(id = "a", title = "A2", updatedAt = 3).toJson().toString())
        file.setLastModified(file.lastModified() + 2000)
        assertEquals(listOf("A2", "B"), store.list().map { it.title })

        store.delete("b")
        assertEquals(listOf("a"), ConversationStore(app).list().map { it.id })
    }

    @Test fun extraFieldsSurviveWithoutTheMessages() {
        val c = Conversation.from(org.json.JSONObject("""{"id":"x","origin":"voice","messages":[{"role":"user","content":"hé"}]}"""))
        assertEquals("voice", c.extra.optString("origin"))
        assertTrue(!c.extra.has("messages"))
        assertEquals("hé", c.messages.single().content)
    }
}
