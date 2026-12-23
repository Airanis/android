package org.airanis.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.airanis.core.ui.Speaker
import org.airanis.core.ui.DeliveryActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Connectors: where things can be sent. The server has its own (the network printer, those of the administrator);
 * each phone adds itself (so another phone, a tablet used as a shared screen or a TV can receive) and the
 * connectors of its app: a USB pedal, an audio interface, a label printer… whatever the app registers.
 *
 * A connector of your own, in your app's Application.onCreate:
 *
 *     Connectors.register(object : Connector {
 *         override val id = "looper"
 *         override val label = "Looper pedal"
 *         override val accepts = listOf("text")
 *         override fun available(c: Context) = MidiDevices.find(c, "Trio") != null
 *         override fun send(c: Context, d: Delivery) = MidiDevices.sendPreset(c, d.text)   // returns a short report
 *     })
 *
 * The phone then offers it to the assistant ("send the chords to the looper") and to "Send to…" on the other phones
 * of the account. A delivery is a store document (kind "delivery", to = this device's id); the store pushes a
 * silent sync, the phone hands it to the connector, or shows it / reads it aloud, then removes it.
 */
interface Connector {
    val id: String
    val label: String
    val accepts: List<String> get() = listOf("text")              // "text", "image", "file"
    fun available(c: Context): Boolean = true
    /** Blocking, off the main thread. Returns a short report (shown in a notification). */
    fun send(c: Context, d: Delivery): String
}

data class DeliveryFile(val attachment: String, val name: String, val type: String)

data class Delivery(
    val id: String, val from: String, val title: String, val text: String, val action: String,
    val connector: String, val files: List<DeliveryFile>, val createdAt: Long,
) {
    /** Blocking: the file, downloaded into the app's cache. */
    fun file(c: Context, f: DeliveryFile): File {
        val out = File(c.cacheDir, "deliveries/${f.attachment}-${f.name.replace(Regex("[^\\w.\\-]"), "_")}")
        if (out.length() > 0) return out
        out.parentFile?.mkdirs()
        Gateway.http.newCall(Gateway.request("${Airanis.config.storePath}/attachments/${f.attachment}").build()).execute().use { r ->
            check(r.isSuccessful) { "HTTP ${r.code}" }
            r.body!!.byteStream().use { input -> out.outputStream().use { input.copyTo(it) } }
        }
        return out
    }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("from", from).put("title", title).put("text", text)
        .put("action", action).put("connector", connector).put("createdAt", createdAt)
        .put("files", JSONArray(files.map { JSONObject().put("attachment", it.attachment).put("name", it.name).put("type", it.type) }))

    companion object {
        fun from(j: JSONObject) = Delivery(j.optString("id"), j.optString("from"), j.optString("title"), j.optString("text"),
            j.optString("action"), j.optString("connector"),
            j.optJSONArray("files")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) }
                .map { DeliveryFile(it.optString("attachment"), it.optString("name"), it.optString("type")) } }.orEmpty(),
            j.optLong("createdAt"))
    }
}

/** A destination offered by the harness (GET /connectors). */
data class Target(val target: String, val label: String, val accepts: List<String>, val where: String)

object Connectors {
    private const val TAG = "AiranisConnectors"
    const val CHANNEL = "airanis_deliveries"
    private val mine = LinkedHashMap<String, Connector>()

    fun register(connector: Connector) { mine[connector.id] = connector }
    val registered: List<Connector> get() = mine.values.toList()

    // ---- this device ---------------------------------------------------------------------------------------

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("airanis_device", Context.MODE_PRIVATE)

    fun deviceId(c: Context): String = prefs(c).getString("id", null)
        ?: UUID.randomUUID().toString().replace("-", "").take(16).also { prefs(c).edit().putString("id", it).apply() }

    /** The name the other phones and the assistant see ("Kitchen tablet"). */
    var name: String
        get() = prefs(Airanis.context).getString("name", null) ?: Build.MODEL
        set(v) { prefs(Airanis.context).edit().putString("name", v.trim().take(60)).remove("announced").apply() }

    /** Whether this phone receives what is sent to it (on by default). */
    var receives: Boolean
        get() = prefs(Airanis.context).getBoolean("receives", true)
        set(v) { prefs(Airanis.context).edit().putBoolean("receives", v).remove("announced").apply() }

    /** A shared screen: what is sent "to show" opens full screen at once, even locked. */
    var screen: Boolean
        get() = prefs(Airanis.context).getBoolean("screen", false)
        set(v) { prefs(Airanis.context).edit().putBoolean("screen", v).remove("announced").apply() }

    /** Blocking: declares this device (and its connectors) in the store; at most twice a day unless something changed. */
    fun announce(c: Context) {
        val app = c.applicationContext
        val available = mine.values.filter { runCatching { it.available(app) }.getOrDefault(false) }
        val doc = JSONObject().put("id", deviceId(app)).put("name", name).put("screen", screen)
            .put("connectors", JSONArray(available.map { JSONObject().put("id", it.id).put("label", it.label).put("accepts", JSONArray(it.accepts)) }))
        val key = doc.toString().hashCode()
        val p = prefs(app)
        if (!receives) {
            if (p.getInt("announced", 0) != -1) runCatching { StoreApi.delete("device", deviceId(app)); p.edit().putInt("announced", -1).apply() }
            return
        }
        if (p.getInt("announced", 0) == key && System.currentTimeMillis() - p.getLong("announcedAt", 0) < 12 * 3600_000L) return
        val now = System.currentTimeMillis()
        StoreApi.put("device", deviceId(app), doc.put("seenAt", now).put("updatedAt", now))
        p.edit().putInt("announced", key).putLong("announcedAt", now).apply()
    }

