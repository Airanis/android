package org.airanis.core.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.HarnessApi
import org.airanis.core.ApiError
import org.airanis.core.Auth
import org.airanis.core.Creation
import org.airanis.core.CreationStore
import org.airanis.core.Discreet
import org.airanis.core.Files
import org.airanis.core.HouseMessage
import org.airanis.core.MessageStore
import org.airanis.core.MessagesApi
import org.airanis.core.R
import org.airanis.core.Vault
import org.airanis.core.VaultFingerprint
import org.json.JSONObject

private fun Activity.toast(text: String) = Notice.makeText(this, text, Toast.LENGTH_LONG).show()

private fun Activity.note(text: String) = Ui.text(this, text, Ui.T.SMALL, Ui.muted(this)).apply {
    setPadding(Ui.dp(this@note, 6), Ui.dp(this@note, 4), Ui.dp(this@note, 6), Ui.dp(this@note, 8))
}

private fun size(c: Context, bytes: Long) = Formatter.formatShortFileSize(c, bytes)

/** Opens (or shares) a file of the account's attachments. */
private fun AppCompatActivity.openAttachment(id: String, name: String, type: String, share: Boolean = false) {
    lifecycleScope.launch(Dispatchers.IO) {
        val f = runCatching { Files.cached(this@openAttachment, name, Files.download(id)) }.getOrNull()
        withContext(Dispatchers.Main) {
            if (f == null) toast(getString(R.string.airanis_unavailable)) else if (share) Files.share(this@openAttachment, f, type) else Files.view(this@openAttachment, f, type)
        }
    }
}

private fun AppCompatActivity.toVault(attachment: String) {
    lifecycleScope.launch(Dispatchers.IO) {
        val r = runCatching { Vault.addAttachment(attachment) }
        withContext(Dispatchers.Main) {
            r.onSuccess { toast(getString(R.string.airanis_vault_added)) }.onFailure { e ->
                toast(if (e is ApiError && e.status == 409) getString(R.string.airanis_vault_none_yet) else getString(R.string.airanis_unavailable))
            }
        }
    }
}

// ---- Messages ---------------------------------------------------------------------------------------------------

/** Messages with the other people of the household: one line per person (or group), the most recent first. */
class MessagesActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private val store by lazy { MessageStore(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_messages),
            actions = listOf(Ui.Action(R.drawable.airanis_ic_new_chat, getString(R.string.airanis_message_new)) { newMessage() })))
    }

    override fun onResume() {
        super.onResume()
        render()
        lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() }; withContext(Dispatchers.Main) { render() } }
    }

    private fun render() {
        val c = this
        page.removeAllViews()
        if (!Auth(c).isSignedIn) { page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_sign_in_first))), Ui.lp()); return }
        val threads = store.list().groupBy { it.peer }.entries.sortedByDescending { e -> e.value.maxOf { it.at } }
        if (threads.isEmpty()) {
            page.addView(c.note(getString(R.string.airanis_messages_none)))
            return
        }
        page.addView(Ui.group(c, *threads.map { (peer, list) ->
            val last = list.maxBy { it.at }
            val unread = list.count { !it.outgoing && !it.read }
            val name = list.firstOrNull { !it.outgoing }?.fromName ?: last.peerName
            Ui.listRow(c, if (unread > 0) "$name  ($unread)" else name, listOf(
                (if (last.outgoing) getString(R.string.airanis_you) + " : " else "") + last.text.ifBlank { last.files.joinToString { it.name } }.replace('\n', ' ').take(80),
                DateUtils.getRelativeTimeSpanString(last.at).toString()).joinToString(" · "),
                color = if (unread > 0) Ui.accent(c) else Ui.fg(c)) { ThreadActivity.open(c, peer, name) }
        }.toTypedArray()), Ui.lp())
    }

    /** Whom to write to: the people and groups the server allows. */
    private fun newMessage() {
        lifecycleScope.launch(Dispatchers.IO) {
            val got = runCatching { MessagesApi.contacts() }.getOrNull()
            withContext(Dispatchers.Main) {
                when {
                    got == null -> toast(getString(R.string.airanis_unavailable))
                    !got.canSend -> toast(getString(R.string.airanis_messages_may_not_send))
                    got.people.isEmpty() && got.groups.isEmpty() -> toast(getString(R.string.airanis_messages_nobody))
                    else -> {
                        val all = got.people + got.groups
                        Popup(this@MessagesActivity).setTitle(R.string.airanis_message_to)
                            .setItems(all.map { it.name }.toTypedArray()) { _, i -> ThreadActivity.open(this@MessagesActivity, all[i].id, all[i].name) }
                            .show()
                    }
                }
            }
        }
    }
}

