package org.airanis.example

import android.app.AlertDialog
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.airanis.core.Airanis
import org.airanis.core.Gateway
import org.airanis.core.R
import org.airanis.core.ui.PeoplePanel
import org.airanis.core.ui.Ui
import org.json.JSONArray
import org.json.JSONObject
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
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

/** Settings › People: inviting someone, refused then done, and taking it back. The gateway is played here. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InvitationsTest {
    private val before = Airanis.config
    private val calls = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())
    private val made = JSONArray()
    private var enabled = true

    private fun answer(method: String, path: String, body: String): Pair<Int, String> = when {
        path.endsWith("/admin/people") -> 200 to """{"people":[{"id":"x:olga","name":"Olga","profile":"admin","lastSeen":1,"devices":[]}],"groups":[]}"""
        path == "/auth/me" -> 200 to """{"id":"x:olga"}"""
        path == "/admin/access" -> 200 to """{"editable":true,"cut":[]}"""
        path == "/admin/provisioning" && method == "GET" -> 200 to JSONObject().put("enabled", enabled).put("activation", "Look at your mail.").put("revocable", true).put("invitations", made).toString()
        path == "/admin/provisioning" && "taken" in body -> 409 to """{"detail":"This address already has an account."}"""
        path == "/admin/provisioning" -> 200 to JSONObject(body).put("id", "p/1").put("at", System.currentTimeMillis()).also { made.put(it) }.toString()
        path == "/admin/provisioning/p%2F1" && method == "DELETE" -> { made.remove(0); 200 to """{"invitations":[]}""" }
        else -> 404 to "{}"
    }

    // The app's HTTP client, put back afterwards: the other tests share it.
    private val lazy = Gateway::class.java.getDeclaredField("http\$delegate").apply { isAccessible = true }.get(Gateway)
    private val http = lazy.javaClass.getDeclaredField("_value").apply { isAccessible = true }
    private var real: Any? = null

    @Before fun server() {
        FakeKeyStore.install()
        Airanis.reconfigure(before.copy(gatewayUrl = "https://stand.invalid", local = false))
        real = http.get(lazy)
        http.set(lazy, okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            val body = r.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() }.orEmpty()
            if (r.method != "GET") calls += "${r.method} ${r.url.encodedPath}" to body
            val (code, said) = answer(r.method, r.url.encodedPath, body)
            Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("x").body(said.toResponseBody("application/json".toMediaType())).build()
        }.build())
    }
    @After fun back() { ShadowDialog.getLatestDialog()?.dismiss(); http.set(lazy, real); Airanis.reconfigure(before) }

    private fun until(what: String, ok: () -> Boolean) {
        repeat(150) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); if (runCatching(ok).getOrDefault(false)) return; Thread.sleep(20) }
        throw AssertionError("never: $what")
    }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun touch(root: View, text: String) {
        var v: View? = all(root).first { (it as? TextView)?.text?.toString() == text }
        while (v != null && !v.hasOnClickListeners()) v = v.parent as? View
        v!!.performClick()
    }
    private val dialog get() = ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
    private val box get() = dialog.window!!.decorView
    private fun yes() { dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick() }

    @Test fun invitedThenTakenBack() {
        val a = Robolectric.buildActivity(AppCompatActivity::class.java).also { it.get().setTheme(R.style.Theme_Airanis) }.setup().get()
        val page = Ui.column(a)
        lateinit var panel: PeoplePanel
        panel = PeoplePanel(a) { page.removeAllViews(); panel.render(page) }
        fun s(id: Int, vararg x: Any) = a.getString(id, *x)
        enabled = false; panel.load()
        until("the people") { "Olga" in texts(page) }
        assertTrue(s(R.string.airanis_people_invite) !in texts(page))
        enabled = true; panel.load()
        until("the offer") { s(R.string.airanis_people_invite) in texts(page) }

        touch(page, s(R.string.airanis_people_invite))
        val (mail, name) = all(box).filterIsInstance<EditText>()
        mail.setText("taken@example.org"); name.setText("Sam")
        all(box).filterIsInstance<SwitchCompat>().single().isChecked = true
        yes()
        until("refused, and why") { "This address already has an account." in texts(box) }
        val again = all(box).filterIsInstance<EditText>()
        assertEquals(listOf("taken@example.org", "Sam"), again.map { it.text.toString() })
        assertTrue(all(box).filterIsInstance<SwitchCompat>().single().isChecked)
        again[0].setText("sam@example.org"); yes()
        until("how to start") { texts(box).any { it.startsWith("Look at your mail.") } }
        JSONObject(calls.last().second).let { assertEquals("sam@example.org Sam child", "${it["email"]} ${it["name"]} ${it["profile"]}") }
        yes()
        until("listed") { "Sam" in texts(page) }

        touch(page, "Sam")
        assertTrue(s(R.string.airanis_people_invite_back_title, "Sam") in texts(box))
        yes()
        until("gone") { "Sam" !in texts(page) }
        assertEquals("DELETE /admin/provisioning/p%2F1", calls.last().first)
    }
}
