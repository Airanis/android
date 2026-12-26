package org.airanis.core.ui

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateUtils
import android.view.Gravity
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.Note
import org.airanis.core.NoteStore
import org.airanis.core.R

/**
 * The person's notes, kept on the phone and in the store (kind "note"), like tasks and the calendar: the assistant
 * reads and writes them too (notes_* tools). The most recently changed first; the field at the top filters them.
 */
class NotesActivity : AppCompatActivity() {
    private lateinit var list: LinearLayout
    private val store by lazy { NoteStore(this) }
    private var query = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_notes),
            actions = listOf(Ui.Action(R.drawable.airanis_ic_add, getString(R.string.airanis_note_new)) { create() })))
        page.addView(Ui.field(this, getString(R.string.airanis_notes_search)).apply {
            isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { query = s?.toString().orEmpty().trim(); render() }
            })
        }, Ui.lp().apply { topMargin = Ui.dp(this@NotesActivity, 4) })
        list = Ui.column(this)
        page.addView(list, Ui.lp())
    }

    override fun onResume() {
        super.onResume()
        render()
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { store.sync() }
            withContext(Dispatchers.Main) { render() }
        }
    }

    /** A new note: written to the phone only once something is typed in it. */
    private fun create() = NoteActivity.open(this, Note().id, fresh = true)

    private fun render() {
        val c = this
        list.removeAllViews()
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val notes = store.list().filter { it.heading().isNotEmpty() || it.text.isNotBlank() }
            .filter { n -> words.all { w -> (n.title + " " + n.text).lowercase().contains(w) } }
        if (notes.isEmpty()) {
            list.addView(Ui.text(c, getString(if (words.isEmpty()) R.string.airanis_notes_empty else R.string.airanis_notes_none_found), Ui.T.SMALL, Ui.muted(c))
                .apply { setPadding(Ui.dp(c, 6), Ui.dp(c, 16), 0, 0) })
            return
        }
        list.addView(Ui.group(c, *notes.map { n ->
            Ui.listRow(c, n.heading(), listOf(DateUtils.getRelativeTimeSpanString(n.updatedAt).toString(), n.preview())
                .filter { it.isNotBlank() }.joinToString(" · ")) { NoteActivity.open(this, n.id) }.apply {
                setOnLongClickListener {
                    Sheet.show(this@NotesActivity, n.heading(), listOf(
                        Sheet.item(getString(R.string.airanis_share), R.drawable.airanis_ic_share) { NoteActivity.share(this@NotesActivity, n) },
                        Sheet.item(getString(R.string.airanis_delete), R.drawable.airanis_ic_delete, danger = true) {
                            store.delete(n.id); render(); lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } }
                        }))
                    true
                }
            }
        }.toTypedArray()), Ui.lp().apply { topMargin = Ui.dp(c, 8) })
    }
}

/** One note: its title and its text, saved when leaving the screen (an empty new note is dropped). */
class NoteActivity : AppCompatActivity() {
    private val store by lazy { NoteStore(this) }
    private lateinit var note: Note
    private lateinit var title: android.widget.EditText
    private lateinit var text: android.widget.EditText
    private var deleted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_ID).orEmpty()
        note = store.note(id) ?: (if (intent.getBooleanExtra(EXTRA_FRESH, false) && id.isNotBlank()) Note(id = id) else run { finish(); return })
        val c = this
        val page = Ui.scrollScreen(this, Ui.topBar(this, note.heading().ifEmpty { getString(R.string.airanis_note_new) }, actions = listOfNotNull(
            if (org.airanis.core.Seal.offered(this)) Ui.Action(R.drawable.airanis_ic_lock, getString(R.string.airanis_seal_do)) {
                saveFields()
                if (store.note(note.id) != null) SealUi.seal(this, note.heading(), { org.airanis.core.Seal.note(this, note.id) }) { deleted = true; finish() }
            } else null,
            Ui.Action(R.drawable.airanis_ic_share, getString(R.string.airanis_share)) { saveFields(); share(this, note) },
            Ui.Action(R.drawable.airanis_ic_delete, getString(R.string.airanis_delete)) {
                deleted = true; store.delete(note.id); syncLater(); finish()
            })))
        title = Ui.field(c, getString(R.string.airanis_title), note.title).apply { isSingleLine = true }
        text = Ui.field(c, getString(R.string.airanis_note_text), note.text).apply {
            minLines = 8; gravity = Gravity.TOP or Gravity.START
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setHorizontallyScrolling(false)
        }
        page.addView(title, Ui.lp().apply { topMargin = Ui.dp(c, 4) })
        page.addView(text, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
        if (intent.getBooleanExtra(EXTRA_FRESH, false)) text.requestFocus()
        else window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }

    override fun onResume() {
        super.onResume()
        // Another phone (or the assistant) may have changed it meanwhile: taken when the fields are untouched.
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { store.sync() }
            withContext(Dispatchers.Main) {
                val newer = store.note(note.id)?.takeIf { it.updatedAt > note.updatedAt } ?: return@withContext
                if (title.text.toString() == note.title && text.text.toString() == note.text) {
                    note = newer; title.setText(newer.title); text.setText(newer.text)
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        if (!deleted && ::note.isInitialized) saveFields()
    }

    private fun saveFields() {
        val t = title.text.toString().trim()
        val body = text.text.toString().trimEnd()
        if (t.isEmpty() && body.isBlank()) {
            if (isFinishing && store.note(note.id) != null) { store.delete(note.id); syncLater() }      // an empty note is not kept
            return
        }
        if (t == note.title && body == note.text) return
        note = note.copy(title = t, text = body, updatedAt = System.currentTimeMillis())
        store.save(note)
        syncLater()
    }

    private fun syncLater() { lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() } } }

    companion object {
        private const val EXTRA_ID = "note"
        private const val EXTRA_FRESH = "fresh"

        fun open(a: android.app.Activity, id: String, fresh: Boolean = false) {
            a.startActivity(Intent(a, NoteActivity::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_FRESH, fresh))
        }

        fun share(a: android.app.Activity, n: Note) {
            val body = listOf(n.title.trim(), n.text.trim()).filter { it.isNotEmpty() }.joinToString("\n\n")
            a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, body), null))
        }
    }
}
