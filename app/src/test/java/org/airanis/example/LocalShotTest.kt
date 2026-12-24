package org.airanis.example

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Airanis
import org.airanis.core.LocalMemory
import org.airanis.core.Menus
import org.airanis.core.ui.SettingsActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.time.Duration

/**
 * Local mode's screens open without a server and without crashing: home, drawer, settings, memory. With SHOTS_DIR
 * set, their pictures too (local-*.png).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class LocalShotTest {
    private val dir = System.getenv("SHOTS_DIR").orEmpty().takeIf { it.isNotBlank() }?.let { File(it).apply { mkdirs() } }
    private fun idle() = repeat(8) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)); Thread.sleep(60) }

    private fun snap(v: View, name: String) {
        val w = 1080; val h = 2340
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val d = dir ?: return
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File(d, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun texts(v: View): List<String> = when (v) {
        is android.widget.TextView -> listOf(v.text.toString())
        is android.view.ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    @Test fun screens() {
        if (System.getenv("SHOTS_LANG") == "fr") { org.robolectric.RuntimeEnvironment.setQualifiers("+fr"); java.util.Locale.setDefault(java.util.Locale.FRANCE) }
        Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "", local = true))
        val field = Menus::class.java.getDeclaredField("cached").apply { isAccessible = true }
        field.set(Menus, null)
        try {
            // The first launch of a generic app: a server, or none.
            val first = Robolectric.buildActivity(org.airanis.core.ui.ServerActivity::class.java).setup().get()
            idle(); snap(first.window.decorView, "local-0-first")
            assertTrue(texts(first.window.decorView).contains(first.getString(org.airanis.core.R.string.airanis_server_none)))
            assertTrue(org.airanis.core.Auth(ApplicationProvider.getApplicationContext()).isSignedIn)
            val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
            idle(); snap(a.window.decorView, "local-1-home")
            (a.window.decorView.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as androidx.drawerlayout.widget.DrawerLayout)
                .openDrawer(android.view.Gravity.START, false)
            idle(); snap(a.window.decorView, "local-2-drawer")

            fun settings(tab: String) = Robolectric.buildActivity(SettingsActivity::class.java, android.content.Intent().putExtra(SettingsActivity.EXTRA_TAB, tab)).setup().get()
            val s = settings("model")
            idle(); snap(s.window.decorView, "local-3-settings")
            val general = settings("general"); idle()
            val shown = texts(s.window.decorView) + texts(general.window.decorView)
            assertTrue(shown.toString(), shown.any { it == s.getString(org.airanis.core.R.string.airanis_local_api) })
            assertTrue(shown.toString(), shown.any { it == s.getString(org.airanis.core.R.string.airanis_local_import) })
            for (t in listOf(s.getString(org.airanis.core.R.string.airanis_local_get, "Qwen 2.5 1.5B"), s.getString(org.airanis.core.R.string.airanis_backup_make), s.getString(org.airanis.core.R.string.airanis_backup_restore)))
                assertTrue("$t in $shown", t in shown)
            // The scrolled part: the phone's model and the backup.
            fun scroller(v: View): android.widget.ScrollView? = if (v is android.widget.ScrollView) v else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { scroller(g.getChildAt(it)) } }
            scroller(s.window.decorView)!!.scrollTo(0, 2300); idle(); snap(s.window.decorView, "local-3-settings-2")
            org.airanis.core.LocalModel.file(s).apply { parentFile!!.mkdirs(); writeText("model"); java.io.RandomAccessFile(java.io.File(parentFile, "qwen2.5-1.5b.task"), "rw").use { it.setLength(1_598_556_720) } }
            val s2 = settings("model"); idle(); snap(s2.window.decorView, "local-6-who"); scroller(s2.window.decorView)!!.scrollTo(0, 3300); idle(); snap(s2.window.decorView, "local-8-models")
            org.airanis.core.ui.WhoAnswers.choose(s2); idle(); snap(org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView, "local-7-who")
            org.airanis.core.LocalModel.models(s2).forEach { org.airanis.core.LocalModel.delete(s2, it) }
            // Its tools: outside services, code, the phone's calendars; and mini-apps brought from a file.
            val prefs = s.getSharedPreferences("airanis_connections", 0)
            prefs.edit().putString("list", """[{"id":"1","label":"Garden","url":"https://garden.example.org/mcp","state":"connected","tools":[{"name":"water"},{"name":"seeds"}]},
                {"id":"2","label":"Library","url":"https://books.example.org/mcp","state":"signed_out","tools":[]}]""").commit()
            val tools = settings("local_tools"); idle(); snap(tools.window.decorView, "local-9-tools")
            for (id in listOf(org.airanis.core.R.string.airanis_local_code, org.airanis.core.R.string.airanis_phone_calendar_allow, org.airanis.core.R.string.airanis_local_web_use)) assertTrue(s.getString(id) in texts(tools.window.decorView))
            assertTrue("Garden" in texts(tools.window.decorView))
            prefs.edit().clear().commit()
            org.airanis.core.LocalMiniApps.read("d.json", """[{"id":"day","label":"My day","config":{"blocks":[{"id":"t","title":"To do","tool":"tasks.tasks_list"}]}},{"id":"w","label":"Weather","config":{"blocks":[{"tool":"trains.next"}]}}]""")
                .also { f -> androidx.appcompat.app.AlertDialog.Builder(tools).setMessage(org.airanis.core.ui.MiniAppImport::class.java.declaredMethods.first { it.name.startsWith("message") && it.parameterCount == 2 }.apply { isAccessible = true }
                    .invoke(org.airanis.core.ui.MiniAppImport, tools, f) as String).show(); idle(); snap(org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView, "local-10-import") }
                .forEach { org.airanis.core.LocalMiniApps.keep(s, it) }
            org.airanis.core.ConversationStore(s).save(org.airanis.core.Conversation("branch-1", "Trip (2)", messages = listOf(org.airanis.core.Message("user", "Hello"), org.airanis.core.Message("assistant", "Hi, where are we going?")),
                extra = org.json.JSONObject().put("branchOf", org.json.JSONObject().put("id", "o").put("title", "Trip"))))
            val chat = Robolectric.buildActivity(MainActivity::class.java, android.content.Intent().putExtra(org.airanis.core.ui.ChatActivity.EXTRA_CONVERSATION, "branch-1")).setup().get()
            idle(); snap(chat.window.decorView, "local-11-branch")
            assertTrue(texts(chat.window.decorView).toString(), s.getString(org.airanis.core.R.string.airanis_branch_of, "Trip") in texts(chat.window.decorView))
            val grid = Robolectric.buildActivity(MainActivity::class.java).setup().get(); idle()
            org.airanis.core.ui.ChatActivity::class.java.getDeclaredMethod("flip", Boolean::class.java).apply { isAccessible = true }.invoke(grid, true); idle(); snap(grid.window.decorView, "local-12-grid")
            assertTrue(texts(grid.window.decorView).toString(), "My day" in texts(grid.window.decorView) && s.getString(org.airanis.core.R.string.airanis_mini_app_import) in texts(grid.window.decorView))
            val vault = Robolectric.buildActivity(org.airanis.core.ui.VaultActivity::class.java).setup().get()
            idle(); snap(vault.window.decorView, "local-5-vault")
            assertTrue(vault.getString(org.airanis.core.R.string.airanis_vault_intro_local) in texts(vault.window.decorView))

            LocalMemory.clear()
            LocalMemory.remember("chat", "Likes hiking in the Alps")
            val m = Robolectric.buildActivity(org.airanis.core.ui.MemoryActivity::class.java).setup().get()
            idle(); snap(m.window.decorView, "local-4-memory")
            assertTrue(texts(m.window.decorView).toString(), texts(m.window.decorView).any { it.contains("hiking") })
        } finally {
            Airanis.reconfigure(Airanis.config.copy(local = false)); field.set(Menus, null)
        }
    }

    @Test fun sentSheet() {
        if (System.getenv("SHOTS_LANG") == "fr") org.robolectric.RuntimeEnvironment.setQualifiers("+fr")
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val turns = listOf(org.airanis.core.SentRequest.Turn("user", "Hello"), org.airanis.core.SentRequest.Turn("assistant", "Hi, how can I help?"),
            org.airanis.core.SentRequest.Turn("user", "Can you write to PERSON_1 at EMAIL_1 to move Tuesday's lunch?", 1))
        val sent = org.airanis.core.SentRequest("api.example.org", true, 3, turns, "SECRET-PROMPT You are Airanis. Known: PHONE_1.",
            listOf("memory_search" to "TOOL-DESCRIPTION"), mapOf("PERSON_1" to "Alice Martin", "EMAIL_1" to "alice@example.org", "PHONE_1" to "+1 555 0100"))
        val sheet = org.airanis.core.ui.SentSheet.show(a, org.airanis.core.SentRequest.parse(sent.toJson().toString()))
        val root = sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)!!
        idle(); snap(root, "sent-1")
        val shown = texts(root).joinToString("\n")
        assertTrue(shown, shown.contains(turns.last().text) && shown.contains("alice@example.org") && !shown.contains("+1 555 0100"))
        // The prompt and the tools: folded until touched.
        assertTrue(shown, !shown.contains("SECRET-PROMPT") && !shown.contains("TOOL-DESCRIPTION") && !shown.contains("how can I help"))
        fun folds(v: View): List<View> = (if (v.tag == "fold") listOf(v) else emptyList()) +
            ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { folds(g.getChildAt(it)) } } ?: emptyList())
        assertEquals(3, folds(root).size)
        folds(root).forEach { it.performClick() }
        idle(); snap(root, "sent-2")
        val all = texts(root).joinToString("\n")
        assertTrue(all, all.contains("SECRET-PROMPT") && all.contains("TOOL-DESCRIPTION") && all.contains("how can I help"))
        sheet.dismiss()
        org.airanis.core.Outgoing.clear(a)
        org.airanis.core.Outgoing.log(a, "api.example.org", true, 2, sent.asText().substringAfter("TOOL-DESCRIPTION\n\n"))
        org.airanis.core.Outgoing.log(a, "example.org", false, 0, "GET https://example.org/weather")
        val list = org.airanis.core.ui.SentSheet.history(a) {}
        val view = list.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)!!
        idle(); snap(view, "sent-3")
        assertTrue(texts(view).toString(), texts(view).any { it.startsWith("GET https://example.org") } && texts(view).any { it.contains("PERSON_1") })
        list.dismiss(); org.airanis.core.Outgoing.clear(a)
    }
}
