package org.airanis.core

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.tables.TablePlugin
import java.io.File
import java.text.DateFormat
import java.util.Date

/** A conversation as a Markdown file or an A4 PDF (the Markdown laid out by Markwon: titles, bold, lists, code,
 *  tables), shared through Android's share sheet. Pictures are named, not included; widgets keep their title. */
object ConversationExport {
    fun markdown(c: Context, conversation: Conversation): String {
        val me = c.getString(R.string.airanis_export_me)
        val assistant = c.getString(R.string.airanis_app_name)
        val now = DateFormat.getDateTimeInstance(DateFormat.LONG, DateFormat.SHORT).format(Date())
        val out = StringBuilder("# ${conversation.title.ifBlank { c.getString(R.string.airanis_new_chat) }}\n\n*")
            .append(c.getString(R.string.airanis_export_header, now, conversation.messages.size)).append("*\n\n")
        for (m in conversation.messages) {
            if (m.role != "user" && m.role != "assistant") continue
            out.append("### ").append(if (m.role == "user") me else assistant).append("\n\n")
            m.files.forEach { out.append("*[").append(c.getString(R.string.airanis_export_attached, it)).append("]*\n\n") }
            if (m.images.isNotEmpty()) out.append("*[").append(c.getString(R.string.airanis_export_picture)).append("]*\n\n")
            if (m.content.isNotBlank()) out.append(m.content.replace(Regex("""!\[([^\]]*)]\((?:data:|file:)[^)]*\)""")) { "*[${it.groupValues[1]}]*" }.trim()).append("\n\n")
            m.widgets.forEach { w -> out.append("*[").append(w.title.ifBlank { w.type }).append("]*\n\n") }
            m.creations.forEach { cr -> out.append("*[").append(c.getString(R.string.airanis_export_attached, cr.title.ifBlank { cr.filename })).append("]*\n\n") }
        }
        return out.toString().replace(Regex("\n{3,}"), "\n\n").trim() + "\n"
    }

    private fun file(c: Context, conversation: Conversation, ext: String): File {
        val dir = File(c.cacheDir, "airanis-exports").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val name = conversation.title.replace(Regex("""[\\/:*?"<>|]"""), "").trim().take(80).ifBlank { "conversation" }
        return File(dir, "$name.$ext")
    }

    fun writeMarkdown(c: Context, conversation: Conversation): File = file(c, conversation, "md").apply { writeText(markdown(c, conversation)) }

    /** A4 at 72 dpi (595 × 842 pt), 48 pt margins, dark text on white, the title and page number at the bottom. */
    fun writePdf(c: Context, conversation: Conversation): File {
        val markwon = Markwon.builder(c).usePlugin(TablePlugin.create(c)).usePlugin(object : AbstractMarkwonPlugin() {
            override fun configureTheme(builder: MarkwonTheme.Builder) {
                builder.linkColor(0xFF2F5BB7.toInt()).codeBackgroundColor(0xFFF2F2F0.toInt()).codeTextColor(0xFF1D1D1B.toInt())
                    .codeBlockBackgroundColor(0xFFF2F2F0.toInt()).blockQuoteColor(0xFFCCCCCC.toInt()).headingBreakHeight(0)
            }
        }).build()
        val spanned = markwon.toMarkdown(markdown(c, conversation))
        val width = 595; val height = 842; val margin = 48
        val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { color = 0xFF1D1D1B.toInt(); textSize = 10.5f }
        val layout = StaticLayout.Builder.obtain(spanned, 0, spanned.length, paint, width - 2 * margin)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.25f).build()
        val pdf = PdfDocument()
        var line = 0; var number = 1
        val usable = height - 2 * margin
        val footer = TextPaint(paint).apply { textSize = 8f; color = 0xFF8A8A8A.toInt() }
        while (line < layout.lineCount) {
            val top = layout.getLineTop(line)
            var last = line
            while (last + 1 < layout.lineCount && layout.getLineBottom(last + 1) - top <= usable) last++
            val page = pdf.startPage(PdfDocument.PageInfo.Builder(width, height, number).create())
            val canvas = page.canvas
            canvas.drawColor(Color.WHITE)
            canvas.save()
            canvas.clipRect(margin, margin, width - margin, margin + layout.getLineBottom(last) - top)
            canvas.translate(margin.toFloat(), (margin - top).toFloat())
            layout.draw(canvas)
            canvas.restore()
            canvas.drawText("${conversation.title.take(80)} · $number", margin.toFloat(), (height - margin / 2).toFloat(), footer)
            pdf.finishPage(page)
            line = last + 1; number++
        }
        val out = file(c, conversation, "pdf")
        out.outputStream().use { pdf.writeTo(it) }
        pdf.close()
        return out
    }

    fun share(c: Context, file: File, mime: String) {
        val uri = FileProvider.getUriForFile(c, "${c.packageName}.airanis.files", file)
        c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, file.nameWithoutExtension).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            c.getString(R.string.airanis_export)))
    }
}
