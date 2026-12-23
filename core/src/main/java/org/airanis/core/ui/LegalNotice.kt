package org.airanis.core.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.appcompat.app.AlertDialog
import org.airanis.core.Airanis
import org.airanis.core.R
import java.lang.ref.WeakReference

/**
 * What a person should know before using the published app: no warranty, an AI can be wrong, what a third-party API
 * receives, no affiliation. Shown once by a generic app (an app built for one server has its own terms), and at any
 * time from Settings › About.
 */
object LegalNotice {
    private const val VERSION = 1            // higher: shown again, when what it says changes
    private const val PRIVACY = "https://airanis.org/legal.html#app-privacy"

    private fun prefs(c: Context) = c.getSharedPreferences("airanis_legal", Context.MODE_PRIVATE)

    fun needed(c: Context) = (Airanis.config.serverChoice || Airanis.needsServer) && prefs(c).getInt("seen", 0) < VERSION

    private var open: WeakReference<AlertDialog>? = null

    fun showOnce(a: Activity) {
        if (!needed(a)) return
        // Already there only if it is on this very screen: a screen made again (a rotation, the dark theme) takes its
        // dialog away, which still says it is showing, and the notice would be skipped without having been accepted.
        val now = open?.get()
        if (now?.isShowing == true && now.ownerActivity === a) return
        runCatching { now?.dismiss() }
        open = WeakReference(show(a, first = true).apply { setOwnerActivity(a) })
    }

    fun show(a: Activity, first: Boolean = false): AlertDialog {
        val b = AlertDialog.Builder(a).setTitle(R.string.airanis_legal_title).setMessage(R.string.airanis_legal_text)
            .setPositiveButton(if (first) R.string.airanis_legal_accept else android.R.string.ok) { _, _ ->
                prefs(a).edit().putInt("seen", VERSION).apply()
            }
            .setNeutralButton(R.string.airanis_legal_privacy) { _, _ ->
                runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY))) }
            }
        if (first) b.setCancelable(false)    // the privacy page does not count as read: shown again on return
        return b.show()
    }
}
