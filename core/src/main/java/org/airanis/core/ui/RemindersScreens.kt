package org.airanis.core.ui

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import android.view.Gravity
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.Alarms
import org.airanis.core.Background
import org.airanis.core.R
import org.airanis.core.Reminder
import org.airanis.core.ReminderReceiver
import org.airanis.core.ReminderStore
import java.util.Calendar

/** When a reminder rings: day and time, the way Android shows them on this phone. */
internal fun reminderWhen(c: Context, at: Long): String {
    val cal = Calendar.getInstance().apply { timeInMillis = at }
    val today = Calendar.getInstance()
    val time = DateFormat.getTimeFormat(c).format(cal.time)
    return when {
        cal.get(Calendar.YEAR) == today.get(Calendar.YEAR) && cal.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR) ->
            c.getString(R.string.airanis_today_at, time)
        else -> java.text.DateFormat.getDateInstance(java.text.DateFormat.FULL).format(cal.time) + " · " + time
    }
}

/** The reminders: those to come, those past; add, change, delete. They ring on the phone, even offline. */
class RemindersActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private val store by lazy { ReminderStore(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_reminders),
            actions = listOf(Ui.Action(R.drawable.airanis_ic_add, getString(R.string.airanis_reminder_new)) { edit(null) })))
    }

    override fun onResume() {
        super.onResume()
        render()
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { store.sync() }
            Alarms.schedule(this@RemindersActivity)
            withContext(Dispatchers.Main) { render() }
        }
    }

    private fun render() {
        val c = this
        page.removeAllViews()
        // What keeps reminders from ringing on time: notifications off, exact alarms not allowed.
        val warnings = mutableListOf<android.view.View>()
        if (!NotificationManagerCompat.from(c).areNotificationsEnabled()) warnings += Ui.listRow(c, getString(R.string.airanis_notifications_off),
            getString(R.string.airanis_notifications_off_hint), Ui.danger(c)) { askNotifications() }
        if (!Alarms.canExact(c) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) warnings += Ui.listRow(c, getString(R.string.airanis_exact_alarms_off),
            getString(R.string.airanis_exact_alarms_off_hint), Ui.danger(c)) {
            runCatching { startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))) }
        }
        if (warnings.isNotEmpty()) page.addView(Ui.group(c, *warnings.toTypedArray()), Ui.lp().apply { bottomMargin = Ui.dp(c, 8) })

        val all = store.list()
        val coming = all.filter { !it.done }
        val past = all.filter { it.done }.sortedByDescending { it.at }.take(30)
        page.addView(Ui.section(c, getString(R.string.airanis_reminders_coming)))
        page.addView(Ui.group(c, *(if (coming.isEmpty()) listOf(Ui.listRow(c, getString(R.string.airanis_reminders_none), getString(R.string.airanis_reminders_hint)))
            else coming.map { row(it) }).toTypedArray()), Ui.lp())
        if (past.isNotEmpty()) {
            page.addView(Ui.section(c, getString(R.string.airanis_reminders_past)))
            page.addView(Ui.group(c, *past.map { row(it) }.toTypedArray()), Ui.lp())
        }
        page.addView(Ui.button(c, getString(R.string.airanis_reminder_new)) { edit(null) }, Ui.lp().apply { topMargin = Ui.dp(c, 20) })
    }

    private fun row(r: Reminder) = Ui.listRow(this, r.text.ifBlank { getString(R.string.airanis_reminder) },
        listOfNotNull(reminderWhen(this, r.at), if (r.alarm) getString(R.string.airanis_alarm) else null).joinToString(" · "),
        if (r.done) Ui.muted(this) else Ui.fg(this)) { edit(r) }.apply {
        setOnLongClickListener { delete(r); true }
    }

    private fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 42)
        else runCatching { startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    private fun changed() {
        Alarms.schedule(this)
        Background.syncSoon(this)
        render()
    }

    private fun delete(r: Reminder) {
        AlertDialog.Builder(this).setMessage(R.string.airanis_reminder_delete_confirm)
            .setPositiveButton(R.string.airanis_delete) { _, _ -> store.delete(r.id); changed() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /** A reminder's text, day, time and kind (notification or alarm); [r] null: a new one, in an hour. */
    private fun edit(r: Reminder?) {
        val c = this
        val start = r ?: Reminder(at = (System.currentTimeMillis() / 60_000 + 60) * 60_000)
        val cal = Calendar.getInstance().apply { timeInMillis = start.at }
        var alarm = start.alarm
        val text = Ui.field(c, getString(R.string.airanis_reminder_text), start.text)
        val whenRow = Ui.text(c, reminderWhen(c, cal.timeInMillis), Ui.T.BODY, Ui.accent(c)).apply {
            setPadding(0, Ui.dp(c, 14), 0, Ui.dp(c, 6))
        }
        fun refresh() { whenRow.text = reminderWhen(c, cal.timeInMillis) }
        whenRow.setOnClickListener {
            DatePickerDialog(c, { _, y, m, d ->
                cal.set(y, m, d)
                TimePickerDialog(c, { _, h, min -> cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, min); cal.set(Calendar.SECOND, 0); refresh() },
                    cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), DateFormat.is24HourFormat(c)).show()
            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
        }
        val box = Ui.column(c).apply {
            setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0)
            addView(text, Ui.lp())
            addView(whenRow, Ui.lp())
            addView(Ui.switchRow(c, getString(R.string.airanis_alarm), getString(R.string.airanis_alarm_hint), alarm) { alarm = it }, Ui.lp())
        }
        AlertDialog.Builder(c).setTitle(if (r == null) R.string.airanis_reminder_new else R.string.airanis_reminder)
            .setView(box)
            .setPositiveButton(R.string.airanis_save) { _, _ ->
                val t = text.text.toString().trim()
                if (t.isEmpty()) return@setPositiveButton
                val at = cal.timeInMillis
                store.save(start.copy(text = t, at = at, alarm = alarm, done = at <= System.currentTimeMillis()))
                changed()
                if (!NotificationManagerCompat.from(c).areNotificationsEnabled()) askNotifications()
            }
            .setNegativeButton(android.R.string.cancel, null).apply {
                if (r != null) setNeutralButton(R.string.airanis_delete) { _, _ -> delete(r) }
            }.show()
    }
}

/** The alarm ringing, over the lock screen: its text and time, Stop, Snooze. The sound is the alarm notification's. */
class AlarmActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) { setShowWhenLocked(true); setTurnScreenOn(true) }
        val c = this
        val id = intent.getStringExtra(ReminderReceiver.EXTRA_ID).orEmpty()
        val text = intent.getStringExtra(EXTRA_TEXT).orEmpty()
        setContentView(Ui.column(c).apply {
            gravity = Gravity.CENTER
            setBackgroundColor(Ui.bg(c))
            setPadding(Ui.dp(c, 32), Ui.dp(c, 32), Ui.dp(c, 32), Ui.dp(c, 32))
            addView(Ui.text(c, DateFormat.getTimeFormat(c).format(java.util.Date()), Ui.T.DISPLAY).apply { gravity = Gravity.CENTER; textSize = 56f }, Ui.lp())
            addView(Ui.text(c, text.ifBlank { getString(R.string.airanis_alarm) }, Ui.T.TITLE).apply {
                gravity = Gravity.CENTER; setPadding(0, Ui.dp(c, 16), 0, Ui.dp(c, 40)) }, Ui.lp())
            addView(Ui.button(c, getString(R.string.airanis_alarm_stop)) { ReminderReceiver.stop(c); finish() }, Ui.lp())
            addView(Ui.button(c, getString(R.string.airanis_alarm_snooze), primaryStyle = false) {
                if (id.isNotBlank()) ReminderReceiver.snooze(c, id) else ReminderReceiver.stop(c); finish()
            }, Ui.lp().apply { topMargin = Ui.dp(c, 12) })
        })
    }

    companion object { const val EXTRA_TEXT = "text" }
}
