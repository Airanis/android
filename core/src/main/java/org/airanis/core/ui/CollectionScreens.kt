package org.airanis.core.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.Files
import org.airanis.core.PictureCollections
import org.airanis.core.CollectionsFingerprint
import org.airanis.core.R
import org.json.JSONObject

/** Opening closed collections: their passphrase typed, or the one the fingerprint keeps on this phone. */
internal object OpenCollections {
    /** Asks what opens [group]; [done] once it is open. [auto]: the fingerprint is asked for at once when there is one. */
    fun views(a: AppCompatActivity, group: String, label: String, u: PictureCollections.Unlock, auto: Boolean, done: () -> Unit): LinearLayout {
        val finger = CollectionsFingerprint(group, label)
        val name = u.label.ifBlank { a.getString(R.string.airanis_col_passphrase) }
        val field = Ui.field(a, name).apply {
            isSingleLine = true; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSaveEnabled = false                             // never written with the state of the screen
        }
        val keep = androidx.appcompat.widget.SwitchCompat(a).apply { text = a.getString(R.string.airanis_col_fingerprint_keep); isChecked = true; setTextColor(Ui.fg(a)) }
        var busy = false
        fun say(m: String) = Notice.makeText(a, m, Toast.LENGTH_LONG).show()
        fun open(secret: String, kept: Boolean) {
            if (secret.isEmpty() || busy) return
            busy = true
            a.lifecycleScope.launch {
                val e = withContext(Dispatchers.IO) { runCatching { PictureCollections.unlock(u, secret) }.exceptionOrNull() }
                busy = false
                if (e != null) {
                    val wrong = e is org.airanis.core.ApiError && e.status == 403
                    if (wrong && kept) { finger.disable(a); say(a.getString(R.string.airanis_col_fingerprint_stale)); done() }
                    else say(e.message?.takeIf { it.isNotBlank() } ?: a.getString(R.string.airanis_unavailable))
                    return@launch
                }
                field.setText("")
                if (!kept && keep.isShown && keep.isChecked) finger.enable(a, secret) { ok, why ->
                    if (ok) say(a.getString(R.string.airanis_col_fingerprint_on)) else if (why != null) say(why)
                    done()
                } else done()
            }
        }
        fun byFinger() = finger.read(a, { open(it, true) }) { m -> if (m != null) say(m) }
        return Ui.column(a).apply {
            if (finger.enabled(a)) {
                addView(Ui.button(a, a.getString(R.string.airanis_vault_fingerprint_open)) { byFinger() }, Ui.lp().apply { bottomMargin = Ui.dp(a, 16) })
                if (auto) post { byFinger() }
            }
            addView(field, Ui.lp())
            if (finger.available(a) && !finger.enabled(a)) addView(keep, Ui.lp().apply { topMargin = Ui.dp(a, 10) })
            addView(Ui.button(a, a.getString(R.string.airanis_vault_open), primaryStyle = !finger.enabled(a)) { open(field.text.toString(), false) }, Ui.lp().apply { topMargin = Ui.dp(a, 10) })
            if (finger.enabled(a)) addView(Ui.button(a, a.getString(R.string.airanis_vault_fingerprint_off), primaryStyle = false) { finger.disable(a); done() }, Ui.lp().apply { topMargin = Ui.dp(a, 10) })
        }
    }
}

