package org.airanis.example

import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.airanis.core.Airanis
import org.airanis.core.Commands
import org.airanis.core.ConversationStore
import org.airanis.core.Creation
import org.airanis.core.Gateway
import org.airanis.core.Message
import org.airanis.core.TokenVault
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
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
import java.io.File
import java.time.Duration

/** "/" lists the server's tools; the one chosen gets the text and the right file, without the model. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class CommandsTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val before = Airanis.config
    private val lazyHttp = Gateway::class.java.getDeclaredField("http\$delegate").apply { isAccessible = true }.get(Gateway)!!
    private val lazyValue = lazyHttp.javaClass.getDeclaredField("_value").apply { isAccessible = true }
    private val http = lazyValue.get(lazyHttp)
    private val asked = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()

    private val listed = JSONObject("""{"items": [
        {"id": "studio.edit_image", "name": "edit-image", "title": "Changes a picture", "group": "Studio", "text": {"name": "instruction", "description": "What to change", "required": true},
         "needs": ["image"], "takes": ["image"], "options": [{"name": "strength"}]},
        {"id": "studio.enlarge", "name": "enlarge", "title": "Larger picture", "group": "Studio", "text": null, "needs": ["image"], "takes": ["image"], "options": []},
        {"id": "weather.get_weather", "name": "meteo", "title": "Météo", "group": "Weather", "text": {"name": "city", "required": true}, "needs": [], "takes": [], "options": []},
        {"id": "sounds.transcribe", "name": "transcribe", "title": "Writes down a sound", "group": "Sounds", "needs": ["sound"], "takes": ["sound"], "options": []}]}""")
    private val all = Commands.parse(listed)
    private fun made(id: String, type: String) = Message("assistant", "", creations = listOf(Creation.from(JSONObject().put("id", id).put("title", id).put("filename", id).put("type", type).put("attachment", "a-$id"))))

    @After fun end() { Airanis.reconfigure(before); lazyValue.set(lazyHttp, http); app.getSharedPreferences("airanis_auth", 0).edit().clear().commit() }

    @Test fun namesAndLetters() {
        assertEquals(listOf("edit-image", "enlarge"), Commands.matching("/e", all).map { it.name })
        assertEquals(listOf("edit-image"), Commands.matching("/ed", all).map { it.name })
        assertEquals(listOf("edit-image"), Commands.matching("/image", all).map { it.name })      // a word of the name
        assertEquals(listOf("transcribe"), Commands.matching("/sounds", all).map { it.name })     // no name: the group
        assertEquals("meteo", Commands.matching("/mété", all).single().name)
        assertEquals(4, Commands.matching("/", all).size)
        assertTrue(Commands.matching("/edit-image ", all).isEmpty() && Commands.matching("see /e", all).isEmpty())
        assertEquals("studio.edit_image", Commands.named("/Edit-Image remove it", all)?.id)
        assertNull(Commands.named("/etc/hosts", all)); assertNull(Commands.named("/edit", all)); assertNull(Commands.named("a /enlarge", all))
    }

    @Test fun theLatestFileThatSuits() {
        val photo = File(app.cacheDir, "p.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val talk = listOf(made("old", "image/png"), Message("user", "look", media = listOf(photo.path)), made("song", "audio/mpeg"))
        assertEquals(photo.path, Commands.latest(all[0], talk)?.path)
        assertEquals("song", Commands.latest(all[3], talk)?.creation?.id)
        assertNull(Commands.latest(all[2], talk))
        assertEquals("old", Commands.latest(all[0], talk.map { it.copy(media = emptyList()) })?.creation?.id)
        assertEquals("studio.enlarge", Message.from(Message("user", "/enlarge", command = "studio.enlarge").toJson()).command)
        // The files of the message itself come first, and only those.
        val files = JSONArray().put(JSONObject().put("name", "a.mp3").put("type", "audio/mpeg")).put(JSONObject().put("name", "b.mp3").put("type", "audio/mpeg"))
        val call = Commands.call("sounds.transcribe", talk + Message("user", "/transcribe", files = listOf("b.mp3")), files, false)
        assertEquals(1, call.files.length()); assertEquals("b.mp3", call.files.getJSONObject(0).getString("name")); assertTrue(call.creations.isEmpty())
    }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            if (runCatching(ok).getOrDefault(false)) return
            Thread.sleep(20)
        }
        throw AssertionError("never: $what")
    }

    private fun server() {
        Airanis.reconfigure(before.copy(gatewayUrl = "https://stand.invalid", oidcIssuer = "https://auth.stand.invalid", local = false))
        lazyValue.set(lazyHttp, okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request(); val path = r.url.encodedPath
            val body = when {
                path.endsWith("/commands") -> listed.toString()
                path.endsWith("/chat") -> {
                    asked += JSONObject(okio.Buffer().also { r.body!!.writeTo(it) }.readUtf8())
                    listOf(JSONObject().put("creation", JSONObject().put("id", "made-${asked.size}").put("title", "Picture ${asked.size}").put("filename", "p.png").put("type", "image/png").put("attachment", "x")),
                        JSONObject().put("message", JSONObject().put("content", "Done ${asked.size}.")), JSONObject().put("done", true)).joinToString("\n") + "\n"
                }
                else -> "{}"
            }
            okhttp3.Response.Builder().request(r).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK").body(body.toResponseBody("application/json".toMediaType())).build()
        }.build())
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(caps).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        // Signed in (the session is normally sealed by Android's keystore, absent here).
        fun b(s: String) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
        val token = b("""{"alg":"none"}""") + "." + b("""{"sub":"noemie","preferred_username":"noemie","name":"Noémie","exp":${System.currentTimeMillis() / 1000 + 9000}}""") + ".x"
        val state = net.openid.appauth.AuthState(net.openid.appauth.AuthorizationServiceConfiguration(
            android.net.Uri.parse("https://auth.stand.invalid/a"), android.net.Uri.parse("https://auth.stand.invalid/t"))).jsonSerializeString()
        val json = JSONObject(state).put("refreshToken", "r").put("mLastTokenResponse", JSONObject()
            .put("request", JSONObject().put("configuration", JSONObject(state).getJSONObject("config"))
                .put("clientId", "x").put("grantType", "refresh_token").put("refreshToken", "r").put("additionalParameters", JSONObject()))
            .put("id_token", token).put("additionalParameters", JSONObject()))
        @Suppress("UNCHECKED_CAST")
        val opened = TokenVault::class.java.getDeclaredField("opened").apply { isAccessible = true }.get(TokenVault) as MutableMap<String, String>
        opened["kv1:commands"] = json.toString()
        val key = org.airanis.core.Auth::class.java.declaredFields.first { it.name == "KEY_STATE" }.apply { isAccessible = true }.get(null) as String
        app.getSharedPreferences("airanis_auth", 0).edit().putString(key, "kv1:commands").commit()
    }

    @Test fun chosenThenSent() {
        server()
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        fun field() = views(a.window.decorView).filterIsInstance<EditText>().first { it.maxLines == 6 }
        fun line(text: String) = views(a.window.decorView).filterIsInstance<TextView>().firstOrNull { text in it.text && generateSequence(it as View) { v -> v.parent as? View }.all { v -> v.visibility == View.VISIBLE } }
        fun send() = ArrayList<View>().also { a.window.decorView.findViewsWithText(it, a.getString(org.airanis.core.R.string.airanis_send), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION) }.first().performClick()
        fun type(t: String) { field().setText(""); field().append(t) }

        until("the list") { type("/met"); line("/meteo") != null }
        assertNull(line("/enlarge"))
        (line("/meteo")!!.parent as View).performClick()
        assertEquals("/meteo ", field().text.toString()); assertNull(line("Weather"))
        assertTrue(asked.isEmpty())
        field().append("Lyon"); send()
        until("the answer") { ConversationStore(app).list().firstOrNull()?.messages?.lastOrNull()?.content == "Done 1." }
        assertEquals("weather.get_weather", asked[0].getString("command")); assertEquals(0, asked[0].getJSONArray("creations").length())
        assertEquals("/meteo Lyon", asked[0].getJSONArray("messages").let { it.getJSONObject(it.length() - 1).getString("content") })

        // The picture just made, by its id.
        type("/enlarge "); until("the file named") { line("Picture 1") != null }
        send()
        until("the second answer") { ConversationStore(app).list().first().messages.last().content == "Done 2." }
        assertEquals("studio.enlarge", asked[1].getString("command")); assertEquals("made-1", asked[1].getJSONArray("creations").getString(0))

        // What is no command goes to the assistant.
        type("/etc/hosts?"); send()
        until("the third answer") { asked.size == 3 }
        assertFalse(asked[2].has("command"))
    }
}
