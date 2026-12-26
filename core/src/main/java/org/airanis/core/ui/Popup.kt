package org.airanis.core.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.LayerDrawable
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.ButtonBarLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import org.airanis.core.R

/**
 * Every alert, question and small form: used like AlertDialog.Builder, with the look of the screens (themes.xml,
 * Theme.Airanis.Dialog). [danger]: something is about to be erased or cut off; a mark above the title and a soft red
 * button say so.
 */
class Popup(c: Context, private val danger: Boolean = false) : AlertDialog.Builder(
    ContextThemeWrapper(c, if (Look.light(c)) R.style.Theme_Airanis_Light else R.style.Theme_Airanis),
    if (Look.light(c)) R.style.Theme_Airanis_LightDialog else R.style.Theme_Airanis_Dialog) {

    override fun create(): AlertDialog {
        if (danger) setIcon(mark(context))
        return super.create().also { d ->
            val root = d.window?.decorView ?: return@also
            root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) { root.removeOnAttachStateChangeListener(this); dress(d) }
                override fun onViewDetachedFromWindow(v: View) {}
            })
        }
    }

    private fun dress(d: AlertDialog) {
        val c = context
        val screen = c.resources.displayMetrics.widthPixels
        val width = minOf(screen, Ui.dp(c, 460))
        d.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (danger) {
            val red = Ui.danger(c)
            for (b in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEUTRAL)) (d.getButton(b) as? MaterialButton)?.apply {
                backgroundTintList = ColorStateList.valueOf(ColorUtils.setAlphaComponent(red, SOFT)); setTextColor(ink(c))
            }
            d.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_GRAVITY }
            d.findViewById<TextView>(android.R.id.message)?.apply { gravity = Gravity.CENTER; textAlignment = View.TEXT_ALIGNMENT_GRAVITY }
            d.findViewById<ImageView>(android.R.id.icon)?.apply { (layoutParams as? LinearLayout.LayoutParams)?.gravity = Gravity.CENTER_HORIZONTAL }
        }
        halves(d, width - Ui.dp(c, 2 * 20 + 12 + 20 + 2 * 8))
    }

    /** Two short answers share the width; longer ones, or three, go one above the other, the way out last. */
    private fun halves(d: AlertDialog, room: Int) {
        val shown = listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_NEGATIVE)
            .mapNotNull { d.getButton(it) }.filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
        if (shown.size < 2) return
        val bar = shown[0].parent as? ButtonBarLayout ?: return
        fun Button.needs() = paint.measureText(text.toString()) + paddingLeft + paddingRight
        val above = shown.size > 2 || shown.any { it.needs() > room / 2f }
        d.findViewById<View>(androidx.appcompat.R.id.spacer)?.visibility = View.GONE
        if (above) {
            bar.setAllowStacking(false); bar.orientation = LinearLayout.VERTICAL
            shown.forEach { bar.removeView(it) }; shown.forEach { bar.addView(it) }
        }
        shown.forEach { b -> b.layoutParams = (b.layoutParams as LinearLayout.LayoutParams).apply {
            this.width = if (above) ViewGroup.LayoutParams.MATCH_PARENT else 0; weight = if (above) 0f else 1f } }
    }

    companion object {
        const val SOFT = 0x2E
        /** Red words on the soft red of a button: a little towards the text's colour, or they are hard to read. */
        fun ink(c: Context) = ColorUtils.blendARGB(Ui.danger(c), Ui.fg(c), .2f)

        private fun mark(c: Context) = LayerDrawable(arrayOf(Ui.oval(ColorUtils.setAlphaComponent(Ui.danger(c), SOFT)),
            ContextCompat.getDrawable(c, R.drawable.airanis_ic_delete)!!.mutate().apply { setTint(Ui.danger(c)) })).apply {
            setLayerSize(0, Ui.dp(c, 52), Ui.dp(c, 52)); setLayerSize(1, Ui.dp(c, 24), Ui.dp(c, 24)); setLayerGravity(1, Gravity.CENTER)
        }
    }
}

/** A short message at the bottom of the screen, used like Toast: the same shape and colours as the rest of the app. */
object Notice {
    fun makeText(c: Context, text: CharSequence, length: Int): Toast = Toast.makeText(c, text, length).apply {
        // From elsewhere than a screen (a service, a receiver), Android shows only its own.
        if (screen(c)) @Suppress("DEPRECATION") { view = Ui.text(c, text, Ui.T.SMALL, Ui.fg(c)).apply {
            setPadding(Ui.dp(c, 20), Ui.dp(c, 13), Ui.dp(c, 20), Ui.dp(c, 13))
            maxWidth = Ui.dp(c, 340); background = Ui.round(Ui.surface2(c), 22f, c, Ui.line(c))
        } }
    }

    fun makeText(c: Context, text: Int, length: Int): Toast = makeText(c, c.getText(text), length)

    private tailrec fun screen(c: Context?): Boolean = when (c) {
        is android.app.Activity -> true
        is android.content.ContextWrapper -> screen(c.baseContext)
        else -> false
    }
}
