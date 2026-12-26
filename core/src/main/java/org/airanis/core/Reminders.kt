package org.airanis.core

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.airanis.core.ui.AlarmActivity
import org.airanis.core.ui.RemindersActivity
import org.json.JSONObject
import java.util.UUID

/**
 * A reminder at a time: a notification, or an alarm that rings until stopped. Kept in the store (kind "reminder", the
 * harness writes them too: "remind me tomorrow at 8…") and on the phone, which sets an Android alarm for each, so it
 * rings even offline. [done] once it has rung.
 */
data class Reminder(
    val id: String = UUID.randomUUID().toString(),
    val text: String = "",
    val at: Long = System.currentTimeMillis() + 3600_000L,
    val alarm: Boolean = false,
    val done: Boolean = false,
    val conversationId: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val extra: JSONObject = JSONObject(),
) {
    fun toJson(): JSONObject = JSONObject(extra.toString()).put("id", id).put("text", text).put("at", at).put("alarm", alarm)
        .put("done", done).put("conversationId", conversationId).put("createdAt", createdAt).put("updatedAt", updatedAt)

    companion object {
        fun from(j: JSONObject) = Reminder(j.optString("id"), j.optString("text"), j.optLong("at"), j.optBoolean("alarm"),
            j.optBoolean("done"), j.optString("conversationId"), j.optLong("createdAt"), j.optLong("updatedAt"), j)
    }
}

class ReminderStore(context: Context) : EntityStore(context, "reminder") {
    fun list(): List<Reminder> = all().map(Reminder::from).filter { it.id.isNotBlank() }.sortedBy { it.at }
    fun reminder(id: String): Reminder? = get(id)?.let(Reminder::from)
    fun save(r: Reminder) = save(r.copy(updatedAt = System.currentTimeMillis()).toJson())
}

/** The Android alarms of the reminders: one per reminder still to come, none for the others. */
object Alarms {
    private const val PREFS = "airanis_alarms"
    /** A reminder more than this late (phone off, app stopped) still shows, as missed; older ones are only marked done. */
    private const val LATE = 6 * 3600_000L

    private fun intent(c: Context, id: String) = PendingIntent.getBroadcast(c, id.hashCode(),
        Intent(c, ReminderReceiver::class.java).setAction(ReminderReceiver.ACTION).putExtra(ReminderReceiver.EXTRA_ID, id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun canExact(c: Context): Boolean {
        val am = c.getSystemService(AlarmManager::class.java)
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
    }

    /** Sets the alarm of every reminder to come and cancels the others (also those deleted since). Cheap: call often. */
    fun schedule(c: Context) {
        val app = c.applicationContext
        if (!Auth(app).isSignedIn) return
        val am = app.getSystemService(AlarmManager::class.java)
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val store = ReminderStore(app)
        val wanted = mutableSetOf<String>()
        for (r in store.list()) {
            if (r.done) continue
            if (r.at < now - LATE) { store.save(r.copy(done = true)); continue }
            wanted += r.id
            val at = maxOf(r.at, now + 1_000)
            val pi = intent(app, r.id)
            runCatching {
                when {
                    r.alarm && canExact(app) -> am.setAlarmClock(AlarmManager.AlarmClockInfo(at, open(app)), pi)
                    canExact(app) -> am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
                    else -> am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)    // without the permission: within minutes
                }
            }
        }
        for (old in prefs.getStringSet("ids", emptySet()).orEmpty() - wanted) am.cancel(intent(app, old))
        prefs.edit().putStringSet("ids", wanted).apply()
        LocalSchedule.schedule(app)
    }

    private fun open(c: Context) = PendingIntent.getActivity(c, 1, Intent(c, RemindersActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
}

/** At the time of a reminder: a notification, or for an alarm a ringing full-screen alarm (stop, snooze). */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val store = ReminderStore(context)
        val r = store.reminder(id) ?: return
        if (r.done) return
        store.save(r.copy(done = true))
        Background.syncSoon(context)
        if (r.alarm) ring(context, r) else Notifier.reminder(context, r)
    }

    companion object {
        const val ACTION = "org.airanis.REMINDER"
        const val EXTRA_ID = "reminder"
        const val ALARM_NOTE = 7700

        /** An insistent notification on the alarm channel (the sound repeats until stopped) that opens the alarm
         *  screen over the lock screen. */
        fun ring(c: Context, r: Reminder) {
            Notifier.channels(c)
            val text = if (Push.hidden(c)) "" else r.text
            val full = PendingIntent.getActivity(c, r.id.hashCode(), Intent(c, AlarmActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION).putExtra(EXTRA_ID, r.id).putExtra(AlarmActivity.EXTRA_TEXT, text),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val stop = PendingIntent.getBroadcast(c, r.id.hashCode() + 1, Intent(c, AlarmActionReceiver::class.java)
                .setAction(AlarmActionReceiver.STOP).putExtra(EXTRA_ID, r.id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val snooze = PendingIntent.getBroadcast(c, r.id.hashCode() + 2, Intent(c, AlarmActionReceiver::class.java)
                .setAction(AlarmActionReceiver.SNOOZE).putExtra(EXTRA_ID, r.id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val note = NotificationCompat.Builder(c, Notifier.ALARMS)
                .setSmallIcon(R.drawable.airanis_ic_alarm)
                .setContentTitle(text.ifBlank { c.getString(R.string.airanis_alarm) })
                .setContentText(java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(r.at)))
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setOngoing(true)
                .setFullScreenIntent(full, true)
                .setContentIntent(full)
                .addAction(R.drawable.airanis_ic_stop, c.getString(R.string.airanis_alarm_stop), stop)
                .addAction(R.drawable.airanis_ic_alarm, c.getString(R.string.airanis_alarm_snooze), snooze)
                .build().apply { flags = flags or android.app.Notification.FLAG_INSISTENT }
            if (NotificationManagerCompat.from(c).areNotificationsEnabled())
                runCatching { NotificationManagerCompat.from(c).notify(ALARM_NOTE, note) }
        }

        fun stop(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(ALARM_NOTE)

        /** The alarm again in [minutes]: a new reminder, so it also shows in the list (and on the other phones). */
        fun snooze(c: Context, id: String, minutes: Int = 10) {
            stop(c)
            val store = ReminderStore(c)
            val r = store.reminder(id) ?: return
            store.save(Reminder(text = r.text, at = System.currentTimeMillis() + minutes * 60_000L, alarm = true, conversationId = r.conversationId))
            Alarms.schedule(c)
            Background.syncSoon(c)
        }
    }
}

/** Stop and Snooze of the alarm's notification. */
class AlarmActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            STOP -> ReminderReceiver.stop(context)
            SNOOZE -> intent.getStringExtra(ReminderReceiver.EXTRA_ID)?.let { ReminderReceiver.snooze(context, it) }
        }
    }

    companion object {
        const val STOP = "org.airanis.ALARM_STOP"
        const val SNOOZE = "org.airanis.ALARM_SNOOZE"
    }
}

/** After a restart, an update or a change of time zone, Android has forgotten the alarms: set them again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Alarms.schedule(context)
        Background.start(context)
    }
}