/** "Add to…" a collection of pictures (PictureCollections), from the viewer or a selection. */
internal object AddToCollection {
    // Goes on when the screen is left: pictures are being sent.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Asks which one, or the name of a new one; [pictures] are read (blocking) once it is chosen. */
    fun ask(a: Activity, pictures: List<() -> Files.Picked>, done: () -> Unit = {}) {
        val groups = PictureCollections.open(a)
        Sheet.open(a, PictureCollections.addLabel(a)) { sheet ->
            val body = Ui.column(a).apply { addView(note(a, a.getString(R.string.airanis_loading))) }
            addView(body, Ui.lp())
            fun load(auto: Boolean) { scope.launch {
                val lists = withContext(Dispatchers.IO) { groups.map { g -> g to runCatching { PictureCollections.names(g.id) }.getOrElse { PictureCollections.Names(false, it.message.orEmpty(), emptyList()) } } }
                if (!sheet.isShowing || a.isDestroyed) return@launch
                body.removeAllViews()
                for ((g, l) in lists) {
                    if (groups.size > 1) body.addView(Ui.section(a, g.label), Ui.lp())
                    if (!l.ready) { body.addView(note(a, l.message.ifBlank { a.getString(R.string.airanis_unavailable) }))
                        if (l.unlock != null && a is AppCompatActivity) body.addView(OpenCollections.views(a, g.id, g.label, l.unlock, auto && groups.size == 1) { load(false) }, Ui.lp())
                        continue }
                    fun to(name: String, create: Boolean) { sheet.dismiss(); put(a, g.id, name, create, pictures, done) }
                    if (l.items.isNotEmpty()) body.addView(Ui.group(a, *l.items.map { (name, n) ->
                        Ui.listRow(a, name, a.resources.getQuantityString(R.plurals.airanis_col_count, n, n)) { to(name, false) } }.toTypedArray()), Ui.lp().apply { topMargin = Ui.dp(a, 10) })
                    body.addView(Ui.button(a, a.getString(R.string.airanis_col_new), primaryStyle = false) { name(a) { to(it, true) } }, Ui.lp().apply { topMargin = Ui.dp(a, 12) })
                }
            } }
            load(true)
        }
    }

    /** The name of a new collection. */
    fun name(a: Activity, then: (String) -> Unit) {
        val field = Ui.field(a, a.getString(R.string.airanis_col_name)).apply { isSingleLine = true }
        Popup(a).setTitle(R.string.airanis_col_new).setView(padded(a, field)).setPositiveButton(android.R.string.ok) { _, _ ->
            field.text.toString().trim().takeIf { it.isNotEmpty() }?.let(then) }.setNegativeButton(android.R.string.cancel, null).show()
    }

    fun put(a: Activity, group: String, name: String, create: Boolean, pictures: List<() -> Files.Picked>, done: () -> Unit = {}) {
        val app = a.applicationContext
        scope.launch {
            var kept = name; var added = 0; var why = ""
            withContext(Dispatchers.IO) {
                for (p in pictures) runCatching { kept = PictureCollections.add(group, kept, create && added == 0, p()); added++ }.onFailure { why = it.message.orEmpty() }
            }
            Notice.makeText(app, listOf(if (added > 0) app.resources.getQuantityString(R.plurals.airanis_col_added, added, added, kept) else "",
                if (added < pictures.size) why.ifBlank { app.getString(R.string.airanis_unavailable) } else "").filter { it.isNotBlank() }.joinToString(" "), Toast.LENGTH_LONG).show()
            if (added > 0) done()
        }
    }

    fun note(a: Activity, text: String) = Ui.text(a, text, Ui.T.SMALL, Ui.muted(a)).apply { setPadding(Ui.dp(a, 6), Ui.dp(a, 6), Ui.dp(a, 6), Ui.dp(a, 12)) }
    fun padded(a: Activity, v: View) = Ui.column(a).apply { setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0); addView(v, Ui.lp()) }
}

/** The collections of one tool server: a tab of the library. One of them opens in [CollectionActivity]. */
class CollectionsActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private val group by lazy { intent.getStringExtra(EXTRA_GROUP).orEmpty() }
    private var naming = ""
    private var asked = false                  // the fingerprint, by itself: once
    private val pick = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty() && naming.isNotEmpty()) AddToCollection.put(this, group, naming, true, uris.map { u -> { Files.read(applicationContext, u) } }) { load() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        naming = savedInstanceState?.getString("naming").orEmpty()
        page = Ui.scrollScreen(this, Ui.column(this).apply {
            addView(Ui.topBar(this@CollectionsActivity, getString(R.string.airanis_library), actions = listOf(
                Ui.Action(R.drawable.airanis_ic_add, getString(R.string.airanis_col_new)) { AddToCollection.name(this@CollectionsActivity) { naming = it; pick.launch(arrayOf("image/*")) } })), Ui.lp())
            addView(libraryTabs(this@CollectionsActivity, "in.$group") { load() }, Ui.lp())
        })
        page.addView(AddToCollection.note(this, getString(R.string.airanis_loading)))
    }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putString("naming", naming) }
    override fun onResume() { super.onResume(); load() }

    private fun load() {
        val c = this
        lifecycleScope.launch {
            val l = withContext(Dispatchers.IO) { runCatching { PictureCollections.names(group) } }.getOrElse { PictureCollections.Names(false, it.message.orEmpty(), emptyList()) }
            page.removeAllViews()
            if (!l.ready) {
                page.addView(AddToCollection.note(c, l.message.ifBlank { getString(R.string.airanis_unavailable) }))
                l.unlock?.let { u ->
                    val label = PictureCollections.groups(c).firstOrNull { it.id == group }?.label.orEmpty()
                    page.addView(OpenCollections.views(c, group, label, u, !asked) { load() }, Ui.lp().apply { bottomMargin = Ui.dp(c, 10) })
                    asked = true
                }
                page.addView(Ui.button(c, getString(R.string.airanis_col_again), primaryStyle = false) { load() }, Ui.lp())
                return@launch
            }
            page.addView(AddToCollection.note(c, getString(if (l.items.isEmpty()) R.string.airanis_col_none else R.string.airanis_col_hint)))
            if (l.items.isNotEmpty()) page.addView(Ui.group(c, *l.items.map { (name, n) ->
                Ui.listRow(c, name, resources.getQuantityString(R.plurals.airanis_col_count, n, n)) {
                    startActivity(Intent(c, CollectionActivity::class.java).putExtra(EXTRA_GROUP, group).putExtra(CollectionActivity.EXTRA_NAME, name))
                } }.toTypedArray()), Ui.lp())
        }
    }

    companion object { const val EXTRA_GROUP = "group" }
}

