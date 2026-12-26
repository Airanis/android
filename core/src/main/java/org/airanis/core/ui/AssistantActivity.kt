package org.airanis.core.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import org.airanis.core.Airanis
import org.airanis.core.chatMemories
import org.airanis.core.AssistantSettings
import org.airanis.core.Auth
import org.airanis.core.ChatOptions
import org.airanis.core.Conversation
import org.airanis.core.ConversationStore
import org.airanis.core.HarnessApi
import org.airanis.core.Live
import org.airanis.core.ScreenService
import org.airanis.core.Message
import org.airanis.core.R
import org.airanis.core.WakeModel
import org.airanis.core.WakeService
import org.json.JSONObject

/**
 * The voice assistant: listens, sends what was said to the harness (tools included, short spoken answers), says the
 * answer, and listens again. The exchange is an ordinary conversation (origin "voice"), found later in the drawer.
 * It listens for one request each time the circle is touched (and once more when its answer is a question). The ear
 * at the top right turns continuous listening on (off by default): the phone then hears the wake word ("Airanis"…,
 * Settings › Assistant) even with the app closed or the screen off, with nothing sent before it ([WakeService]).
 */
class AssistantActivity : AppCompatActivity() {
    private lateinit var settings: AssistantSettings
    private lateinit var orb: VoiceOrb
    private lateinit var state: TextView
    private lateinit var heard: TextView
    private lateinit var said: TextView
    private var listener: Listener? = null
    private var speaker: Speaker? = null
    private var chat: Job? = null
    private var call: Call? = null
    private var running = false
    private val store by lazy { ConversationStore(this) }
    private var conversation = Conversation(title = "", extra = JSONObject().put("origin", "voice"))
    private lateinit var shown: LiveBar              // the camera or the screen, while the person shows it

    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) begin() else show(getString(R.string.airanis_assistant_mic_needed))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = AssistantSettings(this)
        lifecycleScope.launch(Dispatchers.IO) { runCatching { settings.refresh() } }   // name and voice of the personality
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val c = this
        Ui.window(this)
        val name = settings.name
        shown = LiveBar(this)
        orb = VoiceOrb(c, Ui.accent(c)).apply {
            contentDescription = getString(R.string.airanis_assistant_toggle)
            isClickable = true
            setOnClickListener { if (running) pause() else begin() }
        }
        state = Ui.text(c, "", Ui.T.BODY, Ui.muted(c)).apply { gravity = Gravity.CENTER }
        heard = Ui.text(c, "", Ui.T.BODY).apply { gravity = Gravity.CENTER }
        said = Ui.text(c, "", Ui.T.BODY).apply { gravity = Gravity.CENTER; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE }
        shown.onChange = { if (shown.kind.isNotEmpty() && !running) begin() }
        // Asked from the notification, in front of another app: the person's next words are the question.
        ScreenService.onAsk = { speaker?.stop(); if (running) { stopBargeIn(); listen() } else begin() }
        setContentView(Ui.column(c).apply {
            setBackgroundColor(Ui.bg(c))
            addView(Ui.topBar(c, name, actions = listOf(
                Ui.Action(R.drawable.airanis_ic_ear, getString(R.string.airanis_assistant_continuous)) {
                    WakeSetup.toggle(this@AssistantActivity) { renderEar(); if (!running) idle() }
                },
                Ui.Action(R.drawable.airanis_ic_eye, getString(R.string.airanis_live)) { shown.choose() },
                Ui.Action(R.drawable.airanis_ic_settings, getString(R.string.airanis_settings)) {
                    startActivity(Intent(c, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_TAB, "assistant"))
                },
                Ui.Action(R.drawable.airanis_ic_new_chat, getString(R.string.airanis_assistant_open_chat)) {
                    if (conversation.messages.isNotEmpty()) ChatActivity.open(c, conversation.id, back = false); finish()
                })), Ui.lp())
            addView(shown.view, Ui.lp().apply { val m = Ui.dp(c, 16); setMargins(m, m / 2, m, 0) })
            addView(Ui.column(c).apply {
                gravity = Gravity.CENTER
                setPadding(Ui.dp(c, 28), 0, Ui.dp(c, 28), Ui.dp(c, 40))
                addView(heard, Ui.lp().apply { bottomMargin = Ui.dp(c, 28) })
                addView(orb, LinearLayout.LayoutParams(Ui.dp(c, 220), Ui.dp(c, 220)))
                addView(state, Ui.lp().apply { topMargin = Ui.dp(c, 22) })
                // All that is said is written, however long: for whoever does not hear it, or not well.
                addView(android.widget.ScrollView(c).apply { addView(said, android.widget.FrameLayout.LayoutParams(-1, -2)) }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = Ui.dp(c, 28) })
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        })
        show(getString(R.string.airanis_assistant_tap))
        renderEar()
        swipe = android.view.GestureDetector(c, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, vx: Float, vy: Float): Boolean {
                val dx = e2.x - (e1?.x ?: e2.x)
                if (kotlin.math.abs(dx) < Ui.dp(c, 80) || kotlin.math.abs(vx) < 2 * kotlin.math.abs(vy)) return false
                clear(); return true
            }
        })
    }

    private var swipe: android.view.GestureDetector? = null

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (swipe?.onTouchEvent(ev) == true) return true
        return super.dispatchTouchEvent(ev)
    }

    /** A swipe sideways: the discussion is put away (kept in the conversations) and a new one starts. */
    private fun clear() {
        val wasRunning = running
        pause()
        conversation = Conversation(title = "", extra = JSONObject().put("origin", "voice"))
        heard.text = ""; said.text = ""
        listOf(heard, said).forEach { it.alpha = 0f; it.animate().alpha(1f).setDuration(250).start() }
        show(getString(R.string.airanis_assistant_cleared))
        if (wasRunning) begin()
    }

    override fun onResume() {
        super.onResume()
        settings = AssistantSettings(this)
        renderEar()
        if (!Auth(this).isSignedIn) { show(getString(R.string.airanis_sign_in_first)); return }
        if (settings.continuous) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) { setShowWhenLocked(true); setTurnScreenOn(true) }
            WakeService.onWake = { runOnUiThread { if (!isFinishing) { speaker?.stop(); begin() } } }
            WakeService.start(this)
        }
        intent?.removeExtra(WakeService.EXTRA_LISTEN)
        begin()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(WakeService.EXTRA_LISTEN, false)) { pause(); begin() }
    }

    override fun onPause() {
        WakeService.onWake = null
        super.onPause()
        shown.away()                                // the camera stops; a shared screen goes on, and so does the talk
        if (shown.kind == Live.SCREEN && !isFinishing) return
        pause()
        if (settings.continuous) WakeService.resume()
    }

    override fun onDestroy() {
        ScreenService.onAsk = null
        if (isFinishing) shown.stop()
        shown.release()
        pause()
        super.onDestroy()
    }

    /** The ear: green while continuous listening is on. */
    private fun renderEar() {
        val ear = window.decorView.findViewWithTag<FrameLayout>("action_0") ?: return
        val on = settings.continuous
        ear.background = Ui.pressable(this, Ui.oval(if (on) EAR_ON else Ui.surface2(this)))
        (ear.getChildAt(0) as? android.widget.ImageView)?.setColorFilter(if (on) android.graphics.Color.WHITE else Ui.fg(this))
    }

    private fun show(s: String) { state.text = s }

    /** Waits for a touch of the circle, or for the wake word with continuous listening. */
    private fun idle() {
        pause()
        if (settings.continuous && WakeModel.ready(this)) {
            WakeService.resume()
            show(getString(R.string.airanis_assistant_say_name, settings.wakeName.label))
        } else show(getString(R.string.airanis_assistant_tap))
    }

    private fun level(v: Float) { orb.level = v }

    private fun begin() {
        if (running) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            askMic.launch(Manifest.permission.RECORD_AUDIO); return
        }
        running = true
        WakeService.pause()           // the microphone is the assistant's while it listens
        listener = Listener.make(this, lifecycleScope, settings.stt)
        speaker = Speaker.make(this, lifecycleScope, settings)
        listen()
    }

    private fun pause() {
        stopBargeIn()
        running = false
        call?.cancel(); chat?.cancel()
        listener?.release(); listener = null
        speaker?.release(); speaker = null
        level(0f); orb.mode = VoiceOrb.Mode.IDLE
        show(getString(R.string.airanis_assistant_paused))
    }

    private fun listen() {
        if (!running) return
        show(getString(R.string.airanis_assistant_listening))
        orb.mode = VoiceOrb.Mode.LISTENING
        listener?.start(onResult = { text -> if (running) heardText(text) }, onError = { e ->
            if (!running) return@start
            show(getString(R.string.airanis_assistant_error, e))
            val shown = state.text; idle(); show(shown.toString())
        }, onLevel = ::level)
    }

    private fun heardText(raw: String) {
        level(0f)
        val text = raw.trim()
        if (text.isEmpty()) { idle(); return }
        heard.text = text
        ask(text)
    }

    private fun ask(text: String) {
        show(getString(R.string.airanis_status_thinking))
        orb.mode = VoiceOrb.Mode.THINKING
        val now = System.currentTimeMillis()
        conversation = conversation.copy(title = conversation.title.ifBlank { text.take(60) },
            messages = conversation.messages + Message("user", text), updatedAt = now)
        store.save(conversation)
        val pictures = shown.pictures()
        val options = ChatOptions.load(this).copy(live = if (pictures.isEmpty()) "" else shown.kind)
        // For this answer only: the conversation is kept without them.
        val asked = conversation.messages.let { if (pictures.isEmpty()) it else it.dropLast(1) + it.last().copy(images = pictures) }
        val memories = if (options.memory) Airanis.config.chatMemories() else emptyList()
        chat = lifecycleScope.launch(Dispatchers.IO) {
            val buffer = StringBuilder()
            var failed: String? = null
            runCatching {
                HarnessApi.chat(asked, options, memories, "", conversationId = conversation.id,
                    assistant = settings.name, onCall = { call = it }) { e ->
                    when (e) {
                        is HarnessApi.Event.Text -> buffer.append(e.text)
                        is HarnessApi.Event.Status -> if (e.status == "tool") lifecycleScope.launch {
                            show(getString(R.string.airanis_status_tool, e.detail.substringBefore('.')))
                        }
                        is HarnessApi.Event.Failed -> failed = e.message
                        is HarnessApi.Event.Done -> {}
                        is HarnessApi.Event.Ask -> requested = e
                        is HarnessApi.Event.Device -> device.run(e.action)
                        is HarnessApi.Event.Made -> {}      // kept in the Creations; the answer says so
                        is HarnessApi.Event.Called -> {}
                        is HarnessApi.Event.Shown -> {}       // drawn in the chat; here the answer is spoken
                    }
                }
            }.onFailure { if (running) failed = it.message ?: "network" }
            withContext(Dispatchers.Main) {
                if (!running) return@withContext
                val answer = buffer.toString().trim()
                if (answer.isNotEmpty()) {
                    conversation = conversation.copy(messages = conversation.messages + Message("assistant", answer), updatedAt = System.currentTimeMillis())
                    store.save(conversation)
                    lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }
                }
                speak(answer.ifEmpty { getString(R.string.airanis_assistant_failed, failed.orEmpty()) })
            }
        }
    }

    /** Phone actions the assistant asks for (a timer, the flashlight, a call made ready…). */
    private val device = org.airanis.core.DeviceRunner(this)

    /** A tool asked for a barcode (scanned here, then sent like a spoken sentence) or a picture (in the chat). */
    private var requested: HarnessApi.Event.Ask? = null
    private val scanner = org.airanis.core.BarcodeScanner(this) { code -> heardText(getString(R.string.airanis_scanned_code, code)) }

    /** After the answer was said: true when a tool's request took over (scanner or chat). */
    private fun deviceAsked(): Boolean {
        val a = requested ?: return false
        requested = null
        when (a.kind) {
            "barcode" -> scanner.scan(a.prompt.ifBlank { getString(R.string.airanis_scan_hint) })
            "photo" -> { startActivity(Intent(this, ChatActivity::class.java).putExtra(ChatActivity.EXTRA_CONVERSATION, conversation.id)
                .putExtra(ChatActivity.EXTRA_ASK_PHOTO, true)); finish() }
            else -> return false
        }
        return true
    }

    private fun speak(text: String) {
        said.text = text
        show(getString(R.string.airanis_assistant_speaking))
        orb.mode = VoiceOrb.Mode.SPEAKING
        // A question waits for its answer; while something is shown, the talk goes on until nothing more is said.
        val again = text.trimEnd().endsWith("?") || shown.kind.isNotEmpty()
        val s = speaker ?: run { if (deviceAsked()) return; if (again) listen() else idle(); return }
        // Speaking over the assistant stops it and listens (setting "Interrupt by voice", on by default). Started with
        // the sound, not before: it measures the assistant's own voice first, so as not to take it for the person's.
        s.speak(spoken(text), onStart = {
            if (settings.bargeIn && running && bargeIn == null) bargeIn = org.airanis.core.VoiceBargeIn({ v -> runOnUiThread { level(v) } }) {
                runOnUiThread { if (!isFinishing && running) { s.stop(); stopBargeIn(); listen() } }
            }.also { it.start(this) }
        }) { stopBargeIn(); if (deviceAsked()) return@speak; if (again) listen() else idle() }
    }

    private var bargeIn: org.airanis.core.VoiceBargeIn? = null

    private fun stopBargeIn() { bargeIn?.stop(); bargeIn = null }

    companion object {
        private const val EAR_ON = 0xFF1E9E5A.toInt()

        fun open(c: Context) = c.startActivity(Intent(c, AssistantActivity::class.java))

        /** The answer without markdown marks, which speech would read aloud. */
        fun spoken(s: String) = Cast.spoken(s).replace(Regex("```[\\s\\S]*?```"), "")
            .replace(Regex("!?\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
            .replace(Regex("[*_`#>|]+"), "")
            .replace(Regex("(?m)^\\s*[-•]\\s+"), "")
            .trim()
    }
}
