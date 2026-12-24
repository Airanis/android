package org.airanis.example

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Airanis
import org.airanis.core.Menus
import org.airanis.core.R
import org.airanis.core.ui.Look
import org.airanis.core.ui.SettingsActivity
import org.airanis.core.ui.Ui
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/** Dark by default, light when chosen, or the phone's setting; texts stay readable on both. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class LookTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val before = Airanis.config
    private val menus = Menus::class.java.getDeclaredField("cached").apply { isAccessible = true }

    @Before fun start() { Airanis.reconfigure(before.copy(gatewayUrl = "", local = true)); menus.set(Menus, null) }
    @After fun end() { Look.setTheme(c, Look.DARK); Airanis.reconfigure(before); menus.set(Menus, null) }

    private fun light(color: Int) = androidx.core.graphics.ColorUtils.calculateLuminance(color) > 0.5
    private fun idle() = repeat(6) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)); Thread.sleep(40) }
    private fun snap(v: View, name: String) {
        val dir = System.getenv("SHOTS_DIR")?.takeIf { it.isNotBlank() } ?: return
        val b = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b)); File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    @Test fun darkUnlessChosen() {
        RuntimeEnvironment.setQualifiers("+notnight")
        assertTrue(!light(Ui.bg(c)))
        Look.setTheme(c, Look.PHONE); assertTrue(light(Ui.bg(c)))
        RuntimeEnvironment.setQualifiers("+night"); assertTrue(!light(Ui.bg(c)))
        Look.setTheme(c, Look.LIGHT); assertTrue(light(Ui.bg(c)))
    }

    @Test fun readable() = listOf(Look.DARK, Look.LIGHT).forEach { t ->
        Look.setTheme(c, t)
        fun contrast(a: Int, b: Int) = androidx.core.graphics.ColorUtils.calculateContrast(a, b)
        for (on in listOf(Ui.bg(c), Ui.surface(c), Ui.userBubble(c))) assertTrue(t, contrast(Ui.fg(c), on) >= 7 && contrast(Ui.muted(c), on) >= 4.5)
        assertTrue(t, contrast(Ui.onPrimary(c), Ui.primary(c)) >= 7)
        if (t == Look.LIGHT) for (k in listOf(Ui.accent(c), Ui.danger(c), Ui.ok(c), Ui.busy(c))) assertTrue(contrast(k, Ui.bg(c)) >= 4)
    }

    @Test fun screensInLight() {
        Look.setTheme(c, Look.LIGHT)
        for ((name, k) in listOf("home" to MainActivity::class.java, "settings" to SettingsActivity::class.java, "vault" to org.airanis.core.ui.VaultActivity::class.java,
                "calendar" to org.airanis.core.ui.CalendarActivity::class.java, "tasks" to org.airanis.core.ui.TasksActivity::class.java, "help" to org.airanis.core.ui.HelpActivity::class.java,
                "interpreter" to org.airanis.core.ui.InterpreterActivity::class.java, "library" to org.airanis.core.ui.LibraryActivity::class.java)) {
            val a = Robolectric.buildActivity(k, Intent()).setup().get(); idle()
            val v = android.util.TypedValue(); a.theme.resolveAttribute(android.R.attr.colorPrimary, v, true); a.theme.resolveAttribute(android.R.attr.windowBackground, v, true)
            assertEquals(name, c.getColor(R.color.airanis_light_background), v.data)
            snap(a.window.decorView, "light-$name")
            if (name == "home") {
                (a.window.decorView.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as androidx.drawerlayout.widget.DrawerLayout).openDrawer(android.view.Gravity.START, false)
                idle(); snap(a.window.decorView, "light-drawer")
            }
            if (name == "settings") {
                SettingsActivity::class.java.getDeclaredMethod("chooseTheme").apply { isAccessible = true }.invoke(a); idle()
                snap(org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView, "light-dialog")
            }
        }
    }
}