/** The messages with one person (or group), and a field to answer, with files. */
class ThreadActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private lateinit var field: EditText
    private lateinit var attached: LinearLayout
    private val store by lazy { MessageStore(this) }
    private val peer by lazy { intent.getStringExtra(EXTRA_PEER).orEmpty() }
    private val files = mutableListOf<Files.Picked>()
    private var sending = false

    private val pick = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        lifecycleScope.launch(Dispatchers.IO) {
            val got = uris.mapNotNull { runCatching { Files.read(this@ThreadActivity, it) }.getOrNull() }
            withContext(Dispatchers.Main) { files += got; renderAttached() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = this
        val root = Ui.column(c).apply { setBackgroundColor(Ui.bg(c)) }
        root.addView(Ui.topBar(c, intent.getStringExtra(EXTRA_NAME).orEmpty()), Ui.lp())
        page = Ui.column(c).apply { setPadding(Ui.dp(c, 12), 0, Ui.dp(c, 12), Ui.dp(c, 8)) }
        val scroll = android.widget.ScrollView(c).apply { addView(page); isFillViewport = true }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        attached = Ui.column(c).apply { setPadding(Ui.dp(c, 16), 0, Ui.dp(c, 16), 0) }
        root.addView(attached, Ui.lp())
        field = Ui.field(c, getString(R.string.airanis_message_hint)).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 5
        }
        root.addView(Ui.row(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(c, 12), Ui.dp(c, 6), Ui.dp(c, 12), Ui.dp(c, 12))
            addView(Ui.iconButton(c, R.drawable.airanis_ic_add, getString(R.string.airanis_files), 40) { pick.launch(arrayOf("*/*")) })
            addView(field, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(c, 8); marginEnd = Ui.dp(c, 8) })
            addView(Ui.iconButton(c, R.drawable.airanis_ic_send, getString(R.string.airanis_send), 40) { send() })
        }, Ui.lp())
        setContentView(root)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        page.tag = scroll
    }

    override fun onResume() {
        super.onResume()
        render()
        lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() }; withContext(Dispatchers.Main) { render() } }
    }

    private fun mine() = store.list().filter { it.peer == peer }

    private fun render() {
        val c = this
        page.removeAllViews()
        val list = mine()
        list.filter { !it.outgoing && !it.read }.forEach { store.markRead(it) }
        if (list.any { !it.outgoing && !it.read }) lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }
        list.forEach { m -> page.addView(bubble(m)) }
        (page.tag as? android.widget.ScrollView)?.let { s -> s.post { s.fullScroll(View.FOCUS_DOWN) } }
    }

    private fun bubble(m: HouseMessage): View {
        val c = this
        val box = Ui.column(c).apply {
            background = Ui.round(if (m.outgoing) Ui.userBubble(c) else Ui.surface(c), 18f, c)
            setPadding(Ui.dp(c, 12), Ui.dp(c, 8), Ui.dp(c, 12), Ui.dp(c, 8))
            if (!m.outgoing && m.to.size > 1) addView(Ui.text(c, m.fromName, Ui.T.LABEL, Ui.accent(c)))
            if (m.text.isNotBlank()) addView(Ui.text(c, m.text, Ui.T.BODY).apply { setTextIsSelectable(true) })
            m.files.forEach { f ->
                addView(Ui.text(c, "${f.name}  ·  ${size(c, f.size)}", Ui.T.SMALL, Ui.accent(c)).apply {
                    setPadding(0, Ui.dp(c, 4), 0, Ui.dp(c, 2))
                    setOnClickListener { openAttachment(f.id, f.name, f.type) }
                    setOnLongClickListener {
                        Sheet.show(c, f.name, listOf(
                            Sheet.item(getString(R.string.airanis_share), R.drawable.airanis_ic_send) { openAttachment(f.id, f.name, f.type, share = true) },
                            Sheet.item(getString(R.string.airanis_vault_put), R.drawable.airanis_ic_lock) { toVault(f.id) }))
                        true
                    }
                })
            }
            addView(Ui.text(c, DateUtils.getRelativeTimeSpanString(m.at).toString(), Ui.T.CAPTION, Ui.muted(c)).apply { setPadding(0, Ui.dp(c, 4), 0, 0) })
            setOnLongClickListener {
                Sheet.show(c, getString(R.string.airanis_message), listOf(
                    Sheet.item(getString(R.string.airanis_copy), R.drawable.airanis_ic_copy) {
                        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("message", m.text))
                    },
                    Sheet.item(getString(R.string.airanis_delete), R.drawable.airanis_ic_delete, danger = true) {
                        store.delete(m.id); render(); lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }
                    }))
                true
            }
        }
        return FrameLayout(c).apply {
            setPadding(0, Ui.dp(c, 4), 0, Ui.dp(c, 4))
            addView(box, FrameLayout.LayoutParams(-2, -2, if (m.outgoing) Gravity.END else Gravity.START).apply {
                if (m.outgoing) marginStart = Ui.dp(c, 48) else marginEnd = Ui.dp(c, 48)
            })
        }
    }

    private fun renderAttached() {
        attached.removeAllViews()
        files.forEachIndexed { i, f ->
            attached.addView(Ui.text(this, "${f.name}  ×", Ui.T.SMALL, Ui.accent(this)).apply {
                setPadding(0, Ui.dp(context, 4), 0, Ui.dp(context, 2))
                setOnClickListener { files.removeAt(i); renderAttached() }
            })
        }
    }

    private fun send() {
        val text = field.text.toString().trim()
        if (sending || (text.isEmpty() && files.isEmpty())) return
        sending = true
        val toSend = files.toList()
        lifecycleScope.launch(Dispatchers.IO) {
            val r = runCatching {
                val ids = toSend.map { Files.upload(it) }
                MessagesApi.send(peer.split(','), text, ids)
                store.sync()
            }
            withContext(Dispatchers.Main) {
                sending = false
                r.onSuccess { field.setText(""); files.clear(); renderAttached(); render() }
                    .onFailure { e -> toast((e as? ApiError)?.message ?: getString(R.string.airanis_unavailable)) }
            }
        }
    }

    companion object {
        private const val EXTRA_PEER = "peer"
        private const val EXTRA_NAME = "name"
        fun open(c: Context, peer: String, name: String) =
            c.startActivity(Intent(c, ThreadActivity::class.java).putExtra(EXTRA_PEER, peer).putExtra(EXTRA_NAME, name))
    }
}

