package org.airanis.core.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import org.airanis.core.R

/** Dark, light or the phone's own setting (Settings › Appearance). The colours of both are in colors.xml. */
object Look {
    const val DARK = "dark"; const val LIGHT = "light"; const val PHONE = "phone"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("airanis_look", Context.MODE_PRIVATE)
    fun theme(c: Context): String = prefs(c).getString("theme", DARK) ?: DARK
    fun setTheme(c: Context, theme: String) = prefs(c).edit().putString("theme", theme).apply()

    fun light(c: Context): Boolean = when (theme(c)) {
        LIGHT -> true
        PHONE -> c.applicationContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_NO
        else -> false
    }

    /** Every screen that has Airanis's theme takes the light one when it is chosen, and is made again after a change. */
    fun install(app: Application) = app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
        private val shown = java.util.WeakHashMap<Activity, Boolean>()
        private fun apply(a: Activity) {
            if (a in shown) return
            val own = runCatching { a.packageManager.getActivityInfo(a.componentName, 0).themeResource }.getOrDefault(0)
            if (own != R.style.Theme_Airanis) return
            val light = light(a)
            if (light) a.setTheme(R.style.Theme_Airanis_Light)
            shown[a] = light
        }
        override fun onActivityPreCreated(a: Activity, state: Bundle?) = apply(a)
        override fun onActivityCreated(a: Activity, state: Bundle?) { if (Build.VERSION.SDK_INT < 29) apply(a) }
        override fun onActivityResumed(a: Activity) { shown[a]?.let { if (it != light(a)) a.window.decorView.post { a.recreate() } } }
        override fun onActivityStarted(a: Activity) {}
        override fun onActivityPaused(a: Activity) {}
        override fun onActivityStopped(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, out: Bundle) {}
        override fun onActivityDestroyed(a: Activity) { shown.remove(a) }
    })
}
