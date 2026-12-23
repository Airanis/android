package org.airanis.core.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.AssistantSettings
import org.airanis.core.R
import org.airanis.core.WakeModel
import org.airanis.core.WakeName
import org.airanis.core.WakeService

/**
 * Continuous listening, on the phone's side: the speech model (downloaded once), what Android asks of a phone that
 * listens all the time (microphone, notifications, "display over other apps", no battery restriction), one at a time.
 */
object WakeSetup {
    private val LEVELS = listOf(R.string.airanis_wake_sensitive to 0.35f, R.string.airanis_wake_normal to 0.5f, R.string.airanis_wake_strict to 0.7f)

    fun levelLabel(a: AppCompatActivity, v: Float) = a.getString(LEVELS.minBy { kotlin.math.abs(it.second - v) }.first)

    /** The ear: turns continuous listening on (after the model and permissions) or off; [changed] after. */
    fun toggle(a: AppCompatActivity, changed: () -> Unit) {
        val s = AssistantSettings(a)
        if (s.continuous) {
            s.continuous = false
            WakeService.stop(a)
            Toast.makeText(a, R.string.airanis_wake_off, Toast.LENGTH_SHORT).show()
            changed(); return
        }
        if (!WakeModel.ready(a)) { offerDownload(a) { toggle(a, changed) }; return }
        s.continuous = true
        permissions(a)
        WakeService.start(a)
        Toast.makeText(a, a.getString(R.string.airanis_wake_on, s.wakeName.label), Toast.LENGTH_SHORT).show()
        changed()
    }

    fun offerDownload(a: AppCompatActivity, then: () -> Unit = {}) {
        AlertDialog.Builder(a).setTitle(R.string.airanis_assistant_continuous)
            .setMessage(a.getString(R.string.airanis_wake_model_offer, WakeModel.SIZE_MB))
            .setPositiveButton(R.string.airanis_wake_download) { _, _ -> download(a, then) }
            .setNegativeButton(R.string.airanis_later, null).show()
    }

    private fun download(a: AppCompatActivity, then: () -> Unit) {
        val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val d = AlertDialog.Builder(a).setTitle(R.string.airanis_wake_downloading).setView(FrameLayout(a).apply {
            setPadding(Ui.dp(a, 24), Ui.dp(a, 12), Ui.dp(a, 24), 0); addView(bar)
        }).setCancelable(false).show()
        a.lifecycleScope.launch(Dispatchers.IO) {
            val r = runCatching { WakeModel.download(a) { p -> a.runOnUiThread { bar.progress = p } } }
            withContext(Dispatchers.Main) {
                runCatching { d.dismiss() }
                r.onSuccess { then() }.onFailure {
                    AlertDialog.Builder(a).setTitle(R.string.airanis_wake_download_failed).setMessage(it.message ?: "")
                        .setPositiveButton(android.R.string.ok, null).show()
                }
            }
        }
    }

    /** One permission at a time; touching the ear (or the settings row) again goes on with the next. */
    fun permissions(a: AppCompatActivity) {
        when {
            a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                a.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 4311)
            Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
                a.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 4312)
            !Settings.canDrawOverlays(a) -> explain(a, R.string.airanis_wake_overlay_title, a.getString(R.string.airanis_wake_overlay),
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${a.packageName}")))
            !(a.getSystemService(AppCompatActivity.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(a.packageName) ->
                explain(a, R.string.airanis_wake_battery_title, a.getString(R.string.airanis_wake_battery),
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}")))
        }
    }

    /** What is still missing, for the settings row ("" when all is granted). */
    fun missing(a: AppCompatActivity): String = buildList {
        if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) add(a.getString(R.string.airanis_wake_need_mic))
        if (!Settings.canDrawOverlays(a)) add(a.getString(R.string.airanis_wake_need_overlay))
        if (!(a.getSystemService(AppCompatActivity.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(a.packageName))
            add(a.getString(R.string.airanis_wake_need_battery))
    }.joinToString(", ")

    private fun explain(a: AppCompatActivity, title: Int, text: String, intent: Intent) {
        AlertDialog.Builder(a).setTitle(title).setMessage(text)
            .setPositiveButton(R.string.airanis_wake_open_settings) { _, _ -> runCatching { a.startActivity(intent) } }
            .setNegativeButton(R.string.airanis_later, null).show()
    }

    fun chooseName(a: AppCompatActivity, changed: () -> Unit) {
        val s = AssistantSettings(a)
        AlertDialog.Builder(a).setTitle(R.string.airanis_wake_name)
            .setSingleChoiceItems(WakeName.ALL.map { it.label }.toTypedArray(), WakeName.ALL.indexOf(s.wakeName)) { d, i ->
                s.wakeName = WakeName.ALL[i]; d.dismiss(); if (s.continuous) WakeService.restart(a); changed()
            }.show()
    }

    fun chooseLevel(a: AppCompatActivity, changed: () -> Unit) {
        val s = AssistantSettings(a)
        val current = LEVELS.indices.minBy { kotlin.math.abs(LEVELS[it].second - s.wakeThreshold) }
        AlertDialog.Builder(a).setTitle(R.string.airanis_wake_level)
            .setSingleChoiceItems(LEVELS.map { a.getString(it.first) }.toTypedArray(), current) { d, i ->
                s.wakeThreshold = LEVELS[i].second; d.dismiss(); if (s.continuous) WakeService.restart(a); changed()
            }.show()
    }
}
