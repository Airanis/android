package org.airanis.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.airanis.core.ui.ChatActivity
import org.airanis.core.ui.MessagesActivity
import org.airanis.core.ui.RemindersActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** Is the phone online (a network that reaches the Internet)? */
object Net {
    fun online(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork ?: return false) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    /** The phone itself, the home network or a private one (VPN): nothing the internet can reach. */
    fun isPrivate(a: java.net.InetAddress): Boolean {
        if (a.isLoopbackAddress || a.isAnyLocalAddress || a.isLinkLocalAddress || a.isSiteLocalAddress || a.isMulticastAddress) return true
        val b = a.address.map { it.toInt() and 0xff }
        return if (b.size == 4) b[0] == 0 || (b[0] == 100 && b[1] in 64..127)       // carrier and VPN addresses (100.64/10)
        else (b[0] and 0xfe) == 0xfc                                                // IPv6 unique local (fc00::/7)
    }
}

/**
 * Work done without the app on screen, when there is a network: changes made offline go to the store, reminders come
 * back and their alarms are set, notifications written by the server show, messages written offline are sent
 * ([Outbox]). Every 15 minutes (Android's shortest period), and at once after a push or a change ([syncSoon]).
 */
object Background {
    private const val PERIODIC = "airanis-sync"
    private const val NOW = "airanis-sync-now"
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun start(c: Context) {
        runCatching {
            WorkManager.getInstance(c).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES).setConstraints(online).build())
        }
    }

    /** A sync as soon as there is a network (now when online). */
    fun syncSoon(c: Context) {
        runCatching {
            WorkManager.getInstance(c).enqueueUniqueWork(NOW, ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(online).build())
        }
    }

    private val running = MutableStateFlow(0)
    /** How many syncs with the server run now, for the screens that show it. */
    val syncing: StateFlow<Int> = running

    /** Blocking: [work] is shown as a sync while it runs (only when there is a server to sync with and a network). */
    fun <T> shown(c: Context, work: () -> T): T {
        if (Airanis.config.local || !Auth(c).isSignedIn || !Net.online(c)) return work()
        running.update { it + 1 }
        try { return work() } finally { running.update { it - 1 } }
    }

    /** Blocking: everything a sync does. */
    fun syncAll(c: Context) = shown(c) { sync(c) }

    private fun sync(c: Context) {
        val app = c.applicationContext
        if (!Auth(app).isSignedIn) return
        runCatching { ReminderStore(app).sync() }.onFailure { Log.w(TAG, "reminders", it) }
        Alarms.schedule(app)
        if (Push.device(app).isNotEmpty()) runCatching { Push.learn(app, StoreApi.pushDevices().second) }       // chosen from another device
        runCatching { Notifier.fromStore(app) }.onFailure { Log.w(TAG, "notifications", it) }
        Outbox.flush(app)
        var failed = false
        runCatching { ConversationStore(app).sync() }.onFailure { failed = true; SyncHealth.failed(app, "conversations", it) }
        runCatching { Sharing.refresh(app) }.onFailure { Log.w(TAG, "sharing", it) }
        for ((name, store) in listOf("tasks" to TaskStore(app), "events" to EventStore(app), "notes" to NoteStore(app), "projects" to ProjectStore(app), "captures" to CaptureStore(app)))
            runCatching { store.sync() }.onFailure { failed = true; SyncHealth.failed(app, name, it) }
        runCatching { SharedMemories.refresh(app) }
        runCatching { Connectors.announce(app) }.onFailure { Log.w(TAG, "device", it) }
        runCatching { Connectors.receive(app) }.onFailure { Log.w(TAG, "deliveries", it) }
        if (!failed) SyncHealth.succeeded(app)
    }

    private const val TAG = "AiranisSync"
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!Net.online(applicationContext)) return Result.retry()
        Background.syncAll(applicationContext)
        return if (Outbox.isEmpty(applicationContext) || !Net.online(applicationContext)) Result.success() else Result.retry()
    }
}

/**
 * Messages written without a network. A chat message is kept in its conversation, marked [Message.queued]
 * (its images aside, in files/outbox/): when the network is back, the background sync sends it, writes the answer in
 * the conversation and notifies. A quick capture is kept as text and carried out the same way.
 */
object Outbox {
    private fun prefs(c: Context) = c.getSharedPreferences("airanis_outbox", Context.MODE_PRIVATE)
    private fun imagesFile(c: Context, id: String) = File(File(c.filesDir, "outbox").apply { mkdirs() }, "$id.json")
    private val lock = Any()

