package org.airanis.core.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.Airanis
import org.airanis.core.Auth
import org.airanis.core.ConversationStore
import org.airanis.core.EmailApi
import org.airanis.core.LibraryStore
import org.airanis.core.MemoryApi
import org.airanis.core.ProjectStore
import org.airanis.core.R
import java.text.Normalizer

/**
 * Search everywhere: conversations (titles and messages), projects, library documents (names, and passages by
 * meaning), memories by meaning (the chat's and every project's), and emails. Words are matched without accents or
 * case; the memory search runs on the server.
 */
class SearchActivity : AppCompatActivity() {
    private lateinit var results: LinearLayout
    private var job: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_search)))
        val field = Ui.field(this, getString(R.string.airanis_search_hint), intent.getStringExtra(EXTRA_QUERY).orEmpty()).apply {
            imeOptions = EditorInfo.IME_ACTION_SEARCH; isSingleLine = true
            setOnEditorActionListener { v, _, _ -> run(v.text.toString().trim()); true }
        }
        page.addView(field, Ui.lp().apply { topMargin = Ui.dp(this@SearchActivity, 4) })
        results = Ui.column(this)
        page.addView(results, Ui.lp())
        field.text.toString().trim().takeIf { it.isNotEmpty() }?.let(::run) ?: field.requestFocus()
    }

    private fun fold(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()

    private fun run(query: String) {
        if (query.isEmpty()) return
        job?.cancel()
        results.removeAllViews()
        val words = fold(query).split(Regex("\\s+")).filter { it.isNotBlank() }
        fun matches(text: String) = fold(text).let { t -> words.all { it in t } }
        val c = this

        // On the phone: instant.
        val projects = ProjectStore(c).list()
        val convs = ConversationStore(c).list().mapNotNull { conv ->
            val inTitle = matches(conv.title)
            val hit = conv.messages.firstOrNull { matches(it.content) }
            if (!inTitle && hit == null) null else Triple(conv, inTitle, hit)
        }
        section(R.string.airanis_conversations, convs.take(30).map { (conv, _, hit) ->
            val where = projects.firstOrNull { it.id == conv.projectId }?.name
            Ui.listRow(c, conv.title.ifBlank { getString(R.string.airanis_new_chat) },
                listOfNotNull(where, hit?.content?.let { excerpt(it, words) } ?: DateUtils.getRelativeTimeSpanString(conv.updatedAt).toString())
                    .joinToString(" · ")) { ChatActivity.open(c, conversationId = conv.id) }
        })
        section(R.string.airanis_projects, projects.filter { matches(it.name) || matches(it.instructions) }.map { p ->
            projectRow(c, p, p.instructions.take(80)) { ProjectActivity.open(c, p.id) }
        })
        val docs = LibraryStore(c).everything()
        section(R.string.airanis_library, docs.filter { matches(it.name) }.map { d ->
            Ui.listRow(c, d.name, projects.firstOrNull { it.id == d.projectId }?.name ?: getString(R.string.airanis_library_general)) { LibraryActivity.open(c, d.projectId) }
        })

        // On the server: memories and passages by meaning, emails.
        if (!Auth(c).isSignedIn) return
        val pending = Ui.text(c, getString(R.string.airanis_searching), Ui.T.SMALL, Ui.muted(c)).apply { setPadding(Ui.dp(c, 6), Ui.dp(c, 16), 0, 0) }
        results.addView(pending)
        job = lifecycleScope.launch(Dispatchers.IO) {
            val places = listOf(Airanis.config.memoryName to getString(R.string.airanis_chat_defaults)) +
                projects.filter { !it.archived }.take(15).map { it.memoryName to it.name }
            val found = places.map { (memory, label) ->
                async { runCatching { MemoryApi.search(memory, query, 4) }.getOrNull().orEmpty().map { Triple(memory, label, it) } }
            }.awaitAll().flatten()
            val mails = runCatching { EmailApi.messages() }.getOrNull().orEmpty().filter { matches(it.subject) || matches(it.sender) }
            withContext(Dispatchers.Main) {
                results.removeView(pending)
                val passages = found.filter { it.third.kind == "bulk" }
                val memories = found.filter { it.third.kind !in setOf("bulk", "signature") }
                section(R.string.airanis_in_documents, passages.take(12).map { (_, label, m) ->
                    val doc = docs.firstOrNull { "doc-${it.id}" == m.group }
                    Ui.listRow(c, m.title.ifBlank { doc?.name ?: label }, excerpt(m.text, words)) { LibraryActivity.open(c, doc?.projectId) }
                })
                section(R.string.airanis_memories, memories.take(12).map { (memory, label, m) ->
                    Ui.listRow(c, m.text, label) { MemoryActivity.open(c, memory, label) }
                })
                section(R.string.airanis_email, mails.take(20).map { m ->
                    Ui.listRow(c, m.subject.ifBlank { getString(R.string.airanis_no_subject) }, m.sender) {
                        if (m.conversationId.isNotBlank()) ChatActivity.open(c, conversationId = m.conversationId)
                        else startActivity(Intent(c, EmailActivity::class.java))
                    }
                })
                if (results.childCount == 0) results.addView(Ui.text(c, getString(R.string.airanis_no_results), Ui.T.SMALL, Ui.muted(c)).apply { setPadding(Ui.dp(c, 6), Ui.dp(c, 16), 0, 0) })
            }
        }
    }

    /** A short piece of [text] around the first word searched. */
    private fun excerpt(text: String, words: List<String>): String {
        val flat = text.replace(Regex("\\s+"), " ")
        val at = words.firstOrNull()?.let { fold(flat).indexOf(it) } ?: -1
        val start = (at - 40).coerceAtLeast(0)
        return (if (start > 0) "…" else "") + flat.substring(start, minOf(flat.length, start + 140))
    }

    private fun section(title: Int, rows: List<View>) {
        if (rows.isEmpty()) return
        results.addView(Ui.section(this, getString(title)))
        results.addView(Ui.group(this, *rows.toTypedArray()), Ui.lp())
    }

    companion object {
        const val EXTRA_QUERY = "query"
        fun open(a: Activity, query: String = "") = a.startActivity(Intent(a, SearchActivity::class.java).putExtra(EXTRA_QUERY, query))
    }
}
