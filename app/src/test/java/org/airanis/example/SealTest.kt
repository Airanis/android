package org.airanis.example

import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Airanis
import org.airanis.core.Auth
import org.airanis.core.ChatMedia
import org.airanis.core.Conversation
import org.airanis.core.ConversationStore
import org.airanis.core.Gateway
import org.airanis.core.Message
import org.airanis.core.Note
import org.airanis.core.NoteStore
import org.airanis.core.Notifier
import org.airanis.core.Push
import org.airanis.core.Seal
import org.airanis.core.StoreApi
import org.airanis.core.TokenVault
import org.airanis.core.ui.DevicesPanel
import org.airanis.core.ui.SealedActivity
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.net.URL
import java.time.Duration

/**
 * Sealed things and what each device is told. sealed.json was made by the web app (web/tools/e2e/seal.py): both apps open
 * what the other sealed. [together] runs against the real store (STAND_URL, see SharingTest; SHOTS_DIR for screenshots).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class SealTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val stand = System.getenv("STAND_URL").orEmpty()

    private fun inner(name: String, vararg args: Any): Any? = Seal::class.java.declaredMethods.first { it.name.startsWith("$name\$") && it.parameterCount == args.size }
        .apply { isAccessible = true }.let { m -> try { m.invoke(Seal, *args) } catch (e: java.lang.reflect.InvocationTargetException) { throw e.targetException } }
    private fun wrong(f: () -> Unit) = assertTrue(runCatching(f).exceptionOrNull() is Seal.Wrong)
    private fun texts(v: View): List<String> = if (v is TextView) listOf(v.text.toString()) else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { texts(g.getChildAt(it)) } }.orEmpty()

    @Test fun opensWhatTheWebAppSealed() {
        val s = JSONObject(javaClass.getResource("/sealed.json")!!.readText())
        val key = inner("raw", s.getJSONObject("key"), s.getString("passphrase"), "") as ByteArray
        val again = inner("raw", s.getJSONObject("key"), "", s.getString("recovery").lowercase().replace("-", " ").replace('0', 'o').replace('1', 'l')) as ByteArray
        assertTrue(key.size == 32 && key.contentEquals(again))
        wrong { inner("raw", s.getJSONObject("key"), "three green lamp", "") }
        val box = s.getJSONArray("sealed").getJSONObject(0)
        val thing = inner("thing", key, box.getString("id"), box.getString("box")) as JSONObject
        assertEquals("Blood test", thing.getString("name")); assertEquals("conversation", thing.getString("what"))
        wrong { inner("thing", key, "another", box.getString("box")) }                       // not under another name
        val easy = JSONObject(s.getJSONObject("key").toString()).put("rounds", 1000)
        assertTrue(runCatching { inner("raw", easy, s.getString("passphrase"), "") }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun eachPhoneShowsWhatItWasAskedTo() {
        shadowOf(app as android.app.Application).grantPermissions("android.permission.POST_NOTIFICATIONS")
        val m = app.getSystemService(NotificationManager::class.java)
        fun shown() = shadowOf(m).allNotifications.map { it.extras.getCharSequence("android.title").toString() + "|" + it.extras.getCharSequence("android.text") }.also { m.cancelAll() }
        fun doc(id: String, category: String = "") = Notifier.fromDocument(app, id, JSONObject().put("title", "Report").put("body", "The secret").put("category", category))
        doc("n1"); assertEquals(listOf("Report|The secret"), shown())
        Push.choose(app, setOf("server", "message"), true)
        doc("n2"); doc("n3", "server"); Notifier.message(app, "m", "Olga", "The secret")
        val one = shown().single(); assertFalse(one, "secret" in one || "Report" in one)
        Push.choose(app, emptySet(), false); Notifier.message(app, "m", "Olga", "The secret"); assertEquals(listOf("Olga|The secret"), shown())
    }

    @Test fun devicesPanel() {
        val a = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get(); a.setTheme(org.airanis.core.R.style.Theme_Airanis)
        val panel = DevicesPanel(a) {}
        val j = JSONObject("""{"types": ["message", "mention", "notification", "reminder", "server"], "devices": [
            {"id": "x", "label": "Chrome · Linux", "kind": "browser", "off": ["mention"], "hidden": true, "live": false, "browser": true}]}""")
        val read = StoreApi::class.java.declaredMethods.first { it.name.startsWith("pushDevices\$") }.apply { isAccessible = true }.invoke(StoreApi, j) as Pair<*, *>
        DevicesPanel::class.java.declaredMethods.first { it.name.startsWith("show\$") }.apply { isAccessible = true }.invoke(panel, read.first, read.second)
        val page = Ui.column(a); panel.render(page)
        val all = texts(page); assertTrue(all.toString(), "Chrome · Linux" in all && "without: Mentions · content hidden" in all && "This phone" in all)
    }

    // Against the real store ----------------------------------------------------------------------------------------------

    private fun token(user: String): String {
        fun b(s: String) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
        return b("""{"alg":"none"}""") + "." + b("""{"sub":"$user","preferred_username":"$user","name":"$user","exp":${System.currentTimeMillis() / 1000 + 9000}}""") + ".x"
    }
    private fun signIn(user: String) {
        val state = net.openid.appauth.AuthState(net.openid.appauth.AuthorizationServiceConfiguration(android.net.Uri.parse("https://auth.stand.invalid/a"), android.net.Uri.parse("https://auth.stand.invalid/t")))
        val json = JSONObject(state.jsonSerializeString()).put("refreshToken", "r").put("mLastTokenResponse", JSONObject()
            .put("request", JSONObject().put("configuration", JSONObject(state.jsonSerializeString()).getJSONObject("config"))
                .put("clientId", "x").put("grantType", "refresh_token").put("refreshToken", "r").put("additionalParameters", JSONObject()))
            .put("id_token", token(user)).put("additionalParameters", JSONObject()))
        @Suppress("UNCHECKED_CAST")
        val opened = TokenVault::class.java.getDeclaredField("opened").apply { isAccessible = true }.get(TokenVault) as MutableMap<String, String>
        opened["kv1:$user"] = json.toString()
        val field = Auth::class.java.declaredFields.first { it.name == "KEY_STATE" }.apply { isAccessible = true }
        app.getSharedPreferences("airanis_auth", 0).edit().putString(field.get(null) as String, "kv1:$user").commit()
    }
    private fun useStand() {
        Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "https://stand.invalid", oidcIssuer = "https://auth.stand.invalid", local = false))
        val to = URL(stand)
        val client = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            if ("/memories/" in r.url.encodedPath) return@addInterceptor okhttp3.Response.Builder().request(r).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
                .body(okhttp3.ResponseBody.create(null, "{}")).build().also { memory += r.method + " " + r.url.encodedPath }
            chain.proceed(r.newBuilder().url(r.url.newBuilder().scheme("http").host(to.host).port(to.port).build()).header("Authorization", "Bearer " + Auth(app).token).build())
        }.build()
        val lazy = Gateway::class.java.getDeclaredField("http\$delegate").apply { isAccessible = true }.get(Gateway)
        lazy.javaClass.getDeclaredField("_value").apply { isAccessible = true }.set(lazy, client)
    }
    private val memory = java.util.Collections.synchronizedList(mutableListOf<String>())
    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)); if (ok()) return; Thread.sleep(50) }
        throw AssertionError("never: $what")
    }

    @Test fun together() {
        assumeTrue(stand.isNotBlank())
        FakeKeyStore.install(); useStand(); signIn("sealer")
        val conv = Conversation(title = "Blood test", messages = listOf(Message("user", "What does ferritin mean?"), Message("assistant", "It is **iron** in reserve.")))
        ConversationStore(app).apply { save(conv); sync() }
        ChatMedia.keep(app, conv.id, "voice.mp3", byteArrayOf(1, 2, 3))                       // never left this phone
        val note = Note(title = "Codes", text = "gate 4711"); NoteStore(app).apply { save(note); sync() }
        assertTrue(runCatching { Seal.note(app, note.id) }.exceptionOrNull() is Seal.Closed); assertTrue(NoteStore(app).note(note.id) != null)

        val recovery = Seal.create(app, "three gréen lamps", true)
        assertTrue(runCatching { Seal.create(app, "another one here", true) }.exceptionOrNull()!!.message!!.contains("key"))
        assertTrue(Seal.canSeal(app, conv)); Seal.conversation(app, conv); Seal.note(app, note.id); Seal.memory(app, "Allergic to penicillin", true)
        assertNull(ConversationStore(app).get(conv.id)); assertNull(NoteStore(app).note(note.id)); assertTrue(ChatMedia.all(app, conv.id).isEmpty())
        assertTrue(StoreApi.one("conversation", conv.id).deleted && StoreApi.one("note", note.id).deleted)
        assertTrue(memory.any { it.startsWith("DELETE") && conv.id in it })
        val kept = StoreApi.list("sealed").joinToString { it.data.toString() } + StoreApi.list("sealkey").joinToString { it.data.toString() }
        for (w in listOf("ferritin", "Codes", "4711", "penicillin", "voice", "lamps")) assertFalse(w, w in kept)

        val items = Seal.list(app, true); assertEquals(setOf("conversation", "note", "memory"), items.map { it.what }.toSet())
        assertTrue("Allergic to penicillin" in Seal.joined(app, "new"))
        assertTrue(Seal.file(items.first { it.what == "conversation" }.files.single()).contentEquals(byteArrayOf(1, 2, 3)))

        val c = Robolectric.buildActivity(SealedActivity::class.java).setup(); val a = c.get()
        until("the list") { "Blood test" in texts(a.window.decorView) }
        val shots = System.getenv("SHOTS_DIR").orEmpty()
        if (shots.isNotBlank()) { val v = a.window.decorView; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b)); File(shots).mkdirs()
            File(shots, "android-sealed.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) } }
        c.pause().stop().destroy()

        Seal.close(app); assertFalse(Seal.isOpen(app)); assertEquals("", Seal.joined(app, "new"))
        wrong { Seal.open(app, "three green lamps", false) }
        Seal.change(app, "", recovery, "seven quiet boats", false); Seal.close(app)
        wrong { Seal.open(app, "three gréen lamps", false) }; Seal.open(app, "seven quiet boats", false)
        for (x in Seal.list(app)) if (x.what != "memory") Seal.unseal(app, x)
        assertEquals("It is **iron** in reserve.", ConversationStore(app).get(conv.id)!!.messages[1].content); assertEquals("gate 4711", NoteStore(app).note(note.id)!!.text)
        val back = StoreApi.list("creation").single { !it.deleted }.data!!
        assertTrue(org.airanis.core.Files.download(back.getString("attachment")).contentEquals(byteArrayOf(1, 2, 3)))
        assertEquals(1, Seal.list(app, true).size)
        Auth(app).signOut(); assertFalse(Seal.isOpen(app))
    }
}
