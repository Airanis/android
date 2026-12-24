package org.airanis.core

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Instances
import java.util.Calendar
import java.util.TimeZone

/**
 * The phone's own calendars (Google, Samsung, DAVx5…), read without a server: the person allows it and chooses which
 * (Settings › Tools). Shown with the app's events, in the assistant's calendar_list and on the home screen; never
 * changed, never copied.
 */
object PhoneCalendar {
    data class Source(val id: Long, val name: String, val account: String)
    const val PREFIX = "phone:"

    private fun prefs(c: Context) = c.getSharedPreferences("airanis_local", Context.MODE_PRIVATE)
    fun allowed(c: Context) = c.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
    fun chosen(c: Context): Set<Long> = prefs(c).getStringSet("calendars", emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet()
    fun choose(c: Context, id: Long, on: Boolean) = prefs(c).edit().putStringSet("calendars", (if (on) chosen(c) + id else chosen(c) - id).map { "$it" }.toSet()).apply()

    fun sources(c: Context): List<Source> = if (!allowed(c)) emptyList() else runCatching {
        c.contentResolver.query(Calendars.CONTENT_URI, arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME), null, null, null)?.use { q ->
            generateSequence { if (q.moveToNext()) Source(q.getLong(0), q.getString(1).orEmpty(), q.getString(2).orEmpty()) else null }.toList()
        }
    }.getOrNull().orEmpty().sortedBy { it.name.lowercase() }

    /** The events of the chosen calendars between two instants, series already expanded by Android. */
    fun occurrences(c: Context, from: Long, to: Long): List<Occurrence> {
        val ids = chosen(c)
        if (!Airanis.config.local || ids.isEmpty() || !allowed(c)) return emptyList()
        // Whole days are kept in UTC: a day more on each side, then what is really within.
        val uri = Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it, from - DAY); ContentUris.appendId(it, to + DAY) }.build()
        return runCatching {
            c.contentResolver.query(uri, arrayOf(Instances.EVENT_ID, Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY, Instances.DESCRIPTION,
                Instances.EVENT_LOCATION, Instances.RRULE, Instances.CALENDAR_ID, Instances.STATUS), null, null, Instances.BEGIN)?.use { q ->
                generateSequence { if (q.moveToNext()) q else null }.mapNotNull {
                    if (q.getLong(8) !in ids || (!q.isNull(9) && q.getInt(9) == Instances.STATUS_CANCELED)) return@mapNotNull null
                    val allDay = q.getInt(4) == 1
                    val start = if (allDay) localDay(q.getLong(2)) else q.getLong(2)
                    val end = if (allDay) maxOf(localDay(q.getLong(3)) - 1, start) else q.getLong(3)
                    Occurrence(PREFIX + q.getLong(0), q.getString(1).orEmpty(), start, end, allDay, LocalTools.text(q.getString(5).orEmpty()).take(2000), q.getString(6).orEmpty(),
                        readOnly = true, recurrent = !q.getString(7).isNullOrBlank())
                }.filter { it.end >= from && it.start < to }.toList()
            }
        }.getOrNull().orEmpty()
    }

    private const val DAY = 86_400_000L

    /** Midnight here of the day that [utc] is in UTC. */
    fun localDay(utc: Long): Long {
        val u = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = utc }
        return Calendar.getInstance().apply { clear(); set(u.get(Calendar.YEAR), u.get(Calendar.MONTH), u.get(Calendar.DAY_OF_MONTH)) }.timeInMillis
    }
}
