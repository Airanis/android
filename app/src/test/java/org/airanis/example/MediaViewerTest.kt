package org.airanis.example

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import androidx.viewpager2.widget.ViewPager2
import org.airanis.core.Airanis
import org.airanis.core.Conversation
import org.airanis.core.ConversationStore
import org.airanis.core.Creation
import org.airanis.core.CreationStore
import org.airanis.core.Files
import org.airanis.core.LibraryStore
import org.airanis.core.Menus
import org.airanis.core.Message
import org.airanis.core.R
import org.airanis.core.Vault
import org.airanis.core.Widget
import org.airanis.core.ui.ChatActivity
import org.airanis.core.ui.CreationsActivity
import org.airanis.core.ui.LibraryActivity
import org.airanis.core.ui.MediaViewer
import org.airanis.core.ui.ShareActivity
import org.airanis.core.ui.VaultActivity
import org.airanis.core.ui.ZoomImageView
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration

/** Going from one file to the next, several files at once, creations hidden until asked for. With SHOTS_DIR, screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class MediaViewerTest {
    private val c get() = ApplicationProvider.getApplicationContext<Context>()
    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    private fun until(what: String, ok: () -> Boolean) { repeat(150) { idle(); if (ok()) return; Thread.sleep(40) }; throw AssertionError("never: $what") }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun shown(v: View): Boolean = v.visibility == View.VISIBLE && (v.parent as? View)?.let { shown(it) } != false
    private fun views(root: View) = all(root).filter { shown(it) }
    private fun texts(root: View) = views(root).filterIsInstance<TextView>().map { it.text.toString() }
    private fun of(a: Activity) = a.window.decorView
    private fun press(root: View, text: String, long: Boolean = false) {
        var v: View? = views(root).filterIsInstance<TextView>().first { it.text.toString() == text }
        while (v != null && !(if (long) v.isLongClickable else v.hasOnClickListeners())) v = v.parent as? View
        if (long) v!!.performLongClick() else v!!.performClick()
    }
    private fun button(root: View, label: Int) = views(root).first { it.contentDescription == c.getString(label) && it.hasOnClickListeners() }.performClick()
    private fun viewer() = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing && it !is AlertDialog }?.window?.decorView
    private fun pager() = all(viewer()!!).filterIsInstance<ViewPager2>().first()
    private fun draw(v: View, name: String) {
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2340, View.MeasureSpec.EXACTLY)); v.layout(0, 0, 1080, 2340)
        val dir = System.getenv("SHOTS_DIR").orEmpty().ifBlank { return }
        val b = Bitmap.createBitmap(1080, 2340, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File(dir).mkdirs(); File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun picture(color: Int) = ByteArrayOutputStream().also { o -> Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, o) }.toByteArray()
    private fun menus() = Menus::class.java.getDeclaredField("cached").apply { isAccessible = true }.set(Menus, null)
    private fun local(on: Boolean) { Airanis.reconfigure(Airanis.config.copy(local = on)); menus() }

    @Before fun before() { FakeKeyStore.install(); forgetFileProvider(); local(true) }
    @After fun after() { ShadowDialog.getLatestDialog()?.dismiss(); runCatching { Vault.close() }; local(false) }

    @Test fun fromOneFileOfTheChatToTheNext() {
        val one = File(c.cacheDir, "one.png").apply { writeBytes(picture(Color.RED)) }; val two = File(c.cacheDir, "two.png").apply { writeBytes(picture(Color.BLUE)) }
        val drawn = "data:image/png;base64," + android.util.Base64.encodeToString(picture(Color.GREEN), android.util.Base64.NO_WRAP)
        val gallery = Widget("w", "gallery", "", JSONObject().put("items", JSONArray().put(JSONObject().put("image", drawn).put("title", "Green")).put(JSONObject().put("image", drawn).put("prompt", "Ask"))))
        val conv = Conversation(title = "Pictures", messages = listOf(
            Message("user", "Look", files = listOf("plan.docx"), documents = "<document name=\"plan.docx\">\nThe plan\n</document>\n\n<document name=\"more.pdf\">\nMore\n</document>", media = listOf(one.path)),
            Message("assistant", "Here", widgets = listOf(gallery)), Message("user", "And", media = listOf(two.path, "/gone.png"))))
        ConversationStore(c).save(conv)
        val chat = Robolectric.buildActivity(MainActivity::class.java, Intent().putExtra(ChatActivity.EXTRA_CONVERSATION, conv.id)).setup().get()
        until("the conversation") { "Here" in texts(of(chat)) }
        assertEquals(listOf(one.path, "sent:0:0", "sent:0:1", drawn, two.path), chat.mediaPages().map { it.key })

        assertTrue(MediaViewer.openIn(chat, drawn))
        until("the picture") { idle(); viewer()?.let { d -> "2 / 3" in texts(d) && all(d).any { it is ZoomImageView && it.drawable != null } } == true }
        draw(viewer()!!, "viewer-1-chat")
        pager().setCurrentItem(2, false); until("the next one, sent later") { "3 / 3" in texts(viewer()!!) }
        pager().setCurrentItem(0, false); until("the first") { "1 / 3" in texts(viewer()!!) }
        button(viewer()!!, R.string.airanis_close); until("closed") { viewer() == null }

        // The documents of a message: touched, read here, one after the other.
        press(of(chat), texts(of(chat)).first { "plan.docx" in it })
        until("the document") { viewer()?.let { d -> texts(d).containsAll(listOf("1 / 2", "The plan")) } == true }
        pager().setCurrentItem(1, false); until("the other one") { texts(viewer()!!).containsAll(listOf("2 / 2", "More")) }
        assertFalse(MediaViewer.openIn(chat, "nothing"))
    }

    @Test fun severalPicturesOfAGridChosen() {
        fun drawn(color: Int) = "data:image/png;base64," + android.util.Base64.encodeToString(picture(color), android.util.Base64.NO_WRAP)
        fun item(title: String, color: Int) = JSONObject().put("image", drawn(color)).put("title", title)
        val gallery = Widget("w", "gallery", "", JSONObject().put("items", JSONArray().put(item("Red", Color.RED)).put(item("Green", Color.GREEN)).put(item("Blue", Color.BLUE)).put(item("Ask", Color.GRAY).put("prompt", "Ask"))))
        val conv = Conversation(title = "Grid", messages = listOf(Message("user", "Look"), Message("assistant", "Here", widgets = listOf(gallery))))
        ConversationStore(c).save(conv)
        val chat = Robolectric.buildActivity(MainActivity::class.java, Intent().putExtra(ChatActivity.EXTRA_CONVERSATION, conv.id)).setup().get()
        until("the grid") { "Blue" in texts(of(chat)) }
        fun count(n: Int) = c.resources.getQuantityString(R.plurals.airanis_selected, n, n)

        press(of(chat), "Red", long = true); until("one chosen") { count(1) in texts(of(chat)) }
        press(of(chat), "Blue"); assertTrue(count(2) in texts(of(chat))); assertEquals(null, viewer())      // chosen, not opened
        press(of(chat), "Red"); assertTrue(count(1) in texts(of(chat))); press(of(chat), "Red")
        draw(of(chat), "viewer-4-grid")
        shadowOf(chat).clearNextStartedActivities()
        views(of(chat)).last { it.contentDescription == c.getString(R.string.airanis_select_send) && it.hasOnClickListeners() }.performClick()       // the bar's, not the message's
        var sent: Intent? = null; until("both sent") { sent = shadowOf(chat).nextStartedActivity; sent != null }
        val inner = if (sent!!.action == Intent.ACTION_CHOOSER) sent!!.getParcelableExtra(Intent.EXTRA_INTENT)!! else sent!!
        assertEquals(Intent.ACTION_SEND_MULTIPLE, inner.action)
        assertEquals(2, inner.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)!!.size)
        until("over") { texts(of(chat)).none { it == count(2) } }

        press(of(chat), "Green", long = true); chat.onBackPressedDispatcher.onBackPressed(); idle()
        assertTrue(count(1) !in texts(of(chat))); assertFalse(chat.isFinishing)
        press(of(chat), "Green"); until("a touch opens again") { viewer() != null }
    }

    private fun touch(v: View, vararg at: Pair<Float, Float>) {
        val down = android.os.SystemClock.uptimeMillis()
        fun send(kind: Int, p: Pair<Float, Float>) = android.view.MotionEvent.obtain(down, down + 10, kind, p.first, p.second, 0).let { v.dispatchTouchEvent(it); it.recycle() }
        send(android.view.MotionEvent.ACTION_DOWN, at.first()); at.drop(1).forEach { send(android.view.MotionEvent.ACTION_MOVE, it) }; send(android.view.MotionEvent.ACTION_UP, at.last())
    }

    @Test fun aPartOfAPictureHighlighted() {
        local(false)
        val conv = Conversation(title = "Part", messages = listOf(Message("user", "Look", media = listOf(File(c.cacheDir, "part.png").apply { writeBytes(picture(Color.BLUE)) }.path)), Message("assistant", "Here")))
        ConversationStore(c).save(conv)
        val chat = Robolectric.buildActivity(MainActivity::class.java, Intent().putExtra(ChatActivity.EXTRA_CONVERSATION, conv.id)).setup().get()
        until("the conversation") { "Here" in texts(of(chat)) }
        assertTrue(MediaViewer.openIn(chat, conv.messages[0].media[0])); until("the viewer") { viewer() != null }
        button(viewer()!!, R.string.airanis_zone_title)
        fun paper() = viewer()?.let { d -> all(d).firstOrNull { it.contentDescription == c.getString(R.string.airanis_zone_title) && !it.hasOnClickListeners() && it.javaClass.simpleName == "ZoneView" } }
        until("the editor") { paper() != null }; draw(viewer()!!, "zone-0"); repeat(10) { idle(); Thread.sleep(20) }
        fun enabled(label: Int) = all(viewer()!!).first { it.contentDescription == c.getString(label) && it.hasOnClickListeners() }.isEnabled
        val v = paper()!!; val x = v.width / 4f; val y = v.height / 2f
        assertFalse(enabled(R.string.airanis_zone_undo))
        until("the picture") { touch(v, x to y, x + 30 to y); enabled(R.string.airanis_zone_undo) }
        button(viewer()!!, R.string.airanis_zone_undo); assertFalse(enabled(R.string.airanis_zone_undo)); assertTrue(enabled(R.string.airanis_zone_redo))
        button(viewer()!!, R.string.airanis_zone_redo); button(viewer()!!, R.string.airanis_zone_clear); assertFalse(enabled(R.string.airanis_zone_clear))
        // Circled: what is inside counts.
        touch(v, *(0 until 24).map { (x + 150 * Math.cos(it * Math.PI / 12)).toFloat() to (y + 150 * Math.sin(it * Math.PI / 12)).toFloat() }.toTypedArray())
        draw(viewer()!!, "zone-1")
        press(viewer()!!, c.getString(android.R.string.ok))
        val field = { all(of(chat)).filterIsInstance<android.widget.EditText>().first { it.hint == c.getString(R.string.airanis_zone_say) } }
        until("with the message") { viewer() == null && runCatching { field() }.isSuccess }
        draw(of(chat), "zone-2")
        val h = ChatActivity::class.java.getDeclaredField("pendingZone").apply { isAccessible = true }.get(chat) as org.airanis.core.ui.Highlighted
        fun bitmap(s: String) = android.util.Base64.decode(s, android.util.Base64.NO_WRAP).let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
        val mask = bitmap(h.zone.mask); assertEquals(600 to 400, mask.width to mask.height)
        assertEquals(Color.WHITE, mask.getPixel(150, 200)); assertEquals(Color.BLACK, mask.getPixel(450, 200)); assertEquals(Color.BLACK, mask.getPixel(5, 5))
        assertEquals(600, bitmap(h.image).width); assertTrue(Color.red(bitmap(h.zone.view).getPixel(150, 200)) > 50)
        // The photo waiting carries the same button; a touch on it takes everything off.
        assertTrue(views(of(chat)).any { it.contentDescription == c.getString(R.string.airanis_zone_title) })
        assertEquals(h.zone, org.airanis.core.Zone.from(h.zone.toJson()))
    }

    private fun serie() = listOf("0.2" to Color.RED, "0.5" to Color.GREEN, "0.8" to Color.BLUE).map { (v, _) ->
        Creation("s$v", "strength $v", "$v.png", "image/png", 1, "a$v", "", "studio", 1, series = JSONObject().put("id", "serie").put("name", "strength").put("label", v)) }
    private val alone = Creation("x", "Alone", "x.png", "image/png", 1, "ax", "", "studio", 1)

    @Test fun aSeriesIsOnePictureWithASlider() {
        val colors = mapOf("a0.2" to Color.RED, "a0.5" to Color.GREEN, "a0.8" to Color.BLUE, "ax" to Color.GRAY)
        val chosen = mutableListOf<String>()
        val a = Robolectric.buildActivity(CreationsActivity::class.java).setup().get()
        val adapter = org.airanis.core.ui.MessageAdapter({}, thumbnail = { k, v -> v.setImageBitmap(Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(colors.getValue(k.attachment)) }) }, onChoose = { chosen += it.id })
        adapter.messages = listOf(Message("assistant", "Here", creations = serie() + alone))
        val list = androidx.recyclerview.widget.RecyclerView(a).apply { layoutManager = androidx.recyclerview.widget.LinearLayoutManager(a); this.adapter = adapter }
        a.setContentView(list); draw(of(a), "series-1"); idle()
        val bar = { views(list).filterIsInstance<android.widget.SeekBar>().single() }
        fun pictures() = views(list).filterIsInstance<android.widget.ImageView>().mapNotNull { it.contentDescription?.toString() }.filter { it == "Alone" || it.startsWith("strength") }
        assertEquals(listOf("strength 0.8", "Alone"), pictures()); assertTrue("strength 0.8" in texts(list))
        bar().progress = 1; assertEquals(listOf("strength 0.5", "Alone"), pictures()); assertTrue("strength 0.5" in texts(list))
        adapter.notifyDataSetChanged(); draw(of(a), "series-2"); idle(); assertEquals("left where it was", 1, bar().progress)
        press(list, c.getString(R.string.airanis_series_keep)); assertEquals(listOf("s0.5"), chosen)
        adapter.busy = true; adapter.notifyDataSetChanged(); draw(of(a), "series-3"); idle(); assertFalse(c.getString(R.string.airanis_series_keep) in texts(list))
    }

    @Test fun onePictureOfASeriesKept() {
        val conv = Conversation(title = "Series", messages = listOf(Message("user", "Go"), Message("assistant", "Here", creations = serie() + alone)))
        ConversationStore(c).save(conv)
        val chat = Robolectric.buildActivity(MainActivity::class.java, Intent().putExtra(ChatActivity.EXTRA_CONVERSATION, conv.id)).setup().get()
        until("the slider") { views(of(chat)).any { it is android.widget.SeekBar } }
        views(of(chat)).filterIsInstance<android.widget.SeekBar>().first().progress = 0
        press(of(chat), c.getString(R.string.airanis_series_keep))
        until("one left") { views(of(chat)).none { it is android.widget.SeekBar } }
        val left = ConversationStore(c).get(conv.id)!!.messages[1].creations
        assertEquals(listOf("s0.2", "x"), left.map { it.id }); assertEquals("", left[0].seriesId)
    }

    @Test fun aCreationAskedAgainInANewChat() {
        val recipe = JSONObject().put("group", "studio").put("tool", "draw").put("args", JSONObject().put("size", 2)).put("said", "A lamp")
        for (temporary in listOf(false, true)) {
            val conv = Conversation(title = "Again $temporary", temporary = temporary, messages = listOf(Message("user", "Go"), Message("assistant", "Here", creations = listOf(alone.copy(recipe = recipe), alone.copy(id = "y", attachment = "ay")))))
            ConversationStore(c).save(conv)
            val chat = Robolectric.buildActivity(MainActivity::class.java, Intent().putExtra(ChatActivity.EXTRA_CONVERSATION, conv.id)).setup().get()
            if (temporary && chat.mediaPages().isEmpty()) continue                 // a temporary chat is never stored
            until("the conversation") { "Here" in texts(of(chat)) }
            assertTrue(MediaViewer.openIn(chat, "ay")); until("the viewer") { viewer()?.let { d -> "2 / 2" in texts(d) } == true }
            assertTrue("no recipe, no button", views(viewer()!!).none { it.contentDescription == c.getString(R.string.airanis_redo_chat) })
            pager().setCurrentItem(0, false); until("the first") { "1 / 2" in texts(viewer()!!) }; draw(viewer()!!, "viewer-7-again")
            button(viewer()!!, R.string.airanis_redo_chat); until("closed") { viewer() == null }
            val i = shadowOf(chat).nextStartedActivity
            assertEquals("A lamp\n(studio.draw {\"size\":2})", i.getStringExtra(ChatActivity.EXTRA_PROMPT)); assertEquals(temporary, i.getBooleanExtra(ChatActivity.EXTRA_TEMPORARY, false))
        }
    }

    @Test fun severalFilesOfTheVault() {
        Vault.create("abcd1234")
        for ((n, color) in listOf("a.png" to Color.RED, "b.png" to Color.GREEN, "c.png" to Color.BLUE)) Vault.add(Files.Picked(n, "image/png", picture(color)), "android")
        val vault = Robolectric.buildActivity(VaultActivity::class.java).setup().get(); val v = of(vault)
        until("the files") { texts(v).containsAll(listOf("a.png", "b.png", "c.png")) }
        press(v, "b.png"); until("among the others") { viewer()?.let { d -> texts(d).any { it == "2 / 3" } } == true }
        assertTrue(ShadowDialog.getLatestDialog().window!!.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
        assertTrue("nothing decrypted on the storage", c.cacheDir.walkTopDown().none { it.isFile && it.name in setOf("a.png", "b.png", "c.png") })
        ShadowDialog.getLatestDialog().dismiss(); idle()

        press(v, "a.png", long = true); press(v, "c.png"); idle(); draw(v, "viewer-2-chosen")
        assertTrue(c.resources.getQuantityString(R.plurals.airanis_selected, 2, 2) in texts(v)); assertEquals("a touch chooses, it opens nothing", null, viewer())
        vault.onBackPressedDispatcher.onBackPressed(); idle()
        assertFalse(vault.isFinishing); assertFalse(c.getString(R.string.airanis_select_send) in texts(v))

        button(v, R.string.airanis_select); press(v, c.getString(R.string.airanis_select_all)); press(v, "b.png")
        press(v, c.getString(R.string.airanis_select_attach))
        var sent: Intent? = null
        until("the choice of a chat") { sent = sent ?: shadowOf(vault).nextStartedActivity; sent != null }
        assertEquals(ShareActivity::class.java.name, sent!!.component!!.className)
        @Suppress("DEPRECATION") assertEquals(2, sent!!.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)!!.size)

        press(v, "a.png", long = true); press(v, "b.png"); press(v, c.getString(R.string.airanis_delete)); idle()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        until("one left") { texts(v).let { "c.png" in it && "a.png" !in it && "b.png" !in it } }
        assertEquals(listOf("c.png"), Vault.list().map { it.name })
    }

    @Test fun severalDocumentsAsAList() {
        for (n in listOf("x.txt", "y.txt")) LibraryStore(c).add(Uri.fromFile(File(c.cacheDir, n).apply { writeText("Text of $n") }), null, "chat")
        c.getSharedPreferences("airanis_look", 0).edit().putBoolean("files_as_list", true).commit()
        val library = Robolectric.buildActivity(LibraryActivity::class.java).setup().get(); val v = of(library)
        until("the documents") { texts(v).containsAll(listOf("x.txt", "y.txt")) }
        press(v, "x.txt"); until("its text") { viewer()?.let { d -> "Text of x.txt" in texts(d) } == true }
        ShadowDialog.getLatestDialog().dismiss(); idle()
        press(v, "x.txt", long = true); press(v, "y.txt"); draw(v, "viewer-3-list"); press(v, c.getString(R.string.airanis_delete)); idle()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        until("gone") { LibraryStore(c).everything().isEmpty() }
    }

    @Test fun creationsOfADiscreetToolAreAskedFor() {
        local(false)
        c.getSharedPreferences("airanis_discreet", 0).edit().putStringSet("groups", setOf("studio")).commit()
        fun made(id: String, group: String) = CreationStore(c).save(Creation(id, "$id.png", "$id.png", "image/png", 5, "att-$id", "", group, 1L, JSONObject().put("group", group)).toJson())
        made("garden", "images"); made("secret", "studio")
        val controller = Robolectric.buildActivity(CreationsActivity::class.java).setup(); val v = of(controller.get())
        until("the ordinary one") { "garden.png" in texts(v) }
        assertFalse("secret.png" in texts(v)); draw(v, "viewer-4-hidden")
        button(v, R.string.airanis_discreet_show); idle(); assertTrue("secret.png" in texts(v)); draw(v, "viewer-5-shown")
        controller.pause().stop(); controller.start().resume(); idle()
        assertFalse("left, then back: hidden again", "secret.png" in texts(v))
        val narrow = Robolectric.buildActivity(VaultActivity::class.java).setup().get(); draw(of(narrow), "viewer-6-tabs")
        val tab = all(of(narrow)).first { it is TextView && it.isSelected }
        assertTrue("the current tab is in view", tab.getGlobalVisibleRect(android.graphics.Rect()) && tab.right - (tab.parent.parent as View).scrollX <= (tab.parent.parent as View).width)
        CreationStore(c).delete("secret"); controller.pause().resume(); idle()
        assertTrue("nothing hidden: no button", views(v).none { it.contentDescription == c.getString(R.string.airanis_discreet_show) })
    }
}
