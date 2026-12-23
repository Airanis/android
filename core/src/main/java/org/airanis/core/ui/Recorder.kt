package org.airanis.core.ui

import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.HarnessApi
import org.airanis.core.R
import org.airanis.core.Widget
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Date

/**
 * The "recorder" widget: a small studio. The person records (an audio interface on USB is preferred, in stereo when
 * it can), the takes stay on the phone, each one can be played, renamed, shared, deleted, and sent to the tools the
 * widget names: what they answer (sounds, a tablature, a text…) is kept under the take.
 *
 *     {"id": str (the takes are kept by it; default "recorder"),
 *      "actions": [{"label": str, "tool": "group.tool", "args": {…}, "fields": [… as Forms]}],
 *      "hint": str}                                                            shown while there is no take
 *
 * A take goes to a tool as a file of the call (the hidden "files" of the tools, as from a chat). A tool still working
 * when the screen closes goes on; its result is kept when it comes. Nothing leaves the phone but for an action.
 */
object Recorder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val working = mutableMapOf<String, String>()          // take id → action running on it
    private var changed: (() -> Unit)? = null
    private var recorder: MediaRecorder? = null
    private var recording: File? = null
    private var recordingKey = ""
    private var recordingSource = ""
    private var startedAt = 0L
    private var player: MediaPlayer? = null
    private var playingId = ""

    fun view(c: Context, d: JSONObject): View {
        val key = d.optString("id").ifBlank { "recorder" }.replace(Regex("[^A-Za-z0-9_~-]"), "_")
        val actions = d.optJSONArray("actions")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
            ?.filter { it.optString("tool").contains('.') }.orEmpty()
        val root = Ui.column(c)
        fun draw() { root.removeAllViews(); build(c, root, key, actions, d.optString("hint")) { draw() } }
        draw()
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { changed = { draw() } }
            override fun onViewDetachedFromWindow(v: View) {
                changed = null
                stopPlaying()
                if (recorder != null && recordingKey == key) finish(c)       // leaving the screen ends the take, kept
            }
        })
        changed = { draw() }
        return root
    }

    // Takes, kept as a JSON list in the app's files -------------------------------------------------------------

    private fun dir(c: Context) = File(c.filesDir, "recorder").apply { mkdirs() }
    private fun listFile(c: Context, key: String) = File(dir(c), "$key.json")
    private fun takes(c: Context, key: String): JSONArray = runCatching { JSONArray(listFile(c, key).readText()) }.getOrDefault(JSONArray())
    private fun saveTakes(c: Context, key: String, a: JSONArray) { listFile(c, key).writeText(a.toString()) }
    private fun edit(c: Context, key: String, id: String, change: (JSONObject) -> Unit) {
        val a = takes(c, key)
        for (i in 0 until a.length()) a.optJSONObject(i)?.takeIf { it.optString("id") == id }?.let(change)
        saveTakes(c, key, a)
    }

    private fun build(c: Context, root: LinearLayout, key: String, actions: List<JSONObject>, hint: String, redraw: () -> Unit) {
        val live = recorder != null && recordingKey == key
        val clock = Ui.text(c, if (live) "0:00" else c.getString(R.string.airanis_recorder_record), Ui.T.HEADLINE).apply {
            gravity = Gravity.CENTER; if (live) textSize = 36f
        }
        root.addView(clock, Ui.lp())
        val level = View(c).apply { background = Ui.round(Ui.accent(c), 4f, c) }
        val bar = FrameLayout(c).apply { background = Ui.round(Ui.surface2(c), 4f, c); addView(level, FrameLayout.LayoutParams(0, -1)) }
        if (live) root.addView(bar, Ui.lp(h = Ui.dp(c, 8)).apply { topMargin = Ui.dp(c, 10) })
        root.addView(Ui.button(c, c.getString(if (live) R.string.airanis_recorder_stop else R.string.airanis_recorder_record)) {
            if (recorder != null) { finish(c); redraw() }
            else if (Tuner.mic(c)) { begin(c, key); redraw() }
        }, Ui.lp().apply { topMargin = Ui.dp(c, 12) })
        val source = if (live) recordingSource else Tuner.Usb.input(c)?.let { Tuner.Usb.name(c, it) + if (Tuner.Usb.stereo(it)) " · " + c.getString(R.string.airanis_recorder_stereo) else "" }
        source?.takeIf { it.isNotBlank() }?.let {
            root.addView(Ui.text(c, c.getString(R.string.airanis_recorder_by, it), Ui.T.SMALL, Ui.muted(c)).apply {
                gravity = Gravity.CENTER; setPadding(0, Ui.dp(c, 6), 0, 0)
            }, Ui.lp())
        }
        if (live) scope.launch {
            while (recorder != null && clock.isAttachedToWindow) {
                val s = (SystemClock.elapsedRealtime() - startedAt) / 1000
                clock.text = "%d:%02d".format(s / 60, s % 60)
                val amp = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)
                (level.layoutParams as FrameLayout.LayoutParams).width = (bar.width * (amp / 32767f).coerceIn(0f, 1f)).toInt()
                level.requestLayout()
                delay(120)
            }
        }

        val all = takes(c, key)
        if (all.length() == 0) {
            if (hint.isNotBlank()) root.addView(Ui.text(c, hint, Ui.T.SMALL, Ui.muted(c)).apply { setPadding(0, Ui.dp(c, 12), 0, 0) }, Ui.lp())
            return
        }
        for (i in all.length() - 1 downTo 0) {
            val t = all.optJSONObject(i) ?: continue
            root.addView(take(c, key, t, actions, redraw), Ui.lp().apply { topMargin = Ui.dp(c, 14) })
        }
    }

    private fun take(c: Context, key: String, t: JSONObject, actions: List<JSONObject>, redraw: () -> Unit): View = Ui.column(c).apply {
        val id = t.optString("id")
        background = Ui.round(Ui.surface2(c), 12f, c)
        setPadding(Ui.dp(c, 12), Ui.dp(c, 10), Ui.dp(c, 12), Ui.dp(c, 10))
        addView(Ui.row(c).apply {
            addView(Ui.iconButton(c, if (playingId == id) R.drawable.airanis_ic_stop else R.drawable.airanis_ic_play,
                c.getString(R.string.airanis_recorder_listen), 38) { play(c, t); redraw() })
            addView(Ui.column(c).apply {
                setPadding(Ui.dp(c, 10), 0, 0, 0)
                addView(Ui.text(c, t.optString("title"), Ui.T.BODY_M, Ui.fg(c), 2))
                val secs = t.optDouble("seconds", 0.0).toInt()
                if (secs > 0) addView(Ui.text(c, "%d:%02d".format(secs / 60, secs % 60), Ui.T.CAPTION, Ui.muted(c)))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Ui.iconButton(c, R.drawable.airanis_ic_more, c.getString(R.string.airanis_recorder_more), 38) { menu(c, key, t, redraw) })
        }, Ui.lp())
        working[id]?.let { what ->
            addView(Ui.text(c, c.getString(R.string.airanis_recorder_working, what), Ui.T.SMALL, Ui.accent(c)).apply { setPadding(0, Ui.dp(c, 8), 0, 0) }, Ui.lp())
        }
        if (actions.isNotEmpty() && working[id] == null) addView(FlowLayout(c).apply {
            actions.forEach { a -> addView(Ui.chip(c, a.optString("label").ifBlank { a.optString("tool") }, false) { act(c, key, t, a) }) }
        }, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
        val results = t.optJSONArray("results") ?: JSONArray()
        for (i in results.length() - 1 downTo 0) {
            val r = results.optJSONObject(i) ?: continue
            val ws = r.optJSONArray("widgets")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map(Widget::from) }.orEmpty()
            addView(Ui.row(c).apply {
                addView(Ui.text(c, r.optString("label"), Ui.T.CAPTION, Ui.muted(c)), LinearLayout.LayoutParams(0, -2, 1f))
                addView(Ui.text(c, "×", Ui.T.LABEL, Ui.muted(c)).apply {
                    setPadding(Ui.dp(c, 10), 0, Ui.dp(c, 4), 0)
                    contentDescription = c.getString(R.string.airanis_delete)
                    setOnClickListener { edit(c, key, id) { o -> o.optJSONArray("results")?.remove(i) }; redraw() }
                })
            }, Ui.lp().apply { topMargin = Ui.dp(c, 10) })
            if (ws.isEmpty()) addView(Widgets.view(c, Widget("", "markdown", "", JSONObject().put("text", r.optString("text")))), Ui.lp())
            ws.forEach { w -> addView(Widgets.view(c, w), Ui.lp().apply { topMargin = Ui.dp(c, 4) }) }
        }
    }

    // Recording ----------------------------------------------------------------------------------------------------

    @SuppressLint("MissingPermission")
    private fun begin(c: Context, key: String) {
        val f = File(dir(c), "$key-${System.currentTimeMillis()}.m4a")
        val usb = Tuner.Usb.input(c)
        val stereo = usb != null && Tuner.Usb.stereo(usb)
        @Suppress("DEPRECATION")
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(c) else MediaRecorder()
        fun setUp(source: Int) {
            r.setAudioSource(source)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            if (usb != null) { r.setAudioSamplingRate(48000); r.setAudioEncodingBitRate(if (stereo) 256_000 else 192_000); r.setAudioChannels(if (stereo) 2 else 1) }
            else { r.setAudioSamplingRate(44100); r.setAudioEncodingBitRate(160_000); r.setAudioChannels(1) }
            if (usb != null && Build.VERSION.SDK_INT >= 28) r.setPreferredDevice(usb)
            r.setOutputFile(f.absolutePath)
        }
        val ok = runCatching { setUp(MediaRecorder.AudioSource.UNPROCESSED); r.prepare(); r.start() }.isSuccess ||
            runCatching { r.reset(); setUp(MediaRecorder.AudioSource.MIC); r.prepare(); r.start() }.isSuccess
        if (!ok) { r.release(); f.delete(); Toast.makeText(c, R.string.airanis_unavailable, Toast.LENGTH_LONG).show(); return }
        stopPlaying()
        recorder = r; recording = f; recordingKey = key; startedAt = SystemClock.elapsedRealtime()
        recordingSource = usb?.let { Tuner.Usb.name(c, it) + if (stereo) " · " + c.getString(R.string.airanis_recorder_stereo) else "" }.orEmpty()
    }

    private fun finish(c: Context) {
        val r = recorder ?: return
        val f = recording
        val seconds = (SystemClock.elapsedRealtime() - startedAt) / 1000.0
        runCatching { r.stop() }
        r.release()
        recorder = null; recording = null
        if (f != null && f.length() > 0 && seconds >= 1) {
            val a = takes(c, recordingKey)
            a.put(JSONObject().put("id", f.nameWithoutExtension).put("file", f.name).put("seconds", seconds)
                .put("title", c.getString(R.string.airanis_recorder_take, DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date())) +
                    recordingSource.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()))
            saveTakes(c, recordingKey, a)
        } else f?.delete()
    }

    // Playing, menu ------------------------------------------------------------------------------------------------

    private fun play(c: Context, t: JSONObject) {
        val id = t.optString("id")
        val again = playingId == id
        stopPlaying()
        if (again) return
        val f = File(dir(c), t.optString("file"))
        player = runCatching { MediaPlayer().apply {
            setDataSource(f.path); setOnCompletionListener { stopPlaying(); changed?.invoke() }; prepare(); start()
        } }.getOrNull()
        if (player == null) Toast.makeText(c, R.string.airanis_unavailable, Toast.LENGTH_SHORT).show() else playingId = id
    }

    private fun stopPlaying() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null; playingId = ""
    }

    private fun safeName(t: JSONObject) = t.optString("title").replace(Regex("[^\\p{L}\\p{N} .()_-]+"), "_").trim().take(60).ifBlank { "take" }

    private fun menu(c: Context, key: String, t: JSONObject, redraw: () -> Unit) {
        val id = t.optString("id")
        val f = File(dir(c), t.optString("file"))
        val items = listOf(
            c.getString(R.string.airanis_rename) to {
                val field = Ui.field(c, "", t.optString("title"))
                AlertDialog.Builder(c).setTitle(R.string.airanis_rename)
                    .setView(Ui.column(c).apply { setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0); addView(field) })
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        field.text.toString().trim().takeIf { it.isNotEmpty() }?.let { v -> edit(c, key, id) { it.put("title", v) }; redraw() }
                    }.show()
            },
            c.getString(R.string.airanis_share) to {
                runCatching {
                    val copy = File(File(c.cacheDir, "airanis-exports").apply { mkdirs() }, safeName(t) + "." + f.extension)
                    f.copyTo(copy, overwrite = true)
                    org.airanis.core.ConversationExport.share(c, copy, "audio/mp4")
                }.onFailure { Toast.makeText(c, R.string.airanis_unavailable, Toast.LENGTH_SHORT).show() }
            },
            c.getString(R.string.airanis_delete) to {
                AlertDialog.Builder(c).setMessage(c.getString(R.string.airanis_recorder_delete, t.optString("title")))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.airanis_delete) { _, _ ->
                        if (playingId == id) stopPlaying()
                        f.delete()
                        val a = takes(c, key)
                        saveTakes(c, key, JSONArray((0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.optString("id") != id }))
                        redraw()
                    }.show()
            },
        )
        AlertDialog.Builder(c).setTitle(t.optString("title")).setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }.show()
    }

    // Actions --------------------------------------------------------------------------------------------------------

    private fun act(c: Context, key: String, t: JSONObject, a: JSONObject) {
        val fields = a.optJSONArray("fields")?.let { f -> (0 until f.length()).mapNotNull { f.optJSONObject(it) } }.orEmpty()
        val args = JSONObject((a.optJSONObject("args") ?: JSONObject()).toString())
        if (!args.has("title")) args.put("title", t.optString("title"))
        Forms.ask(c, a.optString("label"), fields, args) { run(c.applicationContext, key, t, a, it) }
    }

    private fun run(c: Context, key: String, t: JSONObject, a: JSONObject, args: JSONObject) {
        val id = t.optString("id")
        val label = a.optString("label").ifBlank { a.optString("tool") }
        if (working.containsKey(id)) return
        working[id] = label
        changed?.invoke()
        val (group, tool) = a.optString("tool").split(".", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        scope.launch {
            val got = withContext(Dispatchers.IO) {
                runCatching {
                    val f = File(dir(c), t.optString("file"))
                    check(f.exists()) { c.getString(R.string.airanis_unavailable) }
                    val files = JSONArray().put(JSONObject().put("name", safeName(t) + "." + f.extension).put("type", "audio/mp4")
                        .put("data", Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)))
                    HarnessApi.toolCall(group, tool, args, files)
                }
            }
            working.remove(id)
            val (text, widgets) = got.getOrElse { (it.message ?: c.getString(R.string.airanis_unavailable)) to emptyList() }
            edit(c, key, id) { o ->
                val res = o.optJSONArray("results") ?: JSONArray().also { o.put("results", it) }
                res.put(JSONObject().put("label", label).put("text", text).put("widgets", JSONArray(widgets.map { it.toJson() })))
            }
            changed?.invoke() ?: Toast.makeText(c, c.getString(R.string.airanis_recorder_done, label), Toast.LENGTH_SHORT).show()
        }
    }
}
