package org.airanis.example

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.airanis.core.Airanis
import org.airanis.core.Gateway
import org.airanis.core.ui.PanelMiniAppActivity
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.shadows.ShadowDialog
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration

/** A mini-app's button that sends files to its tool: one, or several at once. The server is played here. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class SeveralFilesTest {
    private val c get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val before = Airanis.config
    private val sent = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())

    private val once = java.util.Collections.synchronizedList(mutableListOf<Boolean>())
    @Volatile private var lost: java.io.IOException? = null

    @Before fun server() {
        FakeKeyStore.install(); forgetFileProvider()
        Airanis.reconfigure(before.copy(gatewayUrl = "https://stand.invalid", local = false))
        val client = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            if (r.url.encodedPath.endsWith("/tool_call")) once += r.body!!.isOneShot()
            if (r.url.encodedPath.endsWith("/tool_call")) sent += JSONObject(Buffer().also { r.body!!.writeTo(it) }.readUtf8())
            lost?.let { throw it }
            Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(200).message("x")
                .body("""{"text": "Added", "widgets": []}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        real = http.get(lazy); http.set(lazy, client)
        signIn()
    }
    /** Signed in (the session is normally sealed by Android's keystore, absent here). */
    @Suppress("UNCHECKED_CAST")
    private fun signIn() {
        fun b(s: String) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
        val token = b("""{"alg":"none"}""") + "." + b("""{"sub":"noemie","preferred_username":"noemie","exp":${System.currentTimeMillis() / 1000 + 9000}}""") + ".x"
        val issuer = android.net.Uri.parse(Airanis.config.oidcIssuer)
        val state = net.openid.appauth.AuthState(net.openid.appauth.AuthorizationServiceConfiguration(
            issuer.buildUpon().path("/a").build(), issuer.buildUpon().path("/t").build())).jsonSerializeString()
        val json = JSONObject(state).put("refreshToken", "r").put("mLastTokenResponse", JSONObject()
            .put("request", JSONObject().put("configuration", JSONObject(state).getJSONObject("config"))
                .put("clientId", "x").put("grantType", "refresh_token").put("refreshToken", "r").put("additionalParameters", JSONObject()))
            .put("id_token", token).put("additionalParameters", JSONObject()))
        (org.airanis.core.TokenVault::class.java.getDeclaredField("opened").apply { isAccessible = true }.get(org.airanis.core.TokenVault) as MutableMap<String, String>)["kv1:several"] = json.toString()
        val key = org.airanis.core.Auth::class.java.declaredFields.first { it.name == "KEY_STATE" }.apply { isAccessible = true }.get(null) as String
        c.getSharedPreferences("airanis_auth", 0).edit().putString(key, "kv1:several").commit()
        assertTrue(org.airanis.core.Auth(c).isSignedIn)
    }
    @After fun back() { ShadowDialog.getLatestDialog()?.dismiss(); http.set(lazy, real); Airanis.reconfigure(before) }

    // The app's HTTP client, put back afterwards: the other tests share it.
    private val lazy = Gateway::class.java.getDeclaredField("http\$delegate").apply { isAccessible = true }.get(Gateway)
    private val http = lazy.javaClass.getDeclaredField("_value").apply { isAccessible = true }
    private var real: Any? = null

    private fun until(what: String, ok: () -> Boolean) {
        repeat(150) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); if (runCatching(ok).getOrDefault(false)) return; Thread.sleep(30) }
        throw AssertionError("never: $what")
    }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun texts(a: Activity) = texts(a.window.decorView)
    private fun find(root: View, text: String): View { var v: View? = all(root).firstOrNull { (it as? TextView)?.text?.toString() == text || it.contentDescription?.toString() == text && it.hasOnClickListeners() }
        while (v != null && !v.hasOnClickListeners()) v = v.parent as? View; return v!! }

    private fun open(several: Boolean): PanelMiniAppActivity {
        val config = """{"blocks": [], "actions": [{"label": "From photos", "tool": "cellar.add", "file": "image/*"${if (several) ", \"several\": true" else ""}}]}"""
        return Robolectric.buildActivity(PanelMiniAppActivity::class.java, Intent(c, PanelMiniAppActivity::class.java)
            .putExtra("id", "cellar").putExtra("title", "Cellar").putExtra("config", config)).setup().get()
    }
    private fun uri(n: Int) = android.net.Uri.parse("content://pictures/$n").also {
        shadowOf(c.contentResolver).registerInputStreamSupplier(it) { "picture $n".byteInputStream() } }
    private fun choose(a: PanelMiniAppActivity, n: Int): Intent {
        find(a.window.decorView, "From photos").performClick()
        val asked = shadowOf(a).nextStartedActivityForResult
        val uris = (1..n).map(::uri)
        val answer = Intent().apply { data = uris.first(); clipData = android.content.ClipData.newRawUri("", uris.first()).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } } }
        shadowOf(a).receiveResult(asked.intent, Activity.RESULT_OK, answer)
        until("sent") { sent.any { it.optString("tool") == "add" } }
        return asked.intent
    }
    private fun files() = sent.single { it.optString("tool") == "add" }.getJSONArray("files").let { f -> (0 until f.length()).map {
        String(android.util.Base64.decode(f.getJSONObject(it).getString("data"), 0)) } }

    @Test fun severalPicturesGoTogether() {
        choose(open(several = true), 2)
        assertEquals(listOf("picture 1", "picture 2"), files())
    }
    @Test fun noMoreThanTheServerTakes() { choose(open(several = true), 7); assertEquals(5, files().size) }
    private fun said(text: Int) = until("said") { c.getString(text) in texts(ShadowDialog.getLatestDialog().window!!.decorView) }

    @Test fun goesOnWithoutTheAppAndIsNotSentTwice() {
        choose(open(several = true), 2)
        assertEquals(listOf(true), once)
        until("held in the foreground") { generateSequence { shadowOf(c as android.app.Application).nextStartedService }
            .any { it.component?.className == org.airanis.core.KeepAliveService::class.java.name } }
    }
    @Test fun aLostAnswerIsNotAFailure() {
        lost = java.io.IOException("unexpected end of stream"); choose(open(several = true), 2); said(org.airanis.core.R.string.airanis_answer_lost)
    }
    @Test fun nothingSentWithoutConnection() {
        lost = java.net.UnknownHostException("Unable to resolve host"); choose(open(several = true), 2); said(org.airanis.core.R.string.airanis_not_sent)
    }
    @Test fun drawnActionsShareALineUnderTheSearch() {
        fun act(label: String, more: String) = """{"label": "$label", "prompt": "x", "row": "Add", "under": "find"$more}"""
        val config = """{"blocks": [{"id": "find", "tool": "cellar.find", "refresh": "manual", "search": {"param": "q", "hint": "Search here"}}],
            "actions": [${act("Camera", ", \"iconPath\": \"M3,5h2v14H3z\"")}, ${act("By hand", ", \"iconPath\": \"M7,5h1v14H7z\"")}, ${act("Broken", ", \"iconPath\": \"nothing\"")}, {"label": "Plain", "prompt": "x"}]}"""
        val a = Robolectric.buildActivity(PanelMiniAppActivity::class.java, Intent(c, PanelMiniAppActivity::class.java)
            .putExtra("id", "cellar").putExtra("title", "Cellar").putExtra("config", config)).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        val views = all(a.window.decorView)
        fun top(v: View) = IntArray(2).also(v::getLocationInWindow)[1]
        val camera = views.first { it.contentDescription == "Camera" && it.hasOnClickListeners() }
        val hand = views.first { it.contentDescription == "By hand" && it.hasOnClickListeners() }
        val field = views.first { it is android.widget.EditText }
        assertEquals(top(camera), top(hand)); assertTrue(top(camera) > top(field)); assertTrue(top(find(a.window.decorView, "Plain")) < top(field))
        val finger = (44 * c.resources.displayMetrics.density).toInt(); assertTrue(camera.width >= finger && camera.height >= finger)
        assertEquals("Camera", camera.tooltipText); assertFalse("Camera" in texts(a)); assertTrue("Add" in texts(a)); assertTrue("Broken" in texts(a))
    }
    @Test fun oneByDefault() {
        val asked = choose(open(several = false), 1)
        assertFalse(asked.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)); assertEquals(listOf("picture 1"), files())
    }
}
