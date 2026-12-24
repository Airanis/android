package org.airanis.core.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.RadioButton
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import org.airanis.core.Airanis
import org.airanis.core.CloudApi
import org.airanis.core.LocalLlm
import org.airanis.core.LocalModel
import org.airanis.core.ParentalControl
import org.airanis.core.R

/** Who answers: the phone's model, the server or a third-party API. One choice, in Settings › Model and in the "+" of
 *  the chat; it deletes nothing: the model stays on the phone, the API keeps its address and key. */
object WhoAnswers {
    enum class Source { PHONE, SERVER, API }

    /** Those this app may have: the server's place is shown without one too, to say how to connect it. */
    fun sources(a: Activity): List<Source> = Source.entries.filter { it != Source.API || !ParentalControl.isChild(a) }

    /** The one in force; null: none yet (no server, no model, no API). */
    fun current(a: Activity): Source? = when {
        Airanis.config.local -> when (LocalLlm.source(a)) { null -> null; LocalModel.ALWAYS -> Source.PHONE; else -> Source.API }
        LocalModel.ready(a) && LocalModel.mode == LocalModel.ALWAYS -> Source.PHONE
        CloudApi.active(a) -> Source.API
        else -> Source.SERVER
    }

    fun ready(a: Activity, s: Source) = when (s) {
        Source.PHONE -> LocalModel.ready(a); Source.SERVER -> !Airanis.config.local; Source.API -> CloudApi.ready(a)
    }

    /** Without a network, the phone's model takes over. */
    fun fallback(a: Activity) = LocalModel.ready(a) && LocalModel.mode == LocalModel.OFFLINE
    fun setFallback(on: Boolean) { LocalModel.mode = if (on) LocalModel.OFFLINE else LocalModel.NEVER }

    /** False, with the reason shown, when [s] is not ready. */
    fun use(a: Activity, s: Source): Boolean {
        if (!ready(a, s)) {
            if (s == Source.SERVER) AlertDialog.Builder(a).setTitle(R.string.airanis_who_server).setMessage(R.string.airanis_who_no_server).setPositiveButton(android.R.string.ok, null).show()
            else Toast.makeText(a, if (s == Source.PHONE) R.string.airanis_who_no_phone else R.string.airanis_who_no_api, Toast.LENGTH_LONG).show()
            return false
        }
        if (s == Source.PHONE) LocalModel.mode = LocalModel.ALWAYS
        else {
            if (LocalModel.mode == LocalModel.ALWAYS) LocalModel.mode = LocalModel.OFFLINE
            CloudApi.setEnabled(a, s == Source.API)
        }
        return true
    }

    fun name(a: Activity, s: Source): String = a.getString(when (s) {
        Source.PHONE -> R.string.airanis_who_phone; Source.SERVER -> R.string.airanis_who_server; Source.API -> R.string.airanis_who_api
    })

    private fun detail(a: Activity, s: Source): String = when (s) {
        Source.PHONE -> a.getString(if (ready(a, s)) R.string.airanis_who_phone_hint else R.string.airanis_who_phone_unset)
        Source.SERVER -> if (Airanis.config.local) a.getString(R.string.airanis_who_server_unset) else host(Airanis.config.gatewayUrl)
        Source.API -> if (ready(a, s)) a.getString(R.string.airanis_who_api_hint, host(CloudApi.url(a))) else a.getString(R.string.airanis_who_api_unset)
    }
    private fun host(url: String) = runCatching { Uri.parse(url).host }.getOrNull().orEmpty().ifBlank { url }

    /** The one in force, in a few words. */
    fun label(a: Activity): String = current(a)?.let { name(a, it) } ?: a.getString(R.string.airanis_local_no_model)

    /** One line per source, the one in force marked. */
    fun rows(a: Activity, done: () -> Unit): List<View> = sources(a).map { s ->
        Ui.row(a).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(Ui.listRow(a, name(a, s), detail(a, s)), android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            addView(RadioButton(a).apply { isChecked = current(a) == s; isClickable = false; isFocusable = false
                buttonTintList = android.content.res.ColorStateList.valueOf(Ui.accent(a)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }, Ui.lp(-2).apply { marginEnd = Ui.dp(a, 12) })
            contentDescription = name(a, s); isSelected = current(a) == s
            tag = "who_$s"
            setOnClickListener { use(a, s); done() }
        }
    }

    /** From the chat. What is not ready opens its settings. */
    fun choose(a: Activity) {
        val all = sources(a).filter { it != Source.SERVER || !Airanis.config.local }
        AlertDialog.Builder(a).setTitle(R.string.airanis_who)
            .setSingleChoiceItems(all.map { name(a, it) + "\n" + detail(a, it) }.toTypedArray(), all.indexOf(current(a))) { d, i ->
                d.dismiss()
                if (!use(a, all[i])) settings(a)
            }.setNeutralButton(R.string.airanis_settings) { _, _ -> settings(a) }.setNegativeButton(android.R.string.cancel, null).show()
    }
    private fun settings(a: Activity) = a.startActivity(Intent(a, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_TAB, "model"))
}
