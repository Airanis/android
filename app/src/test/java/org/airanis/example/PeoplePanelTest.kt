package org.airanis.example

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.airanis.core.StoreApi.PeopleGroup
import org.airanis.core.StoreApi.PersonDevice
import org.airanis.core.StoreApi.PersonInfo
import org.airanis.core.ui.PeoplePanel
import org.airanis.core.ui.Ui
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Settings › People: names, profiles, devices and groups (SHOTS_DIR=/path for a screenshot, SHOTS_LANG=fr in French). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class PeoplePanelTest {
    private fun texts(v: View): List<String> = if (v is TextView) listOf(v.text.toString())
        else (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { texts(g.getChildAt(it)) } }.orEmpty()

    @Test fun peopleGroupsAndDevices() {
        val fr = System.getenv("SHOTS_LANG") == "fr"
        if (fr) { org.robolectric.RuntimeEnvironment.setQualifiers("+fr"); java.util.Locale.setDefault(java.util.Locale.FRANCE) }
        fun tr(en: String, frText: String) = if (fr) frText else en
        val a = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        a.setTheme(org.airanis.core.R.style.Theme_Airanis)
        val panel = PeoplePanel(a) {}
        val now = System.currentTimeMillis()
        val people = listOf(PersonInfo("x:olga", "Olga", "admin", now, listOf(PersonDevice(tr("Olga's phone", "Téléphone d'Olga"), now), PersonDevice(tr("Kitchen tablet", "Tablette de la cuisine"), now - 86_400_000))),
            PersonInfo("x:sam", "Sam", "child", now, listOf(PersonDevice(tr("Sam's phone", "Téléphone de Sam"), now))))
        PeoplePanel::class.java.declaredMethods.first { it.name.startsWith("show") && it.parameterCount == 2 }.apply { isAccessible = true }
            .invoke(panel, people, listOf(PeopleGroup("home", tr("Home", "Maison"), listOf("x:olga", "x:sam"), true), PeopleGroup("hike", tr("Hikers", "Randonneurs"), emptyList(), false)))
        val cut = org.airanis.core.StoreApi.Access(true, setOf("x:sam"))
        PeoplePanel::class.java.declaredMethods.first { it.name.startsWith("accessIs") }.apply { isAccessible = true }.invoke(panel, cut, "x:olga")
        val can = PeoplePanel::class.java.getDeclaredMethod("canCut", PersonInfo::class.java).apply { isAccessible = true }
        assertTrue("never one's own", can.invoke(panel, people[0]) == false && can.invoke(panel, people[1]) == true)
        val page = Ui.column(a).apply { setBackgroundColor(Ui.bg(a)); setPadding(Ui.dp(a, 16), 0, Ui.dp(a, 16), 0) }
        panel.render(page)
        val all = texts(page)
        assertTrue(all.contains("Olga, Sam"))
        assertTrue(all.any { it.contains(tr("Hikers", "Randonneurs")) })
        assertTrue(all.any { it.contains(tr("Olga's phone, Kitchen tablet", "Téléphone d'Olga, Tablette de la cuisine")) && it.contains(tr("Home", "Maison")) })
        assertTrue(all.any { it.startsWith(a.getString(org.airanis.core.R.string.airanis_people_cut) + " · " + a.getString(org.airanis.core.R.string.airanis_profile_child)) })
        assertTrue("no invitation without a provider for it", all.none { it == a.getString(org.airanis.core.R.string.airanis_people_invite) })
        PeoplePanel::class.java.declaredMethods.first { it.name.startsWith("invitationsAre") }.apply { isAccessible = true }.invoke(panel,
            org.airanis.core.StoreApi.Invitations("", true, listOf(org.airanis.core.StoreApi.Invitation("p1", "ines@example.org", "Inès", "child", now))))
        page.removeAllViews(); panel.render(page)
        val more = texts(page)
        assertTrue(a.getString(org.airanis.core.R.string.airanis_people_invite) in more && "Inès" in more)
        assertTrue(more.any { it.startsWith("ines@example.org · " + a.getString(org.airanis.core.R.string.airanis_profile_child)) })
        val out = System.getenv("SHOTS_DIR").orEmpty().ifBlank { return }
        page.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY))
        page.layout(0, 0, 1080, 2340)
        val b = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888)
        page.draw(Canvas(b))
        File(out, if (fr) "people-fr.png" else "people-en.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
