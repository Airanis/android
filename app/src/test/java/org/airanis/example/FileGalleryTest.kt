package org.airanis.example

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Airanis
import org.airanis.core.Files
import org.airanis.core.LibraryStore
import org.airanis.core.Menus
import org.airanis.core.R
import org.airanis.core.Vault
import org.airanis.core.ui.LibraryActivity
import org.airanis.core.ui.PickFilesActivity
import org.airanis.core.ui.VaultActivity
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
import org.robolectric.annotation.LooperMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration

/** The library and the vault as thumbnails, and one of their files picked for a message (local mode: no server).
 *  With SHOTS_DIR, screenshots too. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class FileGalleryTest {
    private val c get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun until(what: String, ok: () -> Boolean) {
        repeat(150) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); if (ok()) return; Thread.sleep(40) }
        throw AssertionError("never: $what")
    }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(a: Activity) = all(a.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }
    private fun touch(a: Activity, text: String) { var v: View? = all(a.window.decorView).filterIsInstance<TextView>().first { it.text.toString() == text }
        while (v != null && !v.hasOnClickListeners()) v = v.parent as? View; v!!.performClick() }
    private fun draw(a: Activity, name: String) {
        val v = a.window.decorView
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)); v.layout(0, 0, 1080, 2340)
        v.viewTreeObserver.dispatchOnPreDraw()
        val dir = System.getenv("SHOTS_DIR").orEmpty().ifBlank { return }
        val b = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File(dir).mkdirs(); File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private val picture by lazy { ByteArrayOutputStream().also { o -> Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(50, 160, 120)) }.compress(Bitmap.CompressFormat.PNG, 100, o) }.toByteArray() }

    private fun menus() = Menus::class.java.getDeclaredField("cached").apply { isAccessible = true }.set(Menus, null)

    @Before fun local() { FakeKeyStore.install(); forgetFileProvider(); Airanis.reconfigure(Airanis.config.copy(local = true)); menus() }
    @After fun back() { runCatching { Vault.close() }; Airanis.reconfigure(Airanis.config.copy(local = false)); menus() }

    @Test fun libraryAndVault() {
        val note = File(c.cacheDir, "recipe.txt").apply { writeText("Apple pie: four apples, butter, sugar.") }
        LibraryStore(c).add(Uri.fromFile(note), null, "chat")
        val library = Robolectric.buildActivity(LibraryActivity::class.java).setup().get()
        until("the first lines of the document") { draw(library, "gallery-1-library"); texts(library).any { it.startsWith("Apple pie") } }
        assertTrue("recipe.txt" in texts(library))

        Vault.create("abcd1234")
        Vault.add(Files.Picked("garden.png", "image/png", picture), "android")
        val vault = Robolectric.buildActivity(VaultActivity::class.java).setup().get()
        fun pictures(a: Activity) = all(a.window.decorView).filterIsInstance<ImageView>().filter { it.scaleType == ImageView.ScaleType.CENTER_CROP && it.drawable != null }
        until("the picture") { draw(vault, "gallery-2-vault"); pictures(vault).isNotEmpty() }
        assertTrue("a small copy", pictures(vault).first().drawable.intrinsicHeight <= 1200)
        assertTrue("nothing decrypted on the storage", c.cacheDir.walkTopDown().none { it.name == "garden.png" })

        // Touched, it opens here to zoom, not in the phone's gallery; no screenshots of it.
        touch(vault, "garden.png")
        fun viewer() = org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }
        until("the picture full screen") { viewer()?.let { d -> all(d.window!!.decorView).any { it is org.airanis.core.ui.ZoomImageView && it.drawable != null } } == true }
        assertEquals(null, shadowOf(vault).nextStartedActivity)
        assertTrue(viewer()!!.window!!.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
        viewer()!!.dismiss()
        // What this phone cannot draw goes to another app.
        val svg = Files.cached(c, "drawing.svg", "<svg/>".toByteArray())
        var asked = false
        Files.view(vault, svg, "image/svg+xml")
        until("another app") { asked = asked || shadowOf(vault).nextStartedActivity?.action == Intent.ACTION_VIEW; asked }

        // Closed: asks for the code; then a document and a picture for the same message.
        Vault.close()
        val picker = Robolectric.buildActivity(PickFilesActivity::class.java, PickFilesActivity.intent(c, "vault")).setup().get()
        until("the code") { all(picker.window.decorView).any { it is EditText } }
        assertFalse("garden.png" in texts(picker))
        all(picker.window.decorView).filterIsInstance<EditText>().first().setText("abcd1234")
        touch(picker, c.getString(R.string.airanis_vault_open))
        until("the vault's files") { "garden.png" in texts(picker) }
        touch(picker, "garden.png")
        until("its picture") { draw(picker, "gallery-3-pick"); pictures(picker).isNotEmpty() }
        touch(picker, c.getString(R.string.airanis_documents_tab))
        until("the documents") { "recipe.txt" in texts(picker) }
        touch(picker, "recipe.txt")
        touch(picker, c.getString(R.string.airanis_attach_n, 2))
        until("the result") { picker.isFinishing }
        val paths = shadowOf(picker).resultIntent.getStringArrayListExtra(PickFilesActivity.EXTRA_FILES)!!
        assertEquals(listOf("garden.png", "recipe.txt"), paths.map { File(it).name })
        assertTrue(File(paths[0]).readBytes().contentEquals(picture))

        // The chat attaches them, then deletes the copies.
        val chat = Robolectric.buildActivity(MainActivity::class.java, Intent()).setup().get()
        chat.activityResultRegistry.let { registry ->
            val field = org.airanis.core.ui.ChatActivity::class.java.getDeclaredField("pickMine").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST") (field.get(chat) as androidx.activity.result.ActivityResultLauncher<Intent>).launch(PickFilesActivity.intent(c, "vault"))
            val asked = shadowOf(chat).nextStartedActivityForResult
            assertEquals(PickFilesActivity::class.java.name, asked.intent.component!!.className)
            registry.dispatchResult(asked.requestCode, Activity.RESULT_OK, Intent().putStringArrayListExtra(PickFilesActivity.EXTRA_FILES, paths))
        }
        until("attached") { texts(chat).any { "recipe.txt" in it && it.contains("1") } && paths.none { File(it).exists() } }
        draw(chat, "gallery-4-chat")
    }

    @Test fun theMenuAttachesInsteadOfAdding() {
        for (local in listOf(true, false)) {
            Airanis.reconfigure(Airanis.config.copy(local = local)); menus()
            val actions = Menus.sections(c, "composer").flatMap { it.items }.map { it.action }
            assertTrue(actions.toString(), actions.containsAll(listOf("from_library", "from_vault")) && "add_to_library" !in actions)
        }
    }
}
