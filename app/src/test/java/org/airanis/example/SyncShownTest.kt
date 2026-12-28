package org.airanis.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.airanis.core.Airanis
import org.airanis.core.Background
import org.airanis.core.Gateway
import org.airanis.core.TokenVault
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/** The first sync shows over the chat, the others on the button of the drawer only. SHOTS_DIR=/path for screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class SyncShownTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    @Volatile private var gate = CountDownLatch(1)
    private val calls = AtomicInteger()

    private fun signIn() {
        fun b(s: String) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
        val token = b("""{"alg":"none"}""") + "." + b("""{"sub":"noemie","preferred_username":"noemie","name":"Noémie","exp":${System.currentTimeMillis() / 1000 + 9000}}""") + ".x"
        val state = net.openid.appauth.AuthState(net.openid.appauth.AuthorizationServiceConfiguration(
            android.net.Uri.parse("https://auth.stand.invalid/a"), android.net.Uri.parse("https://auth.stand.invalid/t")))
        val json = JSONObject(state.jsonSerializeString()).put("refreshToken", "r").put("mLastTokenResponse", JSONObject()
            .put("request", JSONObject().put("configuration", JSONObject(state.jsonSerializeString()).getJSONObject("config"))
                .put("clientId", "x").put("grantType", "refresh_token").put("refreshToken", "r").put("additionalParameters", JSONObject()))
            .put("id_token", token).put("additionalParameters", JSONObject()))
        @Suppress("UNCHECKED_CAST")
        (TokenVault::class.java.getDeclaredField("opened").apply { isAccessible = true }.get(TokenVault) as MutableMap<String, String>)["kv1:noemie"] = json.toString()
        val key = org.airanis.core.Auth::class.java.declaredFields.first { it.name == "KEY_STATE" }.apply { isAccessible = true }.get(null) as String
        app.getSharedPreferences("airanis_auth", 0).edit().putString(key, "kv1:noemie").commit()
        assertTrue(org.airanis.core.Auth(app).isSignedIn)
    }

    /** A server that answers only once [gate] opens. */
    private fun server() {
        Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "https://stand.invalid", oidcIssuer = "https://auth.stand.invalid", local = false))
        val client = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet(); gate.await()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"records":[],"items":[]}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val lazy = Gateway::class.java.getDeclaredField("http\$delegate").apply { isAccessible = true }.get(Gateway)
        lazy.javaClass.getDeclaredField("_value").apply { isAccessible = true }.set(lazy, client)
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET); shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            if (runCatching(ok).getOrDefault(false)) return
            Thread.sleep(20)
        }
        throw AssertionError("never: $what")
    }

    private fun snap(v: View, name: String) {
        val dir = System.getenv("SHOTS_DIR").orEmpty().ifBlank { return }
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1900, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1080, 1900)
        val b = Bitmap.createBitmap(1080, 1900, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b)); File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun theFirstSyncShows() {
        // Kept for the whole app: another test's sync may have ended the opening already.
        org.airanis.core.ui.ChatActivity::class.java.getDeclaredField("opening").apply { isAccessible = true }.setBoolean(null, true)
        server(); signIn()
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val root = a.window.decorView
        fun pill() = root.findViewWithTag<View>("sync_pill").visibility == View.VISIBLE
        fun button() = root.findViewWithTag<View>("sync")
        fun turning() = button().findViewWithTag<View>("sync_spinner").visibility == View.VISIBLE
        until("the overlay") { pill() && turning() }
        assertFalse(button().isEnabled)
        snap(root, "sync-1-opening")
        val drawer = (root.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0) as androidx.drawerlayout.widget.DrawerLayout
        drawer.openDrawer(android.view.Gravity.START, false); snap(root, "sync-2-drawer-turning")
        gate.countDown()
        until("the end") { !pill() && !turning() && Background.syncing.value == 0 }
        assertTrue(button().isEnabled)
        snap(root, "sync-3-drawer")

        gate = CountDownLatch(1)
        val before = calls.get()
        button().performClick()
        until("the button turns") { turning() && calls.get() > before }
        assertFalse("the overlay is for the start only", pill())
        gate.countDown()
        until("its end") { !turning() }
        assertEquals(0, Background.syncing.value)
    }
}
