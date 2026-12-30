package org.airanis.core.ui

import android.os.Bundle
import android.text.InputFilter
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.Commands
import org.airanis.core.R
import org.airanis.core.Sharing
import org.airanis.core.Shortcuts

/** The person's shortcuts ([Shortcuts]): the list, each one opened with a touch. */
class ShortcutsActivity : AppCompatActivity() {
    private val store by lazy { Shortcuts(this) }
    private lateinit var page: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_shortcuts),
            actions = listOf(Ui.Action(R.drawable.airanis_ic_add, getString(R.string.airanis_shortcut_new)) { edit(null) })))
    }

    override fun onResume() {
        super.onResume()
        render()
        sync()
    }

    private fun sync() { lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() }; withContext(Dispatchers.Main) { render() } } }

    private fun render() {
        page.removeAllViews()
        page.addView(Ui.text(this, getString(R.string.airanis_shortcuts_hint), Ui.T.SMALL, Ui.muted(this)).apply { setPadding(Ui.dp(context, 6), Ui.dp(context, 8), Ui.dp(context, 6), Ui.dp(context, 12)) })
        val mine = store.list()
        page.addView(if (mine.isEmpty()) Ui.group(this, Ui.listRow(this, getString(R.string.airanis_shortcut_new), color = Ui.accent(this)) { edit(null) })
            else Ui.group(this, *mine.map { x -> Ui.listRow(this, "/${x.name}", x.text) { edit(x) } }.toTypedArray()), Ui.lp())
    }

    private fun edit(x: Shortcuts.Shortcut?) {
        val name = Ui.field(this, "mini", x?.name.orEmpty()).apply { isSingleLine = true; filters = arrayOf(InputFilter.LengthFilter(Shortcuts.NAME)); contentDescription = getString(R.string.airanis_shortcut_name) }
        val text = Ui.field(this, getString(R.string.airanis_shortcut_example), x?.text.orEmpty()).apply {
            minLines = 3; gravity = Gravity.TOP; filters = arrayOf(InputFilter.LengthFilter(Shortcuts.TEXT)); contentDescription = getString(R.string.airanis_shortcut_text) }
        val wrong = Ui.text(this, "", Ui.T.SMALL, Ui.danger(this)).apply { accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE }
        fun label(id: Int) = Ui.text(this, getString(id), Ui.T.SMALL, Ui.muted(this))
        val box = Ui.column(this).apply {
            setPadding(Ui.dp(context, 20), Ui.dp(context, 8), Ui.dp(context, 20), 0)
            for (v in listOf(label(R.string.airanis_shortcut_name), name, label(R.string.airanis_shortcut_text), text, label(R.string.airanis_shortcut_text_hint), wrong))
                addView(v, Ui.lp().apply { topMargin = Ui.dp(context, 6) })
        }
        val d = Popup(this).setTitle(if (x == null) R.string.airanis_shortcut_new else R.string.airanis_shortcut).setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton(R.string.airanis_save, null).setNegativeButton(android.R.string.cancel, null)
            .apply { if (x != null) setNeutralButton(R.string.airanis_delete) { _, _ -> erase(x) } }.create()
        d.show()
        val save = d.getButton(AlertDialog.BUTTON_POSITIVE)
        save.setOnClickListener {
            val it = Shortcuts.Shortcut(Shortcuts.named(name.text.toString()), text.text.toString().trim())
            if (it.name.isEmpty() || it.text.isEmpty()) { wrong.setText(R.string.airanis_shortcut_empty); return@setOnClickListener }
            save.isEnabled = false
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching { store.sync() }                    // another device may have added some
                val command = (Commands.list() ?: Commands.load()).any { c -> Sharing.fold(c.name) == Sharing.fold(it.name) }
                val done = !command && store.change(x?.name.orEmpty(), it)
                withContext(Dispatchers.Main) {
                    save.isEnabled = true
                    if (done) { d.dismiss(); render(); sync() } else wrong.text = getString(R.string.airanis_shortcut_taken, it.name)
                }
            }
        }
    }

    private fun erase(x: Shortcuts.Shortcut) {
        Popup(this).setTitle("/${x.name}").setMessage(R.string.airanis_shortcut_delete)
            .setPositiveButton(R.string.airanis_delete) { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) { runCatching { store.sync() }; store.change(x.name, null); withContext(Dispatchers.Main) { render(); sync() } }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }
}
