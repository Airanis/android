package org.airanis.example

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.CheckItem
import org.airanis.core.Task
import org.airanis.core.TaskStore
import org.airanis.core.ui.TaskActivity
import org.airanis.core.ui.TasksActivity
import org.json.JSONObject
import org.junit.Assert.assertEquals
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

/** Tasks with a checklist: the format other clients wrote, and (SHOTS_DIR=/path) screenshots of the two screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [34], qualifiers = "fr-w411dp-h891dp-xxhdpi")
class TaskShotTest {
    private val app = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun checklistKeepsItsFormatAndUnknownFields() {
        val t = Task.from(JSONObject("""{"id":"a","title":"Avignon","assignee":"helene","subtasks":[{"id":"x","title":"Maillot","done":true},{"title":"Livre"}]}"""))
        assertEquals(listOf("Maillot", "Livre"), t.subtasks.map { it.title })
        assertEquals(listOf(true, false), t.subtasks.map { it.done })
        val back = t.toJson()
        assertEquals("helene", back.getString("assignee"))
        assertEquals("x", back.getJSONArray("subtasks").getJSONObject(0).getString("id"))
        assertEquals(2, Task.from(back).subtasks.size)
    }

    @Test fun shots() {
        val dirName = System.getenv("SHOTS_DIR").orEmpty()
        val store = TaskStore(app)
        val trip = Task(id = "avignon", title = "Avignon", category = "Voyages", subtasks = listOf(
            CheckItem(title = "Brosses à dents", done = true), CheckItem(title = "Maillots de bain"), CheckItem(title = "Chargeurs"),
            CheckItem(title = "Livres pour le train", done = true)))
        store.save(trip)
        store.save(Task(title = "Appeler le plombier", category = "Maison"))
        val list = Robolectric.buildActivity(TasksActivity::class.java).setup().get()
        idle()
        val detail = Robolectric.buildActivity(TaskActivity::class.java,
            Intent(app, TaskActivity::class.java).putExtra("task", "avignon").putExtra("space", "")).setup().get()
        idle()
        if (dirName.isEmpty()) return
        val dir = File(dirName).apply { mkdirs() }
        snap(list.window.decorView, File(dir, "taches.png"))
        snap(detail.window.decorView, File(dir, "tache-liste-a-cocher.png"))
    }

    private fun idle() = repeat(6) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)); Thread.sleep(40) }

    private fun snap(v: View, f: File) {
        val w = 1080; val h = 2340
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
