package org.airanis.core.ui

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.Connectors
import org.airanis.core.Delivery
import org.airanis.core.DeliveryStore
import org.airanis.core.R

/**
 * What was sent to this device: large text (a shared screen reads from afar), pictures, files to open. Opens over the
 * lock screen when the device is a shared screen. Without an id: the last deliveries received.
 */
class DeliveryActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Connectors.screen) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) { setShowWhenLocked(true); setTurnScreenOn(true) }
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val d = intent.getStringExtra(EXTRA_ID)?.let { DeliveryStore.get(this, it) }
        if (d == null) list() else show(d)
    }

    private fun list() {
        val c = this
        val page = Ui.scrollScreen(c, Ui.topBar(c, getString(R.string.airanis_deliveries)))
        val all = DeliveryStore.list(c)
        page.addView(Ui.group(c, *(if (all.isEmpty()) listOf(Ui.listRow(c, getString(R.string.airanis_deliveries_none)))
            else all.map { d -> Ui.listRow(c, d.title.ifBlank { d.text.take(60) }.ifBlank { d.files.joinToString { it.name } },
                getString(R.string.airanis_delivery_from, d.from) + " · " + android.text.format.DateUtils.getRelativeTimeSpanString(d.createdAt)) {
                startActivity(Intent(c, DeliveryActivity::class.java).putExtra(EXTRA_ID, d.id)) } }).toTypedArray()), Ui.lp())
    }

    private fun show(d: Delivery) {
        val c = this
        val page = Ui.scrollScreen(c, Ui.topBar(c, d.title.ifBlank { getString(R.string.airanis_delivery_from, d.from) }))
        if (d.text.isNotBlank()) page.addView(Ui.text(c, d.text, Ui.T.TITLE).apply {
            textSize = if (Connectors.screen) 30f else 20f
            setTextIsSelectable(true)
            setPadding(Ui.dp(c, 20), Ui.dp(c, 16), Ui.dp(c, 20), Ui.dp(c, 16))
        }, Ui.lp())
        for (f in d.files) {
            val holder = Ui.column(c).apply { gravity = Gravity.CENTER_HORIZONTAL }
            page.addView(holder, Ui.lp().apply { topMargin = Ui.dp(c, 8) })
            lifecycleScope.launch(Dispatchers.IO) {
                val file = runCatching { d.file(c, f) }.getOrNull()
                val bitmap = if (file != null && f.type.startsWith("image/")) runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull() else null
                withContext(Dispatchers.Main) {
                    when {
                        bitmap != null -> holder.addView(ImageView(c).apply { setImageBitmap(bitmap); adjustViewBounds = true
                            contentDescription = f.name; setOnClickListener { org.airanis.core.Files.view(c, file!!, f.type) } }, Ui.lp())
                        file != null -> holder.addView(Ui.group(c, Ui.listRow(c, f.name, getString(R.string.airanis_open)) {
                            val uri = FileProvider.getUriForFile(c, "${packageName}.airanis.files", file)
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, f.type.ifBlank { "*/*" })
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                        }), Ui.lp())
                        else -> holder.addView(Ui.group(c, Ui.listRow(c, f.name, getString(R.string.airanis_unavailable))), Ui.lp())
                    }
                }
            }
        }
    }

    companion object { const val EXTRA_ID = "delivery" }
}

