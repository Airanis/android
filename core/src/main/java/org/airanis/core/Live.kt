package org.airanis.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The last moments of what the person shows while they talk (the camera or the screen): one picture a second, for a few
 * seconds, in memory only. A question takes the last ones; [clear] forgets them all.
 */
class Moments(private val keepMs: Long = 8_000, private val most: Int = 8) {
    private class Moment(val at: Long, val look: IntArray, val jpeg: ByteArray)
    private val list = ArrayDeque<Moment>()

    /** [look]: a small grey version. A picture that shows nothing new replaces the one before it. */
    @Synchronized fun add(now: Long, look: IntArray, jpeg: ByteArray) {
        list.lastOrNull()?.let { if (same(it.look, look)) list.removeLast() }
        list.addLast(Moment(now, look, jpeg))
        while (list.size > most || (list.size > 1 && now - list.first().at > keepMs)) list.removeFirst()
    }

    /** At most [n], oldest first, evenly spread, the last one always there (base64). */
    @Synchronized fun last(n: Int = SENT): List<String> {
        val all = list.toList()
        val some = if (all.size <= n) all else List(n) { all[(it * (all.size - 1) / (n - 1f)).roundToInt()] }
        return some.map { Base64.encodeToString(it.jpeg, Base64.NO_WRAP) }
    }

    @Synchronized fun clear() = list.clear()
    @get:Synchronized val size get() = list.size

    companion object {
        const val SENT = 4
        const val EVERY_MS = 1_000L
        fun same(a: IntArray, b: IntArray) = a.size == b.size && a.indices.sumOf { abs(a[it] - b[it]) } < 2 * a.size

        /** A bitmap as a moment: made smaller ([side], its longest side), its grey 16×16 and its JPEG. */
        fun of(b: Bitmap, side: Int): Pair<IntArray, ByteArray> {
            val scale = minOf(1f, side / max(b.width, b.height).toFloat())
            val small = if (scale < 1f) Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(1), (b.height * scale).toInt().coerceAtLeast(1), true) else b
            val dot = Bitmap.createScaledBitmap(small, 16, 16, true)
            val px = IntArray(256).also { dot.getPixels(it, 0, 16, 0, 0, 16, 16) }
            val look = IntArray(256) { i -> ((px[i] shr 16 and 255) * 3 + (px[i] shr 8 and 255) * 6 + (px[i] and 255)) / 10 }
            val out = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, 75, out)
            if (dot !== small && dot !== b) dot.recycle()
            if (small !== b) small.recycle()
            return look to out.toByteArray()
        }
    }
}

object Live {
    const val CAMERA = "camera"
    const val SCREEN = "screen"

    /** Why nothing may be shown to whoever answers now (a text to say), or null. A picture cannot be anonymized: only
     *  the phone's own model, one at home, or the server's own sees it. The server checks it again. */
    fun refusal(c: Context): Int? {
        if (!Airanis.config.local) return if (CloudApi.active(c)) R.string.airanis_live_local_only else null
        val p = LocalLlm.provider(c) ?: return R.string.airanis_live_no_model
        return when {
            !p.leavesPhone -> if (LocalModel.sees(LocalModel.file(c))) null else R.string.airanis_live_blind
            CloudApi.homeHttp(CloudApi.url(c)) -> null
            else -> R.string.airanis_live_local_only
        }
    }
}

/**
 * Shares the screen with the assistant, after Android's own question: a picture a second into [moments]. Its notification
 * stays as long as it lasts, with Stop and Ask; Android shows its own mark too. The microphone is held as well, so that
 * the person can talk from the app they need help with.
 */
