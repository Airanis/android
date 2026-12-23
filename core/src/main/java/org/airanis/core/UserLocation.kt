package org.airanis.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import androidx.core.content.ContextCompat
import org.json.JSONObject

/**
 * Where the person is, sent with each message (`location` of the harness's chat request) so "around me" needs no
 * question: the phone's last position when it may use it and it is recent, else the usual place written in Settings
 * (Settings › Chat › Location). Android's own providers only (no Google services); no request for the position is
 * made while sending: [refresh] keeps it fresh when the app comes to the front.
 */
object UserLocation {
    private const val MAX_AGE_MS = 60 * 60_000L      // an hour: older, the usual place is closer to the truth
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("airanis_location", Context.MODE_PRIVATE)

    /** Off until the person turns it on in local mode: there, the messages go to a third-party API, not to their server. */
    fun usePhone(c: Context): Boolean = prefs(c).getBoolean("use_phone", !Airanis.config.local)
    fun setUsePhone(c: Context, on: Boolean) = prefs(c).edit().putBoolean("use_phone", on).apply()
    fun place(c: Context): String = prefs(c).getString("place", "").orEmpty()
    fun setPlace(c: Context, place: String) = prefs(c).edit().putString("place", place.trim().take(200)).apply()

    fun permitted(c: Context): Boolean = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        .any { ContextCompat.checkSelfPermission(c, it) == PackageManager.PERMISSION_GRANTED }

    /** What goes with the message: the phone's position, else the usual place, else null. Never blocks. */
    fun current(c: Context): JSONObject? {
        val l = if (usePhone(c) && permitted(c)) last(c)?.takeIf { System.currentTimeMillis() - it.time < MAX_AGE_MS } else null
        if (l != null) return JSONObject().put("lat", l.latitude).put("lon", l.longitude)
            .put("accuracy", l.accuracy.toInt()).put("source", "phone")
        val place = place(c)
        return if (place.isNotBlank()) JSONObject().put("label", place).put("source", "default") else null
    }

    @SuppressLint("MissingPermission")
    private fun last(c: Context): Location? {
        val lm = c.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        return listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, "fused", LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
    }

    /** A new position in the background (network first: quick, enough for "around me"), when allowed. */
    @SuppressLint("MissingPermission")
    fun refresh(c: Context) {
        if (!usePhone(c) || !permitted(c)) return
        if (last(c)?.let { System.currentTimeMillis() - it.time < 5 * 60_000L } == true) return
        val lm = c.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        val provider = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) } ?: return
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 30) lm.getCurrentLocation(provider, null, c.mainExecutor) { }
            else @Suppress("DEPRECATION") lm.requestSingleUpdate(provider, { }, android.os.Looper.getMainLooper())
        }
    }
}
