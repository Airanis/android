package org.airanis.example

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Menus
import org.airanis.core.R
import org.airanis.core.ServerAdmin
import org.airanis.core.ui.InstallationPanel
import org.airanis.core.ui.SettingsActivity
import org.airanis.core.ui.Ui
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Settings › This server: what the harness and the gateway answer, shown and sent back. SHOTS_DIR=/path also draws it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class InstallationTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()

    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }
    private fun rowOf(v: View, text: String): View? = when {
        v is TextView -> null
        v is ViewGroup && v.hasOnClickListeners() && texts(v).any { text in it } -> v
        v is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { rowOf(v.getChildAt(it), text) }
        else -> null
    }
    private fun <T> call(name: String, arg: JSONObject): T {
        @Suppress("UNCHECKED_CAST")
        return ServerAdmin::class.java.declaredMethods.first { it.name.startsWith("$name\$") && it.parameterTypes.contentEquals(arrayOf(JSONObject::class.java)) }
            .apply { isAccessible = true }.invoke(ServerAdmin, arg) as T
    }

    private val models get() = call<ServerAdmin.Models>("models", JSONObject("""{"provider": "ollama", "local": true, "default": "gemma3:latest", "offered": ["gemma3:latest", "qwen3:8b"],
        "context": 16384, "changed": true, "can_pull": true, "pull": {"name": "llama3.2:3b", "state": "running", "done": 30, "total": 60, "error": ""},
        "installed": [{"name": "gemma3:latest", "size": 3300000000, "tools": false}, {"name": "qwen3:8b", "size": 5, "tools": null}]}"""))
    private val groups get() = call<List<ServerAdmin.Group>>("groups", JSONObject("""{"items": [
        {"id": "weather", "label": "Weather", "description": "", "category": "info", "functions": 2, "profiles": ["user", "child"], "changed": false, "added": false, "url": ""},
        {"id": "web", "label": "Web search", "description": "", "category": "info", "functions": null, "profiles": [], "changed": true, "added": false, "url": ""}]}"""))
    private fun limits(rules: String, editable: Boolean = true) = call<ServerAdmin.Limits>("limits", JSONObject("""{"editable": $editable, "changed": false, "rules": $rules,
        "routes": [{"name": "assistant", "prefix": "${org.airanis.core.Airanis.config.harnessPath}"}]}"""))
    private val chat = """{"name": "app-1", "route": "assistant", "paths": ["^/chat$", "^/ask$"], "methods": ["POST"], "profiles": ["child"], "per_minute": 5, "per_day": 50, "per_month": 0}"""

    private fun panel(): Pair<InstallationPanel, () -> List<String>> {
        val a = Robolectric.buildActivity(SettingsActivity::class.java, Intent()).setup().get()
        lateinit var p: InstallationPanel
        val page = Ui.column(a)
        val draw = { page.removeAllViews(); p.render(page) }
        p = InstallationPanel(a, { it }) { draw() }
        return p to { draw(); rowOf(page, "▸  info")?.performClick(); texts(page) }
    }
    private fun InstallationPanel.show(m: ServerAdmin.Models?, g: List<ServerAdmin.Group>?, l: ServerAdmin.Limits?, s: List<ServerAdmin.Check>? = null) =
        InstallationPanel::class.java.declaredMethods.first { it.name.startsWith("show") && it.parameterCount == 4 }.apply { isAccessible = true }.invoke(this, m, g, l, s)

    @Test fun whatIsWrongFirst() {
        val (p, shown) = panel()
        val checks = call<List<ServerAdmin.Check>>("checks", JSONObject("""{"checks": [{"id": "memory", "state": "bad", "title": "memory", "text": "Does not answer."},
            {"id": "disk", "state": "ok", "title": "Disk", "text": "400 GB free."}]}"""))
        p.show(null, null, null, checks)
        val all = shown()
        assertTrue("Does not answer." in all && "memory · " + c.getString(R.string.airanis_state_bad) in all && c.getString(R.string.airanis_state_rest, 1) in all)
        assertFalse("400 GB free." in all)
        p.show(null, null, null, checks.drop(1))
        assertTrue(c.getString(R.string.airanis_state_all, 1) in shown())
    }

    @Test fun everyPartIsShown() {
        val (p, shown) = panel()
        p.show(models, groups, limits("[$chat]"))
        val all = shown().joinToString("\n")
        for (t in listOf(c.getString(R.string.airanis_server_no_tools), "gemma3:latest, qwen3:8b", c.getString(R.string.airanis_server_pulling, "llama3.2:3b", 50),
            c.getString(R.string.airanis_server_back), "Weather", c.getString(R.string.airanis_who_adults_children), c.getString(R.string.airanis_who_nobody),
            c.getString(R.string.airanis_server_down), c.getString(R.string.airanis_limit_questions) + " · " + c.getString(R.string.airanis_limit_kids),
            c.getString(R.string.airanis_limit_per_minute, 5) + ", " + c.getString(R.string.airanis_limit_per_day, 50))) assertTrue("$t in $all", t in all)
    }

    @Test fun onlyWhatTheServerOffers() {
        val (p, shown) = panel()
        p.show(null, null, limits("[]", editable = false))
        val all = shown()
        assertTrue(c.getString(R.string.airanis_server_limits_closed) in all)
        assertFalse(c.getString(R.string.airanis_limit_add) in all)
        assertFalse(c.getString(R.string.airanis_server_models) in all)
        p.show(null, null, null)
        assertTrue(c.getString(R.string.airanis_unavailable) in shown())
    }

    @Test fun aLimitKeepsItsNameWhenOnlyItsNumbersChange() {
        val (p, _) = panel()
        val l = limits("[$chat]"); val r = l.rules.single()
        val make = InstallationPanel::class.java.declaredMethods.first { it.name.startsWith("rule") }.apply { isAccessible = true }
        fun rule(from: ServerAdmin.Rule?, json: String) = make.invoke(p, l, from, "questions", JSONObject(json)) as ServerAdmin.Rule?
        assertEquals(r.copy(perMinute = 0, perDay = 80), rule(r, """{"what": "questions", "who": "child", "day": "80"}"""))
        assertEquals("", rule(r, """{"what": "questions", "who": "user", "day": "80"}""")!!.name)
        assertEquals(ServerAdmin.Rule("", "", emptyList(), emptyList(), listOf("user", "child"), 9, 0, 0), rule(null, """{"what": "everything", "who": "user,child", "minute": "9"}"""))
        assertNull(rule(r, """{"what": "questions", "who": "child", "day": "0", "month": "x"}"""))
        val sent = ServerAdmin::class.java.declaredMethods.first { it.name.startsWith("json") }.apply { isAccessible = true }.invoke(ServerAdmin, r) as JSONObject
        assertEquals(JSONObject(chat).toString().length, sent.toString().length)
        assertEquals(50, sent.getInt("per_day"))
    }

    @Test fun notOfferedToOthers() = assertFalse(Menus.settingsTabs(c).any { it.id == "installation" })

    @Test @Config(qualifiers = "fr-w411dp-h891dp-xxhdpi") fun shot() {
        assumeTrue(System.getenv("SHOTS_DIR").orEmpty().isNotBlank())
        val a = Robolectric.buildActivity(SettingsActivity::class.java, Intent()).setup().get()
        lateinit var p: InstallationPanel
        val page = Ui.column(a).apply { setBackgroundColor(Ui.bg(a)); setPadding(Ui.dp(a, 16), 0, Ui.dp(a, 16), 0) }
        p = InstallationPanel(a, { "Information" }) { page.removeAllViews(); p.render(page) }
        p.show(models, groups, limits("[$chat]")); p.render(page); rowOf(page, "Information")!!.performClick()
        page.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        page.layout(0, 0, 1080, page.measuredHeight)
        val b = Bitmap.createBitmap(1080, page.measuredHeight, Bitmap.Config.ARGB_8888)
        page.draw(Canvas(b))
        File(System.getenv("SHOTS_DIR")!!.also { File(it).mkdirs() }, "installation.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun care() {
        val a = Robolectric.buildActivity(androidx.appcompat.app.AppCompatActivity::class.java).setup().get(); a.setTheme(org.airanis.core.R.style.Theme_Airanis)
        val p = InstallationPanel(a, { it }) {}
        fun drawn(j: String): List<String> {
            p.show(null, null, null, emptyList())
            InstallationPanel::class.java.declaredMethods.first { it.name.startsWith("showCare") }.apply { isAccessible = true }.invoke(p, call<ServerAdmin.Care?>("care", JSONObject(j)))
            return texts(org.airanis.core.ui.Ui.column(a).also(p::render))
        }
        assertTrue(drawn("""{"care": {"on": false, "update": true, "last": null}}""").let { t -> t.any { "care on" in it } && "Update" !in t })
        assertTrue(drawn("""{"care": {"on": true, "update": true, "last": {"do": "backup", "state": "done", "text": "Made.", "at": 1}}}""").let { t -> "Update" in t && t.any { "Made." in it } })
        assertTrue("Back up now" !in drawn("""{"care": {"on": true, "update": true, "last": {"do": "update", "state": "running", "text": null}}}"""))
        assertTrue(drawn("{}").none { "care" in it })                    // an older server
    }
}
