package org.airanis.example

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.ui.PanelMiniAppActivity
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.time.Duration

/**
 * The whole screen of a mini-app described without code, from a fixture: PANEL_FIXTURE=/path/fixture.json
 * ({"item": catalog entry, "kept": what the phone keeps for its blocks}) SHOTS_DIR=/path
 * bash gradlew :app:testDebugUnitTest --tests '*PanelShotTest*'
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class PanelShotTest {
    @Test
    fun panel() {
        val fixture = System.getenv("PANEL_FIXTURE").orEmpty()
        assumeTrue(fixture.isNotBlank() && System.getenv("SHOTS_DIR").orEmpty().isNotBlank())
        if (System.getenv("SHOTS_LANG") == "fr") org.robolectric.RuntimeEnvironment.setQualifiers("+fr")
        val f = JSONObject(File(fixture).readText())
        val item = f.getJSONObject("item")
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        File(ctx.filesDir, "miniapps").apply { mkdirs() }.resolve("${item.getString("id")}.json").writeText(f.getJSONObject("kept").toString())
        val intent = Intent(ctx, PanelMiniAppActivity::class.java).putExtra("id", item.getString("id"))
            .putExtra("title", item.getString("label")).putExtra("config", item.getJSONObject("config").toString())
        val a = Robolectric.buildActivity(PanelMiniAppActivity::class.java, intent).setup().get()
        repeat(8) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)); Thread.sleep(60) }
        val page = PanelMiniAppActivity::class.java.getDeclaredField("page").apply { isAccessible = true }.get(a) as LinearLayout
        snap(a, page, "panel-${item.getString("id")}")
        // A chart's legend: the first name touched shows only that series.
        val names = ArrayList<View>()
        page.findViewsWithText(names, "■", View.FIND_VIEWS_WITH_TEXT)
        if (names.isNotEmpty()) {
            names.first().performClick()
            snap(a, page, "panel-${item.getString("id")}-selection")
        }
    }

    private fun snap(a: android.app.Activity, page: LinearLayout, name: String) {
        val w = 1080
        page.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        page.layout(0, 0, w, page.measuredHeight)
        val b = Bitmap.createBitmap(w, page.measuredHeight, Bitmap.Config.ARGB_8888)
        Canvas(b).apply { drawColor(org.airanis.core.ui.Ui.bg(a)); page.draw(this) }
        File(System.getenv("SHOTS_DIR")!!.also { File(it).mkdirs() }, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