/** "Send to…": the destinations of the account (printer, other devices, their connectors), then the send. */
object SendTo {
    fun pick(a: Activity, title: String, text: String, files: List<Triple<String, String, ByteArray>> = emptyList()) {
        val scope = (a as? AppCompatActivity)?.lifecycleScope ?: return
        scope.launch(Dispatchers.IO) {
            val wanted = if (files.any { it.second.startsWith("image/") }) "image" else if (files.isNotEmpty()) "file" else "text"
            val targets = runCatching { Connectors.targets() }.getOrNull()?.filter { wanted in it.accepts || (wanted == "image" && "file" in it.accepts) }
            withContext(Dispatchers.Main) {
                if (targets.isNullOrEmpty()) {
                    Toast.makeText(a, if (targets == null) R.string.airanis_unavailable else R.string.airanis_send_to_none, Toast.LENGTH_LONG).show()
                    return@withContext
                }
                AlertDialog.Builder(a).setTitle(R.string.airanis_send_to)
                    .setItems(targets.map { it.label }.toTypedArray()) { _, i ->
                        val t = targets[i]
                        if (t.where == "device" && !t.target.contains('/')) chooseAction(a, t.target, title, text, files)
                        else send(a, t.target, title, text, "", files)
                    }.show()
            }
        }
    }

    private fun chooseAction(a: Activity, target: String, title: String, text: String, files: List<Triple<String, String, ByteArray>>) {
        val actions = listOf("notify" to R.string.airanis_send_notify, "show" to R.string.airanis_send_show, "speak" to R.string.airanis_send_speak)
        AlertDialog.Builder(a).setItems(actions.map { a.getString(it.second) }.toTypedArray()) { _, i ->
            send(a, target, title, text, actions[i].first, files)
        }.show()
    }

    private fun send(a: Activity, target: String, title: String, text: String, action: String, files: List<Triple<String, String, ByteArray>>) {
        val scope = (a as? AppCompatActivity)?.lifecycleScope ?: return
        scope.launch(Dispatchers.IO) {
            val r = runCatching { Connectors.send(target, title, text, action, files) }
            withContext(Dispatchers.Main) {
                Toast.makeText(a, r.getOrNull()?.ifBlank { null } ?: a.getString(if (r.isSuccess) R.string.airanis_sent else R.string.airanis_unavailable),
                    Toast.LENGTH_LONG).show()
            }
        }
    }
}

/** Settings › This device: its name, whether it receives, whether it is a shared screen, its connectors. */
class DeviceSettingsActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(R.string.airanis_this_device)))
        render()
    }

    private fun render() {
        val c = this
        page.removeAllViews()
        page.addView(Ui.group(c,
            Ui.listRow(c, getString(R.string.airanis_device_name), Connectors.name) {
                val field = Ui.field(c, getString(R.string.airanis_device_name), Connectors.name)
                AlertDialog.Builder(c).setTitle(R.string.airanis_device_name).setView(field)
                    .setPositiveButton(android.R.string.ok) { _, _ -> if (field.text.isNotBlank()) Connectors.name = field.text.toString(); announce(); render() }
                    .setNegativeButton(android.R.string.cancel, null).show()
            },
            Ui.switchRow(c, getString(R.string.airanis_device_receives), getString(R.string.airanis_device_receives_hint), Connectors.receives) {
                Connectors.receives = it; announce() },
            Ui.switchRow(c, getString(R.string.airanis_device_screen), getString(R.string.airanis_device_screen_hint), Connectors.screen) {
                Connectors.screen = it; announce() },
        ), Ui.lp())
        page.addView(Ui.section(c, getString(R.string.airanis_connectors)))
        val mine = Connectors.registered
        page.addView(Ui.group(c, *(if (mine.isEmpty()) listOf(Ui.listRow(c, getString(R.string.airanis_connectors_none), getString(R.string.airanis_connectors_none_hint)))
            else mine.map { Ui.listRow(c, it.label, getString(if (runCatching { it.available(c) }.getOrDefault(false)) R.string.airanis_connector_ready else R.string.airanis_connector_absent)) }
            ).toTypedArray()), Ui.lp())
        page.addView(Ui.group(c, Ui.listRow(c, getString(R.string.airanis_deliveries)) {
            startActivity(Intent(c, DeliveryActivity::class.java)) }), Ui.lp().apply { topMargin = Ui.dp(c, 16) })
    }

    private fun announce() = lifecycleScope.launch(Dispatchers.IO) { runCatching { Connectors.announce(this@DeviceSettingsActivity) } }
}
