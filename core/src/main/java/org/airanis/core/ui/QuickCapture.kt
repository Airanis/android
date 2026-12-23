package org.airanis.core.ui

import android.Manifest
import android.content.pm.PackageManager
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import org.airanis.core.AssistantSettings
import org.airanis.core.ChatOptions
import org.airanis.core.Conversation
import org.airanis.core.ConversationStore
import org.airanis.core.HarnessApi
import org.airanis.core.Message
import org.airanis.core.R

/**
 * Quick capture, from the home page: one sentence, typed or said ("buy bread tomorrow", "dentist Tuesday 3pm",
 * "tell Mum I'm late"), that the assistant acts on with its tools (tasks, calendar, messages, reminders) and confirms
 * in a line. Nothing goes to the chat history: the exchange lives in this sheet only (a short follow-up is possible
 * when the assistant asks for something missing), unless the person chooses "Open as a chat".
 */
class QuickCapture(private val a: AppCompatActivity) {
    private val dialog = BottomSheetDialog(a)
    private val field: EditText
    private val log: LinearLayout
    private val status: TextView
    private val mic: View
    private val openChat: View
    private val messages = mutableListOf<Message>()
    private var job: Job? = null
    private var call: Call? = null
    private var listener: Listener? = null

    init {
        val c = a
        field = Ui.field(c, c.getString(R.string.airanis_capture_hint)).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 4
        }
        log = Ui.column(c)
        status = Ui.text(c, "", Ui.T.SMALL, Ui.muted(c)).apply { visibility = View.GONE }
        mic = Ui.iconButton(c, R.drawable.airanis_ic_mic, c.getString(R.string.airanis_dictate), 40) { listen() }
        openChat = Ui.text(c, c.getString(R.string.airanis_capture_open_chat), Ui.T.SMALL, Ui.accent(c)).apply {
            visibility = View.GONE
            setPadding(0, Ui.dp(c, 10), 0, 0)
            setOnClickListener { asChat() }
        }
        dialog.setContentView(Ui.column(c).apply {
            setPadding(Ui.dp(c, 20), Ui.dp(c, 16), Ui.dp(c, 20), Ui.dp(c, 20))
            addView(Ui.text(c, c.getString(R.string.airanis_capture), Ui.T.TITLE))
            addView(Ui.text(c, c.getString(R.string.airanis_capture_intro), Ui.T.SMALL, Ui.muted(c)).apply {
                setPadding(0, Ui.dp(c, 4), 0, Ui.dp(c, 12))
            })
            addView(log, Ui.lp())
            addView(status, Ui.lp().apply { bottomMargin = Ui.dp(c, 8) })
            addView(Ui.row(c).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(field, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = Ui.dp(c, 8) })
                addView(mic)
                addView(Ui.iconButton(c, R.drawable.airanis_ic_send, c.getString(R.string.airanis_send), 40) { send() },
                    LinearLayout.LayoutParams(-2, -2).apply { marginStart = Ui.dp(c, 4) })
            }, Ui.lp())
            addView(openChat, Ui.lp())
        })
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.setOnDismissListener { call?.cancel(); job?.cancel(); listener?.release(); listener = null }
    }

    fun show(voice: Boolean = false) {
        dialog.show()
        if (voice) listen() else { field.requestFocus(); dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE) }
    }

    private fun line(text: String, mine: Boolean) {
        log.addView(Ui.text(a, text, Ui.T.BODY, if (mine) Ui.muted(a) else Ui.fg(a)).apply {
            setTextIsSelectable(true)
            setPadding(0, Ui.dp(a, 2), 0, Ui.dp(a, 8))
        }, Ui.lp())
    }

    private fun say(s: String?) { status.text = s.orEmpty(); status.visibility = if (s.isNullOrBlank()) View.GONE else View.VISIBLE }

    private fun listen() {
        if (ContextCompat.checkSelfPermission(a, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(a, arrayOf(Manifest.permission.RECORD_AUDIO), 41); return
        }
        if (listener != null) { listener?.stop(); return }
        val l = Listener.make(a, a.lifecycleScope, AssistantSettings(a).stt)
        listener = l
        mic.alpha = 0.5f
        say(a.getString(R.string.airanis_assistant_listening))
        l.start(onResult = { text ->
            l.release(); listener = null; mic.alpha = 1f; say(null)
            if (text.isNotBlank()) { field.setText(text); send() }
        }, onError = { e ->
            l.release(); listener = null; mic.alpha = 1f; say(a.getString(R.string.airanis_assistant_error, e))
        }, onLevel = { v -> mic.scaleX = 1f + v * 0.2f; mic.scaleY = mic.scaleX })
    }

    private fun send() {
        val text = field.text.toString().trim()
        if (text.isEmpty() || job?.isActive == true) return
        field.setText("")
        line(text, mine = true)
        // No network: kept, carried out when it is back; the answer comes as a notification.
        if (!org.airanis.core.Net.online(a)) {
            org.airanis.core.Outbox.capture(a, text)
            line(a.getString(R.string.airanis_capture_queued), mine = false)
            return
        }
        messages += Message("user", text)
        say(a.getString(R.string.airanis_status_thinking))
        // Temporary: no memory fed, no history; the server adds the quick capture's tools and its short style.
        val options = ChatOptions.load(a).copy(tools = emptySet(), temporary = true, think = false)
        job = a.lifecycleScope.launch(Dispatchers.IO) {
            val buffer = StringBuilder()
            var failed: String? = null
            runCatching {
                HarnessApi.chat(messages.toList(), options, emptyList(), "", capture = true, onCall = { call = it }) { e ->
                    when (e) {
                        is HarnessApi.Event.Text -> buffer.append(e.text)
                        is HarnessApi.Event.Status -> if (e.status == "tool") a.lifecycleScope.launch {
                            say(a.getString(R.string.airanis_status_tool, e.detail.substringBefore('.')))
                        }
                        is HarnessApi.Event.Failed -> failed = e.message
                        is HarnessApi.Event.Done -> {}
                        is HarnessApi.Event.Ask -> {}       // a quick capture opens nothing: the answer says what to do
                        is HarnessApi.Event.Device -> a.runOnUiThread { android.widget.Toast.makeText(a, org.airanis.core.DeviceActions.run(a, e.action), android.widget.Toast.LENGTH_SHORT).show() }
                        is HarnessApi.Event.Made -> {}      // kept in the Creations; the answer says so
                        is HarnessApi.Event.Called -> {}
                        is HarnessApi.Event.Shown -> {}       // drawn in the chat; here the answer is spoken
                    }
                }
            }.onFailure { failed = it.message ?: "network" }
            withContext(Dispatchers.Main) {
                say(null)
                val answer = buffer.toString().trim()
                if (answer.isNotEmpty()) { messages += Message("assistant", answer); line(answer, mine = false) }
                else line(a.getString(R.string.airanis_assistant_failed, failed.orEmpty()), mine = false)
                openChat.visibility = View.VISIBLE
            }
        }
    }

    /** Keeps the exchange as an ordinary conversation, and opens it. */
    private fun asChat() {
        if (messages.isEmpty()) return
        val conv = Conversation(title = messages.first().content.take(60), messages = messages.toList())
        ConversationStore(a).save(conv)
        dialog.dismiss()
        ChatActivity.open(a, conv.id)
    }
}