/** Administrators: who may send messages, and who may write to whom. */
class MessagesAdminActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private var users: List<MessagesApi.Rules>? = null
    private val unfolded = mutableSetOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_messages_rules)))
        load()
    }

    private fun load() = lifecycleScope.launch(Dispatchers.IO) {
        val got = runCatching { MessagesApi.all() }.getOrNull()
        withContext(Dispatchers.Main) { users = got; render(got == null) }
    }

    private fun render(failed: Boolean = false) {
        val c = this
        page.removeAllViews()
        page.addView(c.note(getString(R.string.airanis_messages_rules_hint)))
        val list = users ?: run { page.addView(Ui.group(c, Ui.listRow(c, getString(if (failed) R.string.airanis_unavailable else R.string.airanis_loading))), Ui.lp()); return }
        // One folded line per person (name, profile, summary); a touch unfolds their settings.
        list.forEach { u ->
            val summary = listOf(SettingsActivity.profileLabel(c, u.profile),
                if (u.send) null else getString(R.string.airanis_messages_cannot_send),
                getString(R.string.airanis_messages_receive) + " : " + receiveLabel(c, u.receive).lowercase(),
                if (u.locked) getString(R.string.airanis_messages_locked).lowercase() else null).filterNotNull().joinToString(" · ")
            val open = u.id in unfolded
            page.addView(Ui.group(c, Ui.listRow(c, (if (open) "▾  " else "▸  ") + u.name, summary) {
                if (open) unfolded -= u.id else unfolded += u.id
                render()
            }), Ui.lp().apply { topMargin = Ui.dp(c, 8) })
            if (!open) return@forEach
            page.addView(Ui.group(c,
                Ui.switchRow(c, getString(R.string.airanis_messages_can_send), "", u.send) { set(u.id, JSONObject().put("send", it)) },
                Ui.listRow(c, getString(R.string.airanis_messages_receive), receiveLabel(c, u.receive)) {
                    chooseReceive(c, u.receive) { r -> set(u.id, JSONObject().put("receive", r)) }
                },
                Ui.switchRow(c, getString(R.string.airanis_messages_locked), getString(R.string.airanis_messages_locked_hint), u.locked) {
                    set(u.id, JSONObject().put("locked", it).put("receive", u.receive))
                }), Ui.lp())
        }
    }

    private fun set(user: String, change: JSONObject) = lifecycleScope.launch(Dispatchers.IO) {
        val ok = runCatching { MessagesApi.setRules(user, change) }.isSuccess
        withContext(Dispatchers.Main) { if (!ok) toast(getString(R.string.airanis_unavailable)); load() }
    }

    companion object {
        val RECEIVE = listOf("everyone", "groups", "nobody")

        fun receiveLabel(c: Context, r: String) = c.getString(when (r) {
            "groups" -> R.string.airanis_messages_receive_groups
            "nobody" -> R.string.airanis_messages_receive_nobody
            else -> R.string.airanis_messages_receive_everyone
        })

        fun chooseReceive(c: Context, current: String, set: (String) -> Unit) {
            Popup(c).setTitle(R.string.airanis_messages_receive)
                .setSingleChoiceItems(RECEIVE.map { receiveLabel(c, it) }.toTypedArray(), RECEIVE.indexOf(current)) { d, i -> d.dismiss(); set(RECEIVE[i]) }
                .show()
        }
    }
}

// ---- Creations --------------------------------------------------------------------------------------------------

