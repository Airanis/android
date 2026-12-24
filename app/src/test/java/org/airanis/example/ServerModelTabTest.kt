package org.airanis.example

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Airanis
import org.airanis.core.LocalModel
import org.airanis.core.R
import org.airanis.core.ui.SettingsActivity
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
import java.io.File
import java.io.RandomAccessFile
import java.time.Duration

/** Settings › Model with a server: the same downloads as without one, plus the model the server offers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ServerModelTabTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val before = Airanis.config
    private val auth = c.getSharedPreferences("airanis_auth", Context.MODE_PRIVATE)

    @Before fun start() { Airanis.reconfigure(before.copy(gatewayUrl = "http://127.0.0.1:9", local = false)); clean() }
    @After fun end() { clean(); auth.edit().clear().commit(); Airanis.reconfigure(before) }
    private fun clean() = LocalModel.models(c).forEach { LocalModel.delete(c, it) }

    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }
    private fun tab(): List<String> {
        val a = Robolectric.buildActivity(SettingsActivity::class.java, Intent().putExtra(SettingsActivity.EXTRA_TAB, "model")).setup().get()
        SettingsActivity::class.java.getDeclaredField("offer").apply { isAccessible = true }.set(a, LocalModel.Offer(4_400_000_000))
        SettingsActivity::class.java.getDeclaredMethod("render").apply { isAccessible = true }.invoke(a)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        return texts(a.window.decorView)
    }
    private val qwen = c.getString(R.string.airanis_local_get, "Qwen 2.5 1.5B")
    private val phi = c.getString(R.string.airanis_local_get, "Phi-4 mini 3.8B")
    private val fromServer = c.getString(R.string.airanis_local_download_server)

    @Test fun everyModelIsOffered() {
        val shown = tab()
        for (t in listOf(fromServer, qwen, phi, c.getString(R.string.airanis_local_import), c.getString(R.string.airanis_local_download_url))) assertTrue("$t in $shown", t in shown)
    }

    @Test fun theOthersStayOfferedOnceTheServersIsThere() {
        LocalModel.file(c).apply { parentFile!!.mkdirs() }
        File(LocalModel.file(c).parentFile, "${LocalModel.NAME}.task").writeText("model")
        val shown = tab()
        assertFalse(fromServer in shown)
        assertTrue(qwen in shown && phi in shown)
        RandomAccessFile(File(LocalModel.file(c).parentFile, "qwen2.5-1.5b.task"), "rw").use { it.setLength(1_598_556_720) }
        val two = tab()
        assertFalse(qwen in two)
        assertTrue(phi in two && "Qwen 2.5 1.5B" in two)
        assertEquals(2, LocalModel.models(c).size)
    }
}
