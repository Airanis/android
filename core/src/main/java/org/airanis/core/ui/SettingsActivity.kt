package org.airanis.core.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import org.airanis.core.StoreApi
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.Airanis
import org.airanis.core.Auth
import org.airanis.core.MessagesApi
import org.airanis.core.ChatOptions
import org.airanis.core.HarnessApi
import org.airanis.core.AssistantSettings
import org.airanis.core.VoiceApi
import org.airanis.core.Menus
import org.airanis.core.Updates
import org.airanis.core.R
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeEncoder

/**
 * Settings: tabs under the top bar, and in each tab groups of settings, both listed in menus.json ("settings").
 * By default General holds personalisation, the model and its settings, default tools, the chat, the app's own
 * groups ([extraGroups]), the account and what the app is; Mini-apps chooses what the grid shows.
 */
open class SettingsActivity : AppCompatActivity() {
    private val locationPermission = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) {
        org.airanis.core.UserLocation.refresh(this); render()
    }

    private lateinit var tabs: LinearLayout
    private lateinit var page: LinearLayout
    private var tab = "general"
    private var options = ChatOptions()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tab = savedInstanceState?.getString("tab") ?: intent.getStringExtra(EXTRA_TAB) ?: "general"
        page = Ui.scrollScreen(this, Ui.column(this).apply {
            addView(Ui.topBar(this@SettingsActivity, getString(R.string.airanis_settings)), Ui.lp())
            tabs = Ui.row(context).apply { setPadding(Ui.dp(context, Ui.GUTTER), Ui.dp(context, 2), Ui.dp(context, Ui.GUTTER), Ui.dp(context, 6)) }
            addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(tabs) }, Ui.lp())
        })
    }

    private val assistant by lazy { AssistantPanel(this) { if (tab == "assistant") render() } }
    private val usage by lazy { UsagePanel(this) }
    private var usageLoaded: String? = null              // read again each time its tab opens
    private var assistantLoadedFor: String? = null     // the panel reads the server once each time its tab opens
    private val server by lazy { ServerSettingsPanel(this, { tab == "server" && !isFinishing }) { if (tab == "server") render() } }
    private var serverLoaded: String? = null
    private val people by lazy { PeoplePanel(this) { if (tab == "people") render() } }
    private var peopleLoaded = false
    private val installation by lazy { InstallationPanel(this, ::categoryLabel) { if (tab == "installation") render() } }
    private var installationLoaded = false
    private val devices by lazy { DevicesPanel(this) { if (tab == "general") render() } }
    private val connections by lazy { ConnectionsPanel(this) { tools -> if (tools) toolGroups = null; if (tab == "tools" || tab == "local_tools") render() } }
    private var connectionsLoaded = false
    private var bringing: String? = null
    private val pickImport = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { it?.let(::importFrom) }

    override fun onResume() {
        super.onResume(); assistantLoadedFor = null; serverLoaded = null; peopleLoaded = false; installationLoaded = false; offerAsked = false; connectionsLoaded = false
        if (org.airanis.core.ParentalControl.locked(this)) { askParentCode(); return }
        render(); devices.load()
        if (!Airanis.config.local && Auth(this).profile?.profile == "admin") lifecycleScope.launch(Dispatchers.IO) {
            val news = runCatching { org.airanis.core.NewVersion.server(this@SettingsActivity) }.getOrNull() ?: return@launch
            withContext(Dispatchers.Main) { if (news.isNotEmpty() || serverNews.isNotEmpty() || org.airanis.core.NewVersion.available(this@SettingsActivity).isNotEmpty()) { serverNews = news; render() } }
        }
        // The groups that share a memory may have changed on the server.
        val before = org.airanis.core.SharedMemories.groups(this)
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { org.airanis.core.SharedMemories.refresh(this@SettingsActivity) }
            if (org.airanis.core.SharedMemories.groups(this@SettingsActivity) != before) withContext(Dispatchers.Main) { render() }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putString("tab", tab) }

    /** Groups an app adds where menus.json puts the "app" group: (title, rows). */
    protected open fun extraGroups(): List<Pair<String, List<View>>> = emptyList()

    private fun render() {
        options = ChatOptions.load(this)
        tabs.removeAllViews()
        val all = Menus.settingsTabs(this)
        val current = all.firstOrNull { it.id == tab } ?: all.firstOrNull() ?: return
        tab = current.id
        if (all.size > 1) all.forEach { t ->
            tabs.addView(Ui.chip(this, t.title(this), t.id == tab) { if (tab != t.id) { assistantLoadedFor = null; serverLoaded = null; usageLoaded = null; peopleLoaded = false; installationLoaded = false }; tab = t.id; render() }, Ui.lp(-2).apply { marginEnd = Ui.dp(this@SettingsActivity, 8) })
        }
        page.removeAllViews()
        when (current.id) {
            "miniapps" -> miniAppsTab()
            "tools" -> { toolsTab(); if (!Airanis.config.local && Auth(this).isSignedIn) {
                connections.render(page)
                if (!connectionsLoaded) { connectionsLoaded = true; connections.load() } } }
            "server" -> { if (serverLoaded != tab) { serverLoaded = tab; server.load() }; server.render(page) }
            "people" -> { if (!peopleLoaded) { peopleLoaded = true; people.load() }; people.render(page) }
            "installation" -> { if (!installationLoaded) { installationLoaded = true; installation.load() }; installation.render(page) }
            "assistant" -> { if (assistantLoadedFor != tab) { assistantLoadedFor = tab; assistant.load() }; assistant.render(page) }
            "usage" -> { (usage.view.parent as? android.view.ViewGroup)?.removeView(usage.view); page.addView(usage.view, Ui.lp())
                if (usageLoaded != tab) { usageLoaded = tab; usage.load() } }
            else -> current.groups.forEach(::settingsGroup)
        }
    }

    private fun group(title: String, vararg rows: View) {
        page.addView(Ui.section(this, title))
        page.addView(Ui.group(this, *rows), Ui.lp())
    }

    private fun save(o: ChatOptions) { options = o; ChatOptions.save(this, o) }

    /** The model the server offers, asked once per visit. */
    private var offer: org.airanis.core.LocalModel.Offer? = null
    private var offerAsked = false
    private fun askOffer() {
        if (offerAsked || !Auth(this).isSignedIn) return
        offerAsked = true
        lifecycleScope.launch(Dispatchers.IO) {
            val found = org.airanis.core.LocalModel.offer() ?: return@launch
            withContext(Dispatchers.Main) { offer = found; if (tab == "model") render() }
        }
    }

    private fun getOffer() {
        val c = this
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = runCatching { org.airanis.core.LocalModel.download(c, getString(R.string.airanis_local_server_model)) }.isSuccess
            withContext(Dispatchers.Main) { if (!ok) Notice.makeText(c, R.string.airanis_unavailable, Toast.LENGTH_LONG).show(); render() }
        }
    }

    // ---- Local mode (no server) ------------------------------------------------------------------------------

    private var importing: Int? = null
    private val pickModel = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        importing = 0; render()
        lifecycleScope.launch(Dispatchers.IO) {
            val r = runCatching { org.airanis.core.LocalModel.importFrom(this@SettingsActivity, uri) { p -> importing = p; runOnUiThread { render() } } }
            withContext(Dispatchers.Main) {
                importing = null
                r.exceptionOrNull()?.let { Notice.makeText(this@SettingsActivity, getString(R.string.airanis_local_import_failed, it.message.orEmpty()), Toast.LENGTH_LONG).show() }
                render()
            }
        }
    }

    private fun ask(title: Int, hint: String, now: String, secret: Boolean = false, done: (String) -> Unit) {
        val c = this
        val field = Ui.field(c, hint, now).apply {
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                if (secret) android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD else android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        Popup(c).setTitle(title)
            .setView(FrameLayout(c).apply { setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0); addView(field) })
            .setPositiveButton(android.R.string.ok) { _, _ -> done(field.text.toString()); render() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /** The phone's model, the server or an API, and whether the phone takes over without a network. */
    private fun whoAnswers() {
        val rows = WhoAnswers.rows(this) { render() }.toMutableList()
        if (org.airanis.core.LocalModel.ready(this) && WhoAnswers.current(this) != WhoAnswers.Source.PHONE)
            rows += Ui.switchRow(this, getString(R.string.airanis_who_fallback), getString(R.string.airanis_who_fallback_hint), WhoAnswers.fallback(this)) { WhoAnswers.setFallback(it) }
        group(getString(R.string.airanis_who), *rows.toTypedArray())
    }

    /** Which model answers: the phone's, or a third-party API called by the phone (anonymized first), and the
     *  answering style. */
    private fun localModels() {
        val c = this
        val cloud = org.airanis.core.CloudApi
        val harness = org.airanis.core.LocalHarness
        val url = cloud.url(c)
        val claude = cloud.isClaude(url)
        val host = runCatching { Uri.parse(url).host }.getOrNull().orEmpty()
        val model = cloud.model(c).ifBlank { if (claude) org.airanis.core.LocalLlm.CLAUDE_DEFAULT else "" }
        val phoneReady = org.airanis.core.LocalModel.ready(c)
        whoAnswers()
        group(getString(R.string.airanis_way_of_answering), Ui.listRow(c, getString(R.string.airanis_style), styleLabel(options.style)) { chooseStyle() })
        val child = org.airanis.core.ParentalControl.isChild(c)
        if (child) return
        val plain = url.startsWith("http://")
        group(getString(R.string.airanis_local_api),
            Ui.listRow(c, getString(R.string.airanis_cloud_url), url.ifBlank { getString(R.string.airanis_local_api_url_hint) } +
                if (plain) " · " + getString(R.string.airanis_local_api_plain) else "") {
                ask(R.string.airanis_cloud_url, "https://api.openai.com/v1", url) { cloud.setUrl(c, it); enableWhenComplete() }
            },
            Ui.listRow(c, getString(R.string.airanis_cloud_model), cloud.model(c).ifBlank {
                if (claude) getString(R.string.airanis_cloud_model_default, model) else getString(R.string.airanis_local_model_auto) }) {
                ask(R.string.airanis_cloud_model, if (claude) org.airanis.core.LocalLlm.CLAUDE_DEFAULT else "gpt-5", cloud.model(c)) { cloud.setModel(c, it); enableWhenComplete() }
            },
            Ui.listRow(c, getString(R.string.airanis_cloud_key), getString(if (cloud.hasKey(c)) R.string.airanis_cloud_key_set else R.string.airanis_local_api_key_none)) {
                ask(R.string.airanis_cloud_key, getString(R.string.airanis_cloud_key_hint), "", secret = true) { cloud.setKey(c, it); enableWhenComplete() }
            },
            Ui.switchRow(c, getString(R.string.airanis_local_anonymize), getString(when {
                phoneReady || org.airanis.core.anonymize.NerModel.ready(c) -> R.string.airanis_local_anonymize_hint
                else -> R.string.airanis_local_anonymize_rules_only
            }), harness.anonymize(c)) { on ->
                if (on) { harness.setAnonymize(c, true); render() }
                else Popup(c).setMessage(R.string.airanis_local_anonymize_off_confirm)
                    .setPositiveButton(R.string.airanis_local_anonymize_off) { _, _ -> harness.setAnonymize(c, false); render() }
                    .setNegativeButton(android.R.string.cancel) { _, _ -> render() }.show()
            },
            nerRow(),
            Ui.switchRow(c, getString(R.string.airanis_local_pq), getString(if (plain) R.string.airanis_local_pq_plain else R.string.airanis_local_pq_hint),
                harness.postQuantum(c)) { on ->
                if (on) { harness.setPostQuantum(c, true); render() }
                else Popup(c).setMessage(R.string.airanis_local_pq_off_confirm)
                    .setPositiveButton(R.string.airanis_local_anonymize_off) { _, _ -> harness.setPostQuantum(c, false); render() }
                    .setNegativeButton(android.R.string.cancel) { _, _ -> render() }.show()
            },
            Ui.listRow(c, getString(R.string.airanis_local_outgoing), getString(R.string.airanis_local_outgoing_hint,
                org.airanis.core.Outgoing.entries(c).size)) { SentSheet.history(this) { render() } })
    }

    /** Local mode: what the phone asks the web itself. */
    private val askCalendar = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) render()
        // Refused for good: Android no longer asks, only its settings can allow it.
        else if (!shouldShowRequestPermissionRationale(android.Manifest.permission.READ_CALENDAR)) runCatching {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", packageName, null)))
        }
    }

    /** The phone's own calendars, each shown in the app's or not. */
    private fun phoneCalendars() {
        val c = this
        val phone = org.airanis.core.PhoneCalendar
        val sources = phone.sources(c)
        val chosen = phone.chosen(c)
        group(getString(R.string.airanis_phone_calendar), *(when {
            !phone.allowed(c) -> listOf(Ui.listRow(c, getString(R.string.airanis_phone_calendar_allow), getString(R.string.airanis_phone_calendar_hint), color = Ui.accent(c)) {
                askCalendar.launch(android.Manifest.permission.READ_CALENDAR) })
            sources.isEmpty() -> listOf(Ui.listRow(c, getString(R.string.airanis_phone_calendar_none)))
            else -> sources.map { s -> Ui.switchRow(c, s.name.ifBlank { s.account }, s.account.takeIf { it != s.name }.orEmpty(), s.id in chosen) { on ->
                phone.choose(c, s.id, on); org.airanis.core.HomeWidgets.refresh(c) } }
        }).toTypedArray())
    }

    private fun localWeb() {
        val c = this
        val tools = org.airanis.core.LocalTools
        val searx = tools.searchUrl(c)
        group(getString(R.string.airanis_local_web),
            Ui.switchRow(c, getString(R.string.airanis_local_web_use), getString(R.string.airanis_local_web_hint), tools.web(c)) { on ->
                tools.setWeb(c, on); render()
            },
            Ui.listRow(c, getString(R.string.airanis_local_search), searx.ifBlank { getString(R.string.airanis_local_search_ddg) }) {
                ask(R.string.airanis_local_search, "https://searx.example.org", searx) { tools.setSearchUrl(c, it) }
            })
    }

    /** Filling in the API chooses it when nobody answers yet (the usual "no model"); else only the person does, above:
     *  their messages never start leaving for it by themselves. */
    private fun enableWhenComplete() {
        if (WhoAnswers.current(this) == null && org.airanis.core.CloudApi.ready(this)) org.airanis.core.CloudApi.setEnabled(this, true)
    }

    /** The phone's own models: the server's when it offers one, those that download without an account, a .task file
     *  imported or downloaded from an address. A child only gets the server's. */
    private fun phoneModel() {
        val c = this
        val m = org.airanis.core.LocalModel
        val here = m.models(c)
        val server = !Airanis.config.local
        val child = org.airanis.core.ParentalControl.isChild(c)
        if (server) askOffer()
        if (here.isNotEmpty()) group(getString(R.string.airanis_who_downloaded), *modelRows().toTypedArray())
        val progress = m.progress(c)
        val rows = mutableListOf<View>()
        when {
            importing != null -> rows += Ui.listRow(c, getString(R.string.airanis_local_importing), "${importing} %")
            progress != null && !progress.second -> {
                fun now(p: Int) = when { p >= 100 -> getString(R.string.airanis_local_checking); p >= 0 -> "$p %"; else -> getString(if (m.mobile(c)) R.string.airanis_local_waiting_network else R.string.airanis_local_waiting) }
                val row = Ui.listRow(c, getString(R.string.airanis_local_downloading), now(progress.first))
                rows += row
                rows += Ui.listRow(c, getString(R.string.airanis_local_cancel), color = Ui.danger(c)) { m.cancel(c); render() }
                // Its line follows the download; the screen is drawn again only once it is over.
                val line = (row as android.view.ViewGroup).getChildAt(1) as android.widget.TextView
                row.postDelayed(object : Runnable {
                    override fun run() {
                        if (!row.isAttachedToWindow) return
                        val p = m.progress(c)
                        if (p == null || p.second) render() else { line.text = now(p.first); row.postDelayed(this, 1500) }
                    }
                }, 1500)
            }
            else -> {
                if (progress?.second == true) rows += Ui.listRow(c, getString(R.string.airanis_local_failed), color = Ui.danger(c))
                offer?.takeIf { server && here.none { it.name == "${m.NAME}.task" } }?.let { o ->
                    rows += Ui.listRow(c, getString(R.string.airanis_local_download_server), getString(R.string.airanis_local_download_hint,
                        android.text.format.Formatter.formatShortFileSize(c, o.size))) { getOffer() }
                }
                val best = m.best(c)
                if (!child) m.CHOICES.filter { k -> here.none { m.choiceOf(it) == k } }.forEach { k ->
                    rows += Ui.listRow(c, getString(R.string.airanis_local_get, k.label), listOfNotNull(android.text.format.Formatter.formatShortFileSize(c, k.size), k.licence,
                        if (k == best) getString(R.string.airanis_local_recommended) else getString(R.string.airanis_local_needs, k.ram), if (k.sees) getString(R.string.airanis_local_sees) else null).joinToString(" · ")) { getModel(k) }
                }
                if (!child) rows += Ui.listRow(c, "Gemma 3n", getString(R.string.airanis_local_gemma_hint)) { open("https://huggingface.co/google/gemma-3n-E2B-it-litert-preview") }
                if (!child) rows += Ui.listRow(c, getString(R.string.airanis_local_import), getString(R.string.airanis_local_import_hint)) {
                    pickModel.launch(arrayOf("*/*"))
                }
                if (!child) rows += Ui.listRow(c, getString(R.string.airanis_local_download_url), getString(R.string.airanis_local_download_url_hint)) {
                    ask(R.string.airanis_local_download_url, "https://…/model.task", "") { url ->
                        if (url.isNotBlank()) runCatching { m.downloadFrom(c, url) }
                            .onFailure { Notice.makeText(c, it.message ?: "", Toast.LENGTH_LONG).show() }
                    }
                }
            }
        }
        if (rows.isEmpty() && here.isEmpty()) rows += Ui.listRow(c, getString(R.string.airanis_local_none), getString(R.string.airanis_local_none_hint))
        if (rows.isNotEmpty()) group(getString(if (here.isEmpty()) R.string.airanis_local_model else R.string.airanis_who_more), *rows.toTypedArray())
        if (server) page.addView(Ui.group(c, nerRow()), Ui.lp())
    }

    /** The models of this phone: a touch chooses the one that answers, the bin takes one off. */
    private fun modelRows(): List<View> {
        val c = this
        val m = org.airanis.core.LocalModel
        val current = m.file(c)
        return m.models(c).map { f ->
            val label = m.label(c, f)
            val need = m.choiceOf(f)?.ram?.takeIf { it > m.ram(c) }
            Ui.row(c).apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(android.widget.RadioButton(c).apply { isChecked = f == current; isClickable = false; isFocusable = false
                    buttonTintList = android.content.res.ColorStateList.valueOf(Ui.accent(c)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, Ui.lp(-2).apply { marginStart = Ui.dp(c, 10) })
                addView(Ui.listRow(c, label, listOfNotNull(android.text.format.Formatter.formatShortFileSize(c, f.length()), if (f == current) getString(R.string.airanis_who_used) else null,
                    need?.let { getString(R.string.airanis_who_too_big, it) }).joinToString(" · ")), LinearLayout.LayoutParams(0, -2, 1f))
                addView(Ui.iconButton(c, R.drawable.airanis_ic_delete, getString(R.string.airanis_who_delete_one, label)) {
                    Popup(c, danger = true).setTitle(getString(R.string.airanis_who_delete_one, label)).setMessage(R.string.airanis_who_delete_confirm)
                        .setPositiveButton(R.string.airanis_delete) { _, _ -> m.delete(c, f); render() }
                        .setNegativeButton(android.R.string.cancel, null).show()
                }, LinearLayout.LayoutParams(Ui.dp(c, 42), Ui.dp(c, 42)).apply { marginEnd = Ui.dp(c, 12) })
                contentDescription = label; isSelected = f == current; tag = "model_${f.name}"
                setOnClickListener { m.choose(c, f); render() }
            }
        }
    }

    private fun getModel(k: org.airanis.core.LocalModel.Choice) {
        val c = this
        val m = org.airanis.core.LocalModel
        val size = android.text.format.Formatter.formatShortFileSize(c, k.size)
        if (!m.fits(c, k)) { Popup(c).setMessage(getString(R.string.airanis_local_no_room, size)).setPositiveButton(android.R.string.ok, null).show(); return }
        val small = m.ram(c) < k.ram
        val warning = if (small) "\n\n" + getString(R.string.airanis_local_too_small, k.ram, m.ram(c)) else ""
        fun start(mobile: Boolean) { runCatching { m.download(c, k, mobile) }.onFailure { Notice.makeText(c, it.message ?: "", Toast.LENGTH_LONG).show() }; render() }
        val ask = Popup(c).setTitle(k.label)
        if (m.metered(c)) ask.setMessage(getString(R.string.airanis_local_get_mobile, size) + warning)
            .setPositiveButton(R.string.airanis_local_get_wait) { _, _ -> start(false) }
            .setNeutralButton(R.string.airanis_local_get_anyway) { _, _ -> start(true) }
        else ask.setMessage(getString(R.string.airanis_local_get_confirm, size) + warning)
            .setPositiveButton(R.string.airanis_local_get_now) { _, _ -> start(false) }
        ask.setNegativeButton(android.R.string.cancel, null).show()
    }

    // ---- backup (local mode) -------------------------------------------------------------------------------------

    private var backupPassword: String? = null
    private var backupBusy = false

    private val pickBackupTarget = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val password = backupPassword; backupPassword = null
        if (uri == null) return@registerForActivityResult
        val c = this
        // The screen was made again meanwhile and the password is gone: an empty file is no backup.
        if (password == null) { runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, uri) }; say(R.string.airanis_backup_failed); return@registerForActivityResult }
        backupBusy = true; render()
        lifecycleScope.launch(Dispatchers.IO) {
            val r = runCatching { org.airanis.core.KeepAliveService.around(c) {
                contentResolver.openOutputStream(uri, "wt")!!.buffered().use { if (Airanis.config.local) org.airanis.core.Backup.write(c, it, password) else org.airanis.core.AccountBackup.write(it, password) } }
                org.airanis.core.Backup.done(c) }
            if (r.isFailure) { android.util.Log.e("AiranisBackup", "failed", r.exceptionOrNull()); runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, uri) } }
            withContext(Dispatchers.Main) { backupBusy = false; said(r.exceptionOrNull(), if (r.isSuccess) R.string.airanis_backup_done else R.string.airanis_backup_failed); render() }
        }
    }

    private val pickBackup = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) passwordDialog(R.string.airanis_backup_restore, getString(if (Airanis.config.local) R.string.airanis_backup_restore_confirm else R.string.airanis_account_backup_restore_confirm), twice = false) {
            if (Airanis.config.local) restoreFrom(uri, it) else restoreAccount(uri, it) }
    }

    private fun say(text: Int) = Popup(this).setMessage(text).setPositiveButton(android.R.string.ok, null).show()

    /** The server says why itself (wrong password, no room…), in its own words. */
    private fun said(e: Throwable?, otherwise: Int) = if (e is org.airanis.core.ApiError && !Airanis.config.local)
        Popup(this).setMessage(e.message).setPositiveButton(android.R.string.ok, null).show() else say(otherwise)

    private fun restoreAccount(uri: Uri, password: String) {
        val c = this
        backupBusy = true; render()
        lifecycleScope.launch(Dispatchers.IO) {
            val r = runCatching { org.airanis.core.KeepAliveService.around(c) { org.airanis.core.AccountBackup.restore(c, uri, password) } }
            runCatching { org.airanis.core.ConversationStore(c).sync() }
            withContext(Dispatchers.Main) {
                backupBusy = false; render()
                val back = r.getOrNull()
                if (back == null) said(r.exceptionOrNull(), R.string.airanis_account_backup_failed)
                else Popup(c).setMessage(getString(R.string.airanis_account_backup_restored, back.documents, back.files, back.memories) +
                    if (back.otherVault) "\n\n" + getString(R.string.airanis_account_backup_vault) else "").setPositiveButton(android.R.string.ok, null).show()
            }
        }
    }

    /** Of the account on the server: the same file as the web app makes. */
    private fun accountBackup() {
        val c = this
        if (backupBusy) { group(getString(R.string.airanis_backup), Ui.listRow(c, getString(R.string.airanis_backup_running))); return }
        val last = org.airanis.core.Backup.last(c)
        group(getString(R.string.airanis_backup),
            Ui.listRow(c, getString(R.string.airanis_account_backup_make), if (last == 0L) getString(R.string.airanis_account_backup_what)
                else getString(R.string.airanis_backup_last, android.text.format.DateUtils.getRelativeTimeSpanString(last))) {
                passwordDialog(R.string.airanis_account_backup_make, getString(R.string.airanis_account_backup_hint), twice = true) {
                    backupPassword = it
                    pickBackupTarget.launch("airanis-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date()) + ".airanis-backup")
                }
            },
            Ui.listRow(c, getString(R.string.airanis_backup_restore), getString(R.string.airanis_account_backup_restore_hint)) { pickBackup.launch(arrayOf("*/*")) })
    }

    private fun restoreFrom(uri: Uri, password: String) {
        val c = this
        backupBusy = true; render()
        lifecycleScope.launch(Dispatchers.IO) {
            val r = runCatching { contentResolver.openInputStream(uri)!!.buffered().use { org.airanis.core.Backup.restore(c, it, password) } }
            withContext(Dispatchers.Main) {
                backupBusy = false
                val e = r.exceptionOrNull()
                if (e == null) Popup(c).setMessage(R.string.airanis_backup_restored).setCancelable(false)
                    .setPositiveButton(android.R.string.ok) { _, _ -> org.airanis.core.Backup.startAgain(c) }.show()
                else {
                    android.util.Log.e("AiranisBackup", "restore failed", e)
                    say(when (e) { is org.airanis.core.Backup.WrongPassword -> R.string.airanis_backup_wrong; is org.airanis.core.Backup.NotABackup -> R.string.airanis_backup_not_one
                        else -> R.string.airanis_backup_restore_failed })
                    render()
                }
            }
        }
    }

    private fun passwordDialog(title: Int, message: String, twice: Boolean, done: (String) -> Unit) {
        val c = this
        fun field(hint: Int) = Ui.field(c, getString(hint)).apply { isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val one = field(R.string.airanis_backup_password); val two = field(R.string.airanis_backup_password_again)
        Popup(c).setTitle(title).setMessage(message).setView(Ui.column(c).apply {
            setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0); addView(one, Ui.lp())
            if (twice) addView(two, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
        }).setPositiveButton(android.R.string.ok) { _, _ ->
            val p = one.text.toString()
            when {
                twice && p.length < 8 -> say(R.string.airanis_backup_short)
                twice && p != two.text.toString() -> say(R.string.airanis_backup_mismatch)
                p.isNotEmpty() -> done(p)
            }
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    /** Counts what the export holds, asks, then keeps the new ones; on a server, they leave with the next sync. */
    private fun importFrom(uri: Uri) {
        val c = this
        bringing = getString(R.string.airanis_import_reading); render()
        lifecycleScope.launch(Dispatchers.IO) {
            val here = org.airanis.core.ConversationStore(c)
            var fresh = 0; var already = 0
            val failed = runCatching { org.airanis.core.ConversationImport.read(c, uri) { if (here.get(it.id) == null) fresh++ else already++ } }.isFailure
            withContext(Dispatchers.Main) {
                bringing = null; render()
                val all = fresh + already
                if (failed || all == 0) { Popup(c).setMessage(R.string.airanis_import_unreadable).setPositiveButton(android.R.string.ok, null).show(); return@withContext }
                if (fresh == 0) { Popup(c).setMessage(R.string.airanis_import_nothing_new).setPositiveButton(android.R.string.ok, null).show(); return@withContext }
                val archive = booleanArrayOf(false)
                Popup(c).setTitle(resources.getQuantityString(R.plurals.airanis_import_found, fresh, fresh))
                    .setMultiChoiceItems(arrayOf(getString(R.string.airanis_import_archive)), archive) { _, _, on -> archive[0] = on }
                    .setPositiveButton(R.string.airanis_import_do) { _, _ -> bring(uri, archive[0]) }
                    .setNegativeButton(android.R.string.cancel, null).show()
            }
        }
    }

    private fun bring(uri: Uri, archive: Boolean) {
        val c = this
        bringing = getString(R.string.airanis_import_reading); render()
        lifecycleScope.launch(Dispatchers.IO) {
            val done = runCatching { org.airanis.core.ConversationImport.bring(c, uri, archive) }
            withContext(Dispatchers.Main) {
                bringing = null; render()
                Notice.makeText(c, done.getOrNull()?.let { resources.getQuantityString(R.plurals.airanis_import_done, it.added, it.added) }
                    ?: getString(R.string.airanis_import_unreadable), Toast.LENGTH_LONG).show()
            }
            if (!Airanis.config.local) runCatching { org.airanis.core.ConversationStore(c).sync() }
        }
    }

    private fun localBackup() {
        val c = this
        val last = org.airanis.core.Backup.last(c)
        if (backupBusy) { group(getString(R.string.airanis_backup), Ui.listRow(c, getString(R.string.airanis_backup_running))); return }
        group(getString(R.string.airanis_backup),
            Ui.listRow(c, getString(R.string.airanis_backup_make), if (last == 0L) getString(R.string.airanis_backup_never)
                else getString(R.string.airanis_backup_last, android.text.format.DateUtils.getRelativeTimeSpanString(last))) {
                passwordDialog(R.string.airanis_backup_make, getString(R.string.airanis_backup_hint), twice = true) {
                    backupPassword = it
                    pickBackupTarget.launch("airanis-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date()) + ".airbak")
                }
            },
            Ui.listRow(c, getString(R.string.airanis_backup_restore), getString(R.string.airanis_backup_restore_hint)) { pickBackup.launch(arrayOf("*/*")) })
    }

    private fun localMemory() {
        val c = this
        val harness = org.airanis.core.LocalHarness
        val count = runCatching { org.airanis.core.LocalMemory.count(Airanis.config.memoryName) }.getOrDefault(0)
        group(getString(R.string.airanis_memory),
            Ui.switchRow(c, getString(R.string.airanis_memory), getString(R.string.airanis_memory_hint), options.memory) { save(options.copy(memory = it)) },
            Ui.switchRow(c, getString(R.string.airanis_local_learn), getString(R.string.airanis_local_learn_hint), harness.learn(c)) { harness.setLearn(c, it) },
            Ui.listRow(c, getString(R.string.airanis_local_memory_count), resources.getQuantityString(R.plurals.airanis_local_memories, count, count)),
            Ui.listRow(c, getString(R.string.airanis_local_memory_clear), color = Ui.danger(c)) {
                Popup(c, danger = true).setMessage(R.string.airanis_local_memory_clear_confirm)
                    .setPositiveButton(R.string.airanis_delete) { _, _ -> org.airanis.core.LocalMemory.clear(); render() }
                    .setNegativeButton(android.R.string.cancel, null).show()
            })
    }

    /** A third-party model (OpenAI, Claude…) for testing: the server anonymizes each message before it leaves. */
    private fun cloudGroup() {
        val c = this
        val cloud = org.airanis.core.CloudApi
        fun edit(title: Int, hint: String, now: String, secret: Boolean, done: (String) -> Unit) {
            val field = Ui.field(c, hint, now).apply {
                isSingleLine = true
                if (secret) inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                else inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            }
            Popup(c).setTitle(title)
                .setView(FrameLayout(c).apply { setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0); addView(field) })
                .setPositiveButton(android.R.string.ok) { _, _ -> done(field.text.toString()); render() }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
        val url = cloud.url(c)
        val host = runCatching { Uri.parse(url).host }.getOrNull().orEmpty()
        val model = cloud.model(c).ifBlank { if (cloud.isClaude(url)) "claude-opus-5-5" else "" }
        group(getString(R.string.airanis_cloud),
            Ui.listRow(c, getString(R.string.airanis_cloud_url), url.ifBlank { getString(R.string.airanis_cloud_url_hint) }) {
                edit(R.string.airanis_cloud_url, "https://api.anthropic.com", url, false) { cloud.setUrl(c, it); enableWhenComplete() }
            },
            Ui.listRow(c, getString(R.string.airanis_cloud_model), cloud.model(c).ifBlank {
                if (cloud.isClaude(url)) getString(R.string.airanis_cloud_model_default, model) else getString(R.string.airanis_cloud_model_hint) }) {
                edit(R.string.airanis_cloud_model, if (cloud.isClaude(url)) "claude-opus-5-5" else "gpt-5", cloud.model(c), false) { cloud.setModel(c, it); enableWhenComplete() }
            },
            Ui.listRow(c, getString(R.string.airanis_cloud_key), getString(if (cloud.hasKey(c)) R.string.airanis_cloud_key_set else R.string.airanis_cloud_key_none)) {
                edit(R.string.airanis_cloud_key, getString(R.string.airanis_cloud_key_hint), "", true) { cloud.setKey(c, it); enableWhenComplete() }
            })
    }

    /** The anonymizer's recognizer (GLiNER): names, places, organizations found on the phone before anything leaves. */
    private var nerProgress: Int? = null

    private fun nerRow(): View {
        val c = this
        val ner = org.airanis.core.anonymize.NerModel
        return when {
            ner.ready(c) -> Ui.listRow(c, getString(R.string.airanis_ner), getString(R.string.airanis_ner_ready)) {
                Popup(c, danger = true).setMessage(R.string.airanis_ner_delete_confirm)
                    .setPositiveButton(R.string.airanis_delete) { _, _ -> ner.delete(c); render() }
                    .setNegativeButton(android.R.string.cancel, null).show()
            }
            nerProgress != null -> Ui.listRow(c, getString(R.string.airanis_ner), "${nerProgress} %")
            else -> Ui.listRow(c, getString(R.string.airanis_ner), getString(R.string.airanis_ner_download, ner.SIZE_MB)) {
                nerProgress = 0; render()
                lifecycleScope.launch(Dispatchers.IO) {
                    var shown = 0
                    val ok = runCatching {
                        ner.download(c) { p -> if (p >= shown + 5) { shown = p; nerProgress = p; runOnUiThread { render() } } }
                    }.isSuccess
                    withContext(Dispatchers.Main) {
                        nerProgress = null
                        if (!ok) Notice.makeText(c, R.string.airanis_unavailable, android.widget.Toast.LENGTH_LONG).show()
                        render()
                    }
                }
            }
        }
    }

    // ---- General ------------------------------------------------------------------------------------------------

    /** One group of settings, by its id in menus.json (settings.tabs[].groups). */
    private fun settingsGroup(id: String) {
        val c = this
        val auth = Auth(this)
        when (id) {
            "appearance" -> group(getString(R.string.airanis_appearance),
                Ui.listRow(c, getString(R.string.airanis_theme), themeLabel(Look.theme(c))) { chooseTheme() },
                Ui.listRow(c, getString(R.string.airanis_app_language), resources.configuration.locales[0].let { l -> l.getDisplayLanguage(l).replaceFirstChar { it.uppercase(l) } }) { chooseLanguage() },
                Ui.switchRow(c, getString(R.string.airanis_coloured_icons), getString(R.string.airanis_coloured_icons_hint), Ui.colouredIcons(c)) {
                    Ui.setColouredIcons(c, it)
                })

            "personalisation" -> group(getString(R.string.airanis_personalisation),
                Ui.listRow(c, getString(R.string.airanis_instructions),
                    options.instructions.ifBlank { getString(R.string.airanis_instructions_hint) }) { editInstructions() })

            "models" -> if (Airanis.config.local) localModels() else { whoAnswers(); group(getString(R.string.airanis_models),
                Ui.listRow(c, getString(R.string.airanis_model), options.model.ifBlank { getString(R.string.airanis_model_default) }) { chooseModel() },
                Ui.listRow(c, getString(R.string.airanis_style), styleLabel(options.style)) { chooseStyle() },
                Ui.switchRow(c, getString(R.string.airanis_think), getString(R.string.airanis_think_hint), options.think) { save(options.copy(think = it)) })
                if (!org.airanis.core.ParentalControl.isChild(c)) cloudGroup() }

            // The phone's own model: answers without a network.
            "phone_model" -> phoneModel()

            "local_web" -> if (!org.airanis.core.ParentalControl.isChild(c)) localWeb()

            // Local mode: the outside services, the code the assistant runs, the phone's calendars.
            "connections" -> if (Airanis.config.local && !org.airanis.core.ParentalControl.isChild(c)) {
                connections.render(page)
                if (!connectionsLoaded) { connectionsLoaded = true; connections.load() }
            }
            "local_code" -> if (Airanis.config.local) group(getString(R.string.airanis_local_code_title),
                Ui.switchRow(c, getString(R.string.airanis_local_code), getString(R.string.airanis_local_code_hint), org.airanis.core.RunCode.enabled(c)) { org.airanis.core.RunCode.setEnabled(c, it) })
            "phone_calendar" -> if (Airanis.config.local) phoneCalendars()

            // Local mode: what the phone remembers, and whether it learns from the chats by itself.
            "local_memory" -> localMemory()

            // Local mode: the phone holds the only copy.
            "local_backup" -> localBackup()

            // Of the account on the server.
            "account_backup" -> if (!Airanis.config.local && auth.isSignedIn) accountBackup()

            // Conversations brought from ChatGPT or Claude.
            "import" -> if (Airanis.config.local || auth.isSignedIn) group(getString(R.string.airanis_import),
                Ui.listRow(c, getString(R.string.airanis_import_choose), bringing ?: getString(R.string.airanis_import_hint)) { if (bringing == null) pickImport.launch(arrayOf("*/*")) })

            // This device for the others (name, receives, shared screen) and the connectors of the app.
            "device" -> group(getString(R.string.airanis_this_device),
                Ui.listRow(c, org.airanis.core.Connectors.name, getString(R.string.airanis_this_device_hint)) {
                    startActivity(Intent(c, DeviceSettingsActivity::class.java)) })

            // Default tools: loaded from the server, one switch per group.
            "tools" -> {
                val tools = Ui.column(c)
                page.addView(Ui.section(c, getString(R.string.airanis_tools)))
                page.addView(tools, Ui.lp())
                tools.addView(Ui.group(c, Ui.listRow(c, getString(if (auth.isSignedIn) R.string.airanis_loading else R.string.airanis_sign_in_first))))
                if (auth.isSignedIn) lifecycleScope.launch(Dispatchers.IO) {
                    val groups = runCatching { HarnessApi.toolGroups() }.getOrNull()
                    withContext(Dispatchers.Main) {
                        tools.removeAllViews()
                        tools.addView(when {
                            groups == null -> Ui.group(c, Ui.listRow(c, getString(R.string.airanis_unavailable)))
                            groups.isEmpty() -> Ui.group(c, Ui.listRow(c, getString(R.string.airanis_no_tools)))
                            else -> Ui.group(c, *groups.map { g ->
                                Ui.switchRow(c, g.label, g.description, g.id in options.tools) { on ->
                                    save(options.copy(tools = if (on) options.tools + g.id else options.tools - g.id))
                                }
                            }.toTypedArray())
                        }, Ui.lp())
                    }
                }
            }

            "chat" -> group(getString(R.string.airanis_chat_defaults), *(if (org.airanis.core.ParentalControl.isChild(c)) emptyList() else listOf(
                Ui.listRow(c, getString(R.string.airanis_shortcuts), org.airanis.core.Shortcuts(c).list().joinToString("  ") { "/" + it.name }.ifEmpty { getString(R.string.airanis_shortcuts_hint) }) {
                    startActivity(Intent(c, ShortcutsActivity::class.java)) })).toTypedArray(),
                Ui.switchRow(c, getString(R.string.airanis_memory), getString(R.string.airanis_memory_hint), options.memory) { save(options.copy(memory = it)) },
                // Where the person is, sent with each message: the phone's position, else the usual place.
                Ui.switchRow(c, getString(R.string.airanis_location_phone), getString(R.string.airanis_location_phone_hint),
                    org.airanis.core.UserLocation.usePhone(c)) { on ->
                    org.airanis.core.UserLocation.setUsePhone(c, on)
                    if (on && !org.airanis.core.UserLocation.permitted(c)) locationPermission.launch(arrayOf(
                        android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
                },
                Ui.listRow(c, getString(R.string.airanis_location_place),
                    org.airanis.core.UserLocation.place(c).ifBlank { getString(R.string.airanis_location_place_none) }) {
                    val field = Ui.field(c, getString(R.string.airanis_location_place_hint), org.airanis.core.UserLocation.place(c)).apply { isSingleLine = true }
                    Popup(c).setTitle(R.string.airanis_location_place)
                        .setView(android.widget.FrameLayout(c).apply { setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0); addView(field) })
                        .setPositiveButton(android.R.string.ok) { _, _ -> org.airanis.core.UserLocation.setPlace(c, field.text.toString()); render() }
                        .setNegativeButton(android.R.string.cancel, null).show()
                },
                // How many recent conversations the drawer lists before "See all".
                ChatOptions.recentCount(c).let { now ->
                    fun label(n: Int) = if (n == 0) getString(R.string.airanis_recent_all) else n.toString()
                    Ui.listRow(c, getString(R.string.airanis_recent_count), "${label(now)} · ${getString(R.string.airanis_recent_count_hint)}") {
                        Sheet.show(this, getString(R.string.airanis_recent_count), ChatOptions.RECENT_CHOICES.map { n ->
                            Sheet.item(label(n), R.drawable.airanis_ic_check, active = n == now) { ChatOptions.setRecentCount(c, n); render() }
                        })
                    }
                },
                // Memories the person's groups share (family, team): read with theirs, written when asked "for everyone".
                *org.airanis.core.SharedMemories.groups(c).map { g ->
                    Ui.switchRow(c, getString(R.string.airanis_shared_memory, g), getString(R.string.airanis_shared_memory_hint),
                        org.airanis.core.SharedMemories.enabled(c, g)) { org.airanis.core.SharedMemories.setEnabled(c, g, it) }
                }.toTypedArray())

            // What waits to be sent, the last sync (the usage of the assistant: its own tab, or this row without one).
            "indicators" -> group(getString(R.string.airanis_indicators), *listOfNotNull(
                Ui.listRow(c, getString(R.string.airanis_sync), UsageActivity.syncLabel(this),
                    if (org.airanis.core.SyncHealth.report(c).ok) Ui.fg(c) else Ui.danger(c)) { UsageActivity.syncDialog(this) { render() } },
                if (Menus.settingsTabs(c).any { it.id == "usage" }) null
                else Ui.listRow(c, getString(R.string.airanis_usage), getString(R.string.airanis_usage_hint)) {
                    startActivity(Intent(c, UsageActivity::class.java))
                }).toTypedArray())

            "assistant" -> {}   // now a tab of its own (AssistantPanel)

            // Who may write to me; administrators: the rules of every account.
            "messages" -> {
                val rows = Ui.column(c)
                page.addView(Ui.section(c, getString(R.string.airanis_messages)))
                page.addView(rows, Ui.lp())
                rows.addView(Ui.group(c, Ui.listRow(c, getString(if (auth.isSignedIn) R.string.airanis_loading else R.string.airanis_sign_in_first))))
                if (auth.isSignedIn) lifecycleScope.launch(Dispatchers.IO) {
                    val mine = runCatching { MessagesApi.settings() }.getOrNull()
                    withContext(Dispatchers.Main) {
                        rows.removeAllViews()
                        val list = mutableListOf<View>()
                        if (mine == null) list += Ui.listRow(c, getString(R.string.airanis_unavailable))
                        else list += Ui.listRow(c, getString(R.string.airanis_messages_receive), MessagesAdminActivity.receiveLabel(c, mine.receive) +
                            if (mine.locked) " · " + getString(R.string.airanis_messages_locked_by_admin) else "") {
                            if (!mine.locked) MessagesAdminActivity.chooseReceive(c, mine.receive) { r ->
                                lifecycleScope.launch(Dispatchers.IO) { runCatching { MessagesApi.setReceive(r) }; withContext(Dispatchers.Main) { render() } }
                            }
                        }
                        if (auth.profile?.profile == "admin") list += Ui.listRow(c, getString(R.string.airanis_messages_rules), getString(R.string.airanis_messages_rules_hint)) {
                            startActivity(Intent(c, MessagesAdminActivity::class.java))
                        }
                        rows.addView(Ui.group(c, *list.toTypedArray()), Ui.lp())
                    }
                }
            }

            "app" -> extraGroups().forEach { (title, rows) -> group(title, *rows.toTypedArray()) }

            // Instant notifications (UnifiedPush), and what reminders need to ring on time.
            "notifications" -> {
                val push = org.airanis.core.Push
                val distributors = push.distributors(c)
                val state = when (push.state(c)) {
                    org.airanis.core.Push.State.ON -> getString(R.string.airanis_push_on, if (push.viaProvider(c)) "Firebase" else appLabel(push.distributor(c)))
                    org.airanis.core.Push.State.OFF_SERVER -> getString(R.string.airanis_push_off_server)
                    org.airanis.core.Push.State.FAILED -> getString(R.string.airanis_push_failed)
                    else -> if (distributors.isEmpty()) getString(R.string.airanis_push_no_distributor) else getString(R.string.airanis_push_waiting)
                }
                val mine = mutableListOf(Ui.listRow(c, getString(R.string.airanis_push), state) {
                    if (push.viaProvider(c)) Unit
                    else if (distributors.isEmpty()) Popup(c).setTitle(R.string.airanis_push).setMessage(R.string.airanis_push_explain)
                        .setPositiveButton(android.R.string.ok, null).show()
                    else push.choose(this) { push.setup(this); render() }
                })
                if (!androidx.core.app.NotificationManagerCompat.from(c).areNotificationsEnabled()) mine += Ui.listRow(c,
                    getString(R.string.airanis_notifications_off), getString(R.string.airanis_notifications_off_hint), Ui.danger(c)) {
                    runCatching { startActivity(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)) }
                }
                mine += Ui.listRow(c, getString(R.string.airanis_reminders), getString(R.string.airanis_reminders_settings_hint)) {
                    startActivity(Intent(c, RemindersActivity::class.java))
                }
                group(getString(R.string.airanis_notifications), *mine.toTypedArray())
                devices.render(page)
            }

            "parental" -> parental()

            "account" -> {
                val who = auth.profile
                if (auth.isSignedIn && who != null) group(getString(R.string.airanis_account),
                    Ui.listRow(c, who.name.ifBlank { who.username }, getString(R.string.airanis_signed_in_as, who.username, profileLabel(c, who.profile))),
                    Ui.listRow(c, getString(R.string.airanis_sign_out), color = Ui.danger(c)) {
                        Popup(c).setMessage(R.string.airanis_sign_out_confirm)
                            .setPositiveButton(R.string.airanis_sign_out) { _, _ -> auth.signOut(); render() }
                            .setNegativeButton(android.R.string.cancel, null).show()
                    })
                else group(getString(R.string.airanis_account), Ui.listRow(c, getString(R.string.airanis_sign_in), getString(R.string.airanis_sign_in_hint)) { auth.begin(this) },
                    Ui.listRow(c, getString(R.string.airanis_device_sign_in), getString(R.string.airanis_device_sign_in_hint)) { auth.beginWithCode(this) })
            }

            "about" -> {
                val news = org.airanis.core.NewVersion
                val newer = news.available(c)
                val version = android.text.SpannableStringBuilder(getString(R.string.airanis_version, news.installed(c)))
                if (newer.isNotEmpty()) version.append("  ").append("● " + getString(R.string.airanis_new_version, newer),
                    android.text.style.ForegroundColorSpan(Ui.accent(c)), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val rows = mutableListOf(Ui.listRow(c, getString(R.string.airanis_app_name), version, onClick = if (newer.isEmpty()) null else ({ open(news.page(newer)) })))
                if (news.direct) {
                    rows += Ui.listRow(c, getString(R.string.airanis_check_updates), getString(R.string.airanis_check_updates_hint)) { checkVersion() }
                    rows += Ui.switchRow(c, getString(R.string.airanis_check_weekly), getString(R.string.airanis_check_weekly_hint), news.weekly(c)) { news.setWeekly(c, it) }
                } else if (Airanis.config.updatesPath.isNotBlank()) rows += Ui.listRow(c, getString(R.string.airanis_check_updates)) { Updates.checkNow(this) }
                // A generic app may move to another server: everything it kept for this one goes (sign-in, chats,
                // caches), the way a new installation would start.
                val local = Airanis.config.local
                rows += if (local && !Airanis.config.serverChoice) Ui.listRow(c, getString(R.string.airanis_local_mode), getString(R.string.airanis_local_mode_hint))
                else if (Airanis.config.serverChoice) Ui.listRow(c, getString(if (local) R.string.airanis_local_mode else R.string.airanis_server),
                    if (local) getString(R.string.airanis_local_mode_hint) else Airanis.config.gatewayUrl) {
                    // Without a server, the phone holds the only copy: the message says so.
                    Popup(c).setTitle(R.string.airanis_server_change)
                        .setMessage(if (local) R.string.airanis_local_leave_confirm else R.string.airanis_server_change_confirm)
                        .setPositiveButton(R.string.airanis_server_change) { _, _ ->
                            (getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager).clearApplicationUserData()
                        }.setNegativeButton(android.R.string.cancel, null).show()
                } else Ui.listRow(c, getString(R.string.airanis_server), Airanis.config.gatewayUrl)
                if (!local && Airanis.config.gatewayUrl.isNotBlank()) rows += Ui.listRow(c, getString(R.string.airanis_server_invite), getString(R.string.airanis_server_invite_hint)) {
                    showServerInvite()
                }
                serverNews.forEach { s -> rows += Ui.listRow(c, getString(R.string.airanis_server_new_version, s.name, s.latest),
                    getString(R.string.airanis_server_installed, s.installed), Ui.accent(c)) { open(s.url) } }
                rows += Ui.listRow(c, getString(R.string.airanis_legal_title), getString(R.string.airanis_legal_hint)) { LegalNotice.show(this) }
                rows += Ui.listRow(c, getString(R.string.airanis_website), "airanis.org") {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://airanis.org")))
                }
                rows += Ui.listRow(c, getString(R.string.airanis_built_with), "github.com/airanis") {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/airanis")))
                }
                group(getString(R.string.airanis_about), *rows.toTypedArray())
            }
        }
    }

    private fun open(url: String) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }

    /** A generic Airanis app reads this address before sign-in.  The QR carries no account or credential: the
     * recipient still signs in at this server's identity provider and receives the profile it assigns them. */
    private fun showServerInvite() {
        val url = Airanis.config.gatewayUrl
        val qr = runCatching { BarcodeEncoder().encodeBitmap(url, BarcodeFormat.QR_CODE, Ui.dp(this, 280), Ui.dp(this, 280)) }.getOrNull()
        if (qr == null) {
            Notice.makeText(this, getString(R.string.airanis_server_invite_failed), Toast.LENGTH_LONG).show()
            return
        }
        val image = ImageView(this).apply { setImageBitmap(qr); contentDescription = getString(R.string.airanis_server_invite) }
        val pad = Ui.dp(this, Ui.GUTTER)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, 0, pad, 0)
            addView(Ui.text(this@SettingsActivity, getString(R.string.airanis_server_invite_text), Ui.T.SMALL, Ui.muted(this@SettingsActivity)), Ui.lp())
            addView(image, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this@SettingsActivity, 280)).apply { topMargin = Ui.dp(this@SettingsActivity, 16) })
            addView(Ui.text(this@SettingsActivity, url, Ui.T.SMALL, Ui.muted(this@SettingsActivity)).apply { setPadding(0, Ui.dp(this@SettingsActivity, 12), 0, 0) }, Ui.lp())
        }
        Popup(this).setTitle(R.string.airanis_server_invite).setView(box).setPositiveButton(android.R.string.ok, null).show()
    }

    /** The server's services that have a new version (administrators, when the server checks). */
    private var serverNews = emptyList<org.airanis.core.NewVersion.Service>()

    /** Settings › Check for updates, without a server: asks GitHub, now. */
    private fun checkVersion() {
        lifecycleScope.launch(Dispatchers.IO) {
            val news = org.airanis.core.NewVersion
            val failed = runCatching { news.check(this@SettingsActivity) }.isFailure
            withContext(Dispatchers.Main) {
                val text = when {
                    failed -> getString(R.string.airanis_check_failed)
                    news.available(this@SettingsActivity).isEmpty() -> getString(R.string.airanis_up_to_date, news.installed(this@SettingsActivity))
                    else -> null
                }
                if (text != null) Notice.makeText(this@SettingsActivity, text, Toast.LENGTH_LONG).show() else render()
            }
        }
    }

    // ---- Voice assistant ----------------------------------------------------------------------------------------


    private fun appLabel(pkg: String): String = if (pkg.isBlank()) "" else
        runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    private fun styleLabel(s: String) = getString(when (s) {
        "precise" -> R.string.airanis_style_precise
        "creative" -> R.string.airanis_style_creative
        else -> R.string.airanis_style_balanced
    })

    /** Android keeps the language of each app since 13; before, that of the phone. */
    private fun chooseLanguage() {
        val app = android.net.Uri.fromParts("package", packageName, null)
        val page = if (android.os.Build.VERSION.SDK_INT >= 33) Intent(android.provider.Settings.ACTION_APP_LOCALE_SETTINGS, app) else Intent(android.provider.Settings.ACTION_LOCALE_SETTINGS)
        runCatching { startActivity(page) }.onFailure { runCatching { startActivity(Intent(android.provider.Settings.ACTION_LOCALE_SETTINGS)) } }
    }

    private fun themeLabel(id: String) = getString(when (id) { Look.LIGHT -> R.string.airanis_theme_light; Look.PHONE -> R.string.airanis_theme_phone; else -> R.string.airanis_theme_dark })

    private fun chooseTheme() {
        val ids = listOf(Look.DARK, Look.LIGHT, Look.PHONE)
        Popup(this).setTitle(R.string.airanis_theme)
            .setSingleChoiceItems(ids.map(::themeLabel).toTypedArray(), ids.indexOf(Look.theme(this))) { d, i ->
                val before = Look.light(this)
                Look.setTheme(this, ids[i]); d.dismiss()
                if (Look.light(this) != before) recreate() else render()
            }.show()
    }

    private fun chooseStyle() {
        val ids = listOf("precise", "", "creative")
        Popup(this).setTitle(R.string.airanis_style)
            .setSingleChoiceItems(ids.map(::styleLabel).toTypedArray(), ids.indexOf(options.style)) { d, i ->
                save(options.copy(style = ids[i])); d.dismiss(); render()
            }.show()
    }

    private fun chooseModel() {
        if (!Auth(this).isSignedIn) { Auth(this).begin(this); return }
        lifecycleScope.launch(Dispatchers.IO) {
            val m = runCatching { HarnessApi.models() }.getOrNull()
            withContext(Dispatchers.Main) {
                if (m == null) { Popup(this@SettingsActivity).setMessage(R.string.airanis_unavailable).show(); return@withContext }
                val names = (listOf(m.default) + m.models).filter { it.isNotBlank() }.distinct()
                val current = options.model.ifBlank { m.default }
                Popup(this@SettingsActivity).setTitle(R.string.airanis_model)
                    .setSingleChoiceItems(names.map { if (it == m.default) getString(R.string.airanis_model_server_default, it) else it }.toTypedArray(),
                        names.indexOf(current)) { d, i ->
                        save(options.copy(model = if (names[i] == m.default) "" else names[i])); d.dismiss(); render()
                    }.show()
            }
        }
    }

    private fun editInstructions() {
        val field = Ui.field(this, getString(R.string.airanis_instructions_hint), options.instructions).apply { minLines = 4; gravity = android.view.Gravity.TOP }
        Popup(this).setTitle(R.string.airanis_instructions).setView(FrameLayout(this).apply {
            setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), 0); addView(field)
        }).setPositiveButton(android.R.string.ok) { _, _ -> save(options.copy(instructions = field.text.toString().trim())); render() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    // ---- Tools --------------------------------------------------------------------------------------------------

    private var toolGroups: List<HarnessApi.ToolGroup>? = null      // loaded once per screen
    private val openCategories = mutableSetOf<String>()

    /**
     * The tool groups of the server, filed by category (the harness gives it: general, info, media, organisation,
     * communication, other, or a word of the server's own such as the name of personal servers), each section
     * closed until tapped. The switches choose the tools new conversations start with.
     */
    private fun toolsTab() {
        val c = this
        page.addView(Ui.text(c, getString(R.string.airanis_tools_tab_hint), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), Ui.dp(c, 12), Ui.dp(c, 6), Ui.dp(c, 8))
        })
        val groups = toolGroups
        if (!Auth(c).isSignedIn || groups == null) {
            page.addView(Ui.group(c, Ui.listRow(c, getString(if (Auth(c).isSignedIn) R.string.airanis_loading else R.string.airanis_sign_in_first))), Ui.lp())
            if (Auth(c).isSignedIn) lifecycleScope.launch(Dispatchers.IO) {
                val loaded = runCatching { HarnessApi.toolGroups() }.getOrNull()
                withContext(Dispatchers.Main) {
                    if (loaded == null) { page.removeAllViews(); page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_unavailable))), Ui.lp()) }
                    else { toolGroups = loaded; if (tab == "tools") render() }
                }
            }
            return
        }
        if (groups.isEmpty()) { page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_no_tools))), Ui.lp()); return }
        val known = listOf("general", "info", "media", "organisation", "communication")
        val byCategory = groups.groupBy { it.category }
        val order = known.filter { it in byCategory } + byCategory.keys.filter { it !in known && it != "other" }.sorted() +
            listOf("other").filter { it in byCategory }
        for (cat in order) {
            val inside = byCategory.getValue(cat)
            val open = cat in openCategories
            val on = inside.count { it.id in options.tools }
            val rows = mutableListOf(Ui.listRow(c, (if (open) "▾  " else "▸  ") + categoryLabel(cat),
                resources.getQuantityString(R.plurals.airanis_tools_count, inside.size, inside.size) +
                    if (on > 0) " · " + getString(R.string.airanis_tools_on, on) else "") {
                if (!openCategories.remove(cat)) openCategories += cat
                render()
            })
            if (open) inside.forEach { g ->
                val subtitle = listOf(g.description, resources.getQuantityString(R.plurals.airanis_functions, g.tools.size, g.tools.size))
                    .filter(String::isNotBlank).joinToString(" · ")
                rows += Ui.switchRow(c, g.label, subtitle, g.id in options.tools, onRowClick = { functions(g) }) { checked ->
                    save(options.copy(tools = if (checked) options.tools + g.id else options.tools - g.id))
                }
            }
            page.addView(Ui.group(c, *rows.toTypedArray()), Ui.lp().apply { bottomMargin = Ui.dp(c, 10) })
        }
    }

    /** What a group of tools can do: each function, with the description the model reads. */
    private fun functions(g: HarnessApi.ToolGroup) {
        val c = this
        val list = Ui.column(c).apply { setPadding(Ui.dp(c, 8), Ui.dp(c, 4), Ui.dp(c, 8), Ui.dp(c, 8)) }
        if (g.tools.isEmpty()) list.addView(Ui.listRow(c, getString(R.string.airanis_unavailable), color = Ui.muted(c)))
        g.tools.forEach { (name, description) -> list.addView(Ui.listRow(c, name, description.lineSequence().first().take(400))) }
        Popup(c).setTitle(g.label)
            .setView(android.widget.ScrollView(c).apply { addView(list) })
            .setPositiveButton(android.R.string.ok, null).show()
    }

    private fun categoryLabel(cat: String): String = when (cat) {
        "general" -> getString(R.string.airanis_tools_cat_general)
        "info" -> getString(R.string.airanis_tools_cat_info)
        "media" -> getString(R.string.airanis_tools_cat_media)
        "organisation" -> getString(R.string.airanis_tools_cat_organisation)
        "communication" -> getString(R.string.airanis_tools_cat_communication)
        "other" -> getString(R.string.airanis_tools_cat_other)
        else -> cat.replaceFirstChar { it.uppercase() }
    }

    // ---- Mini-apps ----------------------------------------------------------------------------------------------

    private fun miniAppsTab() {
        val c = this
        page.addView(Ui.text(c, getString(R.string.airanis_mini_apps_hint), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), Ui.dp(c, 12), Ui.dp(c, 6), Ui.dp(c, 8))
        })
        val holder = Ui.column(c)
        page.addView(holder, Ui.lp())
        val admin = Auth(c).profile?.profile == "admin"
        lifecycleScope.launch(Dispatchers.IO) {
            val apps = MiniApps.available(c)
            val managed = if (admin) runCatching { StoreApi.manageMiniApps() }.getOrNull() else null
            withContext(Dispatchers.Main) {
                val hidden = ChatOptions.hiddenMiniApps(c)
                holder.addView(if (apps.isEmpty()) Ui.group(c, Ui.listRow(c, getString(R.string.airanis_no_mini_apps)))
                else Ui.group(c, *apps.map { app ->
                    Ui.switchRow(c, app.label, "", app.id !in hidden) { shown -> ChatOptions.setMiniAppHidden(c, app.id, !shown) }
                }.toTypedArray()), Ui.lp())
                if (!managed.isNullOrEmpty()) profilesOfMiniApps(holder, managed)
            }
        }
    }

    /** Administrators: who sees each mini-app of the catalog, profile by profile (kept by the store, for everyone). */
    private fun profilesOfMiniApps(holder: LinearLayout, apps: List<StoreApi.ManagedApp>) {
        val c = this
        holder.addView(Ui.section(c, getString(R.string.airanis_mini_apps_profiles)))
        holder.addView(Ui.text(c, getString(R.string.airanis_mini_apps_profiles_hint), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), 0, Ui.dp(c, 6), Ui.dp(c, 8))
        })
        for (app in apps) {
            val profiles = app.visible.keys.filter { it != "admin" }
            if (profiles.isEmpty()) continue
            holder.addView(Ui.text(c, app.label, Ui.T.LABEL).apply { setPadding(Ui.dp(c, 6), Ui.dp(c, 10), 0, Ui.dp(c, 4)) })
            holder.addView(FlowLayout(c).apply {
                profiles.forEach { p ->
                    val locked = app.locks[p]
                    var on = app.visible[p] == true
                    lateinit var chip: android.widget.TextView
                    chip = Ui.chip(c, profileLabel(c, p), on) {
                        if (locked != null) { Notice.makeText(c, locked, Toast.LENGTH_SHORT).show(); return@chip }
                        val want = !on
                        lifecycleScope.launch(Dispatchers.IO) {
                            val ok = runCatching { StoreApi.setMiniAppVisible(app.id, p, want) }.isSuccess
                            withContext(Dispatchers.Main) {
                                if (ok) { on = want; render() } else Notice.makeText(c, R.string.airanis_unavailable, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }.apply { if (locked != null) alpha = 0.4f }
                    addView(chip)
                }
            }, Ui.lp())
        }
    }

    /** Parental control: on a child's phone, the parent code that guards Settings; for administrators, what it does. */
    private fun parental() {
        val c = this
        val child = org.airanis.core.ParentalControl.isChild(c)
        val admin = Auth(c).profile?.profile == "admin"
        if (!child && !admin) return
        if (child) {
            val has = org.airanis.core.ParentalControl.hasCode(c)
            val rows = mutableListOf<View>(
                Ui.listRow(c, getString(R.string.airanis_parent_code),
                    getString(if (has) R.string.airanis_parent_code_on else R.string.airanis_parent_code_off)) { setParentCode() })
            if (has) {
                rows += Ui.listRow(c, getString(R.string.airanis_parent_code_remove), color = Ui.danger(c)) {
                    org.airanis.core.ParentalControl.clearCode(c); render()
                }
                rows += Ui.listRow(c, getString(R.string.airanis_parent_lock_now), getString(R.string.airanis_parent_lock_now_hint)) {
                    org.airanis.core.ParentalControl.lockNow(c); finish()
                }
            }
            group(getString(R.string.airanis_parental), *rows.toTypedArray())
        } else group(getString(R.string.airanis_parental),
            Ui.listRow(c, getString(R.string.airanis_parental_admin), getString(R.string.airanis_parental_admin_hint)) { tab = "miniapps"; render() })
    }

    private fun setParentCode() {
        val c = this
        val field = Ui.field(c, getString(R.string.airanis_parent_code_new)).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        Popup(c).setTitle(R.string.airanis_parent_code).setView(Ui.column(c).apply {
            setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0); addView(field, Ui.lp())
        }).setPositiveButton(R.string.airanis_save) { _, _ ->
            val code = field.text.toString().trim()
            if (code.length >= 4) { org.airanis.core.ParentalControl.setCode(c, code); render() }
            else Notice.makeText(c, R.string.airanis_parent_code_short, Toast.LENGTH_SHORT).show()
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    /** A child's phone with a parent code: Settings open only once it is typed. */
    private fun askParentCode() {
        val c = this
        page.removeAllViews(); tabs.removeAllViews()
        val field = Ui.field(c, getString(R.string.airanis_parent_code)).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        Popup(c).setTitle(R.string.airanis_parent_code).setMessage(R.string.airanis_parent_code_ask)
            .setView(Ui.column(c).apply { setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0); addView(field, Ui.lp()) })
            .setCancelable(false)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (org.airanis.core.ParentalControl.unlock(c, field.text.toString())) render()
                else { Notice.makeText(c, R.string.airanis_parent_code_wrong, Toast.LENGTH_SHORT).show(); finish() }
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }.show()
    }

    companion object {
        const val EXTRA_TAB = "tab"

        fun profileLabel(c: Context, p: String): String = c.getString(when (p) {
            "admin" -> R.string.airanis_profile_admin
            "child" -> R.string.airanis_profile_child
            else -> R.string.airanis_profile_user
        })
    }
}