    /** The other devices of the account, from the store (for "Send to…" without the harness). */
    fun devices(): List<JSONObject> = StoreApi.list("device").mapNotNull { if (it.deleted) null else it.data }

    // ---- receiving -----------------------------------------------------------------------------------------

    /** Blocking: what was sent to this device; each delivery handled once, then removed from the store. */
    fun receive(c: Context) {
        val app = c.applicationContext
        val me = deviceId(app)
        val week = System.currentTimeMillis() - 7 * 86_400_000L
        for (r in StoreApi.list("delivery")) {
            val data = r.data ?: continue
            if (r.deleted) continue
            val d = Delivery.from(data)
            when {
                data.optString("to") == me && receives -> {
                    runCatching { handle(app, d) }.onFailure { Log.w(TAG, "delivery", it); notify(app, d, app.getString(R.string.airanis_delivery_failed, it.message ?: "")) }
                    runCatching { StoreApi.delete("delivery", r.id) }
                }
                d.createdAt in 1 until week -> runCatching { StoreApi.delete("delivery", r.id) }   // for a device gone
            }
        }
    }

    private fun handle(c: Context, d: Delivery) {
        if (d.connector.isNotBlank()) {
            val connector = mine[d.connector] ?: error(c.getString(R.string.airanis_connector_missing, d.connector))
            val report = connector.send(c, d)
            notify(c, d, report.ifBlank { c.getString(R.string.airanis_connector_done, connector.label) })
            return
        }
        DeliveryStore.keep(c, d)
        when (d.action) {
            "show" -> notify(c, d, d.text, fullScreen = true)
            "speak" -> { notify(c, d, d.text); speak(c, listOf(d.title, d.text).filter { it.isNotBlank() }.joinToString(". ")) }
            else -> notify(c, d, d.text)
        }
    }

    private val speechScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Says it with the voice chosen in Settings › Assistant (the phone's or the server's). */
    private fun speak(c: Context, text: String) {
        if (text.isBlank()) return
        Handler(Looper.getMainLooper()).post {
            var speaker: Speaker? = null
            speaker = Speaker.make(c, speechScope, AssistantSettings(c)).also { it.speak(text.take(4000)) { speaker?.release() } }
        }
    }

    private fun notify(c: Context, d: Delivery, body: String, fullScreen: Boolean = false) {
        val m = c.getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(NotificationChannel(CHANNEL, c.getString(R.string.airanis_deliveries), NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(c, d.id.hashCode(), Intent(c, DeliveryActivity::class.java)
            .putExtra(DeliveryActivity.EXTRA_ID, d.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val title = d.title.ifBlank { c.getString(R.string.airanis_delivery_from, d.from.ifBlank { "?" }) }
        val note = NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.airanis_ic_notification)
            .setContentTitle(title)
            .setContentText(body.ifBlank { d.files.joinToString { it.name } })
            .setStyle(NotificationCompat.BigTextStyle().bigText(body.take(1000)))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(open)
            .apply { if (fullScreen && screen) setFullScreenIntent(open, true) }
            .build()
        if (NotificationManagerCompat.from(c).areNotificationsEnabled()) runCatching { NotificationManagerCompat.from(c).notify(d.id.hashCode(), note) }
    }

    // ---- sending -------------------------------------------------------------------------------------------

    /** Blocking: where this person can send (server connectors, their devices and theirs). */
    fun targets(): List<Target> {
        val items = Gateway.json(Gateway.request("${Airanis.config.harnessPath}/connectors")).optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).map { items.getJSONObject(it) }.map { j ->
            Target(j.optString("target"), j.optString("label"),
                j.optJSONArray("accepts")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(), j.optString("where"))
        }.filterNot { it.target == "device:${deviceId(Airanis.context)}" || it.target.startsWith("device:${deviceId(Airanis.context)}/") }
    }

    /** Blocking: sends; returns the harness's report. Files: (name, type, bytes), at most 5. */
    fun send(target: String, title: String, text: String, action: String = "", files: List<Triple<String, String, ByteArray>> = emptyList()): String {
        val body = JSONObject().put("target", target).put("title", title).put("text", text).put("action", action)
            .put("files", JSONArray(files.take(5).map { (n, t, b) -> JSONObject().put("name", n).put("type", t).put("data", Base64.encodeToString(b, Base64.NO_WRAP)) }))
        return Gateway.json(Gateway.request("${Airanis.config.harnessPath}/connectors/send").post(Gateway.body(body))).optString("text")
    }
}

/** The last deliveries received, kept on the phone to show them again (the store copy is removed once handled). */
object DeliveryStore {
    private fun dir(c: Context) = File(c.filesDir, "deliveries").apply { mkdirs() }

    fun keep(c: Context, d: Delivery) {
        File(dir(c), "${d.id}.json").writeText(d.toJson().toString())
        dir(c).listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(30).forEach { it.delete() }
    }

    fun get(c: Context, id: String): Delivery? =
        File(dir(c), "$id.json").takeIf { it.isFile }?.let { runCatching { Delivery.from(JSONObject(it.readText())) }.getOrNull() }

    fun list(c: Context): List<Delivery> = dir(c).listFiles().orEmpty().sortedByDescending { it.lastModified() }
        .mapNotNull { runCatching { Delivery.from(JSONObject(it.readText())) }.getOrNull() }
}