/** What the assistant's tools made for the person: open, share, put in the vault, delete. */
class CreationsActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private val store by lazy { CreationStore(this) }
    private val artifactStore by lazy { ArtifactStore(this) }
    private lateinit var selection: Selection
    /** What the discreet tools made shows too: asked for each time, forgotten when the screen is left. */
    private var showHidden = false
    private var asked = false                  // the server was asked which tools are discreet

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.column(this).apply {
            addView(Ui.topBar(this@CreationsActivity, getString(R.string.airanis_library), actions = listOf(
                Ui.Action(R.drawable.airanis_ic_eye, getString(R.string.airanis_discreet_show)) { showHidden = !showHidden; render() },
                Ui.Action(R.drawable.airanis_ic_check, getString(R.string.airanis_select)) { selection.action().onClick() },
                FileGallery.switcher(this@CreationsActivity) { render() })), Ui.lp())
            addView(libraryTabs(this@CreationsActivity, "creations") { sync(asked = true) }, Ui.lp())
        })
        fun made(f: GalleryFile) = store.list().first { "creation:${it.id}" == f.key }
        selection = Selection(this, page, vault = false, remove = { f -> made(f).let { store.delete(it.id); runCatching { store.sync() }; Files.delete(it.attachment) } },
            toVault = { Vault.addAttachment(made(it).attachment) }, menu = { f -> menu(made(f)) }) { render() }
    }

    override fun onStop() { super.onStop(); if (showHidden && !isChangingConfigurations) { showHidden = false; render() } }

    /** The eye: only when something is hidden, or shown because it was asked. */
    private fun eye(any: Boolean) = (window.decorView.findViewWithTag<View>("action_0") as? android.view.ViewGroup)?.let { b ->
        b.visibility = if (any) View.VISIBLE else View.GONE
        b.contentDescription = getString(if (showHidden) R.string.airanis_discreet_hide else R.string.airanis_discreet_show)
        (b.getChildAt(0) as? android.widget.ImageView)?.setImageResource(if (showHidden) R.drawable.airanis_ic_eye_off else R.drawable.airanis_ic_eye)
    }

    override fun onResume() {
        super.onResume()
        render()
        sync()
    }

    private fun sync(asked: Boolean = false) {
        lifecycleScope.launch(Dispatchers.IO) {
            Discreet.refresh(this@CreationsActivity); this@CreationsActivity.asked = true
            val done = runCatching { store.sync() }; runCatching { artifactStore.sync() }
            withContext(Dispatchers.Main) { render(); if (asked && done.isFailure) refreshFailed(this@CreationsActivity) }
        }
    }

    private fun render() {
        val c = this
        page.removeAllViews()
        selection.fresh()
        page.addView(c.note(getString(R.string.airanis_creations_hint)))
        val groups = Discreet.groups(c)
        val all = store.list()
        // Before the first answer of the server, nobody knows what should stay hidden: nothing shows yet.
        if (groups == null && !asked && all.isNotEmpty()) { eye(false); page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_loading))), Ui.lp()); return }
        val list = if (showHidden) all else all.filter { !Discreet.hides(it, groups) }
        eye(all.any { Discreet.hides(it, groups) })
        // Artifacts have their own screen (menu › Activity › Artifacts): a row leads to it.
        val artifacts = artifactStore.all().filter { (it.optJSONArray("versions")?.length() ?: 0) > 0 }
        if (artifacts.isNotEmpty()) {
            page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_artifacts), artifacts.size.toString()) {
                startActivity(Intent(c, ArtifactsActivity::class.java))
            }), Ui.lp())
            if (list.isNotEmpty()) page.addView(Ui.section(c, getString(R.string.airanis_files)), Ui.lp())
        }
        if (list.isEmpty()) { if (artifacts.isEmpty()) page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_creations_none))), Ui.lp()); selection.settle(); return }
        page.addView(FileGallery.view(c, list.map { GalleryFile.of(it) }, selection), Ui.lp())
        selection.settle()
    }

    /** Redo: from how the tool made it, run again as it was, or asked again in a new chat to change it. */
    private fun redo(k: Creation) {
        val r = k.recipe ?: return
        val items = mutableListOf<Sheet.Item>()
        if (!r.optBoolean("files")) items += Sheet.item(getString(R.string.airanis_redo_same), R.drawable.airanis_ic_refresh) {
            Notice.makeText(this, R.string.airanis_redo_started, Toast.LENGTH_SHORT).show()
            lifecycleScope.launch(Dispatchers.IO) {
                val ok = runCatching { HarnessApi.toolCall(r.optString("group"), r.optString("tool"), r.optJSONObject("args") ?: JSONObject()) }.isSuccess
                runCatching { store.sync() }
                withContext(Dispatchers.Main) {
                    if (!ok) Notice.makeText(this@CreationsActivity, R.string.airanis_redo_failed, Toast.LENGTH_LONG).show()
                    render()
                }
            }
        }
        items += Sheet.item(getString(R.string.airanis_redo_chat), R.drawable.airanis_ic_new_chat) { ChatActivity.write(this, k.redoText()) }
        items += Sheet.item(getString(R.string.airanis_redo_temporary), R.drawable.airanis_ic_temporary) { ChatActivity.write(this, k.redoText(), temporary = true) }
        Sheet.show(this, getString(R.string.airanis_redo), items)
    }

    private fun menu(k: Creation) {
        Sheet.show(this, k.title, listOfNotNull(
            Sheet.item(getString(R.string.airanis_reference_copy, k.code), R.drawable.airanis_ic_copy) { k.copyCode(this) },
            k.recipe?.let { Sheet.item(getString(R.string.airanis_redo), R.drawable.airanis_ic_refresh) { redo(k) } },
            Sheet.item(getString(R.string.airanis_share), R.drawable.airanis_ic_send) { openAttachment(k.attachment, k.filename, k.type, share = true) },
            Sheet.item(getString(R.string.airanis_vault_put), R.drawable.airanis_ic_lock) { toVault(k.attachment) },
            Sheet.item(getString(R.string.airanis_delete), R.drawable.airanis_ic_delete, danger = true) {
                store.delete(k.id); render()
                lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() }; Files.delete(k.attachment) }
            }))
    }
}