class ScreenService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP -> { finish(); return START_NOT_STICKY }
            ASK -> { onAsk?.invoke(); return START_NOT_STICKY }
        }
        val shown = runCatching {
            ServiceCompat.startForeground(this, NOTE, note(), if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0)
            begin(intent!!)
        }.onFailure { Log.w("AiranisLive", "screen not shared", it) }.isSuccess
        if (!shown) finish()
        return START_NOT_STICKY
    }

    private fun begin(intent: Intent) {
        @Suppress("DEPRECATION") val data = intent.getParcelableExtra<Intent>(DATA)!!
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(intent.getIntExtra(CODE, 0), data)
        projection = p
        p.registerCallback(object : MediaProjection.Callback() { override fun onStop() = finish() }, main)
        val m = resources.displayMetrics
        val scale = minOf(1f, SIDE / max(m.widthPixels, m.heightPixels).toFloat())
        val w = (m.widthPixels * scale).toInt(); val h = (m.heightPixels * scale).toInt()
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = r
        display = p.createVirtualDisplay("airanis-live", w, h, m.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, main)
        on = true
        onChange?.invoke()
        main.postDelayed(tick, 300)
    }

    /** Nothing new on the screen: no image comes, and the last one is still what is seen. */
    private val tick = object : Runnable {
        override fun run() {
            if (!on) return
            runCatching {
                reader?.acquireLatestImage()?.use { i ->
                    val plane = i.planes[0]
                    val wide = plane.rowStride / plane.pixelStride
                    val b = Bitmap.createBitmap(wide, i.height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(plane.buffer) }
                    val cut = if (wide > i.width) Bitmap.createBitmap(b, 0, 0, i.width, i.height) else b
                    val (look, jpeg) = Moments.of(cut, SIDE)
                    moments.add(SystemClock.elapsedRealtime(), look, jpeg)
                    if (cut !== b) cut.recycle()
                    b.recycle()
                }
            }.onFailure { Log.w("AiranisLive", "no picture", it) }
            main.postDelayed(this, Moments.EVERY_MS)
        }
    }

    private fun note() = NotificationCompat.Builder(this, CHANNEL).also {
        val m = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && m.getNotificationChannel(CHANNEL) == null)
            m.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.airanis_live_screen), NotificationManager.IMPORTANCE_LOW))
    }.setSmallIcon(R.drawable.airanis_ic_eye)
        .setContentTitle(getString(R.string.airanis_live_screen_on))
        .setContentText(getString(R.string.airanis_live_screen_note))
        .setOngoing(true).setUsesChronometer(true)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, org.airanis.core.ui.AssistantActivity::class.java), FLAGS))
        .addAction(R.drawable.airanis_ic_mic, getString(R.string.airanis_live_ask), action(ASK, 1))
        .addAction(R.drawable.airanis_ic_stop, getString(R.string.airanis_live_stop), action(STOP, 2))
        .build()

    private fun action(name: String, code: Int) = PendingIntent.getService(this, code, Intent(this, ScreenService::class.java).setAction(name), FLAGS)

    private fun finish() {
        val was = on
        on = false
        main.removeCallbacks(tick)
        moments.clear()
        display?.release(); display = null
        reader?.close(); reader = null
        projection?.let { p -> projection = null; runCatching { p.stop() } }
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
        if (was) onChange?.invoke()
    }

    /** The app swiped away: nothing is shown to nobody. */
    override fun onTaskRemoved(rootIntent: Intent?) = finish()
    override fun onDestroy() { finish(); super.onDestroy() }

    companion object {
        private const val CHANNEL = "airanis_live"
        private const val NOTE = 51
        private const val SIDE = 1280                // enough to read what is on the screen
        private const val STOP = "stop"
        private const val ASK = "ask"
        private const val CODE = "code"
        private const val DATA = "data"
        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        val moments = Moments()                      // a still screen gives no new picture: the last one stays
        @Volatile var on = false
            private set
        /** On the main thread: shared or no longer; "Ask" touched in the notification. */
        var onChange: (() -> Unit)? = null
        var onAsk: (() -> Unit)? = null

        /** With what Android's question gave ([code], [data]). */
        fun start(c: Context, code: Int, data: Intent) =
            ContextCompat.startForegroundService(c, Intent(c, ScreenService::class.java).putExtra(CODE, code).putExtra(DATA, data))
        fun stop(c: Context) { if (on) c.startService(Intent(c, ScreenService::class.java).setAction(STOP)) }
    }
}
