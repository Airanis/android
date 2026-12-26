package org.airanis.core.ui

import android.os.Bundle
import android.text.InputType
import android.text.format.DateUtils
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import io.noties.markwon.Markwon
import io.noties.markwon.ext.tables.TablePlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.ApiError
import org.airanis.core.Files
import org.airanis.core.R
import org.airanis.core.Seal
import org.json.JSONObject

/** What the screens share about sealing (Seal): its passphrase asked or made, a thing sealed after a word about it. */
object SealUi {
    fun told(a: AppCompatActivity, e: Throwable) = Toast.makeText(a, when {
        e is Seal.Wrong -> a.getString(R.string.airanis_seal_wrong)
        e is Seal.Half -> a.getString(R.string.airanis_seal_half, e.message.orEmpty())
        e is ApiError && e.status == 409 -> a.getString(R.string.airanis_seal_other_device)
        else -> a.getString(R.string.airanis_unavailable) + " (${e.message})"
    }, Toast.LENGTH_LONG).show()

    /** Off the main thread, then [done]; what goes wrong is said. */
    fun <T> run(a: AppCompatActivity, job: () -> T, failed: () -> Unit = {}, done: (T) -> Unit) {
        a.lifecycleScope.launch(Dispatchers.IO) {
            val r = runCatching(job)
            withContext(Dispatchers.Main) { r.onSuccess(done).onFailure { told(a, it); failed() } }
        }
    }

    private fun secret(a: AppCompatActivity, label: Int) = Ui.field(a, a.getString(label)).apply {
        isSingleLine = true; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        imeOptions = imeOptions or android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }
    private fun check(a: AppCompatActivity, label: Int, on: Boolean = false) = CheckBox(a).apply { setText(label); isChecked = on; setTextColor(Ui.fg(a)) }

    private fun dialog(a: AppCompatActivity, title: Int, text: String, vararg views: android.view.View): AlertDialog.Builder {
        val box = Ui.column(a).apply {
            setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0)
            if (text.isNotEmpty()) addView(Ui.text(a, text, Ui.T.SMALL, Ui.muted(a)))
            views.forEach { addView(it, Ui.lp().apply { topMargin = Ui.dp(a, 8) }) }
        }
        return AlertDialog.Builder(a).setTitle(title).setView(android.widget.ScrollView(a).apply { addView(box) }).setNegativeButton(android.R.string.cancel, null)
    }
    private fun AlertDialog.Builder.secure(): AlertDialog = create().apply { window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE); show() }

    /** Asks for a new passphrase, twice; [before]: the label of what must be given to change it. */
    private fun newPassphrase(a: AppCompatActivity, title: Int, text: String, before: Int?, done: (old: String, next: String, keep: Boolean) -> Unit) {
        val old = before?.let { secret(a, it) }; val one = secret(a, R.string.airanis_seal_passphrase); val two = secret(a, R.string.airanis_seal_again)
        val keep = check(a, R.string.airanis_seal_keep); val wrong = Ui.text(a, "", Ui.T.SMALL, Ui.danger(a))
        val d = dialog(a, title, text, *listOfNotNull(old, one, two, keep, wrong).toTypedArray()).setPositiveButton(title, null).secure()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            wrong.text = when {
                one.text.length < Seal.MIN -> a.getString(R.string.airanis_seal_short, Seal.MIN)
                one.text.toString() != two.text.toString() -> a.getString(R.string.airanis_backup_mismatch)
                else -> { d.dismiss(); done(old?.text?.toString().orEmpty(), one.text.toString(), keep.isChecked); "" }
            }
        }
    }

    fun change(a: AppCompatActivity, done: () -> Unit) =
        newPassphrase(a, R.string.airanis_seal_change, a.getString(R.string.airanis_seal_change_hint), R.string.airanis_seal_before) { old, next, keep ->
            run(a, { Seal.change(a, old, "", next, keep) }) { done() }
        }

    /** Opens it if needed, or sets it up, then [then]. */
    fun ready(a: AppCompatActivity, then: () -> Unit) = run(a, { if (Seal.isOpen(a)) null else Seal.exists() }) { exists ->
        when (exists) {
            null -> then()
            true -> ask(a, then)
            false -> newPassphrase(a, R.string.airanis_seal_create, a.getString(R.string.airanis_seal_intro) + "\n\n" + a.getString(R.string.airanis_seal_limits), null) { _, next, keep ->
                run(a, { Seal.create(a, next, keep) }) { recovery ->
                    val shown = Ui.text(a, recovery, Ui.T.BODY).apply { typeface = android.graphics.Typeface.MONOSPACE; setTextIsSelectable(true) }
                    dialog(a, R.string.airanis_vault_recovery, a.getString(R.string.airanis_seal_recovery_hint), shown)
                        .setNegativeButton(null, null).setPositiveButton(R.string.airanis_seal_noted) { _, _ -> then() }.setCancelable(false).secure()
                }
            }
        }
    }

    private fun ask(a: AppCompatActivity, then: () -> Unit) {
        val code = secret(a, R.string.airanis_seal_passphrase); val keep = check(a, R.string.airanis_seal_keep)
        dialog(a, R.string.airanis_seal_open, "", code, keep)
            .setPositiveButton(R.string.airanis_seal_open) { _, _ -> run(a, { Seal.open(a, code.text.toString(), keep.isChecked) }) { then() } }
            .setNeutralButton(R.string.airanis_seal_lost) { _, _ ->
                newPassphrase(a, R.string.airanis_seal_change, a.getString(R.string.airanis_seal_lost_hint), R.string.airanis_vault_recovery) { recovery, next, k ->
                    run(a, { if (recovery.isBlank()) throw Seal.Wrong(); Seal.change(a, "", recovery, next, k) }) { then() }
                }
            }.secure()
    }

    /** Seals after a word about what it means. [job]: one of Seal's. */
    fun seal(a: AppCompatActivity, name: String, job: () -> Unit, done: () -> Unit) {
        AlertDialog.Builder(a).setTitle(R.string.airanis_seal_do).setMessage(listOf(name, a.getString(R.string.airanis_seal_confirm)).filter { it.isNotBlank() }.joinToString("\n\n"))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.airanis_seal_do) { _, _ -> ready(a) {
                Toast.makeText(a, R.string.airanis_sealing, Toast.LENGTH_SHORT).show()
                a.lifecycleScope.launch(Dispatchers.IO) {
                    val e = runCatching(job).exceptionOrNull()
                    withContext(Dispatchers.Main) {
                        if (e == null) Toast.makeText(a, R.string.airanis_seal_done, Toast.LENGTH_SHORT).show() else told(a, e)
                        if (e == null || e is Seal.Half) done()
                    }
                }
            } }.show()
    }

    fun memory(a: AppCompatActivity, done: () -> Unit) {
        val said = Ui.field(a, a.getString(R.string.airanis_seal_memory_text)).apply { minLines = 2 }
        val share = check(a, R.string.airanis_seal_share)
        dialog(a, R.string.airanis_seal_add_memory, "", said, share, Ui.text(a, a.getString(R.string.airanis_seal_share_hint), Ui.T.SMALL, Ui.muted(a)))
            .setPositiveButton(R.string.airanis_save) { _, _ -> val t = said.text.toString().trim(); if (t.isNotEmpty()) run(a, { Seal.memory(a, t, share.isChecked) }) { done() } }.secure()
    }
}

