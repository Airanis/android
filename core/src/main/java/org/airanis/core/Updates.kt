package org.airanis.core

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.ProgressBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Updates of the app from within the app. The gateway publishes one APK ([updates] android_apk): when the app comes
 * to the foreground (at most every 4 hours) it compares the published versionCode with its own and, if newer, offers
 * to install it: download, SHA-256 check, then Android's install screen (one touch is still needed). The first time,
 * Android asks to allow the app to install apps.
 */
object Updates {
    private const val INTERVAL_MS = 4 * 3600_000L

    @Volatile private var lastCheck = 0L
    @Volatile private var busy = false
    @Volatile private var declined = 0                 // version declined with "Later", until the app restarts
    @Volatile private var awaitingPermission: JSONObject? = null

    private fun enabled() = Airanis.config.updatesPath.isNotBlank()

    /** Called when a screen resumes; does nothing most of the time. */
    fun check(activity: Activity) = check(activity, manual = false)

    /** Settings › Check for updates: now, even a version declined earlier, and says the result. */
    fun checkNow(activity: Activity) = check(activity, manual = true)

    private fun versionCode(a: Activity): Long = a.packageManager.getPackageInfo(a.packageName, 0).let {
        if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong()
    }

    private fun versionName(a: Activity) = a.packageManager.getPackageInfo(a.packageName, 0).versionName.orEmpty()

    private fun check(activity: Activity, manual: Boolean) {
        if (activity !is AppCompatActivity || !enabled()) return
        if (!Auth(activity).isSignedIn) { if (manual) toast(activity, R.string.airanis_sign_in_first); return }
        if (busy) return
        if (!manual) awaitingPermission?.let { v ->
            awaitingPermission = null
            if (canInstall(activity)) download(activity, v)
            return
        }
        val now = System.currentTimeMillis()
        if (!manual && now - lastCheck < INTERVAL_MS) return
        lastCheck = now
        if (manual) declined = 0
        busy = true
        Thread {
            val v = runCatching { Gateway.json(Gateway.request("${Airanis.config.updatesPath}/version")) }.getOrNull()
            busy = false
            val code = v?.optLong("versionCode") ?: 0
            if (v == null || code <= versionCode(activity) || code == declined.toLong()) {
                if (manual) activity.runOnUiThread {
                    if (alive(activity)) Toast.makeText(activity, if (v == null) activity.getString(R.string.airanis_update_unreachable)
                        else activity.getString(R.string.airanis_up_to_date, versionName(activity)), Toast.LENGTH_LONG).show()
                }
                return@Thread
            }
            activity.runOnUiThread { offer(activity, v) }
        }.start()
    }

    private fun toast(a: Activity, res: Int) = a.runOnUiThread { if (alive(a)) Toast.makeText(a, res, Toast.LENGTH_LONG).show() }

    private fun alive(a: Activity) = !a.isFinishing && !a.isDestroyed

    private fun offer(a: Activity, v: JSONObject) {
        if (!alive(a)) { lastCheck = 0; return }
        AlertDialog.Builder(a)
            .setTitle(R.string.airanis_update_title)
            .setMessage(a.getString(R.string.airanis_update_message, v.optString("versionName"), versionName(a),
                (v.optLong("size") / (1024 * 1024)).coerceAtLeast(1)))
            .setPositiveButton(R.string.airanis_install) { _, _ -> if (canInstall(a)) download(a, v) else askPermission(a, v) }
            .setNegativeButton(R.string.airanis_later) { _, _ -> declined = v.optInt("versionCode") }
            .show()
    }

    private fun canInstall(a: Activity) = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || a.packageManager.canRequestPackageInstalls()

    private fun askPermission(a: Activity, v: JSONObject) {
        AlertDialog.Builder(a)
            .setTitle(R.string.airanis_update_permission_title)
            .setMessage(a.getString(R.string.airanis_update_permission_message, a.getString(R.string.airanis_app_name)))
            .setPositiveButton(R.string.airanis_continue) { _, _ ->
                awaitingPermission = v
                a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}")))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun download(a: Activity, v: JSONObject) {
        if (!alive(a)) return
        busy = true
        val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            val p = (20 * a.resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
        }
        var cancelled = false
        val dialog = AlertDialog.Builder(a)
            .setTitle(a.getString(R.string.airanis_update_downloading, v.optString("versionName")))
            .setView(bar).setCancelable(false)
            .setNegativeButton(android.R.string.cancel) { _, _ -> cancelled = true }
            .show()
        val file = File(File(a.cacheDir, "airanis-updates").apply { mkdirs() }, "update.apk")
        Thread {
            val error = runCatching {
                Gateway.http.newCall(Gateway.request("${Airanis.config.updatesPath}/apk").build()).execute().use { r ->
                    check(r.isSuccessful) { "HTTP ${r.code}" }
                    val body = r.body ?: error("empty")
                    val total = body.contentLength().takeIf { it > 0 } ?: v.optLong("size")
                    val sha = MessageDigest.getInstance("SHA-256")
                    var read = 0L
                    body.byteStream().use { input ->
                        file.outputStream().use { out ->
                            val buf = ByteArray(1 shl 16)
                            while (!cancelled) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n); sha.update(buf, 0, n); read += n
                                if (total > 0) a.runOnUiThread { bar.progress = (read * 100 / total).toInt() }
                            }
                        }
                    }
                    if (cancelled) return@runCatching
                    check(sha.digest().joinToString("") { "%02x".format(it) } == v.optString("sha256")) { "SHA-256" }
                }
            }.exceptionOrNull()
            busy = false
            a.runOnUiThread {
                runCatching { dialog.dismiss() }
                when {
                    cancelled -> file.delete()
                    error != null -> {
                        file.delete(); lastCheck = 0
                        if (alive(a)) AlertDialog.Builder(a).setTitle(R.string.airanis_update_failed)
                            .setMessage(a.getString(R.string.airanis_update_failed_message, error.message.orEmpty()))
                            .setPositiveButton(android.R.string.ok, null).show()
                    }
                    else -> a.startActivity(Intent(Intent.ACTION_VIEW)
                        .setDataAndType(FileProvider.getUriForFile(a, "${a.packageName}.airanis.files", file), "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }.start()
    }
}
