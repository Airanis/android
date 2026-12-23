package org.airanis.core.ui

import android.content.Context
import android.view.Gravity
import androidx.appcompat.app.AlertDialog
import org.json.JSONObject

/**
 * The small form of an action (a mini-app's buttons, the recorder's): its fields asked in a dialog, then [done] with the
 * arguments ([args] completed by what was typed or chosen). No field: [done] at once.
 *
 *     fields: [{"param": str, "label": str, "hint": str, "lines": int, "choices": [str], "value": str}]
 *
 * A field with "choices" (strings, or {"label", "value"}) is a row of chips (one chosen, "value" or the first); otherwise a text field ("lines" > 1:
 * several lines). An empty answer is left out.
 */
object Forms {
    fun ask(c: Context, title: String, fields: List<JSONObject>, args: JSONObject, done: (JSONObject) -> Unit) {
        if (fields.isEmpty()) { done(args); return }
        val values = mutableListOf<Pair<JSONObject, () -> Any?>>()
        val form = Ui.column(c).apply {
            setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0)
            fields.forEach { f ->
                f.optString("label").takeIf { it.isNotBlank() }?.let {
                    addView(Ui.text(c, it, Ui.T.SMALL, Ui.muted(c)).apply { setPadding(Ui.dp(c, 4), Ui.dp(c, 10), 0, Ui.dp(c, 4)) })
                }
                // A choice is a string, or {"label", "value"} (shown / sent; a value may be any JSON: a list…).
                val choices = f.optJSONArray("choices")?.let { ch -> (0 until ch.length()).map { i ->
                    ch.optJSONObject(i)?.let { o -> o.optString("label") to o.opt("value") } ?: (ch.optString(i) to ch.optString(i))
                } }.orEmpty()
                if (choices.isNotEmpty()) {
                    var chosen = choices.indexOfFirst { it.second.toString() == f.optString("value") || it.first == f.optString("value") }.coerceAtLeast(0)
                    val row = FlowLayout(c)
                    fun draw() {
                        row.removeAllViews()
                        choices.forEachIndexed { i, (label, _) -> row.addView(Ui.chip(c, label, i == chosen) { chosen = i; draw() }) }
                    }
                    draw()
                    addView(row, Ui.lp())
                    values += f to { choices[chosen].second }
                } else {
                    val lines = f.optInt("lines", 1).coerceIn(1, 12)
                    val edit = Ui.field(c, f.optString("hint"), f.optString("value")).apply {
                        if (lines > 1) { minLines = lines; gravity = Gravity.TOP or Gravity.START
                            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES }
                    }
                    addView(edit, Ui.lp())
                    values += f to { edit.text.toString().trim().takeIf { it.isNotEmpty() } }
                }
            }
        }
        AlertDialog.Builder(c)
            .setTitle(title)
            .setView(android.widget.ScrollView(c).apply { addView(form) })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                values.forEach { (f, value) -> value()?.let { args.put(f.optString("param"), it) } }
                done(args)
            }
            .show()
    }
}
