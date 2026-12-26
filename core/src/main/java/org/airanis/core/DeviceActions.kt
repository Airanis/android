package org.airanis.core

import org.airanis.core.ui.Notice
import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.text.Normalizer

/**
 * Actions on this phone asked by the assistant (harness builtin/phone.py, "device" events): open an app, a timer,
 * the flashlight, the volume, a call or a text made ready (the person presses call or send), directions in the
 * maps app chosen on the phone, a settings panel, the camera, a home screen widget. Run here only, with no other service; contacts are
 * looked up on the phone and never leave it (READ_CONTACTS is asked the first time it is needed).
 */
object DeviceActions {
    /** What [run] answers when it needs the contacts permission first: ask it, then run the action again. */
    const val NEEDS_CONTACTS = "contacts"

    fun needsContacts(c: Context, a: JSONObject) = a.optString("type") in setOf("call", "sms") && a.optString("number").isBlank()
        && a.optString("contact").isNotBlank()
        && ContextCompat.checkSelfPermission(c, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED

    /** Runs [a]; returns a short line saying what happened (or [NEEDS_CONTACTS]). */
    fun run(activity: Activity, a: JSONObject): String = runCatching {
        val c = activity
        when (a.optString("type")) {
            "app" -> openApp(activity, a.optString("name"))
            "miniapp" -> {
                // A mini-app of the catalog (harness builtin/miniapps.py): looked up off the main thread, then opened.
                val id = a.optString("id")
                Thread {
                    val app = Airanis.miniApps.firstOrNull { it.id == id }
                        ?: runCatching { org.airanis.core.ui.MiniApps.available(c).firstOrNull { it.id == id } }.getOrNull()
                    activity.runOnUiThread {
                        if (app != null) app.open(activity)
                        else Notice.makeText(c, R.string.airanis_unavailable, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }.start()
                c.getString(R.string.airanis_device_mini_app, a.optString("label").ifBlank { id })
            }
            // A home screen widget: kept, then Android asks the person where to put it.
            "widget" -> try { HomeWidgets.offer(c, a) } catch (e: IllegalArgumentException) { c.getString(R.string.airanis_widget_refused, e.message) }
            "timer" -> {
                activity.startActivity(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, a.optInt("seconds"))
                    .putExtra(AlarmClock.EXTRA_MESSAGE, a.optString("label").ifBlank { c.getString(R.string.airanis_app_name) })
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
                c.getString(R.string.airanis_device_timer)
            }
            "flashlight" -> {
                val cm = c.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                    ?: return@runCatching c.getString(R.string.airanis_device_no_flashlight)
                val on = a.optBoolean("on", true)
                cm.setTorchMode(id, on)
                c.getString(if (on) R.string.airanis_device_flashlight_on else R.string.airanis_device_flashlight_off)
            }
            "volume" -> {
                val am = c.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                when (val level = a.optString("level")) {
                    "up" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    "down" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    "mute" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                    else -> am.setStreamVolume(AudioManager.STREAM_MUSIC, ((level.toIntOrNull() ?: 50) * max / 100).coerceIn(0, max), AudioManager.FLAG_SHOW_UI)
                }
                c.getString(R.string.airanis_device_volume)
            }
            "call", "sms" -> {
                var number = a.optString("number")
                val contact = a.optString("contact")
                if (number.isBlank()) {
                    if (needsContacts(c, a)) return@runCatching NEEDS_CONTACTS
                    number = numberOf(c, contact) ?: return@runCatching c.getString(R.string.airanis_device_no_contact, contact)
                }
                if (a.optString("type") == "call") {
                    activity.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number))))
                    c.getString(R.string.airanis_device_call)
                } else {
                    activity.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number))).putExtra("sms_body", a.optString("text")))
                    c.getString(R.string.airanis_device_sms)
                }
            }
            "directions" -> {
                // geo: opens the maps app chosen on the phone; none is imposed.
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(a.optString("destination")))))
                c.getString(R.string.airanis_device_directions, a.optString("destination"))
            }
            "settings" -> {
                val panel = Build.VERSION.SDK_INT >= 29
                activity.startActivity(when (a.optString("panel")) {
                    "wifi" -> Intent(if (panel) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS)
                    "internet" -> Intent(if (panel) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIRELESS_SETTINGS)
                    "nfc" -> Intent(if (panel) Settings.Panel.ACTION_NFC else Settings.ACTION_NFC_SETTINGS)
                    "sound" -> Intent(if (panel) Settings.Panel.ACTION_VOLUME else Settings.ACTION_SOUND_SETTINGS)
                    "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                    "battery" -> Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
                    "location" -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                    "display" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
                    "airplane_mode" -> Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)
                    "do_not_disturb" -> Intent("android.settings.ZEN_MODE_SETTINGS")
                    else -> Intent(Settings.ACTION_SETTINGS)
                })
                c.getString(R.string.airanis_device_settings)
            }
            "camera" -> {
                val mode = a.optString("mode")
                val i = Intent(if (mode == "video") MediaStore.INTENT_ACTION_VIDEO_CAMERA else MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
                if (mode == "selfie") i.putExtra("android.intent.extras.CAMERA_FACING", 1).putExtra("android.intent.extras.LENS_FACING_FRONT", 1)
                activity.startActivity(i)
                c.getString(R.string.airanis_device_camera)
            }
            else -> c.getString(R.string.airanis_device_unknown)
        }
    }.getOrElse {
        if (it is ActivityNotFoundException) activity.getString(R.string.airanis_device_no_app)
        else activity.getString(R.string.airanis_device_failed)
    }

    private fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").replace(Regex("[^a-z0-9]"), "")

    /** The launcher app whose name is closest to [name] (same name, then starts with it, then contains it). */
    private fun openApp(activity: Activity, name: String): String {
        val pm = activity.packageManager
        val wanted = norm(name)
        if (wanted.isBlank()) return activity.getString(R.string.airanis_device_no_app_named, name)
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        val best = apps.map { it to norm(it.loadLabel(pm).toString()) }.mapNotNull { (ri, label) ->
            val score = when {
                label == wanted -> 3
                label.startsWith(wanted) || wanted.startsWith(label) -> 2
                label.contains(wanted) || (wanted.contains(label) && label.length >= 4) -> 1
                else -> 0
            }
            if (score > 0) Triple(ri, label, score) else null
        }.maxWithOrNull(compareBy<Triple<android.content.pm.ResolveInfo, String, Int>> { it.third }.thenBy { -it.second.length })
            ?: return activity.getString(R.string.airanis_device_no_app_named, name)
        val ri = best.first
        activity.startActivity(pm.getLaunchIntentForPackage(ri.activityInfo.packageName)
            ?: Intent(Intent.ACTION_MAIN).setClassName(ri.activityInfo.packageName, ri.activityInfo.name))
        return activity.getString(R.string.airanis_device_opening, ri.loadLabel(pm))
    }

    private fun numberOf(c: Context, name: String): String? {
        val uri = Uri.withAppendedPath(ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI, Uri.encode(name))
        c.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.IS_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.TYPE), null, null, null)?.use { cur ->
            var chosen: String? = null
            while (cur.moveToNext()) {
                val n = cur.getString(0) ?: continue
                if (chosen == null || cur.getInt(1) == 1 || cur.getInt(2) == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE) chosen = n
                if (cur.getInt(1) == 1) break
            }
            return chosen
        }
        return null
    }
}

/**
 * Runs the phone actions of an answer in an activity: at once, on the main thread, with a short toast; asks for the
 * contacts permission when a call or a text names a contact, then runs it. Create it as a property of the activity.
 */
class DeviceRunner(private val activity: androidx.activity.ComponentActivity) {
    private var waiting: JSONObject? = null
    private val contacts = activity.registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        val a = waiting.also { waiting = null } ?: return@registerForActivityResult
        if (ok) run(a) else toast(activity.getString(R.string.airanis_device_contacts_why))
    }

    fun run(a: JSONObject): Unit = activity.runOnUiThread {
        if (DeviceActions.needsContacts(activity, a)) {
            waiting = a
            contacts.launch(Manifest.permission.READ_CONTACTS)
            return@runOnUiThread
        }
        toast(DeviceActions.run(activity, a))
    }

    private fun toast(text: String) = Notice.makeText(activity, text, android.widget.Toast.LENGTH_SHORT).show()
}

