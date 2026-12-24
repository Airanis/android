package org.airanis.example

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Airanis
import org.airanis.core.Conversation
import org.airanis.core.ConversationStore
import org.airanis.core.Gateway
import org.airanis.core.Message
import org.airanis.core.Project
import org.airanis.core.ProjectStore
import org.airanis.core.SharedApp
import org.airanis.core.Sharing
import org.airanis.core.Sharing.Person
import org.airanis.core.TokenVault
import org.airanis.core.Widget
import org.airanis.core.ui.ChatActivity
import org.airanis.core.ui.ProjectActivity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration

/**
 * Shared conversations and mentions. [together] runs the app's screens against the real store: start the store's
 * tools/stand.py, then STAND_URL=http://127.0.0.1:18931 bash gradlew :app:testDebugUnitTest --tests '*SharingTest*'
 * (tools/e2e/sharing.sh does both; SHOTS_DIR=/path for screenshots). Skipped without STAND_URL.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class SharingTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val people = listOf(Person("1", "Anne"), Person("2", "Anne Laure"), Person("3", "Noémie"))

    @Test fun mentions() {
        fun named(t: String) = Sharing.mentioned(t, people).map { it.id }.sorted()
        assertEquals(listOf("2"), named("Ask @Anne Laure"))
        assertEquals(listOf("1", "2"), named("@anne and @ANNE LAURE"))
        assertEquals(emptyList<String>(), named("mail@Anne, @Annette"))
        assertTrue(Sharing.addressed("@Noémie, train or car?", people))
        assertFalse(Sharing.addressed("What does @Noémie think?", people))
        assertEquals(4 to listOf("Noémie"), Sharing.suggestions("Hey @n", people).let { it.first to it.second.map { p -> p.name } })
        assertEquals(listOf("Anne Laure"), Sharing.suggestions("@Anne", people).second.map { it.name })
        assertTrue(Sharing.suggestions("me@n", people).second.isEmpty())
        // Without accents, and by any of the names.
        val more = people + Person("4", "Bastien Kermadec") + Person("group:f", "The Team", listOf("1", "4"))
        fun found(t: String) = Sharing.suggestions(t, more).second.map { it.name }
        assertEquals(listOf("Noémie"), found("@noe")); assertEquals(listOf("Noémie"), found("@noemie")); assertEquals(emptyList<String>(), found("@noémie"))
        assertEquals(listOf("Bastien Kermadec"), found("@ker")); assertEquals(emptyList<String>(), found("@astien"))
        assertEquals(more.size, found("@").size)
        assertEquals(listOf("3"), named("@noemie, train or car?")); assertTrue(Sharing.addressed("@NOEMIE train?", people))
        assertEquals(listOf("4"), Sharing.reach(Sharing.mentioned("Hey @the team", more), "1"))
    }

    @Test fun whatOthersWroteCannotCallTools() {
        val w = Widget("1", "list", "", JSONObject("""{"items":[{"title":"A","open":{"tool":"mail.send"},"menu":[{"tool":"x.y"}]}],"pager":{"tool":"a.b","page":1}}"""))
        assertFalse(Sharing.inert(w).data.toString().contains("tool"))
        assertEquals("A", Sharing.inert(w).data.getJSONArray("items").getJSONObject(0).getString("title"))
        val c = Conversation.from(JSONObject("""{"id":"x","miniapp":{"responder":{"tool":"mail.send"}},"messages":[]}""")).from("noemie", "Noémie").keptAs(5, 6)
        assertFalse(c.extra.has("miniapp"))
        assertTrue(c.isTheirs)
        for (local in listOf("sharedOwner", "sharedOwnerName", "base", "storeVersion")) assertFalse(c.toStore().has(local))
        assertEquals(c.base, Conversation.from(c.toJson()).base)
    }

    // With the store --------------------------------------------------------------------------------------------------

    private val stand = System.getenv("STAND_URL").orEmpty()

    private fun token(user: String, name: String): String {
        fun b(s: String) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())
        return b("""{"alg":"none"}""") + "." + b("""{"sub":"$user","preferred_username":"$user","name":"$name","exp":${System.currentTimeMillis() / 1000 + 9000}}""") + ".x"
    }

    /** Someone on another device. */
    private fun api(user: String, method: String, path: String, body: String? = null): JSONObject {
        val c = URL(stand + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.setRequestProperty("Authorization", "Bearer " + token(user, if (user == "noemie") "Noémie" else user.replaceFirstChar { it.uppercase() }))
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
        return JSONObject(c.inputStream.bufferedReader().readText())
    }

    private fun conversation(user: String, owner: String, id: String) =
        JSONObject(api(user, "GET", if (user == owner) "/api/store/entities/conversation/$id" else "/api/store/shared/$owner/conversation/$id").getString("data"))
    private fun texts(c: JSONObject) = c.getJSONArray("messages").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("content") } }
    private fun asked() = api("noemie", "GET", "/stand/asked").getJSONArray("asked").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    /** This phone signed in as [user] (the session is normally sealed by Android's keystore, absent here). */
    private fun signIn(user: String, name: String) {
        val state = net.openid.appauth.AuthState(net.openid.appauth.AuthorizationServiceConfiguration(
            android.net.Uri.parse(Airanis.config.oidcIssuer + "/a"), android.net.Uri.parse(Airanis.config.oidcIssuer + "/t")))
        val json = JSONObject(state.jsonSerializeString()).put("refreshToken", "r").put("mLastTokenResponse", JSONObject()
            .put("request", JSONObject().put("configuration", JSONObject(state.jsonSerializeString()).getJSONObject("config"))
                .put("clientId", "x").put("grantType", "refresh_token").put("refreshToken", "r").put("additionalParameters", JSONObject()))
            .put("id_token", token(user, name)).put("additionalParameters", JSONObject()))
        @Suppress("UNCHECKED_CAST")
        val opened = TokenVault::class.java.getDeclaredField("opened").apply { isAccessible = true }.get(TokenVault) as MutableMap<String, String>
        opened["kv1:$user"] = json.toString()
        val field = org.airanis.core.Auth::class.java.declaredFields.first { it.name == "KEY_STATE" }.apply { isAccessible = true }
        app.getSharedPreferences("airanis_auth", 0).edit().putString(field.get(null) as String, "kv1:$user").commit()
        assertEquals(name, org.airanis.core.Auth(app).profile?.name)
    }

    /** The app only speaks HTTPS to its server; the stand is plain HTTP on this machine. */
    private fun useStand() {
        Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "https://stand.invalid", oidcIssuer = "https://auth.stand.invalid", local = false))
        val to = URL(stand)
        val client = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            chain.proceed(r.newBuilder().url(r.url.newBuilder().scheme("http").host(to.host).port(to.port).build())
                .header("Authorization", "Bearer " + org.airanis.core.Auth(app).token).build())
        }.build()
        val lazy = Gateway::class.java.getDeclaredField("http\$delegate").apply { isAccessible = true }.get(Gateway)
        lazy.javaClass.getDeclaredField("_value").apply { isAccessible = true }.set(lazy, client)
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(caps).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            if (runCatching(ok).getOrDefault(false)) return
            Thread.sleep(40)
        }
        throw AssertionError("never: $what")
    }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun shown(a: android.app.Activity) = views(a.window.decorView).filterIsInstance<TextView>().filter { it.isShown }.joinToString("\n") { it.text }
    private fun field(a: android.app.Activity) = views(a.window.decorView).filterIsInstance<EditText>().first { it.isShown && it.maxLines == 6 }
    private fun say(a: ChatActivity, text: String) {
        field(a).setText(text)
        val out = ArrayList<View>()
        a.window.decorView.findViewsWithText(out, a.getString(org.airanis.core.R.string.airanis_send), View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        out.first { it.isShown }.performClick()
    }

    private fun snap(v: View, name: String, h: Int = 1900) {
        val dir = System.getenv("SHOTS_DIR").orEmpty().ifBlank { return }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        val w = 1080
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun lay(a: android.app.Activity) = a.window.decorView.let { it.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1900, View.MeasureSpec.EXACTLY)); it.layout(0, 0, 1080, 1900) }

    private fun chat(id: String? = null, project: String? = null): ActivityController<MainActivity> = Robolectric.buildActivity(MainActivity::class.java,
        Intent(app, MainActivity::class.java).putExtra(ChatActivity.EXTRA_CONVERSATION, id).putExtra(ChatActivity.EXTRA_PROJECT, project)).setup()

    @Test fun together() {
        assumeTrue(stand.isNotBlank())
        useStand()
        for (u in listOf("noemie", "bastien", "capucine")) api(u, "GET", "/api/store/spaces")       // they exist
        val before = asked().size

        // Noémie, on this phone, asks alone, then shares.
        signIn("noemie", "Noémie")
        Sharing.refresh(app)
        assertEquals("noemie", Sharing.me(app))
        val h = chat(); val ha = h.get()
        say(ha, "Plan our weekend")
        val store = ConversationStore(app)
        until("the first answer kept") { store.list().firstOrNull()?.messages?.size == 2 }
        val id = store.list().first().id
        until("sent to the store") { texts(conversation("noemie", "noemie", id)).size == 2 }
        assertEquals(Airanis.config.memoryName, asked()[before].getJSONArray("memories").getString(0))
        Sharing.set(app, "conversation", id, "bastien", "Bastien", true)
        assertTrue(Sharing.isShared(app, store.get(id)!!))

        // Bastien answers from elsewhere: it shows by itself, under his name.
        fun bastien(text: String, base: String = "") {
            val c = conversation("bastien", "noemie", id)
            c.getJSONArray("messages").put(JSONObject().put("role", "user").put("content", text))
            api("bastien", "PUT", "/api/store/shared/noemie/conversation/$id$base", c.put("updatedAt", c.getLong("updatedAt") + 1).toString())
        }
        bastien("Train or car?")
        until("Bastien's message on Noémie's screen") { lay(ha); "Train or car?" in shown(ha) && "Bastien" in shown(ha) }
        snap(ha.window.decorView, "sharing-1-owner")

        // Both at once: she has not seen his second message when she sends hers.
        bastien("I prefer the train")
        say(ha, "And the budget?")
        until("both kept") { texts(conversation("bastien", "noemie", id)).let { "I prefer the train" in it && "And the budget?" in it && it.size == 6 } }
        until("and on her screen") { lay(ha); "I prefer the train" in shown(ha) && "And the budget?" in shown(ha) }
        val second = asked()[before + 1]
        assertEquals("[]", second.getJSONArray("memories").toString())
        assertTrue(second.getJSONArray("messages").toString().contains("[Bastien] Train or car?"))

        // "@": suggested, then for him and not for the assistant.
        until("whom she may mention") { field(ha).apply { setText(""); append("@B") }; lay(ha); "@Bastien" in shown(ha) }
        snap(ha.window.decorView, "sharing-2-suggestion")
        say(ha, "@Bastien see you there")
        until("he is told") { api("bastien", "GET", "/api/store/mentions").getJSONArray("mentions").length() == 1 }
        Thread.sleep(300)
        assertEquals(before + 2, asked().size)

        // A message deleted stays deleted, though the screen's copy is older than the last sending.
        val kept = store.get(id)!!
        store.save(kept.copy(messages = kept.messages.dropLast(1), updatedAt = System.currentTimeMillis())); store.sync()
        assertFalse("@Bastien see you there" in texts(conversation("noemie", "noemie", id)))

        // "@" in a new chat brings someone in: suggested, said, shared, notified; the assistant does not answer.
        val fresh = chat(); val fa = fresh.get(); val count = asked().size
        until("people and groups suggested") { field(fa).apply { setText(""); append("@") }; lay(fa); shown(fa).let { "@Bastien" in it && "@Capucine" in it && "@The Team" in it } }
        until("whom it will be shared with") { field(fa).setText("@capucine what about the boat?"); lay(fa); fa.getString(org.airanis.core.R.string.airanis_will_share, "Capucine") in shown(fa) }
        snap(fa.window.decorView, "sharing-2b-new-chat")
        say(fa, "@capucine what about the boat?")
        until("she is told") { api("capucine", "GET", "/api/store/mentions").getJSONArray("mentions").length() == 1 }
        val boat = store.list().first { c -> c.messages.any { "the boat" in it.content } }
        assertEquals(listOf("@capucine what about the boat?"), texts(conversation("capucine", "noemie", boat.id)))
        Thread.sleep(300); assertEquals(count, asked().size)
        // In one already begun: nothing is shared without a yes; then the message goes to all.
        fun dialog() = org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        until("sent, on screen") { lay(fa); "the boat" in shown(fa) && field(fa).text.isEmpty() }
        say(fa, "Would @Bastien come?")
        until("asked first") { dialog().isShowing }
        assertFalse(Sharing.mine(app).any { it.id == boat.id && it.member == "bastien" })
        dialog().getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick()
        until("answered, not shared") { store.get(boat.id)!!.messages.size == 3 }
        assertFalse(Sharing.mine(app).any { it.id == boat.id && it.member == "bastien" })
        until("ready") { lay(fa); field(fa).text.isEmpty() }
        say(fa, "And @the team?")
        until("asked again") { dialog().isShowing }
        dialog().getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        until("everyone in it") { texts(conversation("bastien", "noemie", boat.id)).let { "And @the team?" in it && it.last().startsWith("Answer") } }
        assertEquals("[]", asked().last().getJSONArray("memories").toString())
        fresh.pause().stop().destroy()

        val project = Project(name = "Trip")
        ProjectStore(app).apply { save(project); sync() }
        Sharing.set(app, "project", project.id, "group:team", "The Team", true)
        h.pause().stop().destroy()

        // The same phone, Bastien's now.
        signIn("bastien", "Bastien")
        Sharing.refresh(app); store.sync()
        val theirs = store.get(id)
        assertNotNull(theirs); assertEquals("Noémie", theirs!!.sharedOwnerName)
        val b = chat(id); val ba = b.get()
        until("Noémie's messages under her name") { lay(ba); "Noémie" in shown(ba) && "And the budget?" in shown(ba) }
        snap(ba.window.decorView, "sharing-3-member")
        (views(ba.window.decorView).first { it is androidx.drawerlayout.widget.DrawerLayout } as androidx.drawerlayout.widget.DrawerLayout).openDrawer(android.view.Gravity.START, false)
        until("the drawer") { lay(ba); ba.getString(org.airanis.core.R.string.airanis_shared_with_me) in shown(ba) }
        snap(ba.window.decorView, "sharing-4-drawer")
        say(ba, "What do you suggest?")
        until("the answer, for everyone") { texts(conversation("noemie", "noemie", id)).let { "What do you suggest?" in it && it.last().startsWith("Answer") } }
        assertEquals("[]", asked().last().getJSONArray("memories").toString())
        val signed = conversation("noemie", "noemie", id).getJSONArray("messages").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.first { it.optString("content") == "What do you suggest?" }
        assertEquals("bastien", signed.getString("authorId"))
        b.pause().stop().destroy()

        // A conversation he starts in her project is hers, and he sees it.
        assertEquals("Trip", Sharing.project(app, project.id)?.project?.name)
        val n = chat(project = project.id)
        say(n.get(), "Which town?")
        until("in her project") { api("noemie", "GET", "/api/store/entities/conversation").toString().contains("Which town?") }
        assertEquals("[]", asked().last().getJSONArray("memories").toString())
        n.pause().stop().destroy()
        val pa = Robolectric.buildActivity(ProjectActivity::class.java, Intent(app, ProjectActivity::class.java).putExtra(ProjectActivity.EXTRA_PROJECT, project.id)).setup().get()
        until("the project's page") { lay(pa); "Which town?" in shown(pa) }
        snap(pa.window.decorView, "sharing-5-project")

        // No longer shared: gone from his phone, a change he had not sent with it.
        api("noemie", "DELETE", "/api/store/shares/conversation/$id/bastien")
        store.save(store.get(id)!!.let { it.copy(messages = it.messages + Message("user", "too late"), updatedAt = System.currentTimeMillis()) })
        store.sync(); store.sync()
        assertNull(store.get(id))
        assertFalse("too late" in texts(conversation("noemie", "noemie", id)))
    }

    /** The site's pictures of sharing (fictitious content): SHOTS_LANG=en or fr, SHOTS_DIR and STAND_URL. */
    @Test fun gallery() {
        val lang = System.getenv("SHOTS_LANG").orEmpty()
        assumeTrue(stand.isNotBlank() && lang.isNotBlank())
        fun tr(en: String, fr: String) = if (lang == "fr") fr else en
        if (lang == "fr") { org.robolectric.RuntimeEnvironment.setQualifiers("+fr"); java.util.Locale.setDefault(java.util.Locale.FRANCE) }
        useStand()
        for (u in listOf("noemie", "bastien", "capucine")) api(u, "GET", "/api/store/spaces")
        signIn("noemie", "Noémie")
        Sharing.refresh(app)
        val project = Project(name = tr("Summer trip", "Voyage d'été"))
        ProjectStore(app).apply { save(project); sync() }
        val store = ConversationStore(app)
        fun begin(title: String, vararg m: Message) = Conversation(title = title, projectId = project.id, messages = m.toList()).also { store.save(it); store.sync() }
        begin(tr("Packing list", "Liste des bagages"), Message("user", "…"))
        begin(tr("Train times", "Horaires des trains"), Message("user", "…"))
        val c = begin(tr("Two days in Nantes", "Deux jours à Nantes"),
            Message("user", tr("Two days in Nantes in July: what should we not miss?", "Deux jours à Nantes en juillet : que ne faut-il pas manquer ?")),
            Message("assistant", tr("Three ideas:\n\n1. **The Machines of the Isle** and the great elephant.\n2. The castle of the Dukes, with its ramparts.\n3. A boat trip on the Erdre.",
                "Trois idées :\n\n1. **Les Machines de l'île** et le grand éléphant.\n2. Le château des ducs et ses remparts.\n3. Une balade en bateau sur l'Erdre.")))
        for ((id, name) in listOf("bastien" to "Bastien", "capucine" to "Capucine")) Sharing.set(app, "conversation", c.id, id, name, true)
        Sharing.set(app, "project", project.id, "group:team", "The Team", true)
        fun writes(user: String, text: String, role: String = "user") {
            val d = conversation(user, "noemie", c.id)
            d.getJSONArray("messages").put(JSONObject().put("role", role).put("content", text))
            api(user, "PUT", "/api/store/shared/noemie/conversation/${c.id}", d.put("updatedAt", d.getLong("updatedAt") + 1).toString())
        }
        writes("bastien", tr("Is the elephant all right for a six-year-old?", "L'éléphant, ça va pour un enfant de six ans ?"))
        writes("bastien", tr("Yes: the ride is slow, and children love the terrace on its back.", "Oui : la promenade est lente, et les enfants adorent la terrasse sur son dos."), "assistant")
        writes("capucine", tr("I vote for the boat!", "Je vote pour le bateau !"))
        val chat = chat(c.id).get()
        until("the messages") { lay(chat); "Capucine" in shown(chat) }
        until("the suggestion") { field(chat).apply { setText(""); append("@Cap") }; lay(chat); "@Capucine" in shown(chat) }
        snap(chat.window.decorView, "feature-sharing-$lang", 2340)
        org.airanis.core.ui.ShareWith.show(chat, "conversation", c.id, c.title)
        until("the sheet") { org.robolectric.shadows.ShadowDialog.getLatestDialog()?.isShowing == true }
        // The sheet over the conversation, as on a phone.
        val sheet = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
        snap(sheet, "sheet-$lang", 2340)
        // The app attached to a conversation, and the choice of what is common in it.
        val walk = begin(tr("Nantes on foot", "Nantes à pied"), Message("user", tr("Make us a list of things to find in Nantes", "Fais-nous une liste de choses à trouver à Nantes")),
            Message("assistant", tr("Here it is: tick what you find, and its story appears.", "La voici : cochez ce que vous trouvez, et son histoire apparaît."), widgets = listOf(Widget("w", "artifact",
                tr("To find in Nantes", "À trouver à Nantes"), JSONObject().put("id", "walk").put("type", "html").put("version", 1)))))
        Sharing.set(app, "conversation", walk.id, "group:team", "The Team", true)
        SharedApp.setCommon("noemie", walk.id, true)
        val wa = chat(walk.id).get()
        until("the app's button") { lay(wa); walk.title in shown(wa) }
        snap(wa.window.decorView, "app-chat-$lang", 2340)
        org.airanis.core.ui.ShareWith.show(wa, "conversation", walk.id, walk.title, app = true)
        until("the choice") { org.robolectric.shadows.ShadowDialog.getLatestDialog()?.let { d -> d.isShowing && app.getString(org.airanis.core.R.string.airanis_chat_app_common) in
            views(d.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() } } == true }
        snap(org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView, "app-sheet-$lang", 2340)
        val pa = Robolectric.buildActivity(ProjectActivity::class.java, Intent(app, ProjectActivity::class.java).putExtra(ProjectActivity.EXTRA_PROJECT, project.id)).setup().get()
        until("the project") { lay(pa); c.title in shown(pa) }
        snap(pa.window.decorView, "feature-project-$lang", 2340)
    }

    /** The app attached to a shared conversation: each their own, or common to everyone. */
    @Test fun appOfASharedChat() {
        assumeTrue(stand.isNotBlank())
        useStand()
        for (u in listOf("noemie", "bastien")) api(u, "GET", "/api/store/spaces")
        signIn("noemie", "Noémie"); Sharing.refresh(app)
        val page = org.airanis.core.ui.ArtifactStore(app).create("Walk", "html", "<p>walk</p>", "made")
        org.airanis.core.ui.ArtifactStore(app).sync()
        val store = ConversationStore(app)
        val conv = Conversation(title = "Walk", messages = listOf(Message("user", "A list"),
            Message("assistant", "Here", widgets = listOf(Widget("w", "artifact", "Walk", JSONObject().put("id", page).put("type", "html"))))))
        store.save(conv); store.sync()
        Sharing.set(app, "conversation", conv.id, "bastien", "Bastien", true)
        assertEquals(page, store.get(conv.id)!!.app)
        assertFalse(SharedApp.isCommon("noemie", conv.id))
        fun open() = SharedApp(app, "noemie", conv.id, page)
        val hers = open()
        hers.sync(); assertFalse(hers.common); assertNull(hers.state)
        SharedApp.setCommon("noemie", conv.id, true)
        hers.sync(); assertTrue(hers.common)
        hers.keep(null, """{"found":{"a":true}}"""); hers.sync()

        // Bastien, on another phone: the page of Noémie's account, and what she found.
        signIn("bastien", "Bastien"); Sharing.refresh(app); ConversationStore(app).sync()
        assertTrue(ConversationStore(app).get(conv.id)!!.isTheirs)
        assertNull(org.airanis.core.ui.ArtifactStore(app).get(page))
        val his = open(); his.sync()
        assertEquals("<p>walk</p>", his.artifact!!.getJSONArray("versions").getJSONObject(0).getString("content"))
        assertTrue(SharedApp.same("""{"found":{"a":true}}""", his.state))
        his.keep(his.state, """{"found":{"a":true,"b":true}}""")          // not sent yet
        assertTrue(SharedApp.same("""{"found":{"a":true,"b":true}}""", open().state))

        // Meanwhile Noémie finds another and unticks the first; both changes are kept.
        signIn("noemie", "Noémie")
        hers.keep(hers.state, """{"found":{"c":true}}"""); hers.sync()
        signIn("bastien", "Bastien")
        his.sync(); assertTrue(his.state, SharedApp.same("""{"found":{"b":true,"c":true}}""", his.state))
        signIn("noemie", "Noémie")
        hers.sync(); assertTrue(hers.state, SharedApp.same(his.state, hers.state))

        // The screen: his app opens on her page, without what is hers to do.
        signIn("bastien", "Bastien")
        val a = Robolectric.buildActivity(org.airanis.core.ui.ArtifactActivity::class.java, Intent(app, org.airanis.core.ui.ArtifactActivity::class.java)
            .putExtra("artifact_id", page).putExtra("artifact_app", true).putExtra("artifact_owner", "noemie").putExtra("artifact_conversation", conv.id)).setup().get()
        until("the title") { "Walk" in shown(a) }
        assertEquals(View.GONE, a.window.decorView.findViewWithTag<View>("action_1").visibility)
        // His chat has the button; nobody but her chooses.
        assertTrue(runCatching { SharedApp.setCommon("noemie", conv.id, false) }.isFailure)
        signIn("noemie", "Noémie")
        Sharing.set(app, "conversation", conv.id, "bastien", "Bastien", false)
        signIn("bastien", "Bastien")
        assertEquals(403, (runCatching { his.sync() }.exceptionOrNull() as org.airanis.core.ApiError).status)
        his.forget(); assertNull(open().artifact)
        signIn("noemie", "Noémie")
    }
}
