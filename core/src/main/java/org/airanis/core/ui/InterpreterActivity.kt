package org.airanis.core.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.AssistantSettings
import org.airanis.core.InterpretApi
import org.airanis.core.R
import org.airanis.core.VoiceApi
import java.util.Locale

/**
 * Interpreter: two people, two languages, one button each. The one who speaks touches the button of their language;
 * what they say is heard, translated by the server's model (POST /interpret, with the last turns for pronouns and
 * tone) and said aloud in the other language.
 *
 * Voice: the phone's by default (its recognizer, offline when it has the language, and its own voice for each
 * language: nothing to install on the server); the server's ([voice] of the harness) when chosen and offered.
 */
class InterpreterActivity : AppCompatActivity() {
    private data class Turn(val from: String, val to: String, val heard: String, val said: String)

    private val prefs by lazy { getSharedPreferences("airanis_interpreter", MODE_PRIVATE) }
    private var langLeft: String
        get() = prefs.getString("left", null) ?: Locale.getDefault().language.takeIf { it in LANGUAGES } ?: "fr"
        set(v) = prefs.edit().putString("left", v).apply()
    private var langRight: String
        get() = prefs.getString("right", null) ?: if (langLeft == "en") "fr" else "en"
        set(v) = prefs.edit().putString("right", v).apply()
    private var server: Boolean
        get() = prefs.getBoolean("server", false)
        set(v) = prefs.edit().putBoolean("server", v).apply()

