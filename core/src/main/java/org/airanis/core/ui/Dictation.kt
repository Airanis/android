package org.airanis.core.ui

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.MainScope
import org.airanis.core.AssistantSettings
import org.airanis.core.R
import org.json.JSONObject

/**
 * The "dictation" widget: pieces of text read aloud one at a time, with the voice the person chose in the app (the
 * assistant's, phone or server), at their own pace: a dictation, a spelling list, a poem to repeat.
 *
 *     {"segments": [{"say": str, "show": str}], "rate": 0.5–1.2 (times the person's speed), "repeat": bool,
 *      "done": str}
 *
 * "say" is what is spoken (with the punctuation said, "comma"), "show" what may be shown once it is read (blank:
 * nothing, as in a real dictation). "repeat": each piece is said twice. "done": the line shown at the end (send a
 * photo of the copy…). Previous, Again and Next move through the pieces; nothing goes to the server.
 */
object Dictation {
    fun view(c: Context, d: JSONObject): View {
        val arr = d.optJSONArray("segments")
        val segments = (0 until (arr?.length() ?: 0)).mapNotNull { arr?.optJSONObject(it) }
            .map { it.optString("say").ifBlank { it.optString("show") } to it.optString("show") }.filter { it.first.isNotBlank() }
        val rate = d.optDouble("rate", 1.0).toFloat().coerceIn(0.4f, 1.5f)
        val twice = d.optBoolean("repeat")
        val scope = (c as? LifecycleOwner)?.lifecycleScope ?: MainScope()
        var speaker: Speaker? = null
        var index = -1
        var reading = false

        val counter = Ui.text(c, "", Ui.T.HEADLINE).apply { gravity = Gravity.CENTER }
        val shown = Ui.text(c, "", Ui.T.BODY, Ui.muted(c)).apply { gravity = Gravity.CENTER; setPadding(0, Ui.dp(c, 6), 0, Ui.dp(c, 6)) }
        val end = Ui.text(c, d.optString("done"), Ui.T.SMALL).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        lateinit var start: android.widget.TextView

        fun voice(): Speaker = speaker ?: run {
            val s = AssistantSettings(c)
            val base = s.rate * rate
            (if (s.tts == AssistantSettings.SERVER) ServerSpeaker(c, scope, s.voice, base) else AndroidSpeaker(c, s.voice, base)).also { speaker = it }
        }

        fun paint() {
            counter.text = if (index < 0) c.getString(R.string.airanis_dictation_ready, segments.size)
                else c.getString(R.string.airanis_dictation_piece, index + 1, segments.size)
            shown.text = segments.getOrNull(index)?.second.orEmpty()
            start.text = c.getString(when { index < 0 -> R.string.airanis_dictation_start; index >= segments.size - 1 -> R.string.airanis_dictation_again_all; else -> R.string.airanis_dictation_next })
            end.visibility = if (index >= segments.size - 1 && end.text.isNotBlank()) View.VISIBLE else View.GONE
        }

        fun say(i: Int) {
            if (i !in segments.indices) return
            index = i
            paint()
            val s = voice()
            s.stop()
            reading = true
            val text = segments[i].first
            s.speak(text) { if (twice) s.speak(text) { reading = false } else reading = false }
        }

        start = Ui.button(c, c.getString(R.string.airanis_dictation_start)) {
            if (index >= segments.size - 1) { index = -1; say(0) } else say(index + 1)
        }
        val back = Ui.button(c, c.getString(R.string.airanis_dictation_previous), false) { say((index - 1).coerceAtLeast(0)) }
        val again = Ui.button(c, c.getString(R.string.airanis_dictation_repeat), false) { if (index >= 0) say(index) }
        return Ui.column(c).apply {
            addView(counter, Ui.lp())
            addView(shown, Ui.lp())
            addView(Ui.row(c).apply {
                addView(back, LinearLayout.LayoutParams(0, -2, 1f))
                addView(again, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(c, 8) })
            }, Ui.lp())
            addView(start, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
            addView(end, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
            paint()
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {}
                override fun onViewDetachedFromWindow(v: View) { speaker?.release(); speaker = null }
            })
        }
    }
}