    /** Set by the chat while on screen: an answer arrived for this conversation (true when it showed it). */
    @Volatile var onAnswered: ((String) -> Boolean)? = null

    fun isEmpty(c: Context) = prefs(c).all.isEmpty()
    fun count(c: Context) = prefs(c).all.size
    fun waiting(c: Context, conversationId: String) = prefs(c).contains("chat:$conversationId")

    private fun zoneFile(c: Context, id: String) = File(imagesFile(c, id).parentFile, "$id.zone.json")

    fun chat(c: Context, conversationId: String, images: List<String>, zone: Zone? = null) {
        if (zone != null) zoneFile(c, conversationId).writeText(zone.toJson().toString())
        if (images.isNotEmpty()) imagesFile(c, conversationId).writeText(JSONArray(images).toString())
        prefs(c).edit().putLong("chat:$conversationId", System.currentTimeMillis()).apply()
        Background.syncSoon(c)
    }

    fun capture(c: Context, text: String) {
        prefs(c).edit().putString("capture:${java.util.UUID.randomUUID()}", text).apply()
        Background.syncSoon(c)
    }

    /** Blocking: sends what waits, one at a time; stops at the first network failure (the next sync goes on). */
    fun flush(c: Context) = synchronized(lock) {
        for ((key, value) in prefs(c).all.entries.sortedBy { it.key }) {
            if (!Net.online(c)) return@synchronized
            val done = runCatching {
                when {
                    key.startsWith("chat:") -> sendChat(c, key.removePrefix("chat:"))
                    key.startsWith("capture:") -> sendCapture(c, value as? String ?: "")
                    else -> true
                }
            }.getOrElse { Log.w("AiranisOutbox", "not sent", it); false }
            if (!done) return@synchronized
            prefs(c).edit().remove(key).apply()
        }
    }

    /** True when finished (answered, or nothing left to send); false to try again later. */
    private fun sendChat(c: Context, id: String): Boolean {
        val store = ConversationStore(c)
        val conv = store.get(id) ?: return true
        val last = conv.messages.lastOrNull()
        if (last == null || last.role != "user" || !last.queued) return true
        val images = runCatching { JSONArray(imagesFile(c, id).readText()).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())
        val history = conv.messages.dropLast(1) + last.copy(images = images, zone = runCatching { Zone.from(org.json.JSONObject(zoneFile(c, id).readText())) }.getOrNull(), queued = false)
        val turn = ChatTurn.prepare(c, conv, ChatOptions.load(c))
        val text = StringBuilder()
        val made = mutableListOf<Creation>()
        val shown = mutableListOf<Widget>()
        var failed: String? = null
        try {
            HarnessApi.chat(Sharing.spoken(c, conv, history), turn.options, turn.memories, turn.instructions, conversationId = id,
                files = runCatching { ConversationFiles.payload(c, id) }.getOrNull(), onCall = {}) { e ->
                when (e) {
                    is HarnessApi.Event.Text -> text.append(e.text)
                    is HarnessApi.Event.Made -> made += e.creation
                    is HarnessApi.Event.Shown -> shown += e.widget
                    is HarnessApi.Event.Failed -> failed = e.message
                    else -> Unit
                }
            }
        } catch (e: java.io.IOException) {
            if (text.isEmpty()) return false                       // the network went away again: later
        }
        if (failed != null && text.isEmpty() && failed == "connection lost") return false
        val answer = Message("assistant", text.toString().ifBlank { c.getString(R.string.airanis_answer_failed, failed.orEmpty()) },
            failed = text.isBlank(), creations = made, widgets = shown)
        val latest = store.get(id) ?: conv
        val msgs = latest.messages.map { if (it === latest.messages.last() && it.queued) it.copy(queued = false) else it }
        store.save(latest.copy(messages = msgs + answer, updatedAt = System.currentTimeMillis()))
        imagesFile(c, id).delete(); zoneFile(c, id).delete()
        runCatching { store.sync() }
        if (onAnswered?.invoke(id) != true) Notifier.answer(c, latest.title, answer.content, id)
        return true
    }

    private fun sendCapture(c: Context, text: String): Boolean {
        if (text.isBlank()) return true
        val options = ChatOptions.load(c).copy(tools = emptySet(), temporary = true, think = false)
        val answer = StringBuilder()
        var failed: String? = null
        try {
            HarnessApi.chat(listOf(Message("user", text)), options, emptyList(), "", capture = true, onCall = {}) { e ->
                when (e) { is HarnessApi.Event.Text -> answer.append(e.text); is HarnessApi.Event.Failed -> failed = e.message; else -> Unit }
            }
        } catch (e: java.io.IOException) { if (answer.isEmpty()) return false }
        Notifier.show(c, "capture:${text.hashCode()}", c.getString(R.string.airanis_capture),
            answer.toString().trim().ifBlank { c.getString(R.string.airanis_assistant_failed, failed.orEmpty()) }, "")
        return true
    }
}