/** Tabs at the top of the library: Documents, Creations, Vault. */
/** The artifacts (menu › Activity › Artifacts): pages, small apps, pictures and diagrams, with their versions; one
 *  opens to be changed with the assistant, or published when the server offers it (ArtifactActivity). */
class ArtifactsActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private val store by lazy { ArtifactStore(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_artifacts)))
    }

    override fun onResume() {
        super.onResume()
        render()
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { store.sync() }
            withContext(Dispatchers.Main) { render() }
        }
    }

    private fun menu(a: JSONObject) {
        val url = a.optJSONObject("published")?.optString("url").orEmpty()
        Sheet.show(this, a.optString("title"), listOfNotNull(
            if (url.isBlank()) null else Sheet.item(getString(R.string.airanis_artifact_open_page), R.drawable.airanis_ic_fullscreen) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
            },
            Sheet.item(getString(R.string.airanis_delete), R.drawable.airanis_ic_delete, danger = true) {
                val id = a.optString("id")
                lifecycleScope.launch(Dispatchers.IO) {
                    if (url.isNotBlank()) runCatching { HarnessApi.unpublish(id) }   // its page goes with it
                    withContext(Dispatchers.Main) { store.delete(id); render() }
                    runCatching { store.sync() }
                    ArtifactStateStore(this@ArtifactsActivity).run { delete(id); runCatching { sync() } }
                }
            }))
    }

    private fun render() {
        val c = this
        page.removeAllViews()
        page.addView(c.note(getString(R.string.airanis_artifacts_hint)))
        val artifacts = store.all().filter { (it.optJSONArray("versions")?.length() ?: 0) > 0 }.sortedByDescending { it.optLong("updatedAt") }
        if (artifacts.isEmpty()) { page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_artifacts_none))), Ui.lp()); return }
        page.addView(Ui.group(c, *artifacts.map { a ->
            val vs = a.getJSONArray("versions")
            Ui.listRow(c, a.optString("title").ifBlank { getString(R.string.airanis_artifact) }, listOfNotNull(
                ArtifactActivity.label(c, a.optString("type")),
                getString(R.string.airanis_artifact_version, vs.getJSONObject(vs.length() - 1).optInt("n")),
                a.optJSONObject("published")?.takeIf { it.optString("url").isNotBlank() }?.let { getString(R.string.airanis_artifact_published_version, it.optInt("version")) },
                DateUtils.getRelativeTimeSpanString(a.optLong("updatedAt")).toString()).joinToString(" · ")) {
                ArtifactActivity.open(c, a.optString("id"))
            }.apply { setOnLongClickListener { menu(a); true } }
        }.toTypedArray()), Ui.lp())
    }
}

/** The tabs of the library and, at their end, always in view, [refresh]: what the open one shows is asked of the server again. */
fun libraryTabs(a: Activity, current: String, refresh: () -> Unit): View = Ui.row(a).apply {
    gravity = android.view.Gravity.CENTER_VERTICAL
    addView(tabsRow(a, current), LinearLayout.LayoutParams(0, -2, 1f))
    lateinit var button: View
    button = Ui.iconButton(a, R.drawable.airanis_ic_refresh, a.getString(R.string.airanis_refresh), sizeDp = 38) { button.animate().rotationBy(360f).setDuration(500).start(); refresh() }
    addView(button, LinearLayout.LayoutParams(Ui.dp(a, 38), Ui.dp(a, 38)).apply { marginStart = Ui.dp(a, 6); marginEnd = Ui.dp(a, 12) })
}

/** Said when [refresh] was asked for and the server did not answer: what is shown is the phone's copy. */
internal fun refreshFailed(a: Activity) { if (!org.airanis.core.Airanis.config.local) Notice.makeText(a, R.string.airanis_mini_app_failed, Toast.LENGTH_SHORT).show() }

