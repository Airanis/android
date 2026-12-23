package org.airanis.core

import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AppCompatActivity
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

/**
 * What a tool may ask of the phone (harness: {"ask": {"kind", "prompt"}}): a barcode, read here without Google
 * services (ZXing), or a picture, taken by the screen's own camera action. Register in the activity's fields.
 */
class BarcodeScanner(activity: AppCompatActivity, private val onCode: (String) -> Unit) {
    private val launcher: ActivityResultLauncher<ScanOptions> = activity.registerForActivityResult(ScanContract()) { r ->
        r.contents?.trim()?.takeIf { it.isNotEmpty() }?.let(onCode)
    }

    fun scan(prompt: String) = launcher.launch(ScanOptions().apply {
        setPrompt(prompt)
        setBeepEnabled(true)
        setOrientationLocked(false)
    })
}

/**
 * Where the phone is, when a tool asks for it (harness ask "location"): asks for the permission if needed, then a
 * fresh position from Android's own providers (no Google services), else the last known one. [onResult] gets null
 * when the person refuses or nothing is known within 20 seconds. Register in the activity's fields.
 */
class PositionFinder(private val activity: AppCompatActivity, private val onResult: (android.location.Location?) -> Unit) {
    private val permissions = arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)
    private val launcher = activity.registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r.values.any { it }) locate() else onResult(null)
    }

    fun find() {
        val granted = permissions.any { androidx.core.content.ContextCompat.checkSelfPermission(activity, it) == android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (granted) locate() else launcher.launch(permissions)
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun locate() {
        val lm = activity.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager
        val providers = listOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER,
            "fused").filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        val last = providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        var done = false
        fun finish(l: android.location.Location?) { if (!done) { done = true; onResult(l ?: last) } }
        // A recent one (two minutes) is enough; else a fresh fix, waited for 20 s at most.
        if (last != null && System.currentTimeMillis() - last.time < 120_000) return finish(last)
        if (providers.isEmpty()) return finish(null)
        main.postDelayed({ finish(null) }, 20_000)
        val provider = providers.first()
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            lm.getCurrentLocation(provider, null, activity.mainExecutor) { l -> finish(l) }
        } else {
            @Suppress("DEPRECATION")
            lm.requestSingleUpdate(provider, { l -> finish(l) }, android.os.Looper.getMainLooper())
        }
    }
}
