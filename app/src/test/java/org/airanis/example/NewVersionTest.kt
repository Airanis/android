package org.airanis.example

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Airanis
import org.airanis.core.LocalLlm
import org.airanis.core.NewVersion
import org.airanis.core.R
import org.airanis.core.ui.SettingsActivity
import org.json.JSONArray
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

/** New versions (NewVersion.kt), with a stand-in for GitHub: nothing is asked unless the person wants it. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class NewVersionTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val asked = java.util.Collections.synchronizedList(ArrayList<okhttp3.Request>())
    private var code = 200
    private val before = Airanis.config
    private val lazyHttp = LocalLlm::class.java.getDeclaredField("http\$delegate").apply { isAccessible = true }.get(LocalLlm)
    private val value = lazyHttp.javaClass.getDeclaredField("_value").apply { isAccessible = true }
    private val realHttp = LocalLlm.http

    @Before fun start() {
        Airanis.reconfigure(before.copy(gatewayUrl = "", local = true, releasesRepo = "Airanis/android"))
        c.getSharedPreferences("airanis_new_version", 0).edit().clear().commit()
        value.set(lazyHttp, okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            asked += chain.request()
            okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1).code(code).message("x")
                .body(okhttp3.ResponseBody.Companion.create(null, """[{"tag_name":"name-finder-1"},{"tag_name":"v98.10.0","prerelease":true},{"tag_name":"v98.9.0"},{"tag_name":"v99.0.0","draft":true}]""")).build()
        }.build())
    }

    @After fun end() { value.set(lazyHttp, realHttp); Airanis.reconfigure(before) }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun texts(a: android.app.Activity) = views(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    private fun settle(ok: () -> Boolean) { val end = System.currentTimeMillis() + 8000
        do { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); Thread.sleep(20) } while (!ok() && System.currentTimeMillis() < end); assertTrue(ok()) }

    @Test fun numbers() {
        assertTrue(NewVersion.newer("0.10.0", "0.9.9") && NewVersion.newer("v1.0.0", "0.99.0"))
        assertFalse(NewVersion.newer("0.2.5", "0.2.5") || NewVersion.newer("name-finder-1", "0.2.5") || NewVersion.newer("0.2.4", "0.2.5"))
        assertEquals("", NewVersion.newest(JSONArray("""[{"tag_name":"name-finder-1"}]""")))
    }

    @Test fun nothingIsAskedByItself() {
        NewVersion.checkIfDue(c); Thread.sleep(200)
        assertTrue(asked.isEmpty())
        NewVersion.setWeekly(c, true)
        NewVersion.checkIfDue(c)
        settle { NewVersion.available(c) == "98.10.0" }
        assertFalse(NewVersion.due(c)); assertTrue(NewVersion.due(c, System.currentTimeMillis() + 8 * 86_400_000L))
        // Neither the installed version nor anything else about the phone.
        val r = asked.single()
        assertEquals("https://api.github.com/repos/Airanis/android/releases?per_page=30", r.url.toString())
        assertEquals(setOf("Accept"), r.headers.names())
        // With a server, or in an app that is not the published one: never.
        Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "https://stand.invalid", local = false)); assertFalse(NewVersion.due(c, Long.MAX_VALUE))
        Airanis.reconfigure(Airanis.config.copy(local = true, releasesRepo = "")); assertFalse(NewVersion.due(c, Long.MAX_VALUE)); assertEquals("", NewVersion.available(c))
        assertEquals(1, asked.size)
    }

    @Test fun aFailureWaitsADay() {
        code = 403; NewVersion.setWeekly(c, true); NewVersion.checkIfDue(c)
        settle { asked.size == 1 && !NewVersion.due(c) }
        assertTrue(NewVersion.due(c, System.currentTimeMillis() + 2 * 86_400_000L)); assertEquals("", NewVersion.available(c))
    }

    @Test fun settings() {
        if (System.getenv("SHOTS_LANG") == "fr") org.robolectric.RuntimeEnvironment.setQualifiers("+fr")
        val a = Robolectric.buildActivity(SettingsActivity::class.java, Intent(c, SettingsActivity::class.java)).setup().get()
        settle { a.getString(R.string.airanis_check_updates) in texts(a) }
        assertTrue(asked.isEmpty()); assertTrue(a.getString(R.string.airanis_check_weekly) in texts(a))
        var v = views(a.window.decorView).first { it is TextView && it.text.toString() == a.getString(R.string.airanis_check_updates) }
        while (!v.hasOnClickListeners()) v = v.parent as View
        v.performClick()
        settle { texts(a).any { "98.10.0" in it } }
        assertEquals(1, asked.size); assertFalse(NewVersion.weekly(c))
        val dir = System.getenv("SHOTS_DIR").orEmpty().ifBlank { return }
        val root = a.window.decorView; val w = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY); val h = View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)
        root.measure(w, h); root.layout(0, 0, 1080, 2340)
        views(root).filterIsInstance<android.widget.ScrollView>().forEach { it.scrollTo(0, 100_000) }
        views(root).filterIsInstance<androidx.core.widget.NestedScrollView>().forEach { it.scrollTo(0, 100_000) }
        val b = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888); root.draw(Canvas(b)); File(dir).mkdirs()
        File(dir, "new-version.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
