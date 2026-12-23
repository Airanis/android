package org.airanis.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Keeps the app running while an answer is on its way. Without a foreground service, Android freezes (and may kill)
 * an app soon after it leaves the screen: the answer's connection drops, and so does the reading of the kept answer
 * that should follow it. This service does nothing itself; it is held, with a count, for as long as calls run
 * ([hold] … [release], or [around]): several can overlap (the chat and the assistant, a capture…).
 */
class KeepAliveService : Service() {
    companion object {
        private const val CHANNEL = "airanis_answer"
        private const val NOTE = 47
        private var count = 0
        /** The service, once in the foreground (null before, and once it is stopping). */
        private var running: KeepAliveService? = null
        private val lock = Any()

        fun hold(c: Context) {
            synchronized(lock) {
                count++
                if (count > 1 || running != null) return
            }
            // Android 12+ may refuse when the app is already in the background: the call goes on without it.
            runCatching { ContextCompat.startForegroundService(c, Intent(c.applicationContext, KeepAliveService::class.java)) }
                .onFailure { Log.w("AiranisKeepAlive", "not started", it) }
        }

        /** Once for each [hold], in a finally. Never stopService: a service started for the foreground and stopped
         *  before it got there closes the app (ForegroundServiceDidNotStartInTimeException), as an answer that ends
         *  at once did. The service stops itself, once in the foreground. */
        fun release(c: Context) {
            val stop = synchronized(lock) {
                if (count == 0) return
                count--
                if (count == 0) running.also { running = null } else null
            }
            stop?.finish()
        }

        inline fun <T> around(c: Context, block: () -> T): T {
            hold(c)
            try { return block() } finally { release(c) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun note() = NotificationCompat.Builder(this, CHANNEL)
        .setContentTitle(getString(R.string.airanis_keepalive_title))
        .setSmallIcon(android.R.drawable.ic_popup_sync)
        .setOngoing(true)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .build()

    override fun onCreate() {
        super.onCreate()
        val m = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && m.getNotificationChannel(CHANNEL) == null)
            m.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.airanis_keepalive_channel), NotificationManager.IMPORTANCE_MIN))
    }

    /** Each startForegroundService comes here: the foreground first, always (Android requires it within seconds),
     *  then stopping at once if every holder has let go meanwhile. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val inForeground = runCatching {
            ServiceCompat.startForeground(this, NOTE, note(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        }.onFailure { Log.w("AiranisKeepAlive", "not in the foreground", it) }.isSuccess
        val keep = synchronized(lock) {
            if (inForeground && count > 0) { running = this; true } else false
        }
        if (!keep) finish()
        return START_NOT_STICKY
    }

    fun finish() {
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        synchronized(lock) { if (running === this) running = null }
        super.onDestroy()
    }
}
