package org.airanis.core

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * When the app closes on an error, what it was is kept on the phone (never sent anywhere) and shown at the next
 * start, to copy: a build being tried on a phone without a cable says why it stopped.
 */
object CrashLog {
    private fun file(c: Context) = File(c.filesDir, "airanis-last-crash.txt")

    fun install(c: Context) {
        val app = c.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull().orEmpty()
                val trace = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()
                file(app).writeText("${java.util.Date()} · ${app.packageName} $version · Android ${android.os.Build.VERSION.RELEASE} " +
                    "(${android.os.Build.MODEL}) · thread ${thread.name}\n\n${trace.take(60_000)}")
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** At start: the last crash, once (then forgotten), with a button to copy it. */
    fun showIfAny(a: Activity) {
        val f = file(a)
        if (!f.isFile) return
        val text = runCatching { f.readText() }.getOrDefault("")
        f.delete()
        if (text.isBlank()) return
        val view = TextView(a).apply {
            setText(text); setTextIsSelectable(true); textSize = 11f
            val pad = (16 * resources.displayMetrics.density).toInt(); setPadding(pad, pad / 2, pad, pad / 2)
        }
        AlertDialog.Builder(a).setTitle(R.string.airanis_crash_title)
            .setView(ScrollView(a).apply { addView(view) })
            .setPositiveButton(R.string.airanis_crash_copy) { _, _ ->
                a.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("crash", text))
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }
}
