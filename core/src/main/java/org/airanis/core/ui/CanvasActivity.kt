package org.airanis.core.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.airanis.core.R

/**
 * A block of code (or any fenced block) of an answer, full screen: read, copy, change it here, then send it back to
 * the conversation (it goes into the message field, with a line saying it was changed), or keep it as an artifact
 * (ArtifactActivity: a page previewed, with versions, in Library › Creations).
 */
class CanvasActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val lang = intent.getStringExtra("lang").orEmpty()
        val original = intent.getStringExtra("code").orEmpty()
        val c = this
        lateinit var field: android.widget.EditText
        val page = Ui.scrollScreen(this, Ui.topBar(this, lang.ifBlank { getString(R.string.airanis_canvas) }, actions = listOf(
            Ui.Action(R.drawable.airanis_ic_copy, getString(R.string.airanis_copy)) {
                (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(lang, field.text))
                Notice.makeText(c, R.string.airanis_copied, Toast.LENGTH_SHORT).show()
            },
            // Kept as an artifact: a page shown as such, with its versions, found again in Library › Creations.
            Ui.Action(R.drawable.airanis_ic_archive, getString(R.string.airanis_artifact_keep)) {
                ArtifactActivity.keep(c, lang, field.text.toString()); finish()
            })))
        field = Ui.field(c, "", original).apply {
            typeface = Typeface.MONOSPACE; textSize = 13f; gravity = Gravity.TOP; minLines = 20
            setHorizontallyScrolling(true)
        }
        page.addView(HorizontalScrollView(c).apply { isFillViewport = true; addView(field) }, Ui.lp())
        page.addView(Ui.row(c).apply {
            setPadding(0, Ui.dp(c, 12), 0, 0)
            addView(Ui.button(c, getString(R.string.airanis_canvas_reset), false) { field.setText(original) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Ui.button(c, getString(R.string.airanis_canvas_send)) {
                val code = field.text.toString()
                val text = getString(R.string.airanis_canvas_message) + "\n\n```$lang\n${code.trimEnd()}\n```"
                setResult(Activity.RESULT_OK, Intent().putExtra("text", text))
                finish()
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(c, 10) })
        }, Ui.lp())
    }

    companion object {
        /** Fenced blocks of a message: (language, code). */
        fun blocks(text: String): List<Pair<String, String>> =
            Regex("(?s)```([\\w+#.-]*)[^\\n]*\\n(.*?)\\n?```").findAll(text).map { it.groupValues[1] to it.groupValues[2] }.toList()

        fun intent(c: Context, lang: String, code: String): Intent =
            Intent(c, CanvasActivity::class.java).putExtra("lang", lang).putExtra("code", code)
    }
}