/** Library › Sealed: what this person encrypted themselves, read here, and what can be done with each thing. */
class SealedActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)              // no screenshots, hidden in recent apps
        page = Ui.scrollScreen(this, Ui.column(this).apply {
            addView(Ui.topBar(this@SealedActivity, getString(R.string.airanis_library)), Ui.lp())
            addView(libraryTabs(this@SealedActivity, "sealed"), Ui.lp())
        })
    }

    override fun onResume() { super.onResume(); load() }

    private fun load() {
        if (!Seal.offered(this)) { finish(); return }
        SealUi.run(this, { if (Seal.isOpen(this)) true to Seal.list(this, true) else Seal.exists() to null }, { page.removeAllViews(); hint(R.string.airanis_unavailable) }) { (exists, items) -> draw(exists, items) }
    }

    private fun hint(text: Int) = page.addView(Ui.text(this, getString(text), Ui.T.SMALL, Ui.muted(this)).apply { val p = Ui.dp(context, 6); setPadding(p, p, p, 2 * p) })

    private fun draw(exists: Boolean, items: List<Seal.Item>?) {
        page.removeAllViews()
        hint(R.string.airanis_seal_hint)
        if (items == null) {
            page.addView(Ui.button(this, getString(if (exists) R.string.airanis_seal_open else R.string.airanis_seal_create)) { SealUi.ready(this) { load() } }, Ui.lp()); return
        }
        page.addView(Ui.group(this, Ui.listRow(this, getString(R.string.airanis_seal_add_memory)) { SealUi.memory(this) { load() } },
            Ui.listRow(this, getString(R.string.airanis_seal_change)) { SealUi.change(this) { Toast.makeText(this, R.string.airanis_saved, Toast.LENGTH_SHORT).show() } },
            Ui.listRow(this, getString(R.string.airanis_seal_close)) { Seal.close(this); load() }), Ui.lp())
        if (items.isEmpty()) hint(R.string.airanis_seal_none)
        for ((what, label) in listOf("conversation" to R.string.airanis_conversations, "note" to R.string.airanis_notes, "document" to R.string.airanis_documents_tab,
            "memory" to R.string.airanis_seal_memories, "" to R.string.airanis_seal_other_key)) {
            val some = items.filter { it.what == what }
            if (some.isEmpty()) continue
            page.addView(Ui.section(this, getString(label)))
            page.addView(Ui.group(this, *some.map { x ->
                Ui.listRow(this, x.name.ifBlank { "…" }, listOfNotNull(if (x.at > 0) DateUtils.formatDateTime(this, x.at, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR) else null,
                    if (x.share) getString(R.string.airanis_seal_shared) else null).joinToString(" · ")) { show(x) }
            }.toTypedArray()), Ui.lp())
        }
    }

    /** One thing, read here. What reaches the model does so only by what is chosen in this sheet. */
    private fun show(x: Seal.Item) {
        Sheet.open(this, x.name.ifBlank { getString(R.string.airanis_seal_other_key) }) { sheet ->
            sheet.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            val c = this@SealedActivity
            fun add(v: android.view.View) = addView(v, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
            val md by lazy { Markwon.builder(c).usePlugin(TablePlugin.create(c)).build() }
            when (x.what) {
                "conversation" -> x.data.optJSONArray("messages")?.let { m -> for (i in 0 until m.length()) m.optJSONObject(i)?.takeIf { it.optString("content").isNotBlank() }?.let { said ->
                    val mine = said.optString("role") == "user"
                    add((Ui.text(c, "", Ui.T.BODY)).apply {
                        md.setMarkdown(this, said.optString("content")); setTextIsSelectable(true)
                        if (mine) { background = Ui.round(Ui.userBubble(c), 16f, c); val p = Ui.dp(c, 12); setPadding(p, p, p, p) }
                    })
                } }
                "note", "memory" -> add(Ui.text(c, x.data.optString("text"), Ui.T.BODY).apply { setTextIsSelectable(true) })
            }
            val rows = mutableListOf<android.view.View>()
            for (f in x.files) rows += Ui.listRow(c, f.optString("name"), android.text.format.Formatter.formatShortFileSize(c, f.optLong("size"))) {
                SealUi.run(c, { Files.cached(c, f.optString("name"), Seal.file(f), VaultActivity.VAULT_CACHE) }) { Files.view(c, it, f.optString("type")) }
            }
            if (x.what == "memory") rows += Ui.switchRow(c, getString(R.string.airanis_seal_share), getString(R.string.airanis_seal_share_hint), x.share) { on -> SealUi.run(c, { Seal.setShare(c, x, on) }, { load() }) { load() } }
            if (x.what == "note" || x.what == "document") rows += Ui.listRow(c, getString(R.string.airanis_select_attach)) { sheet.dismiss(); attach(x) }
            if (x.thing != null) rows += Ui.listRow(c, getString(R.string.airanis_seal_undo)) {
                AlertDialog.Builder(c).setTitle(R.string.airanis_seal_undo).setMessage(R.string.airanis_seal_undo_confirm).setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.airanis_seal_undo) { _, _ -> sheet.dismiss(); SealUi.run(c, { Seal.unseal(c, x) }, { load() }) { Toast.makeText(c, R.string.airanis_seal_undone, Toast.LENGTH_SHORT).show(); load() } }.show()
            }
            rows += Ui.listRow(c, getString(R.string.airanis_delete), color = Ui.danger(c)) {
                AlertDialog.Builder(c).setMessage(R.string.airanis_delete_confirm).setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.airanis_delete) { _, _ -> sheet.dismiss(); SealUi.run(c, { Seal.erase(x) }, { load() }) { load() } }.show()
            }
            add(Ui.group(c, *rows.toTypedArray()))
        }
    }

    /** To a chat, chosen on the screen for what other apps share. */
    private fun attach(x: Seal.Item) = SealUi.run(this, {
        if (x.what == "note") Files.cached(this, x.name.take(40).ifBlank { "note" } + ".txt", (x.data.optString("title") + "\n\n" + x.data.optString("text")).trim().toByteArray(), VaultActivity.VAULT_CACHE) to "text/plain"
        else x.files.first().let { f -> Files.cached(this, f.optString("name"), Seal.file(f), VaultActivity.VAULT_CACHE) to f.optString("type") }
    }) { Files.shareAll(this, listOf(it), ShareActivity::class.java) }
}
