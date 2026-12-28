package org.airanis.core.ui

import android.content.Context
import android.content.ContextWrapper
import android.graphics.BitmapFactory
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.ChatMedia
import org.airanis.core.Files
import org.airanis.core.PictureCollections
import org.airanis.core.R
import org.airanis.core.Vault
import java.util.UUID

/**
 * Choosing several pictures of a grid a tool shows (Widgets): a long press on one, then a touch on each other. A bar at the
 * bottom of the screen says how many and what can be done with them: saved on the phone, sent to another app, put in the vault
 * or in a collection of the server. It goes away with the grid.
 */
internal class Picks private constructor(private val a: AppCompatActivity, grid: View) {
    private class One(val cell: View, val mark: View, val url: String, val name: String)

    private val all = mutableListOf<One>()
    private val chosen = linkedSetOf<One>()
    private var on = false
    private var busy = false
    private var bar: LinearLayout? = null
    private val back = object : OnBackPressedCallback(false) { override fun handleOnBackPressed() { if (!busy) end() } }

    init {
        a.onBackPressedDispatcher.addCallback(a, back)
        grid.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) { if (on) end() }
        })
    }

    /** [cell] shows the picture at [url], in [frame] where its mark goes. To call once its own touch is set: [touch]. */
    fun add(cell: View, frame: FrameLayout, url: String, title: String, touch: () -> Unit) {
        val mark = ImageView(a).apply {
            setImageResource(R.drawable.airanis_ic_check); setColorFilter(Ui.fg(a)); visibility = View.GONE
            background = Ui.round(Ui.surface(a), 14f, a, Ui.line(a)); Ui.dp(a, 4).let { setPadding(it, it, it, it) }
        }
        frame.addView(mark, FrameLayout.LayoutParams(Ui.dp(a, 28), Ui.dp(a, 28), Gravity.TOP or Gravity.END).apply { setMargins(0, Ui.dp(a, 6), Ui.dp(a, 6), 0) })
        val name = title.replace(Regex("[/\\\\:*?\"<>|\\p{Cntrl}]+"), " ").trim().take(60).ifBlank { "picture" }
        val one = One(cell, mark, url, "$name ${all.size + 1}")
        all += one
        cell.setOnClickListener { if (on) toggle(one) else touch() }
        cell.setOnLongClickListener { if (!busy) { if (!on) begin(); toggle(one) }; true }
    }

    private fun begin() { PictureCollections.open(a); on = true; back.isEnabled = true }
    private fun toggle(o: One) { if (busy) return; if (!chosen.remove(o)) chosen += o; draw() }
    private fun end() {
        on = false; chosen.clear(); back.isEnabled = false; marks()
        bar?.let { (it.parent as? FrameLayout)?.removeView(it) }; bar = null
    }

    private fun marks() = all.forEach { o ->
        val yes = o in chosen
        o.mark.visibility = if (yes) View.VISIBLE else View.GONE
        o.cell.alpha = if (on && !yes) 0.6f else 1f
        o.cell.isSelected = yes
    }

    private fun draw() {
        marks()
        val place = a.findViewById<FrameLayout>(android.R.id.content) ?: return
        val b = bar ?: Ui.column(a).apply {
            background = Ui.round(Ui.surface(a), 18f, a, Ui.line(a)); elevation = Ui.dp(a, 8).toFloat(); isClickable = true
            setPadding(Ui.dp(a, 10), Ui.dp(a, 8), Ui.dp(a, 10), Ui.dp(a, 8))
            val under = androidx.core.view.ViewCompat.getRootWindowInsets(place)
                ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.ime())?.bottom ?: 0
            place.addView(this, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(Ui.dp(a, 10), 0, Ui.dp(a, 10), Ui.dp(a, 10) + under) })
            bar = this
        }
        b.removeAllViews()
        val whole = chosen.size == all.size
        b.addView(Ui.row(a).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(Ui.iconButton(a, R.drawable.airanis_ic_close, a.getString(R.string.airanis_close), 36) { if (!busy) end() })
            addView(Ui.text(a, if (busy) a.getString(R.string.airanis_loading) else a.resources.getQuantityString(R.plurals.airanis_selected, chosen.size, chosen.size), Ui.T.LABEL, lines = 1)
                .apply { setPadding(Ui.dp(a, 12), 0, Ui.dp(a, 8), 0) }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(Ui.chip(a, a.getString(if (whole) R.string.airanis_select_none else R.string.airanis_select_all), false) {
                if (!busy) { chosen.clear(); if (!whole) chosen += all; draw() }
            })
        }, Ui.lp())
        if (busy || chosen.isEmpty()) return
        b.addView(Ui.row(a).apply {
            setPadding(0, Ui.dp(a, 6), 0, 0)
            fun act(icon: Int, label: String, run: () -> Unit) = addView(Ui.column(a).apply {
                gravity = Gravity.CENTER; background = Ui.ripple(); setPadding(0, Ui.dp(a, 8), 0, Ui.dp(a, 6))
                addView(ImageView(a).apply { setImageResource(icon); setColorFilter(Ui.fg(a)) }, LinearLayout.LayoutParams(Ui.dp(a, 22), Ui.dp(a, 22)))
                addView(Ui.text(a, label, Ui.T.CAPTION, Ui.fg(a), 1).apply { gravity = Gravity.CENTER }, Ui.lp())
                contentDescription = label
                setOnClickListener { run() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            act(R.drawable.airanis_ic_download, a.getString(R.string.airanis_select_save)) {
                each({ p -> check(ChatMedia.saveToPhone(a, p.name, p.mime, p.bytes)) }) { toast(a.getString(R.string.airanis_saved_in, a.getString(R.string.airanis_folder_download))) }
            }
            act(R.drawable.airanis_ic_send, a.getString(R.string.airanis_select_send)) {
                val out = mutableListOf<Pair<java.io.File, String>>()
                each({ p -> out += Files.cached(a, p.name, p.bytes, "airanis-library/${UUID.randomUUID()}") to p.mime }) {
                    if (out.size == 1) Files.share(a, out[0].first, out[0].second) else Files.shareAll(a, out)
                }
            }
            act(R.drawable.airanis_ic_lock, a.getString(R.string.airanis_vault)) { each({ p -> Vault.add(p, "chat") }) { toast(a.getString(R.string.airanis_vault_added)) } }
            PictureCollections.open(a).takeIf { it.isNotEmpty() }?.let { groups ->
                act(R.drawable.airanis_ic_library, groups.singleOrNull()?.label ?: a.getString(R.string.airanis_col_tab)) {
                    AddToCollection.ask(a, chosen.map { o -> { read(o) } }) { if (!a.isDestroyed) end() }
                }
            }
        }, Ui.lp())
    }

    /** Blocking. The file's type is the one its bytes say. */
    private fun read(o: One): Files.Picked {
        val bytes = RemoteImages.bytes(o.url) ?: error(a.getString(R.string.airanis_unavailable))
        val type = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it) }.outMimeType
            ?: error(a.getString(R.string.airanis_unavailable))
        return Files.Picked("${o.name}.${type.substringAfter('/').replace("jpeg", "jpg")}", type, bytes)
    }

    /** [job] on each picture chosen, one after the other, off the main thread; then [after] if one at least is done. */
    private fun each(job: (Files.Picked) -> Unit, after: () -> Unit) {
        if (busy) return
        busy = true; draw()
        val some = chosen.toList()
        a.lifecycleScope.launch(Dispatchers.IO) {
            val done = some.count { runCatching { job(read(it)) }.isSuccess }
            withContext(Dispatchers.Main) {
                busy = false
                if (done > 0) after()
                if (done < some.size) toast(a.resources.getQuantityString(R.plurals.airanis_select_failed, some.size - done, some.size - done))
                if (on) { if (done > 0) end() else draw() }
            }
        }
    }

    private fun toast(text: String) = Notice.makeText(a, text, Toast.LENGTH_LONG).show()

    companion object {
        /** For the pictures of [grid]; null where there is no screen to put the bar on. */
        fun of(c: Context, grid: View): Picks? {
            var a: Context? = c
            while (a is ContextWrapper && a !is AppCompatActivity) a = a.baseContext
            return (a as? AppCompatActivity)?.let { Picks(it, grid) }
        }
    }
}
