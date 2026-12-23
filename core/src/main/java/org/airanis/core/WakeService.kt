package org.airanis.core

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.airanis.core.ui.AssistantActivity

/**
 * Continuous listening (the ear of the voice assistant): a foreground service that hears the wake word on the
 * phone ([WakeWord]); nothing is sent before it. At the word: a short beep, the screen on, and the assistant listens
 * to the request (already on screen: it listens; else it opens, over the lock screen, which needs "display over other
 * apps"). The microphone is handed to the assistant meanwhile ([pause]) and taken back after ([resume]).
 * Android wants it started with the app on screen: the assistant and the home page start it when it is on.
 */
class WakeService : Service() {
    @Volatile private var active = false
    private var thread: Thread? = null
    private val main = Handler(Looper.getMainLooper())
    private var last = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val settings = AssistantSettings(this)
        if (intent?.action == ACTION_STOP) { settings.continuous = false; stopSelf(); return START_NOT_STICKY }
        if (!settings.continuous) { stopSelf(); return START_NOT_STICKY }
        channel()
        val open = PendingIntent.getActivity(this, 0, Intent(this, AssistantActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, WakeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val note = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.airanis_ic_ear)
            .setContentTitle(getString(R.string.airanis_wake_title))
            .setContentText(getString(R.string.airanis_wake_text, settings.wakeName.label))
            .setOngoing(true).setContentIntent(open)
            .addAction(R.drawable.airanis_ic_stop, getString(R.string.airanis_wake_stop), stop)
            .build()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) startForeground(NOTE, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(NOTE, note)
        }.onFailure {
            Log.w(TAG, "refused", it)      // Android 14: microphone in the foreground refused when the app was not visible
            stopSelf(); return START_NOT_STICKY
        }
        if (thread == null) {
            active = true
            thread = Thread(::loop, "airanis-wake").also { it.start() }
        }
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun loop() {
        val settings = AssistantSettings(this)
        val word = runCatching { WakeWord(this, settings.wakeName) }.getOrElse {
            Log.e(TAG, "no speech model", it); main.post { stopSelf() }; return
        }
        val block = ShortArray(WakeWord.BLOCK)
        var rec: AudioRecord? = null
        try {
            while (active) {
                if (paused) {
                    if (System.currentTimeMillis() - pausedAt > PAUSE_MAX) paused = false
                    rec?.run { runCatching { stop() }; release() }
                    rec = null
                    Thread.sleep(200)
                    continue
                }
                if (rec == null) {
                    val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                    rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, maxOf(min, WakeWord.BLOCK * 4))
                    if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); rec = null; Thread.sleep(2000); continue }
                    rec.startRecording()
                }
                var read = 0
                while (read < block.size && active && !paused) {
                    val n = rec.read(block, read, block.size - read)
                    if (n <= 0) break
                    read += n
                }
                if (read < block.size) continue
                val score = word.feed(block)
                val now = System.currentTimeMillis()
                if (score >= settings.wakeThreshold && now - last > 2500) {
                    last = now
                    word.reset()
                    Log.i(TAG, "wake word (%.2f)".format(score))
                    pause()
                    main.post { wake() }
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            rec?.run { runCatching { stop() }; release() }
            word.close()
        }
    }

    private fun wake() {
        runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70).startTone(ToneGenerator.TONE_PROP_BEEP, 150) }
        @Suppress("DEPRECATION")
        runCatching {
            (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "airanis:wake").acquire(10_000)
        }
        onWake?.let { it(); return }
        runCatching {
            startActivity(Intent(this, AssistantActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).putExtra(EXTRA_LISTEN, true))
        }.onFailure { Log.w(TAG, "cannot open the assistant", it); paused = false }
    }

    private fun channel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val m = getSystemService(NotificationManager::class.java)
        if (m.getNotificationChannel(CHANNEL) == null)
            m.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.airanis_wake_title), NotificationManager.IMPORTANCE_LOW))
    }

    override fun onDestroy() {
        active = false
        thread?.interrupt(); thread = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AiranisWake"
        private const val CHANNEL = "airanis_wake"
        private const val NOTE = 7611
        private const val ACTION_STOP = "org.airanis.WAKE_STOP"
        /** Never left off: without a resume, the wake word is heard again after 2 minutes. */
        private const val PAUSE_MAX = 120_000L
        const val EXTRA_LISTEN = "airanis_wake_listen"

        @Volatile private var pausedAt = 0L
        @Volatile private var paused = false
            set(v) { field = v; if (v) pausedAt = System.currentTimeMillis() }
        /** Set by the assistant while on screen: at the word, it listens at once. */
        @Volatile var onWake: (() -> Unit)? = null

        fun pause() { paused = true }
        fun resume() { paused = false }

        /** Call with the app on screen (Android 14 refuses a microphone service started in the background). */
        fun start(c: Context) {
            if (!AssistantSettings(c).continuous || !WakeModel.ready(c)) return
            if (ContextCompat.checkSelfPermission(c, android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
            runCatching { ContextCompat.startForegroundService(c, Intent(c, WakeService::class.java)) }.onFailure { Log.w(TAG, "cannot start", it) }
        }

        fun stop(c: Context) { c.stopService(Intent(c, WakeService::class.java)) }

        /** Restart, so that a new wake word or threshold is taken. */
        fun restart(c: Context) { stop(c); Handler(Looper.getMainLooper()).postDelayed({ start(c) }, 400) }

        fun canOpenAssistant(c: Context) = Settings.canDrawOverlays(c)
    }
}
