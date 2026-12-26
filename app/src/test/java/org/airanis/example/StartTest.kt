package org.airanis.example

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Airanis
import org.airanis.core.AiranisConfig
import org.airanis.core.ApiError
import org.airanis.core.CloudApi
import org.airanis.core.LocalLlm
import org.airanis.core.R
import org.airanis.core.ServerConfig
import org.airanis.core.ui.ServerActivity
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
import java.io.File
import java.time.Duration

/** First launch: the three doors, and nothing kept before a door is passed. SHOTS_DIR: their pictures (start-*.png). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class StartTest {
    private val app = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val generic = AiranisConfig(gatewayUrl = "", oidcIssuer = "", oidcClientId = "airanis-android", redirectUri = "x://oauth2redirect")
    private lateinit var api: java.net.ServerSocket
    private val seen = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String?>>())
    private val home get() = "http://127.0.0.1:${api.localPort}/v1"

    @Before fun begin() {
        for (n in listOf("airanis_server", "airanis_cloud")) app.getSharedPreferences(n, 0).edit().clear().commit()
        app.getSharedPreferences("airanis_legal", 0).edit().putInt("seen", 99).commit()
        FakeKeyStore.install()
        Airanis.reconfigure(ServerConfig.apply(app, generic))
        if (System.getenv("SHOTS_LANG") == "fr") org.robolectric.RuntimeEnvironment.setQualifiers("+fr")
        api = java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))
        Thread { runCatching { while (true) api.accept().use { x ->
            val head = generateSequence(x.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
            val key = head.firstOrNull { it.startsWith("Authorization:", true) }?.substringAfter(':')?.trim()
            seen += head.first() to key
            val ok = key == null || key == "Bearer good"
            val out = if (ok) """{"data":[{"id":"old","created":1},{"id":"text-embedding-3","created":9},{"id":"new","created":5}]}""" else "{}"
            x.getOutputStream().write("HTTP/1.1 ${if (ok) "200 OK" else "401 No"}\r\nContent-Length: ${out.length}\r\nConnection: close\r\n\r\n$out".toByteArray())
        } } }.apply { isDaemon = true; start() }
    }
    @After fun end() { api.close(); Airanis.reconfigure(generic.copy(gatewayUrl = "https://api.example.org")) }

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
    private fun idle(n: Int = 6) = repeat(n) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Thread.sleep(40) }
    private fun ServerActivity.shown() = views(window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    private fun ServerActivity.touch(id: Int) {
        val t = views(window.decorView).filterIsInstance<TextView>().first { it.text.toString() == getString(id) && it.tag != "title" }
        generateSequence<View>(t) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick(); idle(2)
    }
    private fun ServerActivity.snap(name: String) {
        val dir = System.getenv("SHOTS_DIR").orEmpty().ifBlank { return }
        val v = window.decorView
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)); v.layout(0, 0, 1080, 2340)
        val b = android.graphics.Bitmap.createBitmap(1080, 2340, android.graphics.Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b))
        File(dir).mkdirs(); File(dir, "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun memory(gb: Long) = shadowOf(app.getSystemService(android.app.ActivityManager::class.java))
        .setMemoryInfo(android.app.ActivityManager.MemoryInfo().apply { totalMem = gb * 1073741824L - 300_000_000L })

    @Test fun modelsOfAnApi() {
        assertEquals(listOf("new", "old"), LocalLlm.models(home, "good"))
        assertEquals("Bearer good", seen.last().second)
        assertEquals(401, (runCatching { LocalLlm.models(home, "bad") }.exceptionOrNull() as ApiError).status)
    }

    @Test fun phoneDoor() {
        memory(8)
        val a = Robolectric.buildActivity(ServerActivity::class.java).setup().get(); idle(); a.snap("start-1")
        a.touch(R.string.airanis_start_phone); a.snap("start-2-phone")
        assertTrue(a.shown().toString(), a.shown().contains("Qwen 2.5 1.5B"))
        assertTrue("nothing chosen yet", Airanis.needsServer)
        a.onBackPressedDispatcher.onBackPressed(); idle(2)
        assertTrue(a.shown().contains(a.getString(R.string.airanis_start_title)) && !a.isFinishing)
    }

    @Test fun smallPhoneIsToldSo() {
        memory(3)
        val a = Robolectric.buildActivity(ServerActivity::class.java).setup().get(); idle()
        assertTrue(a.shown().contains(a.getString(R.string.airanis_start_phone_small)))
        a.touch(R.string.airanis_start_phone); a.snap("start-3-small")
        assertFalse(a.shown().any { "Qwen" in it })
        a.touch(R.string.airanis_start_key)
        assertTrue(a.shown().contains(a.getString(R.string.airanis_start_check)))
    }

    @Test fun keyDoorKeepsNothingUntilChecked() {
        val a = Robolectric.buildActivity(ServerActivity::class.java).setup().get(); idle()
        a.touch(R.string.airanis_start_key); a.snap("start-4-key")
        a.touch(R.string.airanis_start_check)
        assertTrue(a.shown().contains(a.getString(R.string.airanis_start_key_missing)))
        a.touch(R.string.airanis_start_home)
        fun fields() = views(a.window.decorView).filterIsInstance<EditText>()
        fields()[0].setText("http://example.org/v1"); a.touch(R.string.airanis_start_check)
        assertTrue(a.shown().contains(a.getString(R.string.airanis_start_bad_url)))
        fields()[0].setText(home); fields()[1].setText("bad"); a.touch(R.string.airanis_start_check); idle(20); a.snap("start-5-refused")
        assertTrue(a.shown().toString(), a.shown().contains(a.getString(R.string.airanis_start_key_refused)))
        assertTrue(Airanis.needsServer && CloudApi.url(app).isEmpty() && !CloudApi.hasKey(app))
        fields()[1].setText("good"); a.touch(R.string.airanis_start_check); idle(20)
        val d = org.robolectric.shadows.ShadowAlertDialog.getLatestDialog() as? androidx.appcompat.app.AlertDialog
            ?: org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        assertEquals(2, d.listView.count)
        d.listView.performItemClick(null, 0, 0); idle(2)
        assertTrue(Airanis.config.local && CloudApi.enabled(app))
        assertEquals("new", CloudApi.model(app)); assertEquals("good", CloudApi.key(app))
    }

    @Test fun serverDoorStillThere() {
        val a = Robolectric.buildActivity(ServerActivity::class.java).setup().get(); idle()
        a.touch(R.string.airanis_start_server); a.snap("start-6-server")
        assertTrue(a.shown().contains(a.getString(R.string.airanis_server_scan)))
    }
}
