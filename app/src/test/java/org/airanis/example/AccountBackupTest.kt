package org.airanis.example

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.airanis.core.AccountBackup
import org.airanis.core.Airanis
import org.airanis.core.ApiError
import org.airanis.core.Gateway
import org.airanis.core.R
import org.airanis.core.ui.SettingsActivity
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Duration

/** The backup of an account on a server: what is asked of the gateway, and what is said of its answers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccountBackupTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val before = Airanis.config
    private val asked = mutableListOf<Triple<String, String?, ByteArray>>()
    private var answer: Pair<Int, ByteArray> = 200 to ByteArray(0)
    private val delegate = Gateway::class.java.getDeclaredField("http\$delegate").apply { isAccessible = true }.get(Gateway)
    private val field = delegate.javaClass.getDeclaredField("_value").apply { isAccessible = true }
    private var client: Any? = null

    @Before fun start() {
        Airanis.reconfigure(before.copy(gatewayUrl = "https://api.example.org", oidcIssuer = "https://auth.stand.invalid", local = false))
        client = Gateway.http
        field.set(delegate, OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            asked += Triple("${r.method} ${r.url.encodedPath}", r.header("X-Airanis-Password"), Buffer().also { r.body?.writeTo(it) }.readByteArray())
            Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(answer.first).message("").body(answer.second.toResponseBody("application/octet-stream".toMediaType())).build()
        }.build())
    }
    @After fun end() { field.set(delegate, client); c.getSharedPreferences("airanis_auth", 0).edit().clear().commit(); Airanis.reconfigure(before) }

    @Test fun madeByTheServerAndGivenBack() {
        val file = ByteArray(200_000) { (it * 7).toByte() }
        answer = 200 to file
        val out = ByteArrayOutputStream()
        AccountBackup.write(out, "un mot de passe é")
        assertArrayEquals(file, out.toByteArray())
        assertEquals("POST /auth/backup", asked[0].first)
        assertEquals("un mot de passe é", org.json.JSONObject(String(asked[0].third)).getString("password"))

        val uri = Uri.parse("content://org.example.files/backup")
        shadowOf(c.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(file) }
        answer = 200 to """{"restored":12,"kept":3,"files":4,"vault":"another","memories":5}""".toByteArray()
        assertEquals(AccountBackup.Back(12, 4, 5, true), AccountBackup.restore(c, uri, "un mot de passe é"))
        assertEquals("PUT /auth/backup", asked[1].first)
        assertEquals("un%20mot%20de%20passe%20%C3%A9", asked[1].second)
        assertArrayEquals(file, asked[1].third)
    }

    @Test fun theServersOwnWords() {
        answer = 400 to """{"detail":"Wrong password."}""".toByteArray()
        val e = runCatching { AccountBackup.write(ByteArrayOutputStream(), "x") }.exceptionOrNull()
        assertTrue(e is ApiError && e.message == "Wrong password.")
        assertTrue(runCatching { AccountBackup.restore(c, Uri.parse("file:///nowhere/none"), "x") }.exceptionOrNull() is IOException)
    }

    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }
    private fun general() = Robolectric.buildActivity(SettingsActivity::class.java, Intent().putExtra(SettingsActivity.EXTRA_TAB, "general")).setup().get().let {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)); texts(it.window.decorView) }

    @Test fun offeredOnceSignedIn() {
        val row = c.getString(R.string.airanis_account_backup_make)
        assertFalse(row in general())
        // Signed in (the session is normally sealed by Android's keystore, absent here).
        fun b(s: String) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
        val token = b("""{"alg":"none"}""") + "." + b("""{"sub":"noemie","preferred_username":"noemie","name":"Noémie","exp":${System.currentTimeMillis() / 1000 + 9000}}""") + ".x"
        val state = net.openid.appauth.AuthState(net.openid.appauth.AuthorizationServiceConfiguration(
            android.net.Uri.parse("https://auth.stand.invalid/a"), android.net.Uri.parse("https://auth.stand.invalid/t"))).jsonSerializeString()
        val json = org.json.JSONObject(state).put("refreshToken", "r").put("mLastTokenResponse", org.json.JSONObject()
            .put("request", org.json.JSONObject().put("configuration", org.json.JSONObject(state).getJSONObject("config"))
                .put("clientId", "x").put("grantType", "refresh_token").put("refreshToken", "r").put("additionalParameters", org.json.JSONObject()))
            .put("id_token", token).put("additionalParameters", org.json.JSONObject()))
        @Suppress("UNCHECKED_CAST")
        val opened = org.airanis.core.TokenVault::class.java.getDeclaredField("opened").apply { isAccessible = true }.get(org.airanis.core.TokenVault) as MutableMap<String, String>
        opened["kv1:backup"] = json.toString()
        val key = org.airanis.core.Auth::class.java.declaredFields.first { it.name == "KEY_STATE" }.apply { isAccessible = true }.get(null) as String
        c.getSharedPreferences("airanis_auth", 0).edit().putString(key, "kv1:backup").commit()
        assertTrue(org.airanis.core.Auth(c).isSignedIn)
        general().let { assertTrue(it.joinToString("|"), row in it) }
    }
}
