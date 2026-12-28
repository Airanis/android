package org.airanis.example

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import org.airanis.core.ui.ServerSettingsPanel
import org.airanis.core.ui.Ui
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The server's tab of Settings with status dots, fresh and kept offline: SHOTS_DIR=/path … --tests '*ServerPanelShotTest*' */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "fr-w411dp-h891dp-xxhdpi")
class ServerPanelShotTest {
    private val panel = JSONObject("""{"sections":[
        {"title":"Server","rows":[{"id":"server","title":"Réveiller Server","subtitle":"Allumé","wake":{"mac":"00:11:22:33:44:55","lan":[]}}]},
        {"title":"Studio","text":"En veille","rows":[{"id":"studio_reveil","title":"Réveiller Studio","subtitle":"Échec : Studio ne se réveille pas (état : down)","state":"error","action":{"label":"Réveiller","post":"studio/wake"}}]},
        {"title":"Studio · Images","rows":[{"id":"m","title":"Modèle","subtitle":"Pour le chat","choice":{"value":"x","post":"model","options":[{"id":"x","label":"Premier"},{"id":"y","label":"Second"}]}},{"id":"a","title":"Images","subtitle":"Chargé il y a 3 min","state":"ok"},{"id":"b","title":"Vidéo","subtitle":"Chargement…","state":"busy"},{"id":"c","title":"Musique","subtitle":"","state":""}]}]}""")

    private fun shot(failed: Boolean, name: String) {
        val a = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        a.setTheme(org.airanis.core.R.style.Theme_Airanis)
        val p = ServerSettingsPanel(a, { false }, {})
        ServerSettingsPanel::class.java.getDeclaredField("panel").apply { isAccessible = true }.set(p, panel)
        ServerSettingsPanel::class.java.getDeclaredField("failed").apply { isAccessible = true }.set(p, failed)
        val page = Ui.column(a).apply { setBackgroundColor(Ui.bg(a)); setPadding(Ui.dp(a, 16), 0, Ui.dp(a, 16), 0) }
        p.render(page)
        val w = 1080; val h = 1700
        page.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        page.layout(0, 0, w, h)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        page.draw(Canvas(b))
        File(System.getenv("SHOTS_DIR")!!.also { File(it).mkdirs() }, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun shots() {
        assumeTrue(System.getenv("SHOTS_DIR").orEmpty().isNotBlank())
        shot(false, "panel-fresh")
        shot(true, "panel-offline")
    }
}