/** The buttons a server gives, for a collection or on the page of one of its pictures. */
internal object ServerAction {
    /** The pictures a button may name; another name: three dots. */
    private val ICONS = mapOf("pin" to R.drawable.airanis_ic_pin, "delete" to R.drawable.airanis_ic_delete, "copy" to R.drawable.airanis_ic_copy, "download" to R.drawable.airanis_ic_download,
        "share" to R.drawable.airanis_ic_share, "lock" to R.drawable.airanis_ic_lock, "refresh" to R.drawable.airanis_ic_refresh)
    fun icon(name: String) = ICONS[name] ?: R.drawable.airanis_ic_more

    /** One piece of work in progress, or just over. */
    fun job(c: Context, j: PictureCollections.Job, stop: () -> Unit): View {
        val state = when (j.state) { "done" -> R.string.airanis_col_done; "failed" -> R.string.airanis_col_failed; "stopped" -> R.string.airanis_col_stopped; else -> 0 }
        return Ui.group(c, Ui.row(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(c, 14), Ui.dp(c, 12), Ui.dp(c, 10), Ui.dp(c, 12))
            addView(Ui.column(c).apply {
                addView(Ui.text(c, j.label, Ui.T.BODY, lines = 2))
                addView(Ui.text(c, listOf(if (state != 0) c.getString(state) else "", j.detail).filter { it.isNotBlank() }.joinToString(" · "), Ui.T.SMALL, if (j.state == "failed") Ui.danger(c) else Ui.muted(c), 4))
                if (j.state == "running") addView(ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; isIndeterminate = j.progress == null; progress = j.progress ?: 0 },
                    Ui.lp().apply { topMargin = Ui.dp(c, 6) })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (j.stop) addView(Ui.iconButton(c, R.drawable.airanis_ic_stop, c.getString(R.string.airanis_stop), 38) { stop() },
                LinearLayout.LayoutParams(Ui.dp(c, 38), Ui.dp(c, 38)))
        })
    }

    /** At once when there is nothing to ask nor to warn of. */
    fun run(c: AppCompatActivity, group: String, name: String, action: PictureCollections.Action, done: (PictureCollections.Said) -> Unit) =
        if (action.danger || action.fields.isNotEmpty() || action.hint.isNotBlank()) ask(c, group, name, action, done) else send(c, group, name, action, JSONObject(), {}, done)

    private fun send(c: AppCompatActivity, group: String, name: String, action: PictureCollections.Action, values: JSONObject, refused: () -> Unit, done: (PictureCollections.Said) -> Unit) {
        c.lifecycleScope.launch {
            withContext(Dispatchers.IO) { runCatching { PictureCollections.act(group, name, action.id, values) } }
                .onSuccess { Notice.makeText(c, it.message.ifBlank { c.getString(R.string.airanis_col_started) }, Toast.LENGTH_LONG).show(); done(it) }
                .onFailure { refused(); Notice.makeText(c, it.message ?: c.getString(R.string.airanis_unavailable), Toast.LENGTH_LONG).show() }
        }
    }

