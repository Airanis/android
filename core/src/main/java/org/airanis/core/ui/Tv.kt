package org.airanis.core.ui

import android.app.Activity
import android.app.Application
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import androidx.recyclerview.widget.RecyclerView

/**
 * The app on a TV (Google TV, Android TV), driven by the remote. The same screens as on the phone; on a
 * TV every screen shows where the focus is (a ring, and a slight zoom on what is small enough to zoom) and starts with
 * something focused, so the arrows and OK reach every button. The launcher entry is in the app's manifest
 * (LEANBACK_LAUNCHER and a banner), the voice button of the remote opens the dictation of the chat (ChatActivity).
 */
object Tv {
    private val TAG_FOREGROUND = org.airanis.core.R.id.airanis_tv_foreground
    private var installed = false

    fun isTv(c: Context): Boolean =
        (c.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            c.packageManager.hasSystemFeature("android.software.leanback")

    /** Called once by Airanis.init: does nothing on a phone. */
    fun install(app: Application) {
        if (installed || !isTv(app)) return
        installed = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, b: Bundle?) {
                a.window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
                    old?.let { unmark(it) }
                    new?.let { mark(a, it) }
                }
            }
            override fun onActivityResumed(a: Activity) {
                val decor = a.window.decorView
                decor.postDelayed({ if (decor.findFocus() == null) firstFocus(decor as ViewGroup)?.requestFocus() }, 300)
            }
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    /** What the remote can reach in a list or a long text: on a TV, rows and answers are made focusable. */
    fun focusable(v: View) {
        if (!isTv(v.context)) return
        v.isFocusable = true
        if (v.background == null) v.background = Ui.ripple()
    }

    private fun firstFocus(root: ViewGroup): View? {
        for (i in 0 until root.childCount) {
            val v = root.getChildAt(i)
            if (v.visibility != View.VISIBLE) continue
            if (v.isFocusable && v !is EditText && v !is ViewGroup) return v
            if (v.isFocusable && v.isClickable) return v
            if (v is ViewGroup) firstFocus(v)?.let { return it }
        }
        return null
    }

    private fun mark(a: Activity, v: View) {
        // Big containers (a scrolling page, the list of messages) keep their look: their focused child shows.
        if (v is ScrollView || v is RecyclerView) return
        val c = v.context
        v.setTag(TAG_FOREGROUND, v.foreground ?: NONE)
        v.foreground = GradientDrawable().apply {
            cornerRadius = Ui.dp(c, 12).toFloat()
            setStroke(Ui.dp(c, 3), Ui.accent(c))
        }
        val screen = a.resources.displayMetrics.widthPixels
        if (v.width in 1 until screen / 2 && v !is EditText) v.animate().scaleX(1.06f).scaleY(1.06f).setDuration(120).start()
    }

    private fun unmark(v: View) {
        val before = v.getTag(TAG_FOREGROUND) ?: return
        v.foreground = before as? android.graphics.drawable.Drawable
        v.setTag(TAG_FOREGROUND, null)
        v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
    }

    private val NONE = Any()
}
