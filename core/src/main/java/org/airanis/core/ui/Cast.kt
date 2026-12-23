package org.airanis.core.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.LineBackgroundSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import androidx.core.graphics.ColorUtils
import org.airanis.core.R

/**
 * Characters added to a mini-app's chat (its config says "cast": true): the person describes them in a few lines (who
 * they are, what they do, what is kept secret from whom), kept with the conversation as "cast_text" in its "miniapp"
 * and added to the model's instructions (or sent to the chat's responder tool as "cast"). Each of their lines comes in
 * a paragraph of its own starting with "[Name]", drawn here in a box lightly tinted by the name, the name above.
 */
object Cast {
    private val MARK = Regex("^\\s*(?:\\*\\*)?\\[([^\\]\\n]{1,40})\\](?:\\*\\*)?\\s*[:—–-]?\\s*")

    /** The model's instructions for the characters described by the person; empty without any. */
    fun instructions(c: Context, cast: String): String =
        if (cast.isBlank()) "" else c.getString(R.string.airanis_cast_instructions, cast.trim())

    /** For reading aloud: « [Marc] Bonsoir » becomes « Marc : Bonsoir ». */
    fun spoken(s: String): String = s.replace(Regex("(?m)^\\s*\\[([^\\]\\n]{1,40})\\]\\s*[:—–-]?\\s*"), "$1 : ")

    /** The answer once rendered: each paragraph starting with "[Name]" in its tinted box, the name on a line of its own. */
    fun apply(c: Context, rendered: Spanned): Spanned {
        val text = rendered.toString()
        if (!text.contains('[')) return rendered
        // Paragraphs: runs of non-blank lines, a new one at each "[Name]" (in case the model left no blank line).
        val paragraphs = mutableListOf<IntRange>()
        var start = -1
        var i = 0
        while (i <= text.length) {
            val end = text.indexOf('\n', i).let { if (it < 0) text.length else it }
            val line = text.substring(i, end)
            val blank = line.isBlank()
            if (start >= 0 && !blank && MARK.find(line) != null) { paragraphs += start until i - 1; start = -1 }
            if (!blank && start < 0) start = i
            if (blank && start >= 0) { paragraphs += start until i - 1; start = -1 }
            if (end >= text.length) { if (start >= 0) paragraphs += start until text.length; break }
            i = end + 1
        }
        val out = SpannableStringBuilder(rendered)
        val dark = ColorUtils.calculateLuminance(Ui.bg(c)) < 0.4
        for (p in paragraphs.asReversed()) {
            val m = MARK.find(text.substring(p.first, p.last + 1)) ?: continue
            val name = m.groupValues[1].trim()
            if (name.isEmpty()) continue
            val hue = ((name.lowercase().hashCode() % 360) + 360) % 360
            val tint = Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.55f, if (dark) 0.85f else 0.75f))
            val fill = ColorUtils.blendARGB(Ui.surface(c), tint, if (dark) 0.16f else 0.12f)
            val ink = ColorUtils.blendARGB(Ui.fg(c), tint, 0.65f)
            val label = "$name\n"
            out.replace(p.first, p.first + m.value.length, label)
            val end = p.last + 1 - m.value.length + label.length
            out.setSpan(StyleSpan(Typeface.BOLD), p.first, p.first + name.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.setSpan(RelativeSizeSpan(0.85f), p.first, p.first + name.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.setSpan(ForegroundColorSpan(ink), p.first, p.first + name.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            out.setSpan(Box(fill, Ui.dp(c, 12), Ui.dp(c, 12).toFloat()), p.first, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return out
    }

    /** A paragraph's box: rounded at its first and last lines, the text moved in from its left edge. */
    private class Box(val fill: Int, val pad: Int, val radius: Float) : LineBackgroundSpan, LeadingMarginSpan {
        override fun getLeadingMargin(first: Boolean) = pad
        override fun drawLeadingMargin(c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int,
                                       text: CharSequence, start: Int, end: Int, first: Boolean, layout: Layout?) {}

        override fun drawBackground(canvas: Canvas, paint: Paint, left: Int, right: Int, top: Int, baseline: Int, bottom: Int,
                                    text: CharSequence, start: Int, end: Int, lineNumber: Int) {
            val sp = text as? Spanned ?: return
            val first = start <= sp.getSpanStart(this)
            val last = end >= sp.getSpanEnd(this)
            val r = RectF(left.toFloat(), top - if (first) pad / 2f else 0f, right.toFloat(), bottom + if (last) pad / 2f else 0f)
            val a = if (first) radius else 0f
            val b = if (last) radius else 0f
            val path = Path().apply { addRoundRect(r, floatArrayOf(a, a, a, a, b, b, b, b), Path.Direction.CW) }
            val old = paint.color
            paint.color = fill
            canvas.drawPath(path, paint)
            paint.color = old
        }
    }
}