    /** One of the server's own buttons: what it does and its fields, then it runs. The sheet stays open when it is refused. */
    fun ask(c: AppCompatActivity, group: String, name: String, action: PictureCollections.Action, done: (PictureCollections.Said) -> Unit) {
        Sheet.open(c, action.label, action.hint) { sheet ->
            val values = JSONObject()
            action.fields.forEach { f ->
                when (f.type) {
                    "bool" -> { values.put(f.id, f.value == "true"); addView(Ui.switchRow(c, f.label, f.hint, f.value == "true") { values.put(f.id, it) }, Ui.lp()) }
                    "choice" -> {
                        values.put(f.id, f.value)
                        addView(Ui.section(c, f.label), Ui.lp())
                        val row = FlowLayout(c)
                        fun draw() { row.removeAllViews(); f.options.forEach { (k, label) -> row.addView(Ui.chip(c, label, values.optString(f.id) == k) { values.put(f.id, k); draw() }) } }
                        draw(); addView(row, Ui.lp())
                    }
                    else -> {
                        addView(Ui.section(c, f.label), Ui.lp())
                        val number = f.type == "number"
                        fun keep(s: String) { values.put(f.id, if (number) s.toDoubleOrNull() ?: 0 else s) }
                        keep(f.value)
                        addView(Ui.field(c, f.hint, f.value).apply {
                            isSingleLine = true; contentDescription = f.label
                            if (number) inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                            addTextChangedListener(object : android.text.TextWatcher {
                                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, n: Int) {}
                                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, n: Int) {}
                                override fun afterTextChanged(s: android.text.Editable?) = keep(s.toString())
                            })
                        }, Ui.lp())
                    }
                }
            }
            var sent = false
            addView(Ui.button(c, action.button) {
                if (sent) return@button
                sent = true
                send(c, group, name, action, values, { sent = false }) { sheet.dismiss(); done(it) }
            }.apply { if (action.danger) { background = Ui.pressable(c, Ui.round(Ui.danger(c), 16f, c)); setTextColor(android.graphics.Color.WHITE) } },
                Ui.lp().apply { topMargin = Ui.dp(c, 18) })
        }
    }
}

