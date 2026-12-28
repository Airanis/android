package org.airanis.example

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.airanis.core.Airanis
import org.airanis.core.Gateway
import org.airanis.core.PictureCollections
import org.airanis.core.R
import org.airanis.core.ui.CatalogueActivity
import org.airanis.core.ui.CollectionActivity
import org.airanis.core.ui.CollectionsActivity
import org.airanis.core.ui.LibraryActivity
import org.airanis.core.ui.MediaPage
import org.airanis.core.ui.MediaViewer
import org.airanis.core.ui.PickFilesActivity
import org.json.JSONArray
import org.json.JSONObject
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration

/** Collections of pictures of a tool server: the tab, the viewer's button, captions, the server's own button and its work.
 *  The server is played here, behind the app's own HTTP client. With SHOTS_DIR, screenshots too. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class CollectionsTest {
    private val c get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val before = Airanis.config
    private val asked = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())
    private val captions = linkedMapOf("p1.png" to "")
    private var gone = false                   // a server without collections
    private var titled = false; @Volatile private var mine = false                 // sorted by their server
    private var fixed = false                  // one more server, which fills its own
    private var opens = "/api/house/open"
    private var closed = false                 // opened by a passphrase
    private var adding = 0                     // looks left while the server of the fixed ones adds something
    private var looks = -1                     // at the work in progress; -1: none started
    private val picture by lazy { ByteArrayOutputStream().also { o -> Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(50, 160, 120)) }.compress(Bitmap.CompressFormat.PNG, 100, o) }.toByteArray() }

    private fun answer(path: String, body: String): Any? = when {
        path == "/api/house/open" -> if ("right" in body) { closed = false; "{}" } else null
        "/collections" !in path || gone -> null
        path.endsWith("/collections/frame") && closed -> """{"ready":false,"message":"It is closed","items":[],"unlock":{"path":"$opens","label":"The word"}}"""
        path.endsWith("/collections") && fixed -> """{"items":[{"group":"frame","label":"Albums"},{"group":"models","label":"Models","fixed":true}]}"""
        path.endsWith("/collections/models") -> """{"open":"Second","items":[{"name":"First","count":0},{"name":"Second","count":2}]}"""
        path.endsWith("/models/show") && adding > 0 && "Second" in body -> { val on = --adding > 0
            JSONObject().put("items", JSONArray("[{\"id\":\"lamp\",\"caption\":\"Old Lamp\"}" + (if (on) "]" else ",{\"id\":\"sea\",\"caption\":\"Sea Style\"}]")))
                .put("jobs", JSONArray().put(JSONObject().put("id", "a").put("label", "Adding Sea").put("state", if (on) "running" else "done").put("detail", if (on) "10 of 40 MB" else "Added").put("progress", 25))).toString() }
        path.endsWith("/models/show") && titled -> """{"items":[{"id":"lamp","caption":"Old Lamp","section":"Light"},{"id":"neon","caption":"Neon","section":"Light"},{"id":"sea","caption":"Sea Style","section":"Sea"}]}"""
        path.endsWith("/models/show") -> if ("Second" in body) """{"items":[{"id":"lamp","caption":"Old Lamp"},{"id":"sea","caption":"Sea Style"}]}""" else """{"items":[],"message":"None of these yet"}"""
        path.endsWith("/models/about") -> """{"title":"Old Lamp","text":"**Words**: lamp","link":"https://example.org/1","link_label":"Its site","items":[{"id":"lamp:0","caption":"1","text":"An old lamp on a table","text_label":"Prompt","note":"Not: rain"}],"items_label":"Made with it","made":{"label":"Yours","empty":"None of yours","items":[${if (mine) """{"id":"k1","title":"My lamp","filename":"my.png","type":"image/png","attachment":"k1","createdAt":1}""" else ""}]},"actions":[{"id":"keep:lamp","label":"Keep","icon":"pin"},{"id":"drop:lamp","label":"Throw away","button":"Yes","hint":"Gone for good.","icon":"delete","danger":true}]}"""
        path.endsWith("/collections") -> """{"items":[{"group":"frame","label":"Albums"}]}"""
        path.endsWith("/collections/frame") -> """{"ready":true,"items":[{"name":"Sea","count":${captions.size}}]}"""
        path.endsWith("/show") -> {
            if (looks >= 0) looks++
            if (looks > 1) captions.keys.toList().forEach { k -> if (captions[k] == "") captions[k] = "Written by the server" }
            JSONObject().put("items", JSONArray(captions.map { JSONObject().put("id", it.key).put("caption", it.value) }))
                .put("actions", JSONArray("""[{"id":"all","label":"Caption everything","button":"Go","fields":[{"id":"words","label":"Words","type":"text","value":""},{"id":"n","label":"How many","type":"number","value":3},
                    {"id":"place","label":"Where","type":"choice","value":"end","options":[{"id":"start","label":"Before"},{"id":"end","label":"After"}]},{"id":"sure","label":"Again","type":"bool","value":true}]},
                    {"id":"rename","label":"Rename","button":"New name","fields":[]},{"id":"erase","label":"Erase","button":"For good","danger":true,"fields":[]}]"""))
                .put("jobs", if (looks < 0) JSONArray() else JSONArray("""[{"id":"j","label":"Captions","state":"${if (looks > 1) "done" else "running"}","detail":"1 of 2","progress":${if (looks > 1) "null" else "40"},"stop":${looks <= 1}}]""")).toString()
        }
        path.endsWith("/file") -> picture
        path.endsWith("/describe") -> """{"text":"A plain square"}"""
        path.endsWith("/caption") -> { JSONObject(body).let { captions[it.getString("id")] = it.getString("text") }; "{}" }
        path.endsWith("/add") -> { captions["p${captions.size + 1}.png"] = ""; """{"name":"Sea","count":${captions.size}}""" }
        path.endsWith("/action") && "rename" in body -> """{"message":"Renamed","name":"Lake"}"""
        path.endsWith("/action") && "erase" in body -> """{"message":"Erased","name":""}"""
        path.endsWith("/action") -> { looks = 0; """{"message":"On its way"}""" }
        else -> "{}"
    }

    @Before fun server() {
        FakeKeyStore.install(); forgetFileProvider()
        Airanis.reconfigure(before.copy(gatewayUrl = "https://stand.invalid", local = false))
        val client = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            val body = r.body?.let { b -> Buffer().also { b.writeTo(it) }.readString(Charsets.ISO_8859_1) } ?: r.url.query.orEmpty()
            asked += r.url.encodedPath.substringAfter("/collections") + (r.url.queryParameter("small")?.let { "+small" } ?: "") to body
            val said = answer(r.url.encodedPath, body)
            Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(if (said == null) 404 else 200).message("x")
                .body(if (said is ByteArray) said.toResponseBody("image/png".toMediaType()) else (said ?: "{}").toString().toResponseBody("application/json".toMediaType())).build()
        }.build()
        real = http.get(lazy); http.set(lazy, client)
    }
    @After fun back() { ShadowDialog.getLatestDialog()?.dismiss(); http.set(lazy, real); Airanis.reconfigure(before) }

    // The app's HTTP client, put back afterwards: the other tests share it.
    private val lazy = Gateway::class.java.getDeclaredField("http\$delegate").apply { isAccessible = true }.get(Gateway)
    private val http = lazy.javaClass.getDeclaredField("_value").apply { isAccessible = true }
    private var real: Any? = null

    private fun until(what: String, ok: () -> Boolean) {
        repeat(150) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100)); if (runCatching(ok).getOrDefault(false)) return; Thread.sleep(30) }
        throw AssertionError("never: $what")
    }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }
    private fun texts(a: Activity) = texts(a.window.decorView)
    private fun find(root: View, text: String): View { var v: View? = all(root).firstOrNull { (it as? TextView)?.text?.toString() == text || it.contentDescription?.toString() == text && it.hasOnClickListeners() }
        while (v != null && !v.hasOnClickListeners()) v = v.parent as? View; return v!! }
    private val dialog get() = ShadowDialog.getLatestDialog().window!!.decorView
    private fun shot(v: View, name: String) {
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)); v.layout(0, 0, 1080, 2340)
        v.viewTreeObserver.dispatchOnPreDraw()
        val dir = System.getenv("SHOTS_DIR").orEmpty().ifBlank { return }
        val b = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File(dir).mkdirs(); File(dir, "collections-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun aClosedOneOpensWithItsPassphrase() {
        PictureCollections.refresh(c)
        closed = true
        val a = Robolectric.buildActivity(CollectionsActivity::class.java, Intent(c, CollectionsActivity::class.java).putExtra(CollectionsActivity.EXTRA_GROUP, "frame")).setup().get()
        until("closed, and why") { "It is closed" in texts(a) }
        val field = all(a.window.decorView).filterIsInstance<EditText>().single()
        assertTrue(field.transformationMethod is android.text.method.PasswordTransformationMethod)
        shot(a.window.decorView, "closed")
        field.setText("wrong"); find(a.window.decorView, c.getString(R.string.airanis_vault_open)).performClick()
        until("refused") { asked.any { "wrong" in it.second } && ShadowToast.shownToastCount() > 0 }
        assertTrue(closed)
        // Offered on a phone with a fingerprint; left out here, where no finger answers.
        all(a.window.decorView).filterIsInstance<android.widget.CompoundButton>().single().let { assertTrue(it.isChecked); it.isChecked = false }
        field.setText("right"); find(a.window.decorView, c.getString(R.string.airanis_vault_open)).performClick()
        until("open") { "Sea" in texts(a) }
        // The passphrase went to the gateway's own path, never to the collections' server.
        assertFalse(asked.any { (path, body) -> "right" in body && path != "/api/house/open" })
        a.finish()
    }

    @Test fun attachedToAMessage() {
        fixed = true; closed = true; captions.clear(); captions["lake.png"] = ""       // a name of its own: thumbnails stay in memory from one test to the next
        val a = Robolectric.buildActivity(PickFilesActivity::class.java, PickFilesActivity.intent(c, "documents")).setup().get()
        val root = a.window.decorView
        until("their tabs") { texts(a).containsAll(listOf("Albums", "Models")) }
        find(root, "Albums").performClick(); until("closed, and why") { "It is closed" in texts(a) }
        all(root).filterIsInstance<android.widget.CompoundButton>().single().isChecked = false
        all(root).filterIsInstance<EditText>().single().setText("right"); find(root, c.getString(R.string.airanis_vault_open)).performClick()
        until("the first one, its picture hidden") { "Sea · 1" in texts(a) && "lake.png" in texts(a) }
        shot(root, "attach-hidden"); assertFalse(asked.any { it.first.contains("/file") })
        find(root, c.getString(R.string.airanis_col_show)).performClick()
        until("small copies only") { shot(root, "attach"); asked.any { it.first.endsWith("/file+small") } }
        assertFalse(asked.any { it.first.endsWith("/file") })
        find(root, "lake.png").performClick()
        find(root, "Models").performClick(); until("the one its server names") { "Old Lamp" in texts(a) }
        find(root, "First · 0").performClick(); until("the other") { "None of these yet" in texts(a) }
        find(root, "Albums").performClick(); until("back") { "lake.png" in texts(a) }
        find(root, c.getString(R.string.airanis_attach_n, 1)).performClick(); until("the result") { a.isFinishing }
        val path = shadowOf(a).resultIntent.getStringArrayListExtra(PickFilesActivity.EXTRA_FILES)!!.single()
        assertEquals("lake.png", File(path).name); assertTrue(File(path).readBytes().contentEquals(picture))
    }

    @Test fun thePassphraseOnlyGoesToAPathOfTheGateway() {
        closed = true
        assertEquals("/api/house/open", PictureCollections.names("frame").unlock?.path)
        for (bad in listOf("https://elsewhere.invalid/x", "//elsewhere.invalid/x", "/api/../auth", "/api/x?y=1", "/api", "")) {
            opens = bad
            assertEquals(bad, null, PictureCollections.names("frame").unlock)
        }
    }

    @Test fun aServerWithoutThemShowsNothing() {
        gone = true
        assertFalse(PictureCollections.refresh(c)); assertTrue(PictureCollections.groups(c).isEmpty())
        val a = Robolectric.buildActivity(LibraryActivity::class.java).setup().get()
        MediaViewer.show(a, listOf(MediaPage("k", "one.png", "image/png") { picture }), 0)
        until("asked") { asked.size >= 2 }; shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Albums" in texts(a))
        assertTrue(all(dialog).none { it.contentDescription?.startsWith("Add to") == true && it.isShown })
    }

    @Test fun thoseTheirServerFillsAreOnlyLookedAt() {
        fixed = true
        val library = Robolectric.buildActivity(LibraryActivity::class.java).setup().get()
        until("the tab") { "Models" in texts(library) }
        assertEquals("nothing is put in them", "Add to Albums", PictureCollections.addLabel(c))
        find(library.window.decorView, "Models").performClick()
        val open = shadowOf(library).nextStartedActivity
        assertEquals(CatalogueActivity::class.java.name, open.component!!.className)
        val screen = Robolectric.buildActivity(CatalogueActivity::class.java, open).setup(); val a = screen.get(); val root = a.window.decorView
        // The one it names at once, hidden and not read; the other a touch away.
        until("its pictures") { shot(root, "10-fixed"); "Old Lamp" in texts(a) && "Sea Style" in texts(a) }
        assertTrue("read while hidden", asked.none { "/file" in it.first })
        find(root, "First · 0").performClick(); until("the other") { "None of these yet" in texts(a) }; shot(root, "11-other")
        find(root, "Second · 2").performClick(); until("back") { "Old Lamp" in texts(a) }
        // The button at the end of the tabs asks the server again.
        asked.clear(); find(root, "Refresh").performClick()
        until("asked again") { asked.any { it.first == "/models" || it.first.startsWith("/models/show") } && "Old Lamp" in texts(a) }
        // A touch opens its page, its pictures hidden there too, then shown with the rest.
        find(root, "Old Lamp").performClick(); until("its page") { "Words: lamp" in texts(dialog) }; val page = dialog; shot(page, "12-page")
        assertTrue("Its site" in texts(page)); assertTrue("still nothing read", asked.none { "/file" in it.first })
        find(page, "Show the pictures").performClick()
        until("shown") { shot(page, "13-page"); shot(root, "14-shown"); asked.any { it.first == "/models/file+small" && "lamp%3A0" in it.second || "lamp:0" in it.second } && "Hide them again" in texts(page) }
        assertTrue("Made with it" in texts(page)); assertTrue("Yours" in texts(page) && "None of yours" in texts(page))
        // Full screen: the text that goes with the picture, read and copied from a button at the top.
        val words = PictureCollections.about("models", "Second", "lamp").items.first().words
        assertEquals(PictureCollections.Words("Prompt", "An old lamp on a table", "Not: rain"), words)
        MediaViewer.show(a, listOf(MediaPage("w", "one.png", "image/png", words = words) { picture }, MediaPage("n", "two.png", "image/png") { picture }), 0)
        val viewer = ShadowDialog.getLatestDialog(); val full = dialog; until("its button") { find(full, "Prompt").visibility == View.VISIBLE }; shot(full, "13b-full")
        find(full, "Prompt").performClick(); until("its text") { "An old lamp on a table" in texts(dialog) && "Not: rain" in texts(dialog) }; shot(dialog, "13c-words")
        find(dialog, "Copy").performClick()
        assertEquals("An old lamp on a table", a.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()); viewer.dismiss()
        // The server's buttons: one runs at once and the page comes back, the other asks first.
        mine = true            // meanwhile, something was made with it: last on the page
        find(page, "Keep").performClick(); until("kept") { asked.any { it.first == "/models/action" && "keep:lamp" in it.second } && dialog !== page && "Words: lamp" in texts(dialog) }
        shot(dialog, "13d-made"); assertTrue("My lamp" in texts(dialog) && "Yours" in texts(dialog) && "None of yours" !in texts(dialog)); mine = false
        val next = dialog; find(next, "Throw away").performClick(); until("asked first") { "Gone for good." in texts(dialog) }; shot(dialog, "15-danger")
        assertTrue(asked.none { "drop:lamp" in it.second }); find(dialog, "Yes").performClick(); until("thrown") { asked.any { "drop:lamp" in it.second } }
        find(page, "Its site").performClick(); assertEquals("https://example.org/1", shadowOf(a).nextStartedActivity.dataString)
        assertTrue(asked.none { (p, _) -> p.startsWith("/models/") && p.substringAfterLast('/').let { it != "show" && it != "about" && it != "action" && !it.startsWith("file") } })
        ShadowDialog.getLatestDialog().dismiss(); screen.pause().stop()
        assertTrue(all(root).any { it.contentDescription == "Show the pictures" }); a.finish()
    }

    @Test fun aPictureOfTheViewerGoesInOne() {
        val a = Robolectric.buildActivity(LibraryActivity::class.java).setup().get()
        until("the tab") { "Albums" in texts(a) }
        MediaViewer.show(a, listOf(MediaPage("k", "one.png", "image/png") { picture }), 0)
        val viewer = dialog
        until("the button") { find(viewer, "Add to Albums").visibility == View.VISIBLE }; shot(viewer, "1-viewer")
        find(viewer, "Add to Albums").performClick()
        until("the albums") { "Sea" in texts(dialog) }; assertTrue("1 picture" in texts(dialog)); shot(dialog, "2-add")
        find(dialog, "Sea").performClick()
        until("told") { ShadowToast.getTextOfLatestToast() == "1 picture added to Sea." }
        val sent = asked.first { it.first == "/frame/add" }.second
        assertTrue("the picture itself", picture.toString(Charsets.ISO_8859_1) in sent && "filename=\"one.png\"" in sent && "image/png" in sent)
    }

    @Test fun whatTheirServerAddsIsFollowed() {
        fixed = true; adding = 3
        val a = Robolectric.buildActivity(CatalogueActivity::class.java, Intent(c, CatalogueActivity::class.java).putExtra(CollectionsActivity.EXTRA_GROUP, "models")).setup().get()
        until("its work") { "Adding Sea" in texts(a) && "10 of 40 MB" in texts(a) }; shot(a.window.decorView, "16-adding"); assertFalse("Sea Style" in texts(a))
        until("over, and there") { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5)); "Sea Style" in texts(a) && texts(a).any { "Added" in it } }; shot(a.window.decorView, "17-added")
        val before = asked.size; shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(20)); assertEquals("no more looks", before, asked.size); a.finish()
    }

    @Test fun thoseSortedAreFoldedUnderTheirTitles() {
        fixed = true; titled = true
        fun screen() = Robolectric.buildActivity(CatalogueActivity::class.java, Intent(c, CatalogueActivity::class.java).putExtra(CollectionsActivity.EXTRA_GROUP, "models")).setup().get()
        val a = screen(); val root = a.window.decorView
        until("the titles") { "Light · 2" in texts(a) && "Sea · 1" in texts(a) }; shot(root, "18-folded"); assertFalse("Old Lamp" in texts(a))
        find(root, "Light · 2").performClick(); until("unfolded") { "Old Lamp" in texts(a) && "Neon" in texts(a) }; shot(root, "19-unfolded"); assertFalse("Sea Style" in texts(a))
        assertTrue(all(root).any { it.contentDescription == "Fold Light · 2" }); a.finish()
        val b = screen(); until("as it was left") { "Old Lamp" in texts(b) && "Sea Style" !in texts(b) }
        find(b.window.decorView, "Light · 2").performClick(); until("folded") { "Old Lamp" !in texts(b) }; b.finish()
    }

    @Test fun everyTabCanBeAskedAgain() {
        for (screen in listOf(LibraryActivity::class.java, org.airanis.core.ui.CapturesActivity::class.java, org.airanis.core.ui.CreationsActivity::class.java,
            org.airanis.core.ui.VaultActivity::class.java, CollectionsActivity::class.java)) {
            val a = Robolectric.buildActivity(screen, Intent(c, screen).putExtra(CollectionsActivity.EXTRA_GROUP, "frame")).setup().get()
            val button = all(a.window.decorView).single { it.contentDescription == "Refresh" }
            assertTrue(screen.simpleName, button.isShown); button.performClick(); shadowOf(Looper.getMainLooper()).idle(); a.finish()
        }
    }

    @Test fun oneOfThem() {
        val list = Robolectric.buildActivity(CollectionsActivity::class.java, Intent(c, CollectionsActivity::class.java).putExtra(CollectionsActivity.EXTRA_GROUP, "frame")).setup().get()
        until("its name") { "Sea" in texts(list) }; shot(list.window.decorView, "3-names")
        find(list.window.decorView, "Sea").performClick()
        val open = shadowOf(list).nextStartedActivity
        val screen = Robolectric.buildActivity(CollectionActivity::class.java, open).setup(); val a = screen.get()
        // Hidden, and not even read, until the eye; a touch opens that one alone; hidden again once the screen is left.
        until("the captions") { shot(a.window.decorView, "4-hidden"); "No caption" in texts(a) }
        repeat(5) { shot(a.window.decorView, "4-hidden"); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)); Thread.sleep(30) }
        assertTrue("read while hidden", asked.none { "/file" in it.first })
        find(a.window.decorView, "No caption").performClick()
        until("that one alone") { asked.any { it.first == "/frame/file" } }; ShadowDialog.getLatestDialog().dismiss(); asked.clear()
        find(a.window.decorView, "Show the pictures").performClick()
        until("the picture") { shot(a.window.decorView, "4-pictures"); "No caption" in texts(a) && asked.any { it.first == "/frame/file+small" } }
        assertTrue("small copies only", asked.none { it.first == "/frame/file" })

        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(all(a.window.decorView).any { it.contentDescription == "Hide them again" })
        screen.pause().stop()
        assertTrue(all(a.window.decorView).any { it.contentDescription == "Show the pictures" })
        screen.start().resume()

        // A long press: its caption, proposed by the model, kept once accepted.
        find(a.window.decorView, "No caption").performLongClick(); shadowOf(Looper.getMainLooper()).idle(); shot(dialog, "5-menu")
        find(dialog, "Generate the caption").performClick()
        val field = { all(dialog).filterIsInstance<EditText>().first() }
        until("proposed") { field().text.toString() == "A plain square" }; shot(dialog, "6-caption")
        assertEquals("", captions["p1.png"])
        (ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog).getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        until("kept") { "A plain square" in texts(a) }
        captions["p2.png"] = ""

        // The server's own button, its fields, its work to the end.
        find(a.window.decorView, "Caption everything").performClick(); shadowOf(Looper.getMainLooper()).idle()
        field().setText("blue"); find(dialog, "Before").performClick(); shot(dialog, "7-action")
        find(dialog, "Go").performClick()
        until("sent") { asked.any { it.first == "/frame/action" } }
        val values = JSONObject(asked.first { it.first == "/frame/action" }.second).getJSONObject("values")
        assertEquals("blue", values.getString("words")); assertEquals(3, values.getInt("n")); assertEquals("start", values.getString("place")); assertTrue(values.getBoolean("sure"))
        until("in progress") { "1 of 2" in texts(a) }; shot(a.window.decorView, "8-work")
        until("over, and read again") { "Written by the server" in texts(a) && texts(a).any { it.startsWith("Done") } }
        shot(a.window.decorView, "9-done")

        // Renamed: opened under its new name; erased: back to the names.
        find(a.window.decorView, "Rename").performClick(); shadowOf(Looper.getMainLooper()).idle(); find(dialog, "New name").performClick()
        until("renamed") { a.isFinishing }
        val renamed = shadowOf(a).nextStartedActivity
        assertEquals("Lake", renamed.getStringExtra(CollectionActivity.EXTRA_NAME))
        val b = Robolectric.buildActivity(CollectionActivity::class.java, renamed).setup().get()
        until("open") { "Erase" in texts(b) }
        find(b.window.decorView, "Erase").performClick(); shadowOf(Looper.getMainLooper()).idle(); shot(dialog, "10-erase"); find(dialog, "For good").performClick()
        until("gone") { b.isFinishing }; assertEquals(null, shadowOf(b).nextStartedActivity)
    }
}