/** The answers being written: conversation -> the server's id for its answer, to read it later if the app is closed or
 *  another chat opened before the end ([HarnessApi.resume]). */
object Answers {
    private const val KEPT_MS = 2 * 3_600_000L            // the server keeps an answer an hour after its end
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("airanis_answers", Context.MODE_PRIVATE)

    /** [messages]: how many the conversation holds, the question last; changed since, the answer is no longer its own. */
    fun put(c: Context, conversationId: String, turn: String, messages: Int) {
        val now = System.currentTimeMillis()
        val e = prefs(c).edit()
        for ((k, v) in prefs(c).all) if (now - ((v as? String)?.substringBefore('|')?.toLongOrNull() ?: 0L) > KEPT_MS) e.remove(k)
        // commit, not apply: the app may be closed at any moment from here.
        e.putString(conversationId, "$now|$messages|$turn").commit()
    }

    fun turn(c: Context, conversationId: String, messages: Int): String? =
        prefs(c).getString(conversationId, null)?.split('|', limit = 3)
            ?.takeIf { it.size == 3 && it[1].toIntOrNull() == messages && System.currentTimeMillis() - (it[0].toLongOrNull() ?: 0L) < KEPT_MS }?.get(2)

    fun remove(c: Context, conversationId: String) = prefs(c).edit().remove(conversationId).apply()
}

/** What a chat turn sends besides the messages: in a project, its memory, instructions, tools and thinking. */
object ChatTurn {
    class Params(val options: ChatOptions, val memories: List<String>, val instructions: String)

    fun prepare(c: Context, conv: Conversation, options: ChatOptions): Params {
        val projects = ProjectStore(c)
        val theirs = if (conv.isTheirs) Sharing.project(c, conv.projectId)?.project else null
        val p = theirs ?: projects.project(conv.projectId)
        val opts = options.copy(temporary = conv.temporary, tools = options.tools + p?.tools.orEmpty() + conv.assistant?.tools.orEmpty(), think = options.think || p?.think == true)
        // Shared: what this person told their assistant elsewhere never comes up in front of the others, nor is this
        // remembered as theirs. A project of their own keeps its memory, which is about the project.
        val memories = when {
            conv.isTheirs -> emptyList()
            p == null && Sharing.isShared(c, conv) -> emptyList()
            p != null -> listOf(p.memoryName)
            options.memory -> conv.assistant?.memoryName?.ifEmpty { null }?.let(::listOf) ?: Airanis.config.chatMemories()
            else -> emptyList()
        }
        // A chat opened from a mini-app: its instructions and its tool groups, every turn.
        val about = conv.extra.optJSONObject("miniapp")
        val aboutTools = about?.optJSONArray("tools")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }.orEmpty()
        val instructions = listOf(theirs?.instructions ?: p?.let { projects.instructions(it) }.orEmpty(), conv.assistant?.instructions.orEmpty(), about?.optString("context").orEmpty(),
            // Characters the person added to the scene (Cast).
            if (about?.optBoolean("cast") == true) org.airanis.core.ui.Cast.instructions(c, about.optString("cast_text")) else "")
            .filter { it.isNotBlank() }.joinToString("\n\n")
        // "only": the mini-app's tool groups and no others (neither the person's nor those the routing would add).
        val withTools = when {
            about?.optBoolean("only") == true && aboutTools.isNotEmpty() -> opts.copy(tools = aboutTools.toSet(), routing = false)
            aboutTools.isEmpty() -> opts
            else -> opts.copy(tools = opts.tools + aboutTools)
        }
        // A mini-app may keep its chats out of memory unless the person asks (a diary…).
        return Params(if (about?.optString("memory") == "explicit") withTools.copy(memoryMode = "explicit") else withTools, memories, instructions)
    }
}

/** The app's notifications: from the server (work done, messages), reminders, alarms, answers to messages sent offline. */
object Notifier {
    const val ASSISTANT = "airanis_assistant"
    const val REMINDERS = "airanis_reminders"
    const val ALARMS = "airanis_alarms"
    private const val SHOWN = "airanis_notifications_shown"

