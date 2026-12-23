package org.airanis.core.ui

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.BarcodeScanner
import org.airanis.core.R
import org.airanis.core.ServerConfig

/**
 * First launch of a generic app: the person types their server's address (or scans it as a QR code), the app reads
 * the installation's settings from it, asks to confirm, then goes on to the sign-in. Or no server: local mode, the
 * assistant on the phone with the phone's model or a third-party API.
 */
class ServerActivity : AppCompatActivity() {
    private var busy = false
    private val scanner = BarcodeScanner(this) { code -> check(code) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = this
        val page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_server_choose)))
        page.addView(Ui.text(c, getString(R.string.airanis_server_intro), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(0, Ui.dp(c, 4), 0, Ui.dp(c, 14))
        }, Ui.lp())
        val field = Ui.field(c, getString(R.string.airanis_server_address)).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI; isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ -> check(text.toString()); true }
        }
        page.addView(field, Ui.lp())
        page.addView(Ui.button(c, getString(R.string.airanis_continue)) { check(field.text.toString()) }, Ui.lp().apply { topMargin = Ui.dp(c, 12) })
        page.addView(Ui.button(c, getString(R.string.airanis_server_scan), primaryStyle = false) {
            scanner.scan(getString(R.string.airanis_server_scan))
        }, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
        page.addView(Ui.text(c, getString(R.string.airanis_server_none_intro), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(0, Ui.dp(c, 32), 0, Ui.dp(c, 12))
        }, Ui.lp())
        page.addView(Ui.button(c, getString(R.string.airanis_server_none), primaryStyle = false) {
            AlertDialog.Builder(c).setTitle(R.string.airanis_server_none).setMessage(R.string.airanis_server_none_confirm)
                .setPositiveButton(R.string.airanis_continue) { _, _ -> ServerConfig.saveLocal(c); restart() }
                .setNegativeButton(android.R.string.cancel, null).show()
        }, Ui.lp())
    }

    override fun onResume() {
        super.onResume()
        LegalNotice.showOnce(this)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun check(input: String) {
        if (busy) return
        val url = ServerConfig.normalize(input) ?: return toast(getString(R.string.airanis_server_bad_address))
        busy = true
        lifecycleScope.launch(Dispatchers.IO) {
            val r = runCatching { ServerConfig.fetch(url) }
            withContext(Dispatchers.Main) {
                busy = false
                r.onFailure { e ->
                    // 404: an Airanis gateway that keeps its settings private ([app] public = false, the default).
                    toast(getString(if (e is org.airanis.core.ApiError && e.status == 404) R.string.airanis_server_closed else R.string.airanis_server_not_found))
                }.onSuccess { found ->
                    val host = ServerConfig.host(found.url)
                    val issuer = ServerConfig.issuerHost(found)
                    // Where the person will type their password is shown, with a warning when it is another domain.
                    var message = getString(R.string.airanis_server_confirm, host, issuer)
                    if (!ServerConfig.sameDomain(host, issuer)) message += "\n\n" + getString(R.string.airanis_server_other_domain, issuer)
                    AlertDialog.Builder(this@ServerActivity).setTitle(R.string.airanis_server_choose)
                        .setMessage(message)
                        .setPositiveButton(R.string.airanis_continue) { _, _ -> use(found) }
                        .setNegativeButton(android.R.string.cancel, null).show()
                }
            }
        }
    }

    private fun use(found: ServerConfig.Found) {
        ServerConfig.save(this, found)
        restart()
    }

    private fun restart() {
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
        finish()
    }
}
