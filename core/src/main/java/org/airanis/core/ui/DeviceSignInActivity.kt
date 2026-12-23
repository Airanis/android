package org.airanis.core.ui

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.DeviceSignIn
import org.airanis.core.R

/**
 * Sign-in with a code (DeviceSignIn), for a device without a browser such as a TV: shows a code, the address where to
 * enter it and a QR code that opens it already filled in; waits for the person to accept on their phone, then goes to
 * the chat. A new code is asked for when one expires. Every control can be reached with a remote.
 */
class DeviceSignInActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    @Volatile private var generation = 0   // each code its own; an older one stops waiting
    @Volatile private var destroyed = false
    private var job: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_device_sign_in)))
        start()
    }

    override fun onDestroy() { destroyed = true; job?.cancel(); super.onDestroy() }

    private fun start() {
        val gen = ++generation
        val stopped = { destroyed || gen != generation }
        message(getString(R.string.airanis_device_asking))
        job = lifecycleScope.launch(Dispatchers.IO) {
            val code = runCatching { DeviceSignIn.request() }
            withContext(Dispatchers.Main) {
                if (stopped()) return@withContext
                code.onSuccess { show(it) }.onFailure { failed(it) }
            }
            val c = code.getOrNull() ?: return@launch
            val result = runCatching { DeviceSignIn.await(this@DeviceSignInActivity, c, stopped) }
            withContext(Dispatchers.Main) {
                if (stopped()) return@withContext
                result.onSuccess {
                    startActivity(Intent(this@DeviceSignInActivity, ChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                    finish()
                }.onFailure { e ->
                    if ((e as? DeviceSignIn.Refused)?.reason == "expired") start() else failed(e)
                }
            }
        }
    }

    private fun show(code: DeviceSignIn.Code) {
        val c = this
        page.removeAllViews()
        page.addView(Ui.text(c, getString(R.string.airanis_device_steps, code.url), Ui.T.BODY).apply {
            gravity = Gravity.CENTER; setPadding(0, Ui.dp(c, 12), 0, Ui.dp(c, 16))
        }, Ui.lp())
        page.addView(Ui.text(c, code.userCode, Ui.T.DISPLAY).apply {
            gravity = Gravity.CENTER; letterSpacing = 0.12f; setTextIsSelectable(true)
            setPadding(0, Ui.dp(c, 8), 0, Ui.dp(c, 16))
        }, Ui.lp())
        runCatching { BarcodeEncoder().encodeBitmap(code.urlComplete, BarcodeFormat.QR_CODE, 600, 600) }.getOrNull()?.let { qr ->
            page.addView(ImageView(c).apply {
                setImageBitmap(qr); setBackgroundColor(Color.WHITE); setPadding(Ui.dp(c, 8), Ui.dp(c, 8), Ui.dp(c, 8), Ui.dp(c, 8))
                contentDescription = getString(R.string.airanis_device_qr)
            }, LinearLayout.LayoutParams(Ui.dp(c, 200), Ui.dp(c, 200)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            page.addView(Ui.text(c, getString(R.string.airanis_device_qr), Ui.T.CAPTION, Ui.muted(c)).apply {
                gravity = Gravity.CENTER; setPadding(0, Ui.dp(c, 6), 0, 0)
            }, Ui.lp())
        }
        page.addView(Ui.text(c, getString(R.string.airanis_device_waiting), Ui.T.SMALL, Ui.muted(c)).apply {
            gravity = Gravity.CENTER; setPadding(0, Ui.dp(c, 20), 0, Ui.dp(c, 12))
        }, Ui.lp())
        page.addView(focusable(Ui.button(c, getString(R.string.airanis_device_new_code), false) { restart() }), Ui.lp())
    }

    private fun failed(e: Throwable) {
        val reason = (e as? DeviceSignIn.Refused)?.reason
        message(getString(when (reason) {
            "denied" -> R.string.airanis_device_denied
            "unsupported" -> R.string.airanis_device_unsupported
            else -> R.string.airanis_sign_in_unreachable
        }))
        page.addView(focusable(Ui.button(this, getString(R.string.airanis_device_new_code)) { restart() }).also { it.requestFocus() }, Ui.lp())
    }

    private fun restart() { job?.cancel(); start() }

    private fun message(text: String) {
        page.removeAllViews()
        page.addView(Ui.text(this, text, Ui.T.BODY).apply { gravity = Gravity.CENTER; setPadding(0, Ui.dp(this@DeviceSignInActivity, 32), 0, Ui.dp(this@DeviceSignInActivity, 16)) }, Ui.lp())
    }

    private fun <V : android.view.View> focusable(v: V): V = v.apply { isFocusable = true; isFocusableInTouchMode = false }
}
