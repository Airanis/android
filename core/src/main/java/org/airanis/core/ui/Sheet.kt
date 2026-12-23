package org.airanis.core.ui

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import org.airanis.core.R

/**
 * A menu that slides up from the bottom: a title, then items with an icon, grouped under section titles. An item
 * may be shown as active (a check), for an option that is on. Used for the composer's "+" menu, a message's menu
 * and a conversation's menu, so they all look alike.
 */
object Sheet {
    class Item(val label: CharSequence, val iconRes: Int, val active: Boolean = false, val danger: Boolean = false,
               val keepOpen: Boolean = false, val run: () -> Unit)

    fun item(label: CharSequence, iconRes: Int, active: Boolean = false, danger: Boolean = false, run: () -> Unit) =
        Item(label, iconRes, active, danger, run = run)

    fun show(a: Activity, title: CharSequence, items: List<Item>, subtitle: CharSequence = ""): BottomSheetDialog =
        sections(a, title, listOf(null to items), subtitle)

    fun sections(a: Activity, title: CharSequence, sections: List<Pair<CharSequence?, List<Item>>>,
                 subtitle: CharSequence = ""): BottomSheetDialog = open(a, title, subtitle) { dialog ->
        for ((section, items) in sections) {
            if (items.isEmpty()) continue
            addView(if (section != null) Ui.section(a, section) else View(a), if (section != null) Ui.lp() else Ui.lp(-1, Ui.dp(a, 14)))
            addView(Ui.group(a, *items.map { row(a, it, dialog) }.toTypedArray()), Ui.lp())
        }
    }

    /** The sheet itself: a handle, a title, then what [fill] adds. */
    fun open(a: Activity, title: CharSequence, subtitle: CharSequence = "", fill: LinearLayout.(BottomSheetDialog) -> Unit): BottomSheetDialog {
        val dialog = BottomSheetDialog(a)
        val content = Ui.column(a).apply {
            setPadding(Ui.dp(a, Ui.GUTTER), Ui.dp(a, 10), Ui.dp(a, Ui.GUTTER), Ui.dp(a, 24))
            background = GradientDrawable().apply {
                setColor(Ui.bg(a))
                val r = Ui.dpf(a, 26f)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            }
        }
        content.addView(View(a).apply { background = Ui.round(Ui.line(a), 3f, a) },
            LinearLayout.LayoutParams(Ui.dp(a, 36), Ui.dp(a, 4)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = Ui.dp(a, 12) })
        if (title.isNotEmpty()) content.addView(Ui.text(a, title, Ui.T.TITLE).apply { setPadding(Ui.dp(a, 6), 0, 0, 0) })
        if (subtitle.isNotEmpty()) content.addView(Ui.text(a, subtitle, Ui.T.SMALL, Ui.muted(a)).apply { setPadding(Ui.dp(a, 6), Ui.dp(a, 2), 0, 0) })
        content.fill(dialog)
        // Nested: a long sheet scrolls back up before a downward swipe closes it.
        dialog.setContentView(NestedScrollView(a).apply { addView(content) })
        // Without this the sheet's own white background shows around the rounded corners.
        dialog.setOnShowListener {
            dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let {
                it.setBackgroundColor(0)
                BottomSheetBehavior.from(it).state = BottomSheetBehavior.STATE_EXPANDED
            }
        }
        dialog.show()
        return dialog
    }

    private fun row(a: Activity, item: Item, dialog: BottomSheetDialog): View = Ui.row(a).apply {
        setPadding(Ui.dp(a, 16), Ui.dp(a, 14), Ui.dp(a, 16), Ui.dp(a, 14))
        val color = when { item.danger -> Ui.danger(a); item.active -> Ui.accent(a); else -> Ui.fg(a) }
        addView(ImageView(a).apply { setImageResource(item.iconRes); setColorFilter(color) }, LinearLayout.LayoutParams(Ui.dp(a, 22), Ui.dp(a, 22)))
        addView(Ui.text(a, item.label, Ui.T.BODY, color, 2).apply { setPadding(Ui.dp(a, 16), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        if (item.active) addView(ImageView(a).apply { setImageResource(R.drawable.airanis_ic_check); setColorFilter(Ui.accent(a)) },
            LinearLayout.LayoutParams(Ui.dp(a, 20), Ui.dp(a, 20)))
        contentDescription = item.label
        background = Ui.ripple()
        setOnClickListener { if (!item.keepOpen) dialog.dismiss(); item.run() }
    }
}
