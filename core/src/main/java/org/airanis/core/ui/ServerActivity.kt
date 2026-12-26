package org.airanis.core.ui

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.ApiError
import org.airanis.core.BarcodeScanner
import org.airanis.core.CloudApi
import org.airanis.core.LocalLlm
import org.airanis.core.LocalModel
import org.airanis.core.R
import org.airanis.core.ServerConfig

/**
 * First launch of a generic app: three doors, each checked before the chat opens.
 * - On this phone: the model this phone holds well, downloaded once.
 * - With an API key: the provider, the key, then a model of the list the API gives (which shows the key works; nothing
 *   else is sent).
 * - With a server: its address, typed or scanned as a QR code; the app reads the installation's settings from it, asks
 *   to confirm, then goes on to the sign-in.
 * The first two are local mode (ServerConfig.saveLocal), entered only once the door is passed.
 */
class ServerActivity : AppCompatActivity() {
    private var busy = false
    private val scanner = BarcodeScanner(this) { code -> check(code) }

    private enum class Step { START, PHONE, KEY, SERVER }
    private var step = Step.START

    /** The providers offered by name; an empty address is typed by the person. */
    private enum class Api(val label: Int, val url: String, val keys: String) {
        OPENAI(R.string.airanis_start_openai, "https://api.openai.com/v1", "https://platform.openai.com/api-keys"),
        CLAUDE(R.string.airanis_start_claude, "https://api.anthropic.com", "https://platform.claude.com/settings/keys"),
        MISTRAL(R.string.airanis_start_mistral, "https://api.mistral.ai/v1", "https://console.mistral.ai/api-keys"),
        HOME(R.string.airanis_start_home, "", ""),
        OTHER(R.string.airanis_start_other, "", "")
    }
    private var api = Api.OPENAI
    private var address = ""         // typed for HOME and OTHER; never the key, which is not kept until it is checked

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.let {
            step = Step.valueOf(it.getString("step") ?: Step.START.name)
            api = Api.valueOf(it.getString("api") ?: Api.OPENAI.name)
            address = it.getString("address").orEmpty()
        }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (step == Step.START) finish() else go(Step.START) }
        })
        render()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("step", step.name); out.putString("api", api.name); out.putString("address", address)
    }

    private fun go(s: Step) { step = s; render() }

    private fun screen(title: Int, intro: CharSequence): LinearLayout {
        val page = Ui.scrollScreen(this, Ui.topBar(this, getString(title), onLeft = { onBackPressedDispatcher.onBackPressed() }))
        page.addView(note(intro, 4, 14), Ui.lp())
        return page
    }

    private fun note(s: CharSequence, top: Int = 12, bottom: Int = 0) = Ui.text(this, s, Ui.T.SMALL, Ui.muted(this)).apply {
        setPadding(Ui.dp(context, 6), Ui.dp(context, top), Ui.dp(context, 6), Ui.dp(context, bottom))
    }

    private fun gap(dp: Int) = Ui.lp().apply { topMargin = Ui.dp(this@ServerActivity, dp) }

    private fun size(bytes: Long) = android.text.format.Formatter.formatShortFileSize(this, bytes)

    private fun render() = when (step) { Step.START -> start(); Step.PHONE -> phone(); Step.KEY -> key(); Step.SERVER -> server() }

    private fun start() {
        val c = this
        val best = LocalModel.best(c)
        val page = screen(R.string.airanis_start_title, getString(R.string.airanis_start_intro))
        fun door(title: Int, hint: CharSequence, to: Step) = page.addView(Ui.group(c, Ui.listRow(c, getString(title), hint) { go(to) }), gap(10))
        door(R.string.airanis_start_phone, if (best != null) getString(R.string.airanis_start_phone_hint, size(best.size)) else getString(R.string.airanis_start_phone_small), Step.PHONE)
        door(R.string.airanis_start_key, getString(R.string.airanis_start_key_hint), Step.KEY)
        door(R.string.airanis_start_server, getString(R.string.airanis_start_server_hint), Step.SERVER)
        page.addView(note(getString(R.string.airanis_start_unsure), 18, 12), Ui.lp())
        page.addView(Ui.button(c, getString(R.string.airanis_server_none), primaryStyle = false) {
            AlertDialog.Builder(c).setTitle(R.string.airanis_server_none).setMessage(R.string.airanis_server_none_confirm)
                .setPositiveButton(R.string.airanis_continue) { _, _ -> ServerConfig.saveLocal(c); restart() }
                .setNegativeButton(android.R.string.cancel, null).show()
        }, Ui.lp())
    }

    // ---- on this phone ------------------------------------------------------------------------------------------------

    private fun phone() {
        val c = this
        val m = LocalModel
        val page = screen(R.string.airanis_start_phone, getString(R.string.airanis_start_phone_intro))
        val best = m.best(c)
        val progress = m.progress(c)
        when {
            m.ready(c) -> {
                page.addView(Ui.group(c, Ui.listRow(c, m.label(c, m.file(c)), getString(R.string.airanis_start_phone_ready))), Ui.lp())
                page.addView(Ui.button(c, getString(R.string.airanis_start_open)) { enterLocal() }, gap(16))
            }
            progress != null && !progress.second -> {
                fun now(p: Int) = when { p >= 100 -> getString(R.string.airanis_local_checking); p >= 0 -> "$p %"
                    else -> getString(if (m.mobile(c)) R.string.airanis_local_waiting_network else R.string.airanis_local_waiting) }
                val row = Ui.listRow(c, getString(R.string.airanis_local_downloading), now(progress.first)) as LinearLayout
                page.addView(Ui.group(c, row), Ui.lp())
                page.addView(note(getString(R.string.airanis_start_phone_wait)), Ui.lp())
                page.addView(Ui.button(c, getString(R.string.airanis_start_open)) { enterLocal() }, gap(16))
                page.addView(Ui.button(c, getString(R.string.airanis_local_cancel), primaryStyle = false) { m.cancel(c); render() }, gap(8))
                val line = row.getChildAt(1) as TextView
                row.postDelayed(object : Runnable {
                    override fun run() {
                        if (!row.isAttachedToWindow) return
                        val p = m.progress(c)
                        if (p == null || p.second) render() else { line.text = now(p.first); row.postDelayed(this, 1500) }
                    }
                }, 1500)
            }
            best == null -> {
                page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_start_phone_no, m.ram(c)), getString(R.string.airanis_start_phone_no_hint))), Ui.lp())
                page.addView(Ui.button(c, getString(R.string.airanis_start_key)) { go(Step.KEY) }, gap(16))
            }
            else -> {
                if (progress?.second == true) page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_local_failed), color = Ui.danger(c))), gap(0))
                page.addView(Ui.group(c, Ui.listRow(c, best.label, getString(R.string.airanis_start_phone_model, size(best.size), best.licence, m.ram(c)))), gap(if (progress != null) 10 else 0))
                if (!m.fits(c, best)) page.addView(note(getString(R.string.airanis_local_no_room, size(best.size))), Ui.lp())
                else {
                    fun get(mobile: Boolean) { runCatching { m.download(c, best, mobile) }.onFailure { toast(it.message.orEmpty()) }; render() }
                    val metered = m.metered(c)
                    if (metered) page.addView(note(getString(R.string.airanis_local_get_mobile, size(best.size))), Ui.lp())
                    page.addView(Ui.button(c, getString(if (metered) R.string.airanis_local_get_wait else R.string.airanis_local_get_now)) { get(false) }, gap(16))
                    if (metered) page.addView(Ui.button(c, getString(R.string.airanis_local_get_anyway), primaryStyle = false) { get(true) }, gap(8))
                }
            }
        }
    }

    private fun enterLocal() { ServerConfig.saveLocal(this); restart() }

    // ---- with an API key ----------------------------------------------------------------------------------------------

    private fun key() {
        val c = this
        val page = screen(R.string.airanis_start_key, getString(R.string.airanis_start_key_intro))
        page.addView(HorizontalScrollView(c).apply {
            isHorizontalScrollBarEnabled = false
            addView(Ui.row(c).apply { Api.entries.forEach { a ->
                addView(Ui.chip(c, getString(a.label), a == api) { api = a; render() }, Ui.lp(-2).apply { marginEnd = Ui.dp(c, 8) })
            } })
        }, Ui.lp())
        val typed = if (api.url.isNotEmpty()) null else Ui.field(c, if (api == Api.HOME) "http://192.168.1.20:11434/v1" else "https://api.example.org/v1", address).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI; isSingleLine = true
            contentDescription = getString(R.string.airanis_cloud_url)
        }
        typed?.let { page.addView(note(getString(if (api == Api.HOME) R.string.airanis_start_home_hint else R.string.airanis_start_other_hint), 12, 8), Ui.lp()); page.addView(it, Ui.lp()) }
        val secret = Ui.field(c, getString(if (api == Api.HOME) R.string.airanis_start_key_optional else R.string.airanis_cloud_key)).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; isSingleLine = true
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        }
        page.addView(secret, gap(12))
        if (api.keys.isNotEmpty()) page.addView(Ui.button(c, getString(R.string.airanis_start_key_get), primaryStyle = false) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(api.keys))) }
        }, gap(8))
        val problem = note("").apply { setTextColor(Ui.danger(c)); visibility = android.view.View.GONE; accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE }
        page.addView(problem, Ui.lp())
        lateinit var button: TextView
        fun fail(s: String) { problem.text = s; problem.visibility = android.view.View.VISIBLE }
        button = Ui.button(c, getString(R.string.airanis_start_check)) {
            if (busy) return@button
            address = typed?.text?.toString()?.trim() ?: address
            val url = api.url.ifEmpty { address }
            val value = secret.text.toString().trim()
            when {
                !url.startsWith("https://") && !CloudApi.homeHttp(url) -> return@button fail(getString(R.string.airanis_start_bad_url))
                value.isEmpty() && url.startsWith("https://") -> return@button fail(getString(R.string.airanis_start_key_missing))
            }
            busy = true; problem.visibility = android.view.View.GONE; button.text = getString(R.string.airanis_start_checking)
            lifecycleScope.launch(Dispatchers.IO) {
                val r = runCatching { LocalLlm.models(url, value) }
                withContext(Dispatchers.Main) {
                    busy = false; button.text = getString(R.string.airanis_start_check)
                    r.onFailure { e ->
                        fail(when ((e as? ApiError)?.status) {
                            401, 403 -> getString(R.string.airanis_start_key_refused)
                            null -> getString(R.string.airanis_start_unreachable) + "\n" + e.message.orEmpty()
                            else -> getString(R.string.airanis_start_no_list, e.message.orEmpty())
                        })
                    }.onSuccess { found ->
                        if (found.isEmpty()) fail(getString(R.string.airanis_start_no_model))
                        else if (found.size == 1) keep(url, value, found.first())
                        else AlertDialog.Builder(c).setTitle(R.string.airanis_start_which)
                            .setItems(found.toTypedArray()) { _, i -> keep(url, value, found[i]) }
                            .setNegativeButton(android.R.string.cancel, null).show()
                    }
                }
            }
        }
        page.addView(button, gap(16))
        page.addView(note(getString(if (api == Api.HOME) R.string.airanis_start_home_private else R.string.airanis_start_key_private)), Ui.lp())
    }

    private fun keep(url: String, key: String, model: String) {
        CloudApi.setUrl(this, url); CloudApi.setModel(this, model); CloudApi.setKey(this, key); CloudApi.setEnabled(this, true)
        enterLocal()
    }

    // ---- with a server ------------------------------------------------------------------------------------------------

    private fun server() {
        val c = this
        val page = screen(R.string.airanis_server_choose, getString(R.string.airanis_server_intro))
        val field = Ui.field(c, getString(R.string.airanis_server_address)).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI; isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, _, _ -> check(text.toString()); true }
        }
        page.addView(field, Ui.lp())
        page.addView(Ui.button(c, getString(R.string.airanis_continue)) { check(field.text.toString()) }, gap(12))
        page.addView(Ui.button(c, getString(R.string.airanis_server_scan), primaryStyle = false) {
            scanner.scan(getString(R.string.airanis_server_scan))
        }, gap(8))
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
                    toast(getString(if (e is ApiError && e.status == 404) R.string.airanis_server_closed else R.string.airanis_server_not_found))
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
