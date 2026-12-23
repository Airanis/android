package org.airanis.example

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Airanis
import org.airanis.core.Conversation
import org.airanis.core.ConversationStore
import org.airanis.core.Message
import org.airanis.core.ui.ChatActivity
import org.airanis.core.ui.SettingsActivity
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.Duration

/**
 * Screenshots without a phone, to check the look: SHOTS_DIR=/path bash gradlew :app:testDebugUnitTest --tests '*ShotTest*'
 * Signed out (no server behind): the home page, the mini-app grid, the "+" menu, a conversation, settings, the drawer,
 * and the screens of the site's "Included features" (SHOTS_LANG=fr for French).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ShotTest {
    private val dir by lazy { File(System.getenv("SHOTS_DIR").orEmpty()).apply { mkdirs() } }

    private fun idle() = repeat(8) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200)); Thread.sleep(60) }

    private fun snap(v: View, name: String) {
        val w = 1080; val h = 2340
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun byDescription(root: View, text: String): View {
        val out = ArrayList<View>()
        root.findViewsWithText(out, text, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        return out.first()
    }

    private val fr = System.getenv("SHOTS_LANG") == "fr"
    private fun tr(en: String, frText: String) = if (fr) frText else en

    @Test
    fun shots() {
        // Built without a server (a generic app): these screens are those of an app whose server is chosen.
        if (Airanis.needsServer) Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "https://api.example.org", oidcIssuer = "https://auth.example.org"))
        assumeTrue(System.getenv("SHOTS_DIR").orEmpty().isNotBlank())
        if (fr) { org.robolectric.RuntimeEnvironment.setQualifiers("+fr"); java.util.Locale.setDefault(java.util.Locale.FRANCE) }
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle(); snap(a.window.decorView, "1-home")
        byDescription(a.window.decorView, a.getString(org.airanis.core.R.string.airanis_show_mini_apps)).performClick()
        idle(); snap(a.window.decorView, "2-mini-apps")
        byDescription(a.window.decorView, a.getString(org.airanis.core.R.string.airanis_add)).performClick()
        idle(); snap(ShadowDialog.getLatestDialog().window!!.decorView, "3-plus-menu")
        ShadowDialog.getLatestDialog().dismiss()
        (a.window.decorView.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as androidx.drawerlayout.widget.DrawerLayout)
            .openDrawer(android.view.Gravity.START, false)
        idle(); snap(a.window.decorView, "6-drawer")

        val c = Conversation(title = "Weekend plans", messages = listOf(
            Message("user", "Can you suggest three things to do this weekend?"),
            Message("assistant", "Here are three ideas:\n\n1. **A walk** by the river in the morning.\n2. A board game afternoon.\n3. Cook something new together.\n\nWant me to add them to your notes?")))
        ConversationStore(ApplicationProvider.getApplicationContext()).save(c)
        val chat = Robolectric.buildActivity(MainActivity::class.java,
            Intent(ApplicationProvider.getApplicationContext(), MainActivity::class.java).putExtra(ChatActivity.EXTRA_CONVERSATION, c.id)).setup().get()
        idle(); snap(chat.window.decorView, "4-conversation")
        val s = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        idle(); snap(s.window.decorView, "5-settings")

        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        org.airanis.core.TaskStore(ctx).apply {
            save(org.airanis.core.Task(title = tr("Buy bread", "Acheter du pain"))); save(org.airanis.core.Task(title = tr("Call the plumber", "Appeler le plombier")))
            save(org.airanis.core.Task(title = tr("Book the train to Lyon", "Réserver le train pour Lyon"))); save(org.airanis.core.Task(title = tr("Sign the school form", "Signer le papier de l'école")))
            save(org.airanis.core.Task(title = tr("Return the library books", "Rendre les livres à la médiathèque"), done = true))
        }
        val now = System.currentTimeMillis()
        val day = java.util.Calendar.getInstance().apply { set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis
        val h = 3600_000L
        org.airanis.core.EventStore(ctx).apply {
            save(org.airanis.core.Event(title = tr("Dentist", "Dentiste"), start = day + 9 * h, end = day + 10 * h))
            save(org.airanis.core.Event(title = tr("Swimming lesson", "Cours de natation"), start = day + 17 * h + h / 2, end = day + 18 * h + h / 2))
            save(org.airanis.core.Event(title = tr("Dinner at Lucie's", "Dîner chez Lucie"), start = day + 2 * 24 * h + 20 * h, end = day + 2 * 24 * h + 23 * h))
        }
        val t = Robolectric.buildActivity(org.airanis.core.ui.TasksActivity::class.java).setup().get()
        idle(); snap(t.window.decorView, "7-tasks")
        val cal = Robolectric.buildActivity(org.airanis.core.ui.CalendarActivity::class.java).setup().get()
        idle(); snap(cal.window.decorView, "8-calendar")

        org.airanis.core.ReminderStore(ctx).apply {
            save(org.airanis.core.Reminder(text = tr("Call the garage", "Appeler le garage"), at = now + 3 * 3600_000L))
            save(org.airanis.core.Reminder(text = tr("Wake up", "Réveil"), at = now + 20 * 3600_000L, alarm = true))
            save(org.airanis.core.Reminder(text = tr("Water the plants", "Arroser les plantes"), at = now - 3600_000L, done = true))
        }
        val r = Robolectric.buildActivity(org.airanis.core.ui.RemindersActivity::class.java).setup().get()
        idle(); snap(r.window.decorView, "9-reminders")

        val p = org.airanis.core.Project(name = "Holidays")
        org.airanis.core.ProjectStore(ctx).save(p)
        val q = Conversation(title = "Train tickets", projectId = p.id, messages = listOf(Message("user", "Find trains to Lyon on Friday", queued = true)))
        ConversationStore(ctx).save(q)
        val qa = Robolectric.buildActivity(MainActivity::class.java,
            Intent(ctx, MainActivity::class.java).putExtra(ChatActivity.EXTRA_CONVERSATION, q.id)).setup().get()
        idle(); snap(qa.window.decorView, "10-queued")
        val pa = Robolectric.buildActivity(org.airanis.core.ui.ProjectActivity::class.java,
            Intent(ctx, org.airanis.core.ui.ProjectActivity::class.java).putExtra(org.airanis.core.ui.ProjectActivity.EXTRA_PROJECT, p.id)).setup().get()
        idle(); snap(pa.window.decorView, "11-project")
        val alarm = Robolectric.buildActivity(org.airanis.core.ui.AlarmActivity::class.java,
            Intent(ctx, org.airanis.core.ui.AlarmActivity::class.java).putExtra(org.airanis.core.ui.AlarmActivity.EXTRA_TEXT, "Wake up")).setup().get()
        idle(); snap(alarm.window.decorView, "12-alarm")
        features(ctx)
    }

    /** The screens of the site's "Included features" (fictitious content): interpreter, widgets, music. */
    private fun features(ctx: android.content.Context) {
        ctx.getSharedPreferences("airanis_interpreter", 0).edit().putString("left", if (fr) "fr" else "en").putString("right", "es").apply()
        val it = Robolectric.buildActivity(org.airanis.core.ui.InterpreterActivity::class.java).setup().get()
        val turn = Class.forName("org.airanis.core.ui.InterpreterActivity\$Turn").declaredConstructors.first().apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val turns = org.airanis.core.ui.InterpreterActivity::class.java.getDeclaredField("turns").apply { isAccessible = true }.get(it) as MutableList<Any>
        val me = if (fr) "fr" else "en"
        turns += turn.newInstance(me, "es", tr("Hello, where is the nearest station?", "Bonjour, où est la gare la plus proche ?"), "Hola, ¿dónde está la estación más cercana?")
        turns += turn.newInstance("es", me, "Está a diez minutos andando, al final de esta calle.", tr("It's a ten-minute walk, at the end of this street.", "C'est à dix minutes à pied, au bout de cette rue."))
        turns += turn.newInstance(me, "es", tr("Thank you! Is there a bakery on the way?", "Merci ! Il y a une boulangerie sur le chemin ?"), "¡Gracias! ¿Hay una panadería en el camino?")
        org.airanis.core.ui.InterpreterActivity::class.java.getDeclaredMethod("renderTurns").apply { isAccessible = true }.invoke(it)
        idle(); snap(it.window.decorView, "13-interpreter")

        fun w(type: String, title: String, data: String) = org.airanis.core.Widget(java.util.UUID.randomUUID().toString().take(12), type, title, org.json.JSONObject(data))
        val run = Conversation(title = tr("My running week", "Ma semaine de course"), messages = listOf(
            Message("user", tr("How did my running go this week?", "Comment s'est passée ma semaine de course ?")),
            Message("assistant", tr("A good week: three runs, 24 km in all, and your fastest 10 km this month on Saturday.",
                "Une bonne semaine : trois sorties, 24 km en tout, et ton 10 km le plus rapide du mois samedi."),
                widgets = listOf(
                    w("stats", "", """{"items":[{"label":"${tr("Distance", "Distance")}","value":24.3,"unit":"km"},{"label":"${tr("Runs", "Sorties")}","value":3},{"label":"${tr("Best pace", "Meilleure allure")}","value":"5:12","unit":"/km"}]}"""),
                    w("chart", tr("Km per day", "Km par jour"), """{"kind":"bar","labels":["${tr("Mon", "lun")}","${tr("Tue", "mar")}","${tr("Wed", "mer")}","${tr("Thu", "jeu")}","${tr("Fri", "ven")}","${tr("Sat", "sam")}","${tr("Sun", "dim")}"],"series":[{"name":"km","values":[0,6.2,0,8.1,0,10,0]}],"unit":"km"}""")))))
        ConversationStore(ctx).save(run)
        val ra = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(ChatActivity.EXTRA_CONVERSATION, run.id)).setup().get()
        idle(); snap(ra.window.decorView, "14-widgets")

        val guitar = Conversation(title = tr("Guitar practice", "Guitare"), messages = listOf(
            Message("user", tr("Show me C, G, Am and F, and give me a metronome at 80", "Montre-moi Do, Sol, La mineur et Fa, et un métronome à 80")),
            Message("assistant", tr("Here are the four chords; F is a barre on the first fret. Start slowly and change on each bar.",
                "Voici les quatre accords ; Fa se joue barré en première case. Commence lentement et change à chaque mesure."),
                widgets = listOf(
                    w("tablature", "", """{"tuning":["E","A","D","G","B","E"],"notes":[{"t":0,"s":1,"f":3},{"t":0,"s":2,"f":2},{"t":0,"s":3,"f":0},{"t":0,"s":4,"f":1},{"t":0,"s":5,"f":0},{"t":2,"s":0,"f":3},{"t":2,"s":1,"f":2},{"t":2,"s":2,"f":0},{"t":2,"s":3,"f":0},{"t":2,"s":4,"f":0},{"t":2,"s":5,"f":3},{"t":4,"s":1,"f":0},{"t":4,"s":2,"f":2},{"t":4,"s":3,"f":2},{"t":4,"s":4,"f":1},{"t":4,"s":5,"f":0},{"t":6,"s":0,"f":1},{"t":6,"s":1,"f":3},{"t":6,"s":2,"f":3},{"t":6,"s":3,"f":2},{"t":6,"s":4,"f":1},{"t":6,"s":5,"f":1}],"bars":[],"chords":[{"t":0,"name":"C"},{"t":2,"name":"G"},{"t":4,"name":"Am"},{"t":6,"name":"F"}]}"""),
                    w("metronome", "", """{"bpm":80,"beats":4,"subdivision":1,"accent":true}""")))))
        ConversationStore(ctx).save(guitar)
        val ga = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(ChatActivity.EXTRA_CONVERSATION, guitar.id)).setup().get()
        idle(); snap(ga.window.decorView, "15-music")
    }
}
