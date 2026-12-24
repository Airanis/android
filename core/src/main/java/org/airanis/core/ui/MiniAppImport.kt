package org.airanis.core.ui

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.Airanis
import org.airanis.core.Files
import org.airanis.core.LocalMiniApps
import org.airanis.core.ParentalControl
import org.airanis.core.R

/** Mini-apps brought from a file, without a server ([LocalMiniApps]): what they use is said before anything is kept. */
object MiniAppImport {
    fun offered(c: Context) = Airanis.config.local && !ParentalControl.isChild(c)

    fun choose(a: AppCompatActivity, uri: Uri, done: () -> Unit) {
        a.lifecycleScope.launch(Dispatchers.IO) {
            val got = runCatching {
                val size = a.contentResolver.openInputStream(uri)!!.use { s -> val b = ByteArray(LocalMiniApps.MAX + 1); var n = 0
                    while (n < b.size) { val r = s.read(b, n, b.size - n); if (r < 0) break; n += r }; b.copyOf(n) }
                if (size.size > LocalMiniApps.MAX) throw LocalMiniApps.Unreadable()
                val name = a.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                val found = LocalMiniApps.read(name.orEmpty(), String(size, Charsets.UTF_8))
                found to message(a, found)
            }
            withContext(Dispatchers.Main) {
                if (a.isFinishing) return@withContext
                val (found, text) = got.getOrElse { e ->
                    AlertDialog.Builder(a).setMessage(if ((e as? LocalMiniApps.Unreadable)?.server == true) R.string.airanis_mini_app_needs_server else R.string.airanis_mini_app_unreadable)
                        .setPositiveButton(android.R.string.ok, null).show()
                    return@withContext
                }
                AlertDialog.Builder(a).setTitle(found.joinToString(", ") { it.label }.take(120)).setMessage(text)
                    .setPositiveButton(R.string.airanis_import_do) { _, _ ->
                        val kept = runCatching { found.forEach { LocalMiniApps.keep(a, it) } }
                        Toast.makeText(a, if (kept.isSuccess) R.string.airanis_mini_app_import_done else R.string.airanis_unavailable, Toast.LENGTH_SHORT).show()
                        done()
                    }.setNegativeButton(android.R.string.cancel, null).show()
            }
        }
    }

    /** What the person agrees to, in words. */
    internal fun message(c: Context, found: List<LocalMiniApps.Found>): String {
        val uses = found.map { LocalMiniApps.uses(c, it) }
        fun names(l: List<String>) = l.distinct().take(20).joinToString(", ")
        return listOfNotNull(
            found.singleOrNull()?.description?.takeIf { it.isNotBlank() },
            if (found.any { it.html.isNotEmpty() }) c.getString(R.string.airanis_mini_app_is_page) else null,
            uses.map { it.site }.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.let { c.getString(R.string.airanis_mini_app_is_site, names(it)) },
            uses.flatMap { it.here }.takeIf { it.isNotEmpty() }?.let { c.getString(R.string.airanis_mini_app_uses, names(it)) },
            uses.flatMap { it.missing }.takeIf { it.isNotEmpty() }?.let { c.getString(R.string.airanis_mini_app_missing, names(it)) },
            if (uses.any { it.asks }) c.getString(R.string.airanis_mini_app_asks) else null,
            if (found.any { LocalMiniApps.kept(c, it.id) != null }) c.getString(R.string.airanis_mini_app_replaces) else null,
            c.getString(R.string.airanis_mini_app_trust)).joinToString("\n\n")
    }

    fun menu(a: AppCompatActivity, id: String, label: CharSequence, changed: () -> Unit) {
        Sheet.show(a, label, listOf(
            Sheet.item(a.getString(R.string.airanis_share), R.drawable.airanis_ic_share) {
                val (name, type, content) = LocalMiniApps.export(a, id) ?: return@item
                runCatching { Files.share(a, Files.cached(a, name, content.toByteArray()), type) }
            },
            Sheet.item(a.getString(R.string.airanis_delete), R.drawable.airanis_ic_delete, danger = true) {
                AlertDialog.Builder(a).setTitle(label).setMessage(R.string.airanis_mini_app_delete_confirm)
                    .setPositiveButton(R.string.airanis_delete) { _, _ -> LocalMiniApps.remove(a, id); changed() }.setNegativeButton(android.R.string.cancel, null).show()
            }))
    }
}