/** One collection: its pictures and their captions, the server's own buttons, its work in progress. */
class CollectionActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private lateinit var jobs: LinearLayout
    private lateinit var selection: Selection
    private val group by lazy { intent.getStringExtra(CollectionsActivity.EXTRA_GROUP).orEmpty() }
    private val name by lazy { intent.getStringExtra(EXTRA_NAME).orEmpty() }
    private var content: PictureCollections.Content? = null
    private var look: Job? = null
    /** The pictures stay hidden until asked for, each time: forgotten when the screen is left. */
    private var shown = false
    private val pick = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) AddToCollection.put(this, group, name, false, uris.map { u -> { Files.read(applicationContext, u) } }) { refresh() }
    }

    private fun toast(text: String) = Notice.makeText(this, text, Toast.LENGTH_LONG).show()
    private fun id(f: GalleryFile) = f.key.removePrefix("col:$group:$name:")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.column(this).apply {
            addView(Ui.topBar(this@CollectionActivity, name, actions = listOf(
                Ui.Action(R.drawable.airanis_ic_eye, getString(R.string.airanis_col_show)) { shown = !shown; render() },
                Ui.Action(R.drawable.airanis_ic_check, getString(R.string.airanis_select)) { selection.action().onClick() },
                FileGallery.switcher(this@CollectionActivity) { render() },
                Ui.Action(R.drawable.airanis_ic_add, getString(R.string.airanis_col_add_pictures)) { pick.launch(arrayOf("image/*")) })), Ui.lp())
        })
        jobs = Ui.column(this)
        selection = Selection(this, page, vault = false, remove = { PictureCollections.remove(group, name, id(it)) }, toVault = null, menu = null, collect = false) { refresh() }
        render()
    }

    override fun onResume() { super.onResume(); refresh() }
    override fun onPause() { super.onPause(); look?.cancel() }
    override fun onStop() { super.onStop(); if (shown && !isChangingConfigurations) { shown = false; render() } }

    private fun eye(any: Boolean) = (window.decorView.findViewWithTag<View>("action_0") as? android.view.ViewGroup)?.let { b ->
        b.visibility = if (any) View.VISIBLE else View.GONE
        b.contentDescription = getString(if (shown) R.string.airanis_col_hide else R.string.airanis_col_show)
        (b.getChildAt(0) as? android.widget.ImageView)?.setImageResource(if (shown) R.drawable.airanis_ic_eye_off else R.drawable.airanis_ic_eye)
    }

    /** Reads it again, then only its work in progress while there is some; the pictures once more when it is over. */
    private fun refresh() {
        look?.cancel()
        look = lifecycleScope.launch {
            var drawn = false
            while (true) {
                val r = withContext(Dispatchers.IO) { runCatching { PictureCollections.show(group, name) } }
                val c = r.getOrNull()
                if (c == null) { if (!drawn) { if (content == null) { page.removeAllViews(); page.addView(AddToCollection.note(this@CollectionActivity, r.exceptionOrNull()?.message ?: getString(R.string.airanis_unavailable))) }; return@launch } }
                else {
                    val running = c.jobs.any { it.state == "running" }
                    content = c
                    if (!drawn || !running && !selection.on) render() else works()
                    drawn = true
                    if (!running) return@launch
                }
                delay(EVERY)
            }
        }
    }

    private fun render() {
        val c = this
        page.removeAllViews()
        selection.fresh()
        eye(content?.items?.isNotEmpty() == true)
        val now = content ?: run { page.addView(AddToCollection.note(c, getString(R.string.airanis_loading))); return }
        if (now.actions.isNotEmpty()) page.addView(FlowLayout(c).apply {
            setPadding(0, 0, 0, Ui.dp(c, 10))
            now.actions.forEach { a -> addView(Ui.chip(c, a.label, false) { run(a) }.apply { if (a.danger) setTextColor(Ui.danger(c)) }) }
        }, Ui.lp())
        page.addView(jobs, Ui.lp())
        works()
        if (now.items.isEmpty()) page.addView(AddToCollection.note(c, getString(R.string.airanis_col_empty)))
        else page.addView(FileGallery.view(c, now.items.map { i ->
            GalleryFile("col:$group:$name:${i.id}", i.id, "image/jpeg", 0, 0, title = i.caption.ifBlank { getString(R.string.airanis_col_no_caption) },
                small = { PictureCollections.file(group, name, i.id, small = true) }, veiled = !shown) { PictureCollections.file(group, name, i.id) }
        }, selection, onLong = { menu(it) }), Ui.lp())
        selection.settle()
    }

    private fun works() {
        val c = this
        jobs.removeAllViews()
        content?.jobs.orEmpty().forEach { j ->
            jobs.addView(ServerAction.job(c, j) { does({ PictureCollections.stop(group, name, j.id) }) { toast(it) } }, Ui.lp().apply { bottomMargin = Ui.dp(c, 10) })
        }
    }

    /** [job] off the main thread, then [after] with what it said and the screen read again; a refusal is told. */
    private fun does(job: () -> String, after: (String) -> Unit = {}) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { runCatching(job) }.onSuccess { if (it.isNotBlank()) after(it); refresh() }.onFailure { toast(it.message ?: getString(R.string.airanis_unavailable)) }
        }
    }

    /** What a long press on a picture offers. */
    private fun menu(f: GalleryFile) {
        if (selection.on) { selection.toggle(f); selection.marks.forEach { it() }; return }
        val caption = content?.items?.firstOrNull { it.id == id(f) }?.caption.orEmpty()
        Sheet.show(this, getString(R.string.airanis_image), listOf(
            Sheet.item(getString(if (caption.isBlank()) R.string.airanis_col_caption_add else R.string.airanis_col_caption_edit), R.drawable.airanis_ic_edit) { captionOf(id(f), caption, false) },
            Sheet.item(getString(R.string.airanis_col_caption_make), R.drawable.airanis_ic_think) { captionOf(id(f), caption, true) },
            Sheet.item(getString(R.string.airanis_select), R.drawable.airanis_ic_check) { selection.begin(f) },
            Sheet.item(getString(R.string.airanis_col_remove), R.drawable.airanis_ic_delete, danger = true) { does({ PictureCollections.remove(group, name, id(f)); "" }) }), subtitle = caption)
    }

    /** The caption of one picture, by hand or proposed by the model; nothing is kept before "Save". */
    private fun captionOf(id: String, now: String, generate: Boolean) {
        val c = this
        val text = Ui.field(c, getString(R.string.airanis_col_caption), now).apply { minLines = 3; maxLines = 9; gravity = Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
        val wait = ProgressBar(c, null, android.R.attr.progressBarStyleSmall).apply { visibility = View.GONE }
        fun propose() {
            if (wait.visibility == View.VISIBLE) return
            wait.visibility = View.VISIBLE
            lifecycleScope.launch {
                withContext(Dispatchers.IO) { runCatching { PictureCollections.describe(group, name, id) } }.onSuccess { text.setText(it) }.onFailure { toast(it.message ?: getString(R.string.airanis_unavailable)) }
                wait.visibility = View.GONE
            }
        }
        Popup(c).setTitle(R.string.airanis_col_caption).setView(AddToCollection.padded(c, Ui.column(c).apply {
            addView(text, Ui.lp())
            addView(Ui.row(c).apply { setPadding(0, Ui.dp(c, 10), 0, 0); addView(Ui.chip(c, getString(R.string.airanis_col_caption_make), false) { propose() }, Ui.lp(-2)); addView(wait, Ui.lp(-2).apply { marginStart = Ui.dp(c, 12) }) }, Ui.lp())
        })).setPositiveButton(R.string.airanis_save) { _, _ -> val said = text.text.toString(); does({ PictureCollections.caption(group, name, id, said); "" }) }
            .setNegativeButton(android.R.string.cancel, null).show()
        if (generate) propose()
    }

    private fun run(action: PictureCollections.Action) = ServerAction.ask(this, group, name, action) { said ->
        if (said.name == null || said.name == name) { refresh(); return@ask }
        if (said.name.isNotEmpty()) startActivity(Intent(this, CollectionActivity::class.java).putExtra(CollectionsActivity.EXTRA_GROUP, group).putExtra(EXTRA_NAME, said.name))
        finish()
    }

    companion object { const val EXTRA_NAME = "name"; private const val EVERY = 4000L }
}

