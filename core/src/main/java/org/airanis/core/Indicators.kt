package org.airanis.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Memories a group shares (a family, a team): the gateway lists the person's groups that have one (GET /auth/me,
 * "shared_memories", set by the server's [memory] shared_groups) and checks membership on every request. Each can be
 * turned off on this phone. The chat sends them as "shared": read with the person's own memory, written only when
 * the person asks to remember something for the group.
 */
object SharedMemories {
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("airanis_shared_memories", Context.MODE_PRIVATE)

    /** Groups of this person that share a memory (as last read from the gateway). */
    fun groups(c: Context): List<String> = prefs(c).getString("groups", "").orEmpty().split(',').filter { it.isNotBlank() }

    fun enabled(c: Context, group: String) = !prefs(c).getBoolean("off:$group", false)

    fun setEnabled(c: Context, group: String, on: Boolean) = prefs(c).edit().putBoolean("off:$group", !on).apply()

    /** The names the chat sends: "group.<group>.<memory>". */
    fun names(c: Context): List<String> = groups(c).filter { enabled(c, it) }.map { "group.$it.${Airanis.config.memoryName}" }

    /** Blocking: reads the groups again from the gateway. */
    fun refresh(c: Context) {
        if (!Auth(c).isSignedIn) return
        val arr = runCatching { Gateway.json(Gateway.request("/auth/me")).optJSONArray("shared_memories") }.getOrNull() ?: return
        prefs(c).edit().putString("groups", (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }.joinToString(",")).apply()
    }
}

/** What is waiting to be sent, and how the last background sync went, for the "Sync" row of the settings. */
object SyncHealth {
    data class Report(val offline: Boolean, val pending: Int, val outbox: Int, val lastOk: Long, val lastError: Long, val error: String) {
        /** Problems only: an error newer than the last success, or changes still waiting while online. */
        val ok get() = !offline && pending == 0 && outbox == 0 && lastError <= lastOk
    }

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("airanis_sync_health", Context.MODE_PRIVATE)
    private val STORES = listOf("airanis_sync", "airanis_sync_task", "airanis_sync_event", "airanis_sync_project",
        "airanis_sync_reminder", "airanis_sync_preference", "airanis_sync_capture")

    fun report(c: Context): Report {
        val app = c.applicationContext
        val pending = STORES.sumOf { app.getSharedPreferences(it, Context.MODE_PRIVATE).all.size }
        val p = prefs(c)
        return Report(!Net.online(app), pending, Outbox.count(app), p.getLong("ok", 0), p.getLong("error", 0), p.getString("message", "").orEmpty())
    }

    fun succeeded(c: Context) = prefs(c).edit().putLong("ok", System.currentTimeMillis()).apply()

    fun failed(c: Context, what: String, e: Throwable) = prefs(c).edit().putLong("error", System.currentTimeMillis())
        .putString("message", "$what: ${e.message ?: e.javaClass.simpleName}".take(200)).apply()
}

/** How full the model's context was at the last answer of a conversation (from the harness's last event). */
object ContextGauge {
    data class Reading(val tokens: Int, val size: Int, val compressAt: Int, val compressed: Int) {
        /** Share of the context used, 0..100 (0 when the server does not say its size). */
        val percent get() = if (size > 0) (tokens * 100 / size).coerceIn(0, 100) else 0
        fun toJson(): JSONObject = JSONObject().put("tokens", tokens).put("size", size).put("compress_at", compressAt).put("compressed", compressed)

        companion object {
            fun from(j: JSONObject?) = j?.let { Reading(it.optInt("tokens"), it.optInt("size"), it.optInt("compress_at"), it.optInt("compressed")) }
        }
    }

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("airanis_context", Context.MODE_PRIVATE)

    fun save(c: Context, conversationId: String, r: Reading?) {
        if (conversationId.isBlank() || r == null) return
        prefs(c).edit().putString(conversationId, r.toJson().toString()).apply()
    }

    fun get(c: Context, conversationId: String): Reading? =
        prefs(c).getString(conversationId, null)?.let { runCatching { Reading.from(JSONObject(it)) }.getOrNull() }
}

/** The person's usage, from the harness's log (GET /usage): metadata only, never what was said. */
object UsageApi {
    /** The harness's usage summary (usage.py): totals, by day, model, project, origin, mini-app, tool, account. */
    fun summary(days: Int, everyone: Boolean = false): JSONObject =
        Gateway.json(Gateway.request("${Airanis.config.harnessPath}/usage?days=$days" + if (everyone) "&everyone=true" else ""))
}

/**
 * Interrupting the assistant by voice while it speaks. The microphone is read as a "communication" source (the
 * phone's echo cancellation, when it has one); the level of the speech's own echo is measured during the first
 * 600 ms, then the person must speak clearly louder than it for ~360 ms in a row. [onBargeIn] runs on the
 * listening thread.
 */
class VoiceBargeIn(private val onLevel: (Float) -> Unit, private val onBargeIn: () -> Unit) {
    @Volatile private var running = false
    private var thread: Thread? = null

    @SuppressLint("MissingPermission")
    fun start(c: Context) {
        if (running) return
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        running = true
        thread = Thread {
            val minBuffer = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val record = runCatching {
                AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, max(minBuffer, FRAME * 4))
            }.getOrNull()
            if (record == null || record.state != AudioRecord.STATE_INITIALIZED) { record?.release(); running = false; return@Thread }
            val echo = if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(record.audioSessionId)?.apply { enabled = true } else null
            val noise = if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true } else null
            val frame = ShortArray(FRAME)
            val started = System.currentTimeMillis()
            var echoLevel = 0f
            var loud = 0
            try {
                record.startRecording()
                while (running) {
                    val read = record.read(frame, 0, frame.size)
                    if (read <= 0) continue
                    var sum = 0.0
                    for (i in 0 until read) { val v = frame[i] / 32768.0; sum += v * v }
                    val level = sqrt(sum / read).toFloat()
                    if (System.currentTimeMillis() - started < CALIBRATION_MS) { echoLevel = max(echoLevel, level); continue }
                    onLevel((level * 12).coerceAtMost(1f))
                    loud = if (level > max(MIN_LEVEL, echoLevel * ECHO_FACTOR)) loud + 1 else 0
                    if (loud >= FRAMES) { running = false; onBargeIn() }
                }
            } finally {
                runCatching { record.stop() }
                echo?.release(); noise?.release()
                record.release()
            }
        }.apply { name = "airanis-barge-in"; start() }
    }

    /** Waits briefly for the microphone to be free: recognition takes it right after. */
    fun stop() {
        running = false
        thread?.takeIf { it != Thread.currentThread() }?.join(200)
        thread = null
    }

    companion object {
        private const val RATE = 16_000
        private const val FRAME = 960              // 60 ms
        private const val CALIBRATION_MS = 900L     // the assistant's own voice, heard by the microphone
        private const val MIN_LEVEL = 0.05f
        private const val ECHO_FACTOR = 2.5f
        private const val FRAMES = 8              // about half a second of a louder voice
    }
}
