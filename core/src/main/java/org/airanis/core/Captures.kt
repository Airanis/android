package org.airanis.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID

/** A sound captured on the phone (microphone, audio file, a video's soundtrack), its transcript and summary. */
data class Capture(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val createdAt: Long = System.currentTimeMillis(),
    val durationMs: Long = 0,
    val source: String = "mic",            // mic, file, video
    val transcript: String = "",
    val summary: String = "",
    val uploaded: Boolean = false,         // the sound is in the store (attachment of the same id)
    val updatedAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("createdAt", createdAt)
        .put("durationMs", durationMs).put("source", source).put("transcript", transcript).put("summary", summary)
        .put("uploaded", uploaded).put("updatedAt", updatedAt)

    companion object {
        fun from(j: JSONObject) = Capture(j.optString("id"), j.optString("title"), j.optLong("createdAt"), j.optLong("durationMs"),
            j.optString("source", "mic"), j.optString("transcript"), j.optString("summary"), j.optBoolean("uploaded"), j.optLong("updatedAt"))
    }
}

/** Captures kept in the store (kind "capture"); the sound itself is an attachment, cached on the phone. */
class CaptureStore(context: Context) : EntityStore(context, "capture") {
    private val dir get() = File(app.filesDir, "captures").apply { mkdirs() }

    fun list(): List<Capture> = all().map(Capture::from).filter { it.id.isNotBlank() }.sortedByDescending { it.createdAt }
    fun capture(id: String): Capture? = get(id)?.let(Capture::from)
    fun save(c: Capture) = save(c.copy(updatedAt = System.currentTimeMillis()).toJson())
    fun file(id: String) = File(dir, "$id.m4a")

    /** Blocking (network): the sound, from the phone or else from the store. */
    fun sound(c: Capture): File {
        val f = file(c.id)
        if (f.length() > 0) return f
        Gateway.http.newCall(Gateway.request("${Airanis.config.storePath}/attachments/${c.id}").build()).execute().use { r ->
            check(r.isSuccessful) { "HTTP ${r.code}" }
            f.outputStream().use { o -> r.body!!.byteStream().copyTo(o) }
        }
        return f
    }

    /** Blocking (network): sends the sound to the store, so the other phones of the account have it. */
    fun upload(c: Capture): Capture {
        if (c.uploaded) return c
        val f = file(c.id)
        Gateway.json(Gateway.request("${Airanis.config.storePath}/attachments/${c.id}")
            .header("X-Airanis-Filename", "${c.id}.m4a").put(f.readBytes().toRequestBody("audio/mp4".toMediaTypeOrNull())))
        return c.copy(uploaded = true).also(::save)
    }

    fun remove(c: Capture) {
        runCatching { Gateway.json(Gateway.request("${Airanis.config.storePath}/attachments/${c.id}").delete()) }
        file(c.id).delete()
        delete(c.id)
    }

    /** A capture from an audio file, or from a video's sound track (AAC, copied without re-encoding). */
    fun import(uri: Uri, video: Boolean, title: String): Capture? {
        val c = Capture(title = title, source = if (video) "video" else "file")
        val out = file(c.id)
        val ok = if (video) extractAudio(uri, out) else runCatching {
            app.contentResolver.openInputStream(uri)!!.use { i -> out.outputStream().use { i.copyTo(it) } }; out.length() > 0
        }.getOrDefault(false)
        if (!ok) { out.delete(); return null }
        return c.copy(durationMs = durationOf(out)).also(::save)
    }

    fun durationOf(f: File): Long = runCatching {
        MediaMetadataRetriever().run { try { setDataSource(f.absolutePath); extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L } finally { release() } }
    }.getOrDefault(0L)

    private fun extractAudio(uri: Uri, out: File): Boolean = runCatching {
        val ex = MediaExtractor()
        app.contentResolver.openFileDescriptor(uri, "r")!!.use { ex.setDataSource(it.fileDescriptor) }
        val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME) == "audio/mp4a-latm" }
            ?: run { ex.release(); return@runCatching false }
        ex.selectTrack(track)
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val dst = muxer.addTrack(ex.getTrackFormat(track))
        muxer.start()
        val buf = ByteBuffer.allocate(1 shl 20)
        val info = MediaCodec.BufferInfo()
        while (true) {
            val size = ex.readSampleData(buf, 0)
            if (size < 0) break
            info.set(0, size, ex.sampleTime, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            muxer.writeSampleData(dst, buf, info)
            ex.advance()
        }
        muxer.stop(); muxer.release(); ex.release()
        out.length() > 0
    }.getOrDefault(false)
}

/** Records with the microphone in the foreground (the screen may be locked) until stopped from the app or the notification. */
class CaptureService : Service() {
    private var recorder: MediaRecorder? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopRecording(); stopSelf(); return START_NOT_STICKY }
        if (recorder != null) return START_NOT_STICKY
        val m = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && m.getNotificationChannel(CHANNEL) == null)
            m.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.airanis_captures), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, org.airanis.core.ui.CapturesActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val note = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.airanis_ic_mic)
            .setContentTitle(getString(R.string.airanis_capture_recording))
            .setContentText(getString(R.string.airanis_capture_recording_hint))
            .setOngoing(true).setUsesChronometer(true).setContentIntent(open)
            .addAction(R.drawable.airanis_ic_delete, getString(R.string.airanis_capture_stop), PendingIntent.getService(this, 1,
                Intent(this, CaptureService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) startForeground(NOTIFICATION_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        else startForeground(NOTIFICATION_ID, note)
        val c = Capture(title = getString(R.string.airanis_capture_title, java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date())))
        val file = CaptureStore(this).file(c.id)
        val rec = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()).apply {
            setAudioSource(MediaRecorder.AudioSource.MIC)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioChannels(1); setAudioSamplingRate(44100); setAudioEncodingBitRate(64000)
            setOutputFile(file.absolutePath)
        }
        runCatching { rec.prepare(); rec.start() }.onFailure { rec.release(); file.delete(); stopSelf(); return START_NOT_STICKY }
        recorder = rec
        current = Current(c, SystemClock.elapsedRealtime())
        listeners.forEach { it() }
        return START_NOT_STICKY
    }

    private fun stopRecording() {
        val rec = recorder ?: return
        val cur = current
        runCatching { rec.stop() }
        rec.release()
        recorder = null; current = null
        if (cur != null) {
            val store = CaptureStore(this)
            if (store.file(cur.capture.id).length() > 0) store.save(cur.capture.copy(durationMs = SystemClock.elapsedRealtime() - cur.startedElapsed))
        }
        listeners.forEach { it() }
    }

    override fun onDestroy() { stopRecording(); super.onDestroy() }

    data class Current(val capture: Capture, val startedElapsed: Long)

    companion object {
        private const val CHANNEL = "airanis_captures"
        private const val NOTIFICATION_ID = 7710
        private const val ACTION_STOP = "org.airanis.core.CAPTURE_STOP"
        @Volatile var current: Current? = null
        val listeners = mutableListOf<() -> Unit>()

        fun start(c: Context) = ContextCompat.startForegroundService(c, Intent(c, CaptureService::class.java))
        fun stop(c: Context) { c.startService(Intent(c, CaptureService::class.java).setAction(ACTION_STOP)) }
    }
}
