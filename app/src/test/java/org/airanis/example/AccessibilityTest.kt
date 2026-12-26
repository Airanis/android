package org.airanis.example

import android.app.Activity
import android.content.Intent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.test.core.app.ApplicationProvider
import org.airanis.core.Airanis
import org.airanis.core.Conversation
import org.airanis.core.ConversationStore
import org.airanis.core.Message
import org.airanis.core.R
import org.airanis.core.ui.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What a screen reader finds on the screens: every button has a name, every title is one; the colours can be read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccessibilityTest {
    private val c = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val before = Airanis.config

    @Before fun alone() = Airanis.reconfigure(before.copy(gatewayUrl = "", local = true))
    @After fun back() = Airanis.reconfigure(before)

    private fun all(v: View): Sequence<View> = sequence {
        if (v.visibility != View.VISIBLE) return@sequence
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(all(v.getChildAt(i)))
    }

    /** What TalkBack reads: its own words, else those inside. */
    private fun name(v: View): String = v.contentDescription?.toString()?.takeIf { it.isNotBlank() }
        ?: (v as? EditText)?.let { (it.hint ?: it.text).toString() } ?: (v as? TextView)?.text?.toString()?.takeIf { it.isNotBlank() }
        ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).joinToString(" ") { name(g.getChildAt(it)) }.trim() }.orEmpty()

    private fun nameless(a: Activity): List<String> = all(a.window.decorView).filter { it.isClickable && it.isEnabled && it.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        .filter { name(it).isBlank() }.map { v ->
            "${a.javaClass.simpleName}: ${v.javaClass.simpleName} in ${generateSequence(v.parent as? View) { it.parent as? View }.take(4).joinToString(" < ") { it.javaClass.simpleName }}"
        }.toList()

    @Test fun `every button of every screen has a name`() {
        ConversationStore(c).save(Conversation(title = "A walk", messages = listOf(Message("user", "Where to?"), Message("assistant", "**The coast**, early.\n\n| Bay | 4 |\n|---|---|"))))
        val screens = listOf<Class<out Activity>>(MainActivity::class.java, SettingsActivity::class.java, TasksActivity::class.java, TaskActivity::class.java, CalendarActivity::class.java,
            NotesActivity::class.java, NoteActivity::class.java, ProjectsActivity::class.java, ProjectEditActivity::class.java, AssistantsActivity::class.java, AssistantEditActivity::class.java,
            LibraryActivity::class.java, MemoryActivity::class.java, SearchActivity::class.java, CreationsActivity::class.java, VaultActivity::class.java, RemindersActivity::class.java,
            ScheduledTasksActivity::class.java, ArchivedActivity::class.java, PinnedMessagesActivity::class.java, InterpreterActivity::class.java, AssistantActivity::class.java,
            CapturesActivity::class.java, UsageActivity::class.java, HelpActivity::class.java, ServerActivity::class.java, HomeWidgetsActivity::class.java)
        val bad = screens.flatMap { k ->
            val a = Robolectric.buildActivity(k, Intent()).setup().get()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            nameless(a).also { a.finish() }
        }.distinct()
        assertEquals(bad.joinToString("\n"), 0, bad.size)
    }

    private fun info(v: View) = AccessibilityNodeInfoCompat.wrap(android.view.accessibility.AccessibilityNodeInfo.obtain()).also { v.onInitializeAccessibilityNodeInfo(it.unwrap()) }

    @Test fun `titles, buttons and switches say what they are`() {
        val a = Robolectric.buildActivity(androidx.appcompat.app.AppCompatActivity::class.java).apply { get().setTheme(org.airanis.core.R.style.Theme_Airanis) }.setup().get()
        val bar = Ui.topBar(a, "Notes")
        val title = all(bar).filterIsInstance<TextView>().first { it.text == "Notes" }
        assertTrue(ViewCompat.isAccessibilityHeading(title)); assertTrue(ViewCompat.isAccessibilityHeading(Ui.section(a, "Chat")))
        assertEquals(Ui.BUTTON, info(Ui.iconButton(a, R.drawable.airanis_ic_eye, "See") {}).className)
        var on = false
        val row = Ui.switchRow(a, "Wi-Fi only", "", false) { on = it }
        assertTrue(info(row).isCheckable && !info(row).isChecked); assertEquals("android.widget.Switch", info(row).className)
        row.performClick(); assertTrue(on && info(row).isChecked)
    }

    @Test fun `a small button answers around it`() {
        val a = Robolectric.buildActivity(androidx.appcompat.app.AppCompatActivity::class.java).apply { get().setTheme(org.airanis.core.R.style.Theme_Airanis) }.setup().get()
        val hits = mutableListOf<String>()
        val row = LinearLayout(a)
        for (n in listOf("one", "two")) row.addView(Ui.iconButton(a, R.drawable.airanis_ic_eye, n, 30) { hits += n }, LinearLayout.LayoutParams(Ui.dp(a, 30), Ui.dp(a, 30)).apply { val m = Ui.dp(a, 10); setMargins(m, m, m, m) })
        a.setContentView(FrameLayout(a).apply { addView(row, FrameLayout.LayoutParams(-2, -2)) })
        shadowOf(android.os.Looper.getMainLooper()).idle()
        fun touch(x: Int, y: Int) { for (k in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) row.dispatchTouchEvent(MotionEvent.obtain(0, 50, k, Ui.dp(a, x).toFloat(), Ui.dp(a, y).toFloat(), 0)); shadowOf(android.os.Looper.getMainLooper()).idle() }
        touch(25, 3); touch(47, 25); touch(53, 25); touch(25, 25)
        assertEquals(listOf("one", "one", "two", "one"), hits)
    }

    private fun light(rgb: Int): Double = listOf(16 to .2126, 8 to .7152, 0 to .0722).sumOf { (s, k) ->
        val v = (rgb shr s and 255) / 255.0; k * if (v <= .04045) v / 12.92 else Math.pow((v + .055) / 1.055, 2.4) }
    private fun contrast(a: Int, b: Int) = listOf(light(a), light(b)).sorted().let { (l, h) -> (h + .05) / (l + .05) }

    @Test fun `the words can be read on every background, dark and light`() {
        val bad = mutableListOf<String>()
        for (mode in listOf("", "light_")) {
            fun k(n: String) = c.getColor(c.resources.getIdentifier("airanis_$mode$n", "color", c.packageName))
            for (ink in listOf("on_background", "muted", "danger")) for (paper in listOf("background", "surface", "surface2"))
                contrast(k(ink), k(paper)).let { if (it < 4.5) bad += "$mode$ink on $paper: %.2f".format(it) }
            contrast(k("on_primary"), k("primary")).let { if (it < 4.5) bad += "$mode on_primary: $it" }
            // The soft red button of a question (Popup): its words on that red, over the window.
            val red = androidx.core.graphics.ColorUtils.compositeColors(androidx.core.graphics.ColorUtils.setAlphaComponent(k("danger"), org.airanis.core.ui.Popup.SOFT), k("surface"))
            contrast(androidx.core.graphics.ColorUtils.blendARGB(k("danger"), k("on_background"), .2f), red).let { if (it < 4.5) bad += "$mode soft danger: $it" }
            contrast(k("on_background"), k("user_bubble")).let { if (it < 4.5) bad += "$mode bubble: $it" }
            contrast(k("accent"), k("surface")).let { if (it < 3.0) bad += "$mode accent, for a line: $it" }
        }
        assertEquals(bad.joinToString("\n"), 0, bad.size)
    }
}
