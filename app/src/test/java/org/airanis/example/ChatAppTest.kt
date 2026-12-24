package org.airanis.example

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Conversation
import org.airanis.core.ConversationStore
import org.airanis.core.Message
import org.airanis.core.Widget
import org.airanis.core.ui.ArtifactActivity
import org.airanis.core.ui.ArtifactStateStore
import org.airanis.core.ui.ChatActivity
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The app attached to a chat: its button in the top bar, and what is done in it kept. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ChatAppTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()

    private fun find(v: View, text: String): View? = if (v.contentDescription?.toString() == text) v
        else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it), text) } }

    @Test fun buttonOpensTheAppAndReplacesTheTemporaryChat() {
        val open = app.getString(org.airanis.core.R.string.airanis_chat_app_open)
        val temporary = app.getString(org.airanis.core.R.string.airanis_temporary_chat)
        val widget = Widget("w", "artifact", "Walk", JSONObject().put("id", "art1").put("type", "html").put("version", 1))
        ConversationStore(app).save(Conversation(id = "c1", title = "Walk", messages = listOf(
            Message("user", "A list"), Message("assistant", "Here", widgets = listOf(widget)), Message("user", "Thanks"), Message("assistant", "Enjoy"))))
        val a = Robolectric.buildActivity(ChatActivity::class.java, Intent(app, ChatActivity::class.java)).setup().get()
        val root = a.window.decorView
        assertEquals(View.VISIBLE, find(root, temporary)?.visibility)            // home page: no chat yet
        ChatActivity::class.java.getDeclaredField("conversation").apply { isAccessible = true }.set(a, ConversationStore(app).get("c1"))
        ChatActivity::class.java.getDeclaredMethod("render", Boolean::class.java).apply { isAccessible = true }.invoke(a, true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.GONE, find(root, temporary)?.visibility)
        val b = find(root, open)!!
        assertEquals(View.VISIBLE, b.visibility)
        b.performClick()
        val next = shadowOf(a).nextStartedActivity
        assertEquals(ArtifactActivity::class.java.name, next.component?.className)
        assertEquals("art1", next.getStringExtra(ArtifactActivity.EXTRA_ID))
        assertTrue(next.getBooleanExtra(ArtifactActivity.EXTRA_APP, false))
    }

    @Test fun messagesAreInTheDrawerNotTheTopBar() {
        assertFalse(org.airanis.core.Menus.entries(app, "top_bar").any { it.action == "messages" })
        assertTrue(org.airanis.core.Menus.sections(app, "drawer.sections").any { s -> s.items.any { it.action == "messages" } })
    }

    @Test fun stateIsKeptAndCannotLeaveItsScript() {
        val s = ArtifactStateStore(app)
        assertNull(s.state("x"))
        s.keep("x", """{"found":{"a":true}}""")
        assertEquals("""{"found":{"a":true}}""", s.state("x"))
        val page = ArtifactActivity.document("html", "<html><head></head><body></body></html>", "T", """{"t":"</script><img src=x>\u2028"}""")
        assertTrue(page.contains("window.airanis"))
        assertFalse(page.contains("<img src=x>")); assertFalse(page.contains("\u2028"))
        assertTrue(ArtifactActivity.document("html", "<p>x</p>", "T", null).contains("known=\"null\""))
        assertFalse(ArtifactActivity.document("svg", "<svg/>", "T", "{}").contains("window.airanis"))
        System.getenv("PAGE_OUT")?.let { java.io.File(it).writeText(ArtifactActivity.document("html", java.io.File(System.getenv("PAGE_IN")).readText(), "T", """{"found":{"le-theatre":true}}""")) }
    }
}
