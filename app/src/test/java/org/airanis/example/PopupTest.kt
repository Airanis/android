package org.airanis.example

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import org.airanis.core.ui.Look
import org.airanis.core.ui.Notice
import org.airanis.core.ui.Popup
import org.airanis.core.ui.SettingsActivity
import org.airanis.core.ui.Ui
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.time.Duration

/** Questions and short messages: the app's own look, dark and light. SHOTS_DIR=/path also keeps pictures of them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "fr-w411dp-h891dp-xxhdpi")
class PopupTest {
    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

    private fun snap(v: View, name: String) {
        val dir = System.getenv("SHOTS_DIR").orEmpty().ifBlank { return }
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        Canvas(b).apply { drawColor(0xFF777777.toInt()); v.draw(this) }
        File(dir).mkdirs(); File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @After fun back() = Look.setTheme(org.robolectric.RuntimeEnvironment.getApplication(), Look.DARK)

    private fun look(theme: String) {
        Look.setTheme(org.robolectric.RuntimeEnvironment.getApplication(), theme)
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        fun show(name: String, b: AlertDialog.Builder): AlertDialog = b.show().also { idle(); snap(it.window!!.decorView, "popup-$name-$theme") }
        fun button(d: AlertDialog, which: Int) = d.getButton(which)

        var erased = false
        val erase = show("erase", Popup(a, danger = true).setTitle("Supprimer 3 fichiers ?").setMessage("plage.png\nfacture-mars.pdf\nnotes.txt")
            .setPositiveButton(org.airanis.core.R.string.airanis_delete) { _, _ -> erased = true }.setNegativeButton(android.R.string.cancel, null))
        assertEquals(org.airanis.core.ui.Popup.ink(a), button(erase, AlertDialog.BUTTON_POSITIVE).currentTextColor)
        assertEquals(button(erase, AlertDialog.BUTTON_NEGATIVE).width.toFloat(), button(erase, AlertDialog.BUTTON_POSITIVE).width.toFloat(), 2f)
        assertNotNull(erase.findViewById<android.widget.ImageView>(android.R.id.icon)!!.drawable)
        button(erase, AlertDialog.BUTTON_POSITIVE).performClick(); idle()
        assertTrue(erased); assertTrue(!erase.isShowing)

        val plain = show("plain", Popup(a).setTitle("Mise à jour").setMessage("La version 0.5.0 est prête. L'installer maintenant ?")
            .setPositiveButton("Installer", null).setNegativeButton("Plus tard", null))
        assertEquals(Ui.onPrimary(a), button(plain, AlertDialog.BUTTON_POSITIVE).currentTextColor)
        assertNull(plain.findViewById<android.widget.ImageView>(android.R.id.icon)!!.drawable)
        plain.dismiss()
        show("three", Popup(a, danger = true).setTitle("Supprimer « Vacances » ?").setMessage("Ce projet contient 4 discussions.")
            .setPositiveButton("Garder les discussions", null).setNeutralButton("Tout supprimer", null).setNegativeButton(android.R.string.cancel, null)).dismiss()
        show("form", Popup(a).setTitle("Renommer").setView(FrameLayout(a).apply {
            setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0); addView(Ui.field(a, "Titre", "Vacances")) })
            .setPositiveButton("Enregistrer", null).setNegativeButton(android.R.string.cancel, null)).dismiss()
        show("choice", Popup(a).setTitle("Nom d'appel").setSingleChoiceItems(arrayOf("Airanis", "Assistant", "Maison"), 1, null)
            .setNegativeButton(android.R.string.cancel, null)).dismiss()

        Notice.makeText(a, "3 fichiers supprimés", Toast.LENGTH_SHORT).show(); idle()
        assertEquals("3 fichiers supprimés", ShadowToast.getTextOfLatestToast())
        @Suppress("DEPRECATION") val said = ShadowToast.getLatestToast().view as TextView
        assertEquals(Ui.fg(a), said.currentTextColor)
        said.measure(0, 0); said.layout(0, 0, said.measuredWidth, said.measuredHeight); snap(said, "notice-$theme")
    }

    @Test fun dark() = look(Look.DARK)
    @Test fun light() = look(Look.LIGHT)
}