    private val turns = mutableListOf<Turn>()
    private var serverVoice: VoiceApi.Offer? = null
    private var listener: Listener? = null
    private var speaker: Speaker? = null
    private var busy: String? = null                 // the language being heard or translated
    private lateinit var header: LinearLayout
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var buttons: LinearLayout
    private var pending: String? = null

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val lang = pending.also { pending = null }
        if (ok && lang != null) listen(lang)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.window(this)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)   // a conversation: the screen stays on
        header = Ui.column(this).apply { setPadding(Ui.dp(this@InterpreterActivity, Ui.GUTTER), 0, Ui.dp(this@InterpreterActivity, Ui.GUTTER), Ui.dp(this@InterpreterActivity, 8)) }
        list = Ui.column(this).apply { setPadding(Ui.dp(this@InterpreterActivity, Ui.GUTTER), Ui.dp(this@InterpreterActivity, 4), Ui.dp(this@InterpreterActivity, Ui.GUTTER), Ui.dp(this@InterpreterActivity, 16)) }
        scroll = ScrollView(this).apply { addView(list) }
        buttons = Ui.row(this).apply { setPadding(Ui.dp(this@InterpreterActivity, Ui.GUTTER), Ui.dp(this@InterpreterActivity, 8), Ui.dp(this@InterpreterActivity, Ui.GUTTER), Ui.dp(this@InterpreterActivity, 20)) }
        setContentView(Ui.column(this).apply {
            setBackgroundColor(Ui.bg(this@InterpreterActivity))
            addView(Ui.topBar(this@InterpreterActivity, getString(R.string.airanis_interpreter),
                actions = listOf(Ui.Action(R.drawable.airanis_ic_delete, getString(R.string.airanis_interpreter_clear)) { turns.clear(); renderTurns() })), Ui.lp())
            addView(header, Ui.lp())
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(buttons, Ui.lp())
        })
        render()
        lifecycleScope.launch(Dispatchers.IO) {
            val offer = runCatching { VoiceApi.offer() }.getOrNull()?.takeIf { it.stt && it.tts }
            withContext(Dispatchers.Main) { serverVoice = offer; if (offer == null) server = false; render() }
        }
    }

    override fun onDestroy() {
        listener?.release(); speaker?.release()
        super.onDestroy()
    }

    private fun name(code: String) = Locale(code).getDisplayLanguage(Locale.getDefault()).replaceFirstChar { it.titlecase(Locale.getDefault()) }

    private fun render() {
        val c = this
        header.removeAllViews()
        header.addView(FlowLayout(c).apply {
            addView(Ui.chip(c, name(langLeft), false) { pick(langLeft) { langLeft = it; render() } })
            addView(Ui.chip(c, "⇄", false) { val l = langLeft; langLeft = langRight; langRight = l; render() })
            addView(Ui.chip(c, name(langRight), false) { pick(langRight) { langRight = it; render() } })
            addView(Ui.chip(c, getString(if (server) R.string.airanis_interpreter_voice_server else R.string.airanis_interpreter_voice_phone), server) {
                if (serverVoice == null && !server) {
                    android.widget.Toast.makeText(c, R.string.airanis_interpreter_no_server_voice, android.widget.Toast.LENGTH_LONG).show()
                } else { server = !server; render() }
            })
        })
        buttons.removeAllViews()
        listOf(langLeft, langRight).forEachIndexed { i, lang ->
            buttons.addView(talkButton(lang), LinearLayout.LayoutParams(0, Ui.dp(c, 64), 1f).apply { if (i > 0) marginStart = Ui.dp(c, 10) })
        }
        renderTurns()
    }

    private fun talkButton(lang: String): TextView {
        val c = this
        val active = busy == lang
        return Ui.text(c, if (active) getString(R.string.airanis_interpreter_listening) else getString(R.string.airanis_interpreter_speak, name(lang)),
            Ui.T.BODY_M, if (active) Ui.bg(c) else Ui.fg(c)).apply {
            gravity = Gravity.CENTER
            background = Ui.pressable(c, Ui.round(if (active) Ui.accent(c) else Ui.surface(c), 18f, c, Ui.line(c)))
            setOnClickListener { if (busy == lang) stopListening() else if (busy == null) listen(lang) }
        }
    }

    private fun renderTurns() {
        val c = this
        list.removeAllViews()
        if (turns.isEmpty()) list.addView(Ui.text(c, getString(R.string.airanis_interpreter_hint), Ui.T.BODY, Ui.muted(c)).apply {
            setPadding(0, Ui.dp(c, 24), 0, 0); gravity = Gravity.CENTER
        }, Ui.lp())
        turns.forEach { t ->
            list.addView(Ui.column(c).apply {
                background = Ui.round(Ui.surface(c), 14f, c)
                setPadding(Ui.dp(c, 14), Ui.dp(c, 10), Ui.dp(c, 14), Ui.dp(c, 10))
                addView(Ui.text(c, "${name(t.from)} · ${t.heard}", Ui.T.SMALL, Ui.muted(c)))
                addView(Ui.text(c, t.said, Ui.T.BODY).apply { setPadding(0, Ui.dp(c, 4), 0, 0) })
                setOnClickListener { say(t.said, t.to) }
            }, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
        }
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun pick(current: String, onPick: (String) -> Unit) {
        val codes = LANGUAGES.sortedBy { name(it) }
        AlertDialog.Builder(this).setTitle(R.string.airanis_interpreter_language)
            .setSingleChoiceItems(codes.map { name(it) }.toTypedArray(), codes.indexOf(current)) { d, i -> d.dismiss(); onPick(codes[i]) }
            .show()
    }

    private fun listen(lang: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pending = lang; askMic.launch(Manifest.permission.RECORD_AUDIO); return
        }
        speaker?.stop()
        listener?.release()
        busy = lang; render()
        val l = if (server) ServerListener(this, lifecycleScope, lang) else AndroidListener(this, lang)
        listener = l
        l.start(onResult = { heard -> runOnUiThread { heard(lang, heard) } },
            onError = { e -> runOnUiThread {
                busy = null; render()
                android.widget.Toast.makeText(this, getString(R.string.airanis_interpreter_not_heard, e), android.widget.Toast.LENGTH_LONG).show()
            } },
            onLevel = {})
    }

    private fun stopListening() { listener?.stop(); busy = null; render() }

    private fun heard(from: String, text: String) {
        if (text.isBlank()) { busy = null; render(); return }
        val to = if (from == langLeft) langRight else langLeft
        val context = turns.takeLast(4).map { "${it.heard} → ${it.said}" }
        lifecycleScope.launch(Dispatchers.IO) {
            val said = runCatching { InterpretApi.translate(text, from, to, name(from), name(to), context) }
            withContext(Dispatchers.Main) {
                busy = null
                said.onSuccess { s ->
                    if (s.isNotBlank()) { turns += Turn(from, to, text, s); say(s, to) }
                }.onFailure {
                    android.widget.Toast.makeText(this@InterpreterActivity, getString(R.string.airanis_interpreter_failed, it.message ?: ""), android.widget.Toast.LENGTH_LONG).show()
                }
                render()
            }
        }
    }

    private fun say(text: String, lang: String) {
        speaker?.release()
        val s = AssistantSettings(this)
        speaker = (if (server) ServerSpeaker(this, lifecycleScope, serverVoice?.defaultVoice.orEmpty(), s.rate, lang)
                   else AndroidSpeaker(this, "", s.rate, lang)).also { it.speak(text) {} }
    }

    companion object {
        /** Languages offered (the phone and the model handle many more; these are the common ones). */
        val LANGUAGES = listOf("fr", "en", "de", "es", "it", "pt", "nl", "pl", "ru", "uk", "tr", "ar", "hi", "ja", "ko", "zh")

        fun open(c: Context) = c.startActivity(Intent(c, InterpreterActivity::class.java))
    }
}