    fun channels(c: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val m = c.getSystemService(NotificationManager::class.java)
        if (m.getNotificationChannel(ASSISTANT) == null)
            m.createNotificationChannel(NotificationChannel(ASSISTANT, c.getString(R.string.airanis_channel_assistant), NotificationManager.IMPORTANCE_DEFAULT))
        if (m.getNotificationChannel(REMINDERS) == null)
            m.createNotificationChannel(NotificationChannel(REMINDERS, c.getString(R.string.airanis_reminders), NotificationManager.IMPORTANCE_HIGH))
        if (m.getNotificationChannel(ALARMS) == null)
            m.createNotificationChannel(NotificationChannel(ALARMS, c.getString(R.string.airanis_alarms), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                enableVibration(true)
                setBypassDnd(true)
            })
    }

    private fun post(c: Context, id: Int, note: android.app.Notification) {
        if (NotificationManagerCompat.from(c).areNotificationsEnabled()) runCatching { NotificationManagerCompat.from(c).notify(id, note) }
    }

    /** Opens the conversation, or the app. */
    private fun openChat(c: Context, conversationId: String, request: Int): PendingIntent {
        val i = (c.packageManager.getLaunchIntentForPackage(c.packageName) ?: Intent(c, ChatActivity::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (conversationId.isNotBlank()) i.putExtra(ChatActivity.EXTRA_CONVERSATION, conversationId)
        return PendingIntent.getActivity(c, request, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** [type]: one of the store's (devices.py), which the person may have turned off on this phone, or "" (always shown). */
    fun show(c: Context, key: String, title: String, body: String, conversationId: String, open: PendingIntent? = null, type: String = "notification") {
        if (type in Push.off(c)) return
        channels(c)
        val hidden = Push.hidden(c)
        val about = c.getString(when (type) { "message" -> R.string.airanis_hidden_message; "mention" -> R.string.airanis_hidden_mention
            "server" -> R.string.airanis_push_type_server; else -> R.string.airanis_hidden_notification })
        val heading = if (hidden) c.getString(R.string.airanis_app_name) else title
        val text = if (hidden) about else body
        val note = NotificationCompat.Builder(c, ASSISTANT)
            .setSmallIcon(R.drawable.airanis_ic_notification)
            .setContentTitle(heading.ifBlank { c.getString(R.string.airanis_app_name) })
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(open ?: openChat(c, conversationId, key.hashCode()))
            .build()
        post(c, key.hashCode(), note)
    }

    fun cancel(c: Context, key: String) = NotificationManagerCompat.from(c).cancel(key.hashCode())

    fun answer(c: Context, title: String, body: String, conversationId: String) =
        show(c, "answer:$conversationId", title.ifBlank { c.getString(R.string.airanis_answer_ready) }, body.take(300), conversationId)

    fun message(c: Context, key: String, title: String, body: String) =
        show(c, key, title, body, "", PendingIntent.getActivity(c, key.hashCode(),
            Intent(c, MessagesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE), "message")

    fun reminder(c: Context, r: Reminder) {
        channels(c)
        val text = if (Push.hidden(c)) "" else r.text
        val open = if (r.conversationId.isNotBlank()) openChat(c, r.conversationId, r.id.hashCode())
            else PendingIntent.getActivity(c, r.id.hashCode(), Intent(c, RemindersActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        post(c, r.id.hashCode(), NotificationCompat.Builder(c, REMINDERS)
            .setSmallIcon(R.drawable.airanis_ic_alarm)
            .setContentTitle(c.getString(R.string.airanis_reminder))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build())
    }

    /** A "notification" document of the store (written by the harness), shown once on this phone. */
    fun fromDocument(c: Context, id: String, data: JSONObject) {
        val prefs = c.getSharedPreferences(SHOWN, Context.MODE_PRIVATE)
        if (prefs.contains(id)) return
        prefs.edit().putLong(id, System.currentTimeMillis()).apply()
        show(c, "notification:$id", data.optString("title"), data.optString("body"), data.optString("conversationId"),
            type = if (data.optString("category") == "server") "server" else "notification")
    }

    /** Blocking: notifications of the last two days not shown yet; those older than a week leave the store. */
    fun fromStore(c: Context) {
        val now = System.currentTimeMillis()
        val prefs = c.getSharedPreferences(SHOWN, Context.MODE_PRIVATE)
        val records = StoreApi.list("notification")
        for (r in records) {
            val data = r.data ?: continue
            val at = data.optLong("createdAt")
            when {
                r.deleted -> Unit
                at < now - 7 * 86_400_000L -> runCatching { StoreApi.delete("notification", r.id) }
                at > now - 2 * 86_400_000L -> fromDocument(c, r.id, data)
            }
        }
        val known = records.map { it.id }.toSet()
        prefs.edit().apply { prefs.all.keys.filter { it !in known }.forEach { remove(it) } }.apply()
    }
}
