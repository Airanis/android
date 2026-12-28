package org.airanis.core.ui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import io.noties.markwon.Markwon
import io.noties.markwon.ext.tables.TablePlugin
import org.airanis.core.Creation
import org.airanis.core.Message
import org.airanis.core.R

/**
 * Messages of a conversation: the user's in a bubble on the right, answers as Markdown across the width, with Copy
 * and (the last one) Regenerate buttons under them.
 */
class MessageAdapter(
    private val onLongPress: (position: Int) -> Unit,
    private val onCopy: (position: Int) -> Unit = {},
    private val onRegenerate: (position: Int) -> Unit = {},
    private val onSent: (position: Int) -> Unit = {},   // what left for the API (local mode), shown anonymized
    private val onOpen: (Creation) -> Unit = {},
    private val thumbnail: (Creation, ImageView) -> Unit = { _, _ -> },
    private val onPlay: (Creation) -> Unit = {},
    private val onPrompt: (String) -> Unit = {},   // a widget's item asks to send this (put in the composer)
    private val onVersion: (position: Int, step: Int) -> Unit = { _, _ -> },   // another version of the last answer
    private val onKeep: (Creation) -> Unit = {},   // a long press on a creation: save it on the phone, open it elsewhere…
    private val onMedia: (String) -> Unit = {},    // a picture or a video the user attached (a path on the phone)
    private val onDocument: (position: Int) -> Unit = {},   // the documents the user attached to this message
    private val onChoose: (Creation) -> Unit = {},  // the picture of a series to keep in the answer
) : RecyclerView.Adapter<MessageAdapter.Holder>() {
    var playing: String = ""                  // id of the sound being played (its button shows Stop)
    var messages: List<Message> = emptyList()
    var status: String = ""                   // shown under an answer being written ("Thinking…")
    var busy: Boolean = false                 // an answer is being written: no buttons under it
    var regenerable: Boolean = true           // false in a chat led by a tool (its answers are not the model's)
    var cast: Boolean = false                 // a chat with added characters: their "[Name]" paragraphs in boxes (Cast)
    var author: (Message) -> String? = { null }   // who wrote a message, when it is someone else (a shared conversation)
    var inert: Boolean = false                // results shown without what they open: several people write here (Sharing)
    private var markwon: Markwon? = null

    companion object {
        const val TEXT_ONLY = "text"
        private val DOCUMENT = Regex("<document name=\"([^\"]*)\"[^>]*>\\n?([\\s\\S]*?)\\n?</document>")

        /** The documents attached to a message: name and text. */
        fun documents(m: Message): List<Pair<String, String>> = DOCUMENT.findAll(m.documents).map { it.groupValues[1] to it.groupValues[2] }.toList()

        /** A square picture with rounded corners; a video gets a play mark over its frame. [fill] sets the picture. */
        fun mediaTile(c: android.content.Context, size: Int, video: Boolean, fill: (ImageView) -> Unit): FrameLayout = FrameLayout(c).apply {
            background = Ui.round(Ui.surface2(c), 14f, c); clipToOutline = true
            addView(ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; fill(this) }, FrameLayout.LayoutParams(-1, -1))
            if (video) addView(ImageView(c).apply {
                setImageResource(R.drawable.airanis_ic_play); setColorFilter(0xFFFFFFFF.toInt())
                background = Ui.oval(0x99000000.toInt()); val p = Ui.dp(c, 6); setPadding(p, p, p, p)
            }, FrameLayout.LayoutParams(minOf(Ui.dp(c, 40), size / 2), minOf(Ui.dp(c, 40), size / 2), Gravity.CENTER))
        }
    }

    class Holder(val frame: FrameLayout, val text: TextView, val actions: LinearLayout? = null, val regenerate: View? = null,
                 val made: LinearLayout? = null, val tools: TextView? = null, val image: ImageView? = null,
                 val versions: TextView? = null, val media: LinearLayout? = null, val sent: View? = null, val name: TextView? = null) : RecyclerView.ViewHolder(frame)

    override fun getItemCount() = messages.size

    override fun getItemViewType(position: Int) = if (messages[position].role != "user") 1 else if (author(messages[position]) != null) 2 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val c = parent.context
        val text = Ui.text(c, "", Ui.T.BODY).apply { setTextIsSelectable(false); setLineSpacing(0f, 1.25f) }
        val frame = FrameLayout(c).apply {
            layoutParams = RecyclerView.LayoutParams(-1, -2)
            setPadding(Ui.dp(c, 16), Ui.dp(c, 6), Ui.dp(c, 16), Ui.dp(c, 6))
        }
        Tv.focusable(frame)                  // a TV: the remote goes from message to message, the list follows
        if (viewType != 1) {
            // One's own on the right; someone else's on the left, under their name.
            val other = viewType == 2
            val side = if (other) Gravity.START else Gravity.END
            val name = if (other) Ui.text(c, "", Ui.T.CAPTION, Ui.muted(c), 1).apply { typeface = Ui.sansMedium(c); setPadding(Ui.dp(c, 14), 0, Ui.dp(c, 14), Ui.dp(c, 3)) } else null
            text.background = Ui.round(if (other) Ui.surface2(c) else Ui.userBubble(c), 20f, c)
            text.setPadding(Ui.dp(c, 14), Ui.dp(c, 10), Ui.dp(c, 14), Ui.dp(c, 10))
            // Pictures and videos attached, above the bubble, at its right.
            val media = Ui.row(c).apply { gravity = side }
            frame.addView(Ui.column(c).apply {
                gravity = side
                if (name != null) addView(name, LinearLayout.LayoutParams(-2, -2))
                addView(android.widget.HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(media) },
                    LinearLayout.LayoutParams(-2, -2).apply { gravity = side })
                addView(text, LinearLayout.LayoutParams(-2, -2).apply { gravity = side })
            }, FrameLayout.LayoutParams(-1, -2, side).apply { if (other) marginEnd = Ui.dp(c, 48) else marginStart = Ui.dp(c, 48) })
            return Holder(frame, text, media = media, name = name)
        } else {
            lateinit var copy: View
            lateinit var again: View
            lateinit var sent: View
            // The tools used for the answer: a small key and their number (red when one failed); a touch lists them.
            val tools = Ui.text(c, "", Ui.T.SMALL, Ui.muted(c)).apply {
                gravity = Gravity.CENTER_VERTICAL
                compoundDrawablePadding = Ui.dp(c, 4)
                setPadding(Ui.dp(c, 8), 0, Ui.dp(c, 8), 0)
                background = Ui.pressable(c, Ui.oval(0))
            }
            // Several versions of the answer: « ‹ 2/3 › », a touch on a side or a swipe on the answer changes it.
            val versions = Ui.text(c, "", Ui.T.SMALL, Ui.muted(c)).apply {
                gravity = Gravity.CENTER
                setPadding(Ui.dp(c, 10), 0, Ui.dp(c, 10), 0)
                background = Ui.round(Ui.surface2(c), 14f, c)
                visibility = View.GONE
            }
            val actions = Ui.row(c).apply {
                setPadding(0, Ui.dp(c, 2), 0, 0)
                addView(versions, LinearLayout.LayoutParams(-2, Ui.dp(c, 28)).apply { marginEnd = Ui.dp(c, 6); gravity = Gravity.CENTER_VERTICAL })
                copy = small(c, R.drawable.airanis_ic_copy, c.getString(R.string.airanis_copy)); addView(copy)
                again = small(c, R.drawable.airanis_ic_refresh, c.getString(R.string.airanis_regenerate)); addView(again)
                sent = small(c, R.drawable.airanis_ic_lock, c.getString(R.string.airanis_sent_title)); addView(sent)
                addView(tools, LinearLayout.LayoutParams(-2, Ui.dp(c, 36)))
            }
            val made = Ui.column(c)
            // A picture above the answer (Message.image: a chat's greeting, such as a character's portrait).
            val image = ImageView(c).apply {
                adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER
                background = Ui.round(Ui.surface2(c), 12f, c); clipToOutline = true; visibility = View.GONE
            }
            frame.addView(Ui.column(c).apply {
                addView(image, LinearLayout.LayoutParams(-2, Ui.dp(c, 260)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = Ui.dp(c, 10) })
                addView(text, Ui.lp()); addView(made, Ui.lp()); addView(actions, Ui.lp(-2))
            }, FrameLayout.LayoutParams(-1, -2))
            return Holder(frame, text, actions, again, made, tools, image, versions, sent = sent).also { h ->
                copy.setOnClickListener { onCopy(h.bindingAdapterPosition) }
                sent.setOnClickListener { onSent(h.bindingAdapterPosition) }
                again.setOnClickListener { onRegenerate(h.bindingAdapterPosition) }
                var downX = 0f
                versions.setOnTouchListener { v, e ->
                    if (e.action == android.view.MotionEvent.ACTION_DOWN) downX = e.x
                    if (e.action == android.view.MotionEvent.ACTION_UP) { v.performClick(); onVersion(h.bindingAdapterPosition, if (downX < v.width / 2f) -1 else 1) }
                    true
                }
                val swipe = android.view.GestureDetector(c, object : android.view.GestureDetector.SimpleOnGestureListener() {
                    override fun onFling(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, vx: Float, vy: Float): Boolean {
                        val dx = e2.x - (e1?.x ?: e2.x)
                        if (versions.visibility != View.VISIBLE || kotlin.math.abs(dx) < Ui.dp(c, 60) || kotlin.math.abs(vx) < kotlin.math.abs(vy) * 1.5f) return false
                        onVersion(h.bindingAdapterPosition, if (dx < 0) 1 else -1); return true
                    }
                })
                text.setOnTouchListener { _, e -> swipe.onTouchEvent(e); false }
            }
        }
        return Holder(frame, text)
    }

    /** A piece of the answer being written: only its text changes (no widget, picture or file built again). */
    override fun onBindViewHolder(holder: Holder, position: Int, payloads: MutableList<Any>) {
        val m = messages.getOrNull(position)
        if (m == null || m.role == "user" || payloads.isEmpty() || payloads.any { it != TEXT_ONLY }) {
            onBindViewHolder(holder, position); return
        }
        val c = holder.text.context
        val md = markwon ?: Markwon.builder(c).usePlugin(TablePlugin.create(c)).build().also { markwon = it }
        val last = position == messages.size - 1
        if (m.content.isEmpty() && last && status.isNotEmpty()) holder.text.text = status
        else if (holder.text.tag != m.content) markdown(md, holder.text, m.content)
        holder.text.tag = m.content
        holder.text.setTextColor(if (m.failed || (m.content.isEmpty() && status.isNotEmpty())) Ui.muted(c) else Ui.fg(c))
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val m = messages[position]
        holder.text.tag = null
        holder.name?.text = author(m).orEmpty()
        val c = holder.text.context
        val md = markwon ?: Markwon.builder(c).usePlugin(TablePlugin.create(c)).build().also { markwon = it }
        val last = position == messages.size - 1
        val shown = holder.media?.let { userMedia(it, m) } ?: false
        when {
            m.role == "user" -> holder.text.text = listOfNotNull(
                m.content.ifBlank { null },
                m.files.filter { !(shown && (org.airanis.core.ChatMedia.isVideo(it) || org.airanis.core.ChatMedia.isAudio(it))) }.takeIf { it.isNotEmpty() }?.joinToString("\n") { "[$it]" },
                if (!shown && m.images.isNotEmpty() && m.files.isEmpty()) c.resources.getQuantityString(org.airanis.core.R.plurals.airanis_images, m.images.size, m.images.size) else null,
                if (m.queued) c.getString(org.airanis.core.R.string.airanis_queued) else null,
            ).joinToString("\n")
            m.content.isEmpty() && last && status.isNotEmpty() -> holder.text.text = status
            else -> markdown(md, holder.text, if (m.local && m.content.isNotEmpty()) m.content + "\n\n*" + c.getString(org.airanis.core.R.string.airanis_local_answer) + "*" else m.content)
        }
        holder.text.setTextColor(if (m.failed || m.queued || (m.content.isEmpty() && status.isNotEmpty())) Ui.muted(c) else Ui.fg(c))
        holder.frame.setOnLongClickListener { onLongPress(holder.bindingAdapterPosition); true }
        holder.text.setOnLongClickListener { onLongPress(holder.bindingAdapterPosition); true }
        if (m.role == "user" && documents(m).isNotEmpty()) holder.text.setOnClickListener { onDocument(holder.bindingAdapterPosition) }
        else { holder.text.setOnClickListener(null); holder.text.isClickable = false }
        holder.text.visibility = if (m.role == "user" && holder.text.text.isEmpty()) View.GONE else View.VISIBLE
        holder.actions?.visibility = if (m.content.isBlank() || (last && busy)) View.GONE else View.VISIBLE
        // Nothing to answer again before the person has written (a greeting).
        holder.regenerate?.visibility = if (regenerable && last && !busy && messages.take(position).any { it.role == "user" }) View.VISIBLE else View.GONE
        holder.sent?.visibility = if (m.sent.isBlank()) View.GONE else View.VISIBLE
        holder.versions?.let { v ->
            val on = last && !busy && m.versions.size > 1
            v.visibility = if (on) View.VISIBLE else View.GONE
            v.text = "‹  ${m.version + 1}/${m.versions.size}  ›"
            v.contentDescription = c.getString(R.string.airanis_versions, m.version + 1, m.versions.size)
        }
        holder.image?.let { v ->
            v.visibility = if (m.image.isBlank()) View.GONE else View.VISIBLE
            if (m.image.isNotBlank()) RemoteImages.load(v, m.image, Ui.dp(c, 260)) else v.setImageDrawable(null)
            v.setOnClickListener(if (m.image.isBlank()) null else View.OnClickListener { RemoteImages.show(c, m.image) })
        }
        holder.tools?.let { v -> toolsUsed(v, m.tools) }
        holder.made?.let { box ->
            box.removeAllViews()
            m.widgets.forEach { w -> box.addView(Widgets.view(c, if (inert) org.airanis.core.Sharing.inert(w) else w, onPrompt), Ui.lp().apply { topMargin = Ui.dp(c, 8) }) }
            Creation.grouped(m.creations).forEach { g ->
                box.addView(if (g.size > 1) series(c, g, choice = !busy && !inert) else made(c, g[0]), Ui.lp().apply { topMargin = Ui.dp(c, 8) })
            }
        }
    }

    /** The pictures and videos of a user's message still on this phone; true when there are some. */
    private fun userMedia(row: LinearLayout, m: Message): Boolean {
        val c = row.context
        row.removeAllViews()
        val all = m.media.filter { java.io.File(it).exists() }
        val sounds = all.filter { org.airanis.core.ChatMedia.isAudio(it) }
        val paths = all - sounds.toSet()
        val size = Ui.dp(c, if (paths.size == 1) 200 else 128)
        val box = row.parent?.parent as? LinearLayout
        box?.findViewWithTag<View>("sounds")?.let { box.removeView(it) }
        if (sounds.isNotEmpty() && box != null) box.addView(Ui.column(c).apply {
            tag = "sounds"; gravity = Gravity.END
            sounds.forEach { path -> addView(soundRow(c, path), LinearLayout.LayoutParams(-2, -2).apply {
                gravity = Gravity.END; bottomMargin = Ui.dp(c, 6) }) }
        }, box.indexOfChild(row.parent as View) + 1, LinearLayout.LayoutParams(-1, -2))
        paths.forEach { path ->
            row.addView(mediaTile(c, size, org.airanis.core.ChatMedia.isVideo(path)) { RemoteImages.load(it, "file://$path", size) }.apply {
                contentDescription = c.getString(if (org.airanis.core.ChatMedia.isVideo(path)) R.string.airanis_video else R.string.airanis_image)
                setOnClickListener { onMedia(path) }
            }, LinearLayout.LayoutParams(size, size).apply { marginStart = Ui.dp(c, 6); bottomMargin = Ui.dp(c, 6) })
        }
        (row.parent as View).visibility = if (paths.isEmpty()) View.GONE else View.VISIBLE
        return all.isNotEmpty()
    }

    /** A sound the user attached: its name with a play button (a second touch stops it). */
    private fun soundRow(c: android.content.Context, path: String): View = Ui.row(c).apply {
        background = Ui.round(Ui.surface(c), 14f, c, Ui.line(c))
        setPadding(Ui.dp(c, 10), Ui.dp(c, 6), Ui.dp(c, 14), Ui.dp(c, 6))
        val on = playing == path
        addView(ImageView(c).apply {
            setImageResource(if (on) R.drawable.airanis_ic_stop else R.drawable.airanis_ic_play)
            setColorFilter(Ui.accent(c))
            contentDescription = c.getString(if (on) R.string.airanis_stop else R.string.airanis_play)
        }, LinearLayout.LayoutParams(Ui.dp(c, 28), Ui.dp(c, 28)))
        addView(Ui.text(c, org.airanis.core.ChatMedia.displayName(path), Ui.T.BODY, Ui.accent(c), 1).apply {
            setPadding(Ui.dp(c, 8), 0, 0, 0) })
        setOnClickListener { onMedia(path) }
    }

    private fun markdown(md: Markwon, v: TextView, s: String) {
        if (cast) md.setParsedMarkdown(v, Cast.apply(v.context, md.toMarkdown(s))) else md.setMarkdown(v, s)
    }

    private fun toolsUsed(v: TextView, calls: List<org.airanis.core.ToolCall>) {
        v.visibility = if (calls.isEmpty()) View.GONE else View.VISIBLE
        if (calls.isEmpty()) return
        val c = v.context
        val failed = calls.count { !it.ok }
        val color = if (failed > 0) Ui.danger(c) else Ui.muted(c)
        val icon = androidx.core.content.ContextCompat.getDrawable(c, R.drawable.airanis_ic_tool)?.mutate()?.apply {
            setBounds(0, 0, Ui.dp(c, 14), Ui.dp(c, 14)); setTint(color)
        }
        v.setCompoundDrawablesRelative(icon, null, null, null)
        v.text = if (failed > 0) "${calls.size} · $failed !" else "${calls.size}"
        v.setTextColor(color)
        v.contentDescription = c.resources.getQuantityString(R.plurals.airanis_tools_used, calls.size, calls.size)
        v.setOnClickListener { toolsDialog(c, calls) }
    }

    /** Each call: group · tool and whether it worked; a touch shows what was sent and what came back. */
    private fun toolsDialog(c: android.content.Context, calls: List<org.airanis.core.ToolCall>) {
        val list = Ui.column(c).apply { setPadding(Ui.dp(c, 18), Ui.dp(c, 8), Ui.dp(c, 18), Ui.dp(c, 8)) }
        calls.forEach { call ->
            val detail = Ui.text(c, c.getString(R.string.airanis_tool_call_detail, call.arguments.ifBlank { "{}" },
                call.result.ifBlank { "-" }), Ui.T.SMALL).apply {
                typeface = android.graphics.Typeface.MONOSPACE
                setTextIsSelectable(true)
                setPadding(Ui.dp(c, 6), Ui.dp(c, 2), Ui.dp(c, 6), Ui.dp(c, 12))
                visibility = View.GONE
            }
            list.addView(Ui.listRow(c, "${call.label} · ${call.tool}",
                c.getString(if (call.ok) R.string.airanis_tool_call_ok else R.string.airanis_tool_call_failed),
                if (call.ok) Ui.fg(c) else Ui.danger(c)) { detail.visibility = if (detail.visibility == View.VISIBLE) View.GONE else View.VISIBLE })
            list.addView(detail)
        }
        Popup(c).setTitle(R.string.airanis_tools_used_title)
            .setView(android.widget.ScrollView(c).apply { addView(list) })
            .setPositiveButton(android.R.string.ok, null).show()
    }

    private val places = mutableMapOf<String, Int>()   // where each slider was left, by series

    /** Pictures that differ by one setting only: one shown at a time, a slider under them. They are all there, one over
     *  the other: the slider asks nothing. [choice]: a button keeps the one shown. */
    private fun series(c: android.content.Context, all: List<Creation>, choice: Boolean): View = Ui.column(c).apply {
        val id = all[0].seriesId
        val name = all[0].series?.optString("name").orEmpty()
        var at = (places[id] ?: all.lastIndex).coerceIn(0, all.lastIndex)
        val pictures = all.map { made(c, it) }
        addView(FrameLayout(c).apply { pictures.forEach { addView(it, FrameLayout.LayoutParams(-1, -2)) } }, Ui.lp())
        val value = Ui.text(c, "", Ui.T.SMALL, Ui.muted(c))
        val bar = android.widget.SeekBar(c).apply {
            max = all.lastIndex
            progress = at
            contentDescription = name.ifBlank { c.getString(R.string.airanis_series_setting) }
        }
        fun draw() {
            val label = all[at].series?.optString("label").orEmpty()
            places[id] = at
            pictures.forEachIndexed { i, v -> v.visibility = if (i == at) View.VISIBLE else View.INVISIBLE }
            value.text = listOf(name, label).filter { it.isNotBlank() }.joinToString(" ")
            if (android.os.Build.VERSION.SDK_INT >= 30) bar.stateDescription = label
        }
        bar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: android.widget.SeekBar, to: Int, byPerson: Boolean) { at = to; draw() }
            override fun onStartTrackingTouch(s: android.widget.SeekBar) {}
            override fun onStopTrackingTouch(s: android.widget.SeekBar) {}
        })
        draw()
        addView(bar, LinearLayout.LayoutParams(-1, Ui.dp(c, 44)))
        addView(Ui.row(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(value, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = Ui.dp(c, 14) })
            if (choice) addView(Ui.button(c, c.getString(R.string.airanis_series_keep), primaryStyle = false) { onChoose(all[at]) }, LinearLayout.LayoutParams(-2, -2))
        }, Ui.lp())
    }

    /** A file under the answer: the picture itself for an image, else a line with its name; a touch opens it. */
    private fun made(c: android.content.Context, k: Creation): View = if (k.isImage) {
        ImageView(c).apply {
            adjustViewBounds = true
            maxHeight = Ui.dp(c, 320)
            scaleType = ImageView.ScaleType.FIT_START
            background = Ui.round(Ui.surface(c), 14f, c)
            minimumHeight = Ui.dp(c, 120)
            contentDescription = k.title
            clipToOutline = true
            setOnClickListener { onOpen(k) }
            setOnLongClickListener { onKeep(k); true }
            thumbnail(k, this)
        }
    } else if (k.type.startsWith("audio/") || k.type.startsWith("video/")) Ui.row(c).apply {
        // A sound made by a tool: played here, a long press opens it in another app. A video opens in the phone's player.
        background = Ui.round(Ui.surface(c), 14f, c, Ui.line(c))
        setPadding(Ui.dp(c, 10), Ui.dp(c, 6), Ui.dp(c, 14), Ui.dp(c, 6))
        val video = k.type.startsWith("video/")
        val on = !video && playing == k.id
        addView(ImageView(c).apply {
            setImageResource(if (on) R.drawable.airanis_ic_stop else R.drawable.airanis_ic_play)
            setColorFilter(Ui.accent(c))
            contentDescription = c.getString(if (on) R.string.airanis_stop else R.string.airanis_play)
        }, LinearLayout.LayoutParams(Ui.dp(c, 28), Ui.dp(c, 28)))
        addView(Ui.text(c, k.title.ifBlank { k.filename }, Ui.T.BODY, Ui.accent(c)).apply { setPadding(Ui.dp(c, 8), 0, 0, 0) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        setOnClickListener { if (video) onOpen(k) else onPlay(k) }
        setOnLongClickListener { onKeep(k); true }
    } else Ui.text(c, k.title.ifBlank { k.filename }, Ui.T.BODY, Ui.accent(c)).apply {
        background = Ui.round(Ui.surface(c), 14f, c, Ui.line(c))
        setPadding(Ui.dp(c, 14), Ui.dp(c, 10), Ui.dp(c, 14), Ui.dp(c, 10))
        setOnClickListener { onOpen(k) }
        setOnLongClickListener { onKeep(k); true }
    }

    private fun small(c: android.content.Context, icon: Int, label: String): View = FrameLayout(c).apply {
        contentDescription = label
        background = Ui.pressable(c, Ui.oval(0))
        addView(ImageView(c).apply { setImageResource(icon); setColorFilter(Ui.muted(c)) },
            FrameLayout.LayoutParams(Ui.dp(c, 18), Ui.dp(c, 18), Gravity.CENTER))
        layoutParams = LinearLayout.LayoutParams(Ui.dp(c, 36), Ui.dp(c, 36))
        tooltipText = label
    }
}