private fun tabsRow(a: Activity, current: String): View = sideways(a, Ui.row(a).apply {
    setPadding(Ui.dp(a, Ui.GUTTER), Ui.dp(a, 2), Ui.dp(a, Ui.GUTTER), Ui.dp(a, 6))
    // Without a server: the documents and the vault.
    listOf("documents" to R.string.airanis_documents_tab, "captures" to R.string.airanis_captures, "creations" to R.string.airanis_creations,
        "vault" to R.string.airanis_vault, "sealed" to R.string.airanis_sealed).filter { it.first != "sealed" || org.airanis.core.Seal.offered(a) }.filter { !org.airanis.core.Airanis.config.local || it.first in setOf("documents", "vault") }.forEach { (id, label) ->
        addView(Ui.chip(a, a.getString(label), id == current) {
            if (id == current) return@chip
            val target = when (id) { "creations" -> CreationsActivity::class.java; "vault" -> VaultActivity::class.java
                "captures" -> CapturesActivity::class.java; "sealed" -> SealedActivity::class.java; else -> LibraryActivity::class.java }
            a.startActivity(Intent(a, target).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
            if (current != "documents") a.finish()
        }, Ui.lp(-2).apply { marginEnd = Ui.dp(a, 8) })
    }
    // One more per tool server that keeps collections of pictures; the server is asked again each time.
    val fixed = childCount
    fun more() {
        removeViews(fixed, childCount - fixed)
        org.airanis.core.PictureCollections.groups(a).forEach { g ->
            addView(Ui.chip(a, g.label, current == "in.${g.id}") {
                if (current == "in.${g.id}") return@chip
                a.startActivity(Intent(a, if (g.fixed) CatalogueActivity::class.java else CollectionsActivity::class.java).putExtra(CollectionsActivity.EXTRA_GROUP, g.id).addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
                if (current != "documents") a.finish()
            }, Ui.lp(-2).apply { marginEnd = Ui.dp(a, 8) })
        }
    }
    more()
    (a as? AppCompatActivity)?.lifecycleScope?.launch { if (withContext(Dispatchers.IO) { org.airanis.core.PictureCollections.refresh(a) }) more() }
})

/** A row of tabs wider than a narrow screen (or a longer language) slides, the current one in view. */
internal fun sideways(a: Activity, row: LinearLayout): View = android.widget.HorizontalScrollView(a).apply {
    isHorizontalScrollBarEnabled = false
    addView(row)
    addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->          // once: a row the person slid stays there
        if (right - left != oldRight - oldLeft) (0 until row.childCount).map { row.getChildAt(it) }.firstOrNull { it.isSelected }?.let { if (it.right > scrollX + width) scrollTo(it.right - width + Ui.dp(a, Ui.GUTTER), 0) }
    }
}

// ---- Vault ------------------------------------------------------------------------------------------------------

/**
 * The vault: private files, encrypted on the server. Created with a code (the recovery key is shown once), opened
 * with the code; files can be added even when it is closed (from a message, a creation…).
 */
class VaultActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private var state: Vault.State? = null
    private var items: List<Vault.Item>? = null
    private var busy = false
    /** The fingerprint is offered by itself once per visit of the closed vault (not again after a cancel). */
    private var fingerprintAsked = false
    private lateinit var selection: Selection

    private val pick = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@registerForActivityResult
        busy = true; render()
        lifecycleScope.launch(Dispatchers.IO) {
            val failed = uris.count { u -> runCatching { Vault.add(Files.read(this@VaultActivity, u), "android") }.isFailure }
            withContext(Dispatchers.Main) { busy = false; if (failed > 0) toast(getString(R.string.airanis_unavailable)); refresh() }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)       // no screenshots, hidden in recent apps
        java.io.File(cacheDir, VAULT_CACHE).listFiles()?.forEach { it.deleteRecursively() }
        page = Ui.scrollScreen(this, Ui.column(this).apply {
            addView(Ui.topBar(this@VaultActivity, getString(R.string.airanis_vault), actions = listOf(
                Ui.Action(R.drawable.airanis_ic_check, getString(R.string.airanis_select)) { selection.action().onClick() },
                FileGallery.switcher(this@VaultActivity) { render() },
                Ui.Action(R.drawable.airanis_ic_add, getString(R.string.airanis_add_documents)) { pick.launch(arrayOf("*/*")) },
                Ui.Action(R.drawable.airanis_ic_lock, getString(R.string.airanis_vault_close)) { lock() })), Ui.lp())
            addView(libraryTabs(this@VaultActivity, "vault") { refresh() }, Ui.lp())
        })
        selection = Selection(this, page, vault = true, remove = { Vault.delete(it.key.removePrefix("vault:")) }, toVault = null, menu = null) { refresh() }
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun refresh() {
        render()
        lifecycleScope.launch(Dispatchers.IO) {
            val s = runCatching { Vault.state() }.getOrNull()
            val list = if (s?.open == true) runCatching { Vault.list() }.getOrNull() else null
            withContext(Dispatchers.Main) { state = s; items = list; render(failed = s == null) }
        }
    }

    private fun lock() {
        lifecycleScope.launch(Dispatchers.IO) { Vault.close(); withContext(Dispatchers.Main) { items = null; Thumbs.forgetVault(); refresh() } }
    }

    private fun render(failed: Boolean = false) {
        val c = this
        page.removeAllViews()
        selection.fresh()
        val s = state
        when {
            !Auth(c).isSignedIn -> page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_sign_in_first))), Ui.lp())
            s == null -> page.addView(Ui.group(c, Ui.listRow(c, getString(if (failed) R.string.airanis_unavailable else R.string.airanis_loading))), Ui.lp())
            !s.exists -> {
                page.addView(c.note(getString(if (org.airanis.core.Airanis.config.local) R.string.airanis_vault_intro_local else R.string.airanis_vault_intro)))
                page.addView(Ui.button(c, getString(R.string.airanis_vault_create)) { create() }, Ui.lp())
            }
            !s.open -> {
                Thumbs.forgetVault()
                page.addView(c.note(getString(R.string.airanis_vault_closed)))
                if (VaultFingerprint.enabled(c)) {
                    page.addView(Ui.button(c, getString(R.string.airanis_vault_fingerprint_open)) { byFingerprint() }, Ui.lp().apply { bottomMargin = Ui.dp(c, 16) })
                    if (!fingerprintAsked && !busy) { fingerprintAsked = true; page.post { byFingerprint() } }
                }
                val code = Ui.field(c, getString(R.string.airanis_vault_code)).apply {
                    isSingleLine = true; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
                page.addView(code, Ui.lp())
                page.addView(Ui.button(c, getString(R.string.airanis_vault_open)) { unlock(code.text.toString()) }, Ui.lp().apply { topMargin = Ui.dp(c, 10) })
                page.addView(Ui.button(c, getString(R.string.airanis_vault_recovery_use), primaryStyle = false) { recover() }, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
            }
            else -> {
                if (busy) page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_loading))), Ui.lp())
                // One tab per source: what a tool or an MCP server (a studio…) puts in the vault gets its own tab.
                val all = items.orEmpty()
                val sources = all.map { tabOf(it) }.filter { it.isNotEmpty() }.distinct().sortedBy { it.lowercase() }
                if (sources.isNotEmpty()) page.addView(FlowLayout(c).apply {
                    setPadding(0, 0, 0, Ui.dp(c, 10))
                    (listOf(ALL, "") + sources).forEach { t ->
                        val label = when (t) { ALL -> getString(R.string.airanis_vault_all); "" -> getString(R.string.airanis_vault_mine)
                            else -> t.replaceFirstChar { it.uppercase() } }
                        addView(Ui.chip(c, label, t == tab) { tab = t; render() })
                    }
                }, Ui.lp())
                if (tab != ALL && tab !in sources + "") tab = ALL
                val list = if (sources.isEmpty() || tab == ALL) all else all.filter { tabOf(it) == tab }
                if (list.isEmpty()) page.addView(c.note(getString(R.string.airanis_vault_empty)))
                else {
                    page.addView(FileGallery.view(c, list.map { GalleryFile.of(it) }, selection, VAULT_CACHE), Ui.lp())
                }
                page.addView(Ui.button(c, getString(R.string.airanis_vault_change_code), primaryStyle = false) { changeCode() }, Ui.lp().apply { topMargin = Ui.dp(c, 16) })
                if (VaultFingerprint.enabled(c)) page.addView(Ui.button(c, getString(R.string.airanis_vault_fingerprint_off), primaryStyle = false) {
                    VaultFingerprint.disable(c); toast(getString(R.string.airanis_vault_fingerprint_disabled)); render()
                }, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
                else if (VaultFingerprint.available(c)) page.addView(Ui.button(c, getString(R.string.airanis_vault_fingerprint_on), primaryStyle = false) {
                    askCodeForFingerprint()
                }, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
                page.addView(Ui.listRow(c, getString(R.string.airanis_vault_destroy), color = Ui.danger(c)) {
                    Popup(c, danger = true).setTitle(R.string.airanis_vault_destroy).setMessage(R.string.airanis_vault_destroy_confirm)
                        .setPositiveButton(R.string.airanis_delete) { _, _ ->
                            lifecycleScope.launch(Dispatchers.IO) {
                                val ok = runCatching { Vault.destroy() }.isSuccess
                                withContext(Dispatchers.Main) { if (ok) VaultFingerprint.disable(c); refresh() }
                            }
                        }.setNegativeButton(android.R.string.cancel, null).show()
                }, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
            }
        }
        selection.settle()
    }

    private fun codeDialog(title: Int, onCode: (String) -> Unit) {
        val c = this
        fun field(hint: Int) = Ui.field(c, getString(hint)).apply { isSingleLine = true; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val a = field(R.string.airanis_vault_code)
        val b = field(R.string.airanis_vault_code_again)
        Popup(c).setTitle(title).setMessage(R.string.airanis_vault_code_hint).setView(Ui.column(c).apply {
            setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0); addView(a, Ui.lp()); addView(b, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
        }).setPositiveButton(android.R.string.ok) { _, _ ->
            val code = a.text.toString()
            when {
                code.length < 6 -> toast(getString(R.string.airanis_vault_code_short))
                code != b.text.toString() -> toast(getString(R.string.airanis_vault_code_mismatch))
                else -> onCode(code)
            }
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun create() = codeDialog(R.string.airanis_vault_create) { code ->
        lifecycleScope.launch(Dispatchers.IO) {
            val r = runCatching { Vault.create(code) }
            withContext(Dispatchers.Main) {
                r.onFailure { toast(getString(R.string.airanis_unavailable)) }.onSuccess { recovery ->
                    Popup(this@VaultActivity).setTitle(R.string.airanis_vault_recovery)
                        .setMessage(getString(R.string.airanis_vault_recovery_message, recovery)).setCancelable(false)
                        .setNeutralButton(R.string.airanis_copy) { _, _ ->
                            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("recovery", recovery)); refresh()
                        }
                        .setPositiveButton(R.string.airanis_vault_recovery_kept) { _, _ -> refresh() }.show()
                }
            }
        }
    }

    private fun unlock(code: String, recovery: String = "", fromFingerprint: Boolean = false) {
        if (code.isBlank() && recovery.isBlank()) return
        busy = true
        lifecycleScope.launch(Dispatchers.IO) {
            val r = runCatching { Vault.open(code, recovery) }
            withContext(Dispatchers.Main) {
                busy = false
                r.onFailure { e ->
                    val wrong = e is ApiError && e.status == 403
                    // The code kept behind the fingerprint is no longer the vault's (changed elsewhere): forget it.
                    if (wrong && fromFingerprint) { VaultFingerprint.disable(this@VaultActivity); toast(getString(R.string.airanis_vault_fingerprint_stale)) }
                    else toast(getString(if (wrong) R.string.airanis_vault_wrong_code else R.string.airanis_unavailable))
                }
                r.onSuccess { if (recovery.isBlank() && !fromFingerprint) offerFingerprint(code) }
                refresh()
            }
        }
    }

    private fun byFingerprint() = VaultFingerprint.read(this, { code -> unlock(code, fromFingerprint = true) }) { msg ->
        if (msg != null) { toast(msg); render() }
    }

    /** After an opening with the code: offers to open with the fingerprint next time (once, unless refused). */
    private fun offerFingerprint(code: String) {
        val c = this
        if (!VaultFingerprint.available(c) || VaultFingerprint.enabled(c) || VaultFingerprint.declined(c)) return
        Popup(c).setTitle(R.string.airanis_vault_fingerprint_on).setMessage(R.string.airanis_vault_fingerprint_offer)
            .setPositiveButton(R.string.airanis_vault_fingerprint_yes) { _, _ -> enableFingerprint(code) }
            .setNegativeButton(R.string.airanis_vault_fingerprint_no) { _, _ -> VaultFingerprint.decline(c) }.show()
    }

    private fun enableFingerprint(code: String) = VaultFingerprint.enable(this, code) { ok, msg ->
        if (ok) toast(getString(R.string.airanis_vault_fingerprint_enabled)) else if (msg != null) toast(msg)
        render()
    }

    /** Turning the fingerprint on from the open vault: the code is checked by the server before it is kept. */
    private fun askCodeForFingerprint() {
        val c = this
        val field = Ui.field(c, getString(R.string.airanis_vault_code)).apply {
            isSingleLine = true; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        Popup(c).setTitle(R.string.airanis_vault_fingerprint_on).setView(FrameLayout(c).apply {
            setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0); addView(field)
        }).setPositiveButton(android.R.string.ok) { _, _ ->
            val code = field.text.toString()
            if (code.isBlank()) return@setPositiveButton
            lifecycleScope.launch(Dispatchers.IO) {
                val r = runCatching { Vault.open(code) }
                withContext(Dispatchers.Main) {
                    r.onSuccess { enableFingerprint(code) }.onFailure { e ->
                        toast(getString(if (e is ApiError && e.status == 403) R.string.airanis_vault_wrong_code else R.string.airanis_unavailable))
                    }
                }
            }
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun recover() {
        val c = this
        val field = Ui.field(c, "XXXX-XXXX-XXXX-XXXX-XXXX-XXXX").apply { isSingleLine = true }
        Popup(c).setTitle(R.string.airanis_vault_recovery_use).setView(FrameLayout(c).apply {
            setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0); addView(field)
        }).setPositiveButton(android.R.string.ok) { _, _ -> unlock("", field.text.toString().trim()) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun changeCode() = codeDialog(R.string.airanis_vault_change_code) { code ->
        lifecycleScope.launch(Dispatchers.IO) {
            val ok = runCatching { Vault.changeCode(code) }.isSuccess
            withContext(Dispatchers.Main) {
                toast(getString(if (ok) R.string.airanis_vault_code_changed else R.string.airanis_unavailable)); refresh()
                // The fingerprint kept the old code: one touch keeps the new one instead.
                if (ok && VaultFingerprint.enabled(this@VaultActivity)) enableFingerprint(code)
            }
        }
    }

    private var tab = ALL

    /** The tab of an item: "" for the person's own files (added here, from a message…), else its source. */
    private fun tabOf(i: Vault.Item) = i.source.trim().takeUnless { it.lowercase() in OWN } ?: ""

    companion object {
        private const val ALL = "*"
        private val OWN = setOf("", "android", "attachment", "web", "capture")

        /** Decrypted copies handed to a viewer: cleared each time the vault screen opens again. */
        const val VAULT_CACHE = "airanis-vault"
    }
}
