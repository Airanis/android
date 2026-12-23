package org.airanis.core.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.airanis.core.Outgoing
import org.airanis.core.R
import org.airanis.core.SentRequest
import java.text.DateFormat
import java.util.Date

/**
 * What left for a third-party API: the person's message as the API read it, what was hidden in it, then the rest of
 * the request (documents, earlier messages, instructions, tools), folded until touched.
 */
object SentSheet {
    fun show(a: Activity, sent: SentRequest, subtitle: String = sent.header.ifBlank { sent.to }): BottomSheetDialog =
        Sheet.open(a, a.getString(R.string.airanis_sent_title), subtitle) {
            sent.anonymized?.let { addView(status(a, it, sent.hidden), Ui.lp(-2).apply { topMargin = Ui.dp(a, 14) }) }

            val plain = sent.turns.none { it.kind == "user" }
            addView(Ui.section(a, a.getString(if (plain) R.string.airanis_sent_text else R.string.airanis_sent_message)), Ui.lp())
            addView(Ui.column(a).apply {
                background = Ui.round(if (plain) Ui.surface(a) else Ui.userBubble(a), 22f, a)
                setPadding(Ui.dp(a, 16), Ui.dp(a, 14), Ui.dp(a, 16), Ui.dp(a, 14))
                if (sent.message.isNotBlank()) addView(body(a, marked(a, sent, sent.message), Ui.T.BODY), Ui.lp())
                if (sent.images > 0) addView(Ui.text(a, a.resources.getQuantityString(R.plurals.airanis_sent_images, sent.images, sent.images),
                    Ui.T.SMALL, Ui.busy(a)).apply { if (sent.message.isNotBlank()) setPadding(0, Ui.dp(a, 8), 0, 0) }, Ui.lp())
            }, Ui.lp())

            val here = sent.tokens(sent.message).map { it.value }.distinct()
            val known = here.filter { it in sent.originals }
            if (known.isNotEmpty()) {
                addView(Ui.section(a, a.getString(R.string.airanis_sent_hidden)), Ui.lp())
                addView(Ui.group(a, *known.map { replaced(a, sent.originals.getValue(it), it) }.toTypedArray()), Ui.lp())
            }
            val elsewhere = sent.originals.size - known.size
            if (elsewhere > 0) addView(Ui.text(a, a.resources.getQuantityString(R.plurals.airanis_sent_elsewhere, elsewhere, elsewhere), Ui.T.SMALL, Ui.muted(a))
                .apply { setPadding(Ui.dp(a, 6), Ui.dp(a, 8), 0, 0) }, Ui.lp())

            val rest = buildList {
                if (sent.documents.isNotBlank()) add(fold(a, a.getString(R.string.airanis_sent_documents)) { marked(a, sent, sent.documents) })
                if (sent.earlier.isNotEmpty()) add(fold(a, a.getString(R.string.airanis_sent_earlier, sent.earlier.size)) { talk(a, sent, sent.earlier) })
                if (sent.toolTurns.isNotEmpty()) add(fold(a, a.getString(R.string.airanis_sent_tools_used)) { talk(a, sent, sent.toolTurns) })
                if (sent.instructions.isNotBlank()) add(fold(a, a.getString(R.string.airanis_sent_instructions)) { marked(a, sent, sent.instructions) })
                if (sent.tools.isNotEmpty()) add(fold(a, a.getString(R.string.airanis_sent_tools, sent.tools.size)) { toolList(sent) })
            }
            if (rest.isNotEmpty()) {
                addView(Ui.section(a, a.getString(R.string.airanis_sent_rest)), Ui.lp())
                addView(Ui.group(a, *rest.toTypedArray()), Ui.lp())
            }
            addView(Ui.button(a, a.getString(R.string.airanis_sent_copy), primaryStyle = false) {
                a.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText(a.getString(R.string.airanis_sent_title), sent.asText()))
            }, Ui.lp().apply { topMargin = Ui.dp(a, 20) })
        }

    /** The last requests, newest first; a touch opens one. */
    fun history(a: Activity, onCleared: () -> Unit): BottomSheetDialog {
        val all = Outgoing.entries(a)
        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        return Sheet.open(a, a.getString(R.string.airanis_local_outgoing),
            if (all.isEmpty()) a.getString(R.string.airanis_local_outgoing_none) else a.getString(R.string.airanis_local_outgoing_hint, all.size)) { dialog ->
            if (all.isEmpty()) return@open
            addView(Ui.group(a, *all.take(50).map { e ->
                val sent = SentRequest.of(e)
                val where = fmt.format(Date(e.optLong("at"))) + " · " + sent.to
                Ui.column(a).apply {
                    setPadding(Ui.dp(a, 16), Ui.dp(a, 12), Ui.dp(a, 16), Ui.dp(a, 12))
                    addView(Ui.text(a, sent.message.trim().replace(Regex("\\s+"), " ").take(200).ifBlank { sent.to }, Ui.T.BODY, lines = 2))
                    addView(Ui.text(a, where, Ui.T.SMALL, Ui.muted(a), 1).apply { setPadding(0, Ui.dp(a, 2), 0, 0) })
                    addView(Ui.text(a, statusText(a, sent.anonymized == true, sent.hidden), Ui.T.CAPTION, if (sent.anonymized == true) Ui.ok(a) else Ui.danger(a)))
                    background = Ui.ripple()
                    setOnClickListener { show(a, sent, where) }
                }
            }.toTypedArray()), Ui.lp().apply { topMargin = Ui.dp(a, 14) })
            addView(Ui.button(a, a.getString(R.string.airanis_local_outgoing_clear_all), primaryStyle = false) {
                Outgoing.clear(a); dialog.dismiss(); onCleared()
            }, Ui.lp().apply { topMargin = Ui.dp(a, 20) })
        }
    }

    private fun statusText(a: Activity, anonymized: Boolean, hidden: Int): String = when {
        !anonymized -> a.getString(R.string.airanis_sent_clear)
        hidden == 0 -> a.getString(R.string.airanis_sent_nothing_hidden)
        else -> a.resources.getQuantityString(R.plurals.airanis_sent_masked, hidden, hidden)
    }

    private fun status(a: Activity, anonymized: Boolean, hidden: Int): View {
        val color = if (anonymized) Ui.ok(a) else Ui.danger(a)
        return Ui.text(a, statusText(a, anonymized, hidden), Ui.T.LABEL, color).apply {
            setPadding(Ui.dp(a, 14), Ui.dp(a, 7), Ui.dp(a, 14), Ui.dp(a, 7))
            background = Ui.round(tint(color, 0x22), 50f, a)
        }
    }

    private fun tint(color: Int, alpha: Int) = (color and 0xFFFFFF) or (alpha shl 24)

    private fun body(a: Activity, s: CharSequence, t: Ui.T, color: Int = Ui.fg(a)): TextView = Ui.text(a, s, t, color).apply { setTextIsSelectable(true) }

    /** The tokens of [text] stand out: they are all the API saw of what was hidden. */
    private fun marked(a: Activity, sent: SentRequest, text: String): CharSequence = SpannableStringBuilder(text).also { out ->
        for (m in sent.tokens(text)) {
            val end = m.range.last + 1
            out.setSpan(BackgroundColorSpan(tint(Ui.accent(a), 0x66)), m.range.first, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.setSpan(StyleSpan(Typeface.BOLD), m.range.first, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** One hidden thing: what it is on the phone, what the API saw instead. */
    private fun replaced(a: Activity, original: String, token: String): View = Ui.row(a).apply {
        setPadding(Ui.dp(a, 16), Ui.dp(a, 12), Ui.dp(a, 16), Ui.dp(a, 12))
        addView(Ui.text(a, original, Ui.T.BODY, lines = 2), LinearLayout.LayoutParams(0, -2, 1f))
        addView(Ui.text(a, "→", Ui.T.BODY, Ui.muted(a)).apply { setPadding(Ui.dp(a, 10), 0, Ui.dp(a, 10), 0) })
        addView(Ui.text(a, token, Ui.T.LABEL).apply {
            setPadding(Ui.dp(a, 8), Ui.dp(a, 4), Ui.dp(a, 8), Ui.dp(a, 4))
            background = Ui.round(tint(Ui.accent(a), 0x66), 8f, a)
        })
        contentDescription = a.getString(R.string.airanis_sent_replaced, original, token)
    }

    private fun talk(a: Activity, sent: SentRequest, turns: List<SentRequest.Turn>): CharSequence = SpannableStringBuilder().also { out ->
        for (t in turns) {
            if (out.isNotEmpty()) out.append("\n\n")
            val start = out.length
            out.append(a.getString(when (t.kind) {
                "user" -> R.string.airanis_you
                "call" -> R.string.airanis_sent_call
                "result" -> R.string.airanis_sent_result
                else -> R.string.airanis_sent_assistant
            }))
            out.setSpan(ForegroundColorSpan(Ui.muted(a)), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.append("\n").append(marked(a, sent, t.text))
        }
    }

    private fun toolList(sent: SentRequest): CharSequence = SpannableStringBuilder().also { out ->
        for ((name, description) in sent.tools) {
            if (out.isNotEmpty()) out.append("\n\n")
            val start = out.length
            out.append(name)
            out.setSpan(StyleSpan(Typeface.BOLD), start, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.append("\n").append(description)
        }
    }

    /** A row that opens on a touch; its text is made only then. */
    private fun fold(a: Activity, title: String, text: () -> CharSequence): View = Ui.column(a).apply {
        val sign = Ui.text(a, "+", Ui.T.HEADLINE, Ui.muted(a)).apply { gravity = Gravity.CENTER }
        val holder = Ui.column(a).apply { visibility = View.GONE; setPadding(Ui.dp(a, 16), 0, Ui.dp(a, 16), Ui.dp(a, 14)) }
        val row = Ui.row(a).apply {
            setPadding(Ui.dp(a, 16), Ui.dp(a, 14), Ui.dp(a, 12), Ui.dp(a, 14))
            addView(Ui.text(a, title, Ui.T.BODY), LinearLayout.LayoutParams(0, -2, 1f))
            addView(sign, LinearLayout.LayoutParams(Ui.dp(a, 28), -2))
            background = Ui.ripple()
            tag = "fold"
        }
        fun describe(open: Boolean) { androidx.core.view.ViewCompat.setStateDescription(row, a.getString(if (open) R.string.airanis_sent_open else R.string.airanis_sent_closed)) }
        describe(false)
        row.setOnClickListener {
            val open = holder.visibility != View.VISIBLE
            if (holder.childCount == 0) holder.addView(body(a, text(), Ui.T.SMALL, Ui.fg(a)), Ui.lp())
            holder.visibility = if (open) View.VISIBLE else View.GONE
            sign.text = if (open) "–" else "+"
            describe(open)
        }
        addView(row, Ui.lp()); addView(holder, Ui.lp())
    }
}
