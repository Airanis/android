package org.airanis.example

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Airanis
import org.airanis.core.CloudApi
import org.airanis.core.Live
import org.airanis.core.LocalModel
import org.airanis.core.Moments
import org.airanis.core.R
import org.airanis.core.ui.AssistantActivity
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The camera or the screen shown while talking: what is kept, what goes with a question, and to whom. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveTest {
    private val c = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val before = Airanis.config

    @After fun back() {
        LocalModel.models(c).forEach { LocalModel.delete(c, it) }
        CloudApi.setEnabled(c, false); CloudApi.setUrl(c, ""); Airanis.reconfigure(before)
    }

    private fun look(v: Int) = IntArray(256) { v }
    private fun Moments.names() = last().map { String(Base64.decode(it, 0)) }

    @Test fun `the last moments only, and a scene that does not move counts once`() {
        val m = Moments()
        for (i in 0..20) m.add(i * 1000L, look(i * 10), "p$i".toByteArray())
        assertEquals(8, m.size)
        assertEquals(listOf("p13", "p15", "p18", "p20"), m.names())
        m.add(21_000, look(200), "still".toByteArray())
        assertEquals("still", m.names().last()); assertEquals(8, m.size)
        m.add(90_000, look(0), "late".toByteArray())
        assertEquals(listOf("late"), m.names())
        m.clear(); assertTrue(m.last().isEmpty())
    }

    @Test fun `a picture is made smaller`() {
        val b = Bitmap.createBitmap(2000, 1000, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val (look, jpeg) = Moments.of(b, 500)
        assertEquals(256, look.size); assertTrue(jpeg.isNotEmpty())
        assertTrue(Moments.same(look, look.clone())); assertTrue(!Moments.same(look(0), look(9)))
        assertArrayEquals(look, Moments.of(b, 500).first)
    }

    @Test fun `only a model that is not outside sees`() {
        Airanis.reconfigure(before.copy(local = true))
        assertEquals(R.string.airanis_live_no_model, Live.refusal(c))
        CloudApi.setUrl(c, "https://api.example.org/v1"); CloudApi.setEnabled(c, true)
        assertEquals(R.string.airanis_live_local_only, Live.refusal(c))
        CloudApi.setUrl(c, "http://192.168.1.20:11434/v1"); assertNull(Live.refusal(c))
        CloudApi.setEnabled(c, false)
        val f = LocalModel.file(c).apply { parentFile!!.mkdirs(); writeText("text only") }
        assertEquals(R.string.airanis_live_blind, Live.refusal(c))
        File(f.parentFile, "gemma-4-e2b.litertlm").writeText("sees")
        LocalModel.choose(c, LocalModel.models(c).first { LocalModel.sees(it) })
        assertEquals("gemma-4-e2b", LocalModel.label(c, LocalModel.file(c))); assertNull(Live.refusal(c))
        assertEquals(listOf("Gemma 4 E2B", "Gemma 4 E4B"), LocalModel.CHOICES.filter { it.sees }.map { it.label })
        assertTrue(LocalModel.CHOICES.filter { it.sees }.all { it.file.endsWith(".litertlm") && it.sha256.length == 64 })
    }

    @Test fun `the bar of the assistant shows only while something is shown`() {
        val a = Robolectric.buildActivity(AssistantActivity::class.java).setup().get()
        val bar = AssistantActivity::class.java.getDeclaredField("shown").apply { isAccessible = true }.get(a) as org.airanis.core.ui.LiveBar
        assertEquals("", bar.kind); assertEquals(View.GONE, bar.view.visibility); assertTrue(bar.pictures().isEmpty())
        val set = bar.javaClass.getDeclaredMethod("set", String::class.java).apply { isAccessible = true }
        set.invoke(bar, Live.CAMERA); assertEquals(View.VISIBLE, bar.view.visibility)
        bar.away(); assertEquals("", bar.kind); assertEquals(View.GONE, bar.view.visibility)
        a.finish()
    }
}
