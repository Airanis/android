package org.airanis.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Airanis
import org.airanis.core.ConnectionsApi
import org.airanis.core.ConversationImport
import org.airanis.core.ConversationStore
import org.airanis.core.R
import org.airanis.core.ui.ConnectionsPanel
import org.airanis.core.ui.SettingsActivity
import org.airanis.core.ui.Ui
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Exports of ChatGPT and Claude: the cases the web app passes too (import.json); then the Connections panel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ImportTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val cases = JSONObject(javaClass.getResource("/import.json")!!.readText())

    private fun file(name: String, text: String) = File(c.cacheDir, name).apply { writeText(text) }
    private fun zip(source: String) = File(c.cacheDir, "$source.zip").apply {
        ZipOutputStream(outputStream()).use { z ->
            for ((n, t) in listOf("users.json" to "[]", "data/conversations.json" to cases.getJSONArray(source).toString())) { z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() }
        }
    }
    private fun plain(v: Any?): Any? = when (v) {
        is JSONObject -> v.keys().asSequence().associateWith { plain(v.get(it)) }
        is JSONArray -> (0 until v.length()).map { plain(v.get(it)) }
        is Number -> v.toLong()
        else -> v
    }

    @Test fun theSameCasesAsTheWebApp() {
        for (source in listOf("chatgpt", "claude")) for (f in listOf(zip(source), file("$source.json", cases.getJSONArray(source).toString()))) {
            val got = mutableListOf<Any?>()
            ConversationImport.read(f) { got += plain(it.toJson()) }
            assertEquals(plain(cases.getJSONObject("expected").getJSONArray(source)), got)
        }
    }

    @Test fun broughtOnceAndNeverReplaced() {
        val uri = Uri.fromFile(zip("chatgpt"))
        assertEquals(ConversationImport.Result(2, 0), ConversationImport.bring(c, uri, archive = true))
        val store = ConversationStore(c)
        val first = store.get("chatgpt-6b1e-02")!!
        assertTrue(first.archived)
        store.save(first.copy(title = "Mine now"))
        assertEquals(ConversationImport.Result(0, 2), ConversationImport.bring(c, uri, archive = false))
        assertEquals("Mine now", store.get("chatgpt-6b1e-02")!!.title)
        assertTrue(c.cacheDir.listFiles()!!.none { it.name.startsWith("import") && it.name.endsWith(".tmp") })
    }

    @Test fun otherFilesAreRefused() {
        for (f in listOf(file("a.txt", "hello"), file("b.zip", "PK not a zip"), file("c.json", "[{\"mapping\": "), file("d.json", "")))
            assertThrows(f.name, ConversationImport.Unreadable::class.java) { ConversationImport.read(f) { } }
    }

    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    @Test fun offeredInSettingsWithAndWithoutAServer() {
        val before = Airanis.config
        try {
            Airanis.reconfigure(before.copy(local = true))
            val a = Robolectric.buildActivity(SettingsActivity::class.java, Intent()).setup().get()
            shadowOf(Looper.getMainLooper()).idle()
            val shown = org.airanis.core.Menus.settingsTabs(a).flatMap { it.groups }
            assertTrue("import" in shown)
            SettingsActivity::class.java.getDeclaredMethod("settingsGroup", String::class.java).apply { isAccessible = true }.invoke(a, "import")
            assertTrue(c.getString(R.string.airanis_import_choose) in texts(a.window.decorView))
        } finally { Airanis.reconfigure(before) }
    }

    @Test fun connectionsSayTheirState() {
        val a = Robolectric.buildActivity(SettingsActivity::class.java, Intent()).setup().get()
        val panel = ConnectionsPanel(a) { }
        val page = Ui.column(a)
        panel.render(page)
        assertEquals("nothing until the server offers it", 0, page.childCount)
        fun one(state: String, error: String = "") = ConnectionsApi.Connection(state, "Work $state", "https://mcp.example.org/mcp", state, error, listOf("x", "y"), "")
        val show = ConnectionsPanel::class.java.declaredMethods.first { it.name.startsWith("show") }.apply { isAccessible = true }
        show.invoke(panel, ConnectionsApi.Listing(listOf(one("connected"), one("authorize"), one("signed_out"), one("failed", "Too slow")), true))
        panel.render(page)
        val shown = texts(page).joinToString("\n")
        for (t in listOf(c.resources.getQuantityString(R.plurals.airanis_connection_tools, 2, 2), c.getString(R.string.airanis_connection_waiting),
            c.getString(R.string.airanis_connection_signed_out), "Too slow", c.getString(R.string.airanis_connection_add))) assertTrue("$t in $shown", t in shown)
    }

    /** connectors.json is the web app's file too (tools/connectors.py checks its addresses). */
    @Test fun knownServices() {
        val known = ConnectionsApi.known(c)
        assertTrue(known.size > 10 && known.all { it.url.startsWith("https://") && it.label.isNotBlank() && it.text.isNotBlank() })
        assertEquals(known.size, known.map { it.url }.toSet().size)
        val web = java.io.File("../../web/connectors.json")
        if (web.isFile) assertEquals("the same as the web app's", web.readText(), c.assets.open("airanis/connectors.json").bufferedReader().readText())
    }
}