/** Collections their server fills itself (fixed): the one it names is shown at once, the others a touch away; a touch on a
 *  picture opens its page. */
class CatalogueActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private val group by lazy { intent.getStringExtra(CollectionsActivity.EXTRA_GROUP).orEmpty() }
    private var name = ""
    private var names = PictureCollections.Names(true, "", emptyList())
    private var content: PictureCollections.Content? = null
    private var asked = false                  // the fingerprint, by itself: once
    private var look: Job? = null
    /** The pictures stay hidden until asked for, each time: forgotten when the screen is left. */
    private var shown = false
    private val jobs by lazy { Ui.column(this) }
    private var sheet: Pair<android.app.Dialog, () -> Unit>? = null       // the page open, and what draws its pictures again

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        name = savedInstanceState?.getString("name").orEmpty()
        page = Ui.scrollScreen(this, Ui.column(this).apply {
            addView(Ui.topBar(this@CatalogueActivity, getString(R.string.airanis_library), actions = listOf(
                Ui.Action(R.drawable.airanis_ic_eye, getString(R.string.airanis_col_show)) { shown = !shown; render() },
                FileGallery.switcher(this@CatalogueActivity) { render() })), Ui.lp())
            addView(libraryTabs(this@CatalogueActivity, "in.$group") { load(asked = true) }, Ui.lp())
        })
        render()
    }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putString("name", name) }
    override fun onResume() { super.onResume(); load() }
    override fun onPause() { super.onPause(); look?.cancel() }
    override fun onStop() { super.onStop(); if (shown && !isChangingConfigurations) { shown = false; render() } }
    override fun onDestroy() { super.onDestroy(); sheet?.first?.dismiss() }

    private fun load(asked: Boolean = false) {
        val c = this
        look?.cancel()
        look = lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching {
                val l = PictureCollections.names(group)
                val wanted = name.takeIf { n -> l.items.any { it.first == n } } ?: l.open.ifBlank { l.items.firstOrNull()?.first.orEmpty() }
                Triple(l, wanted, if (l.ready && wanted.isNotEmpty()) PictureCollections.show(group, wanted) else null)
            } }
            val (l, wanted, now) = r.getOrElse { if (content == null) again(it.message.orEmpty(), null) else if (asked) refreshFailed(c); return@launch }
            if (!l.ready) { content = null; again(l.message, l.unlock); return@launch }
            names = l; name = wanted; content = now ?: PictureCollections.Content(emptyList(), emptyList(), emptyList())
            c.render()
            follow()
        }
    }

    /** While its server works: how far it is; then what it holds now, and how many. */
    private suspend fun follow() {
        while (content?.jobs?.any { it.state == "running" } == true) {
            delay(EVERY)
            val now = withContext(Dispatchers.IO) { runCatching { PictureCollections.show(group, name) } }.getOrNull() ?: continue
            if (now.jobs.none { it.state == "running" }) withContext(Dispatchers.IO) { runCatching { PictureCollections.names(group) } }.getOrNull()?.takeIf { it.ready }?.let { names = it }
            val same = content?.items == now.items && now.jobs.any { it.state == "running" }
            content = now
            if (same) works() else render()
        }
    }

    private fun works() {
        jobs.removeAllViews()
        content?.jobs.orEmpty().forEach { j ->
            jobs.addView(ServerAction.job(this, j) {
                lifecycleScope.launch {
                    val said = withContext(Dispatchers.IO) { runCatching { PictureCollections.stop(group, name, j.id) }.getOrElse { it.message ?: getString(R.string.airanis_unavailable) } }
                    if (said.isNotBlank()) Notice.makeText(this@CatalogueActivity, said, Toast.LENGTH_LONG).show()
                    load()
                }
            }, Ui.lp().apply { bottomMargin = Ui.dp(this@CatalogueActivity, 10) })
        }
    }

    /** Not to be shown: why, what opens it, and another try. */
    private fun again(why: String, unlock: PictureCollections.Unlock?) {
        page.removeAllViews()
        page.addView(AddToCollection.note(this, why.ifBlank { getString(R.string.airanis_unavailable) }))
        unlock?.let { u ->
            val label = PictureCollections.groups(this).firstOrNull { it.id == group }?.label.orEmpty()
            page.addView(OpenCollections.views(this, group, label, u, !asked) { load() }, Ui.lp().apply { bottomMargin = Ui.dp(this@CatalogueActivity, 10) })
            asked = true
        }
        page.addView(Ui.button(this, getString(R.string.airanis_col_again), primaryStyle = false) { load() }, Ui.lp())
    }

    private fun eye(any: Boolean) = (window.decorView.findViewWithTag<View>("action_0") as? android.view.ViewGroup)?.let { b ->
        b.visibility = if (any) View.VISIBLE else View.GONE
        b.contentDescription = getString(if (shown) R.string.airanis_col_hide else R.string.airanis_col_show)
        (b.getChildAt(0) as? android.widget.ImageView)?.setImageResource(if (shown) R.drawable.airanis_ic_eye_off else R.drawable.airanis_ic_eye)
    }

    private fun files(of: String, items: List<PictureCollections.Item>) = items.map { i ->
        GalleryFile("col:$group:$of:${i.id}", i.id, "image/jpeg", 0, 0, title = i.caption, small = { PictureCollections.file(group, of, i.id, small = true) }, veiled = !shown, words = i.words, redo = i.redo) { PictureCollections.file(group, of, i.id) }
    }

    private fun render() {
        val c = this
        val now = content
        page.removeAllViews()
        eye(now?.items?.isNotEmpty() == true)
        if (now == null) { page.addView(AddToCollection.note(c, getString(R.string.airanis_loading))); return }
        if (names.items.size > 1) page.addView(FlowLayout(c).apply {
            setPadding(0, 0, 0, Ui.dp(c, 10))
            names.items.forEach { (n, count) -> addView(Ui.chip(c, "$n · $count", n == name) { if (n != name) { name = n; content = null; render(); load() } }) }
        }, Ui.lp())
        page.addView(jobs, Ui.lp())
        works()
        if (now.items.isEmpty()) page.addView(AddToCollection.note(c, now.message.ifBlank { getString(R.string.airanis_col_empty) }))
        else name.let { of -> now.items.groupBy { it.section }.forEach { (title, some) ->
            if (title.isEmpty() || fold(title, some.size, "$of:$title")) page.addView(FileGallery.view(c, files(of, some), listToo = true) { f -> about(of, f.name) }, Ui.lp())
        } }
        sheet?.takeIf { it.first.isShowing }?.second?.invoke()
    }

    /** The title some are folded under, with how many there are; true when unfolded. */
    private fun fold(title: String, count: Int, key: String): Boolean {
        val c = this
        val open = key in unfolded
        page.addView(Ui.row(c).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = Ui.dp(c, 52)
            addView(Ui.text(c, "$title · $count", Ui.T.HEADLINE, Ui.fg(c)).apply { setPadding(Ui.dp(c, 6), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Ui.text(c, if (open) "−" else "+", Ui.T.HEADLINE, Ui.fg(c)).apply { setPadding(Ui.dp(c, 8), 0, Ui.dp(c, 10), 0) })
            contentDescription = getString(if (open) R.string.airanis_fold else R.string.airanis_unfold, "$title · $count")
            background = Ui.ripple()
            setOnClickListener { if (open) unfolded -= key else unfolded += key; render() }
        }, Ui.lp())
        return open
    }

    private companion object {
        const val EVERY = 4000L
        /** The titles unfolded: they stay so while the app runs. */
        val unfolded = mutableSetOf<String>()
    }

    /** The page of one: its pictures, hidden like the others until asked for, its text and its link. */
    private fun about(of: String, id: String) {
        val c = this
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { PictureCollections.about(group, of, id) } }
            val d = r.getOrElse { Notice.makeText(c, it.message ?: getString(R.string.airanis_unavailable), Toast.LENGTH_LONG).show(); return@launch }
            if (isFinishing || isDestroyed || sheet?.first?.isShowing == true) return@launch
            val pictures = Ui.column(c)
            fun draw() {
                pictures.removeAllViews()
                val made = d.made?.items.orEmpty()
                fun eye() = pictures.addView(Ui.chip(c, getString(if (shown) R.string.airanis_col_hide else R.string.airanis_col_show), false) { shown = !shown; render() }, Ui.lp(-2).apply { topMargin = Ui.dp(c, 16); bottomMargin = Ui.dp(c, 10) })
                if (d.items.isNotEmpty()) {
                    if (d.itemsLabel.isNotBlank()) pictures.addView(Ui.section(c, d.itemsLabel), Ui.lp())
                    eye()
                    val files = files(of, d.items)
                    pictures.addView(FileGallery.view(c, files) { f -> FileGallery.open(c, files, f) }, Ui.lp())
                }
                // The person's own, made with it.
                if (d.made == null || made.isEmpty() && d.made.empty.isBlank()) return
                pictures.addView(Ui.section(c, d.made.label.ifBlank { getString(R.string.airanis_creations) }), Ui.lp())
                if (made.isEmpty()) { pictures.addView(AddToCollection.note(c, d.made.empty), Ui.lp()); return }
                if (d.items.isEmpty()) eye()
                val mine = made.map { GalleryFile.of(it, veiled = !shown) }
                pictures.addView(FileGallery.view(c, mine) { f -> FileGallery.open(c, mine, f) }, Ui.lp())
            }
            sheet = Sheet.open(c, d.title.ifBlank { id }) {
                if (d.actions.isNotEmpty()) addView(Ui.row(c).apply {
                    d.actions.forEach { action ->
                        addView(Ui.iconButton(c, ServerAction.icon(action.icon), action.label, 44) {
                            // Its page again, as it is now; or the others, when it is no more.
                            ServerAction.run(c, group, of, action) { said -> sheet?.first?.dismiss(); load(); if (said.name == null) about(of, id) }
                        }, Ui.lp(-2).apply { width = Ui.dp(c, 44); height = Ui.dp(c, 44); marginEnd = Ui.dp(c, 8) })
                    }
                }, Ui.lp().apply { bottomMargin = Ui.dp(c, 8) })
                if (d.text.isNotBlank()) addView(Ui.text(c, "").apply {
                    setPadding(Ui.dp(c, 6), Ui.dp(c, 10), Ui.dp(c, 6), 0); setTextIsSelectable(true)
                    io.noties.markwon.Markwon.create(c).setMarkdown(this, d.text)
                }, Ui.lp())
                if (d.link.isNotBlank()) addView(Ui.button(c, d.linkLabel.ifBlank { getString(R.string.airanis_open) }) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(d.link))) } }, Ui.lp().apply { topMargin = Ui.dp(c, 16) })
                addView(pictures, Ui.lp())
            } to ::draw
            draw()
        }
    }
}
