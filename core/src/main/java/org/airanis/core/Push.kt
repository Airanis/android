package org.airanis.core

import android.app.Activity
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.appcompat.app.AlertDialog
import org.json.JSONObject
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/**
 * Instant notifications without Google: UnifiedPush. A distributor app on the phone (ntfy, NextPush…, self-hosted or
 * not) holds the connection and hands Airanis a Web Push endpoint, which the store uses like a browser's
 * (POST /push/subscribe, encrypted with the keys the connector made). Without a distributor, or a server without
 * VAPID keys, nothing breaks: the background sync shows the same notifications within 15 minutes.
 */
object Push {
    private const val INSTANCE = "default"

    /**
     * Another way to receive pushes, set by an optional module before the app starts (the `fcm` module: Firebase,
     * no distributor app needed). Used when the store offers it; UnifiedPush otherwise.
     */
    interface Provider {
        /** Calls [done] with this phone's token (null when unavailable). */
        fun token(c: Context, done: (String?) -> Unit)
    }
    @Volatile var provider: Provider? = null

    private fun prefs(c: Context) = c.getSharedPreferences("airanis_push", Context.MODE_PRIVATE)

    enum class State { OFF_SERVER, NO_DISTRIBUTOR, WAITING, ON, FAILED }

    fun state(c: Context): State = runCatching { State.valueOf(prefs(c).getString("state", "") ?: "") }.getOrDefault(State.WAITING)
    internal fun setState(c: Context, s: State) = prefs(c).edit().putString("state", s.name).apply()

    // What this phone shows. The store applies it before sending (StoreApi.setPushDevice); the phone too, for what it finds by itself.
    fun off(c: Context): Set<String> = prefs(c).getStringSet("off", null).orEmpty()
    fun hidden(c: Context) = prefs(c).getBoolean("hidden", false)
    /** This phone among the person's devices, blank when it gets no instant notifications. */
    fun device(c: Context) = prefs(c).getString("device", "").orEmpty()
    private fun keep(c: Context, off: Set<String>, hidden: Boolean) = prefs(c).edit().putStringSet("off", off).putBoolean("hidden", hidden).apply()

    /** Blocking. */
    fun choose(c: Context, off: Set<String>, hidden: Boolean) { keep(c, off, hidden); device(c).takeIf { it.isNotEmpty() }?.let { StoreApi.setPushDevice(it, off, hidden) } }
    /** What was chosen for this phone from another device. */
    fun learn(c: Context, all: List<StoreApi.PushDevice>) { all.firstOrNull { it.id == device(c) }?.let { keep(c, it.off, it.hidden) } }

    /** Blocking. A phone not known yet comes with its choices; a known one keeps those the store has. */
    private fun subscribe(c: Context, sub: JSONObject, endpoint: String) {
        val new = prefs(c).getString("endpoint", "") != endpoint || device(c).isEmpty()
        sub.put("label", Build.MODEL.orEmpty().take(60))
        if (new) sub.put("off", org.json.JSONArray(off(c).toList())).put("hidden", hidden(c))
        val r = Gateway.json(Gateway.request("${Airanis.config.storePath}/push/subscribe").post(Gateway.body(sub)))
        prefs(c).edit().putString("endpoint", endpoint).putString("device", r.optString("device")).apply()
    }

    fun distributors(c: Context): List<String> = runCatching { UnifiedPush.getDistributors(c) }.getOrDefault(emptyList())
    fun distributor(c: Context): String = runCatching { UnifiedPush.getAckDistributor(c) ?: UnifiedPush.getSavedDistributor(c) }.getOrNull().orEmpty()

    /** Call from the app on screen (the connector may open the distributor to link): registers once a key is known. */
    fun setup(a: Activity) {
        if (!Auth(a).isSignedIn) return
        Thread {
            val answer = runCatching { Gateway.json(Gateway.request("${Airanis.config.storePath}/push/key")) }.getOrNull()
                ?: return@Thread                                              // offline: next time
            val firebase = provider
            if (firebase != null && answer.optBoolean("fcm")) {
                firebase.token(a.applicationContext) { token -> if (token == null) setState(a, State.FAILED) else subscribeToken(a, token) }
                return@Thread
            }
            val key = answer.optString("publicKey")
            prefs(a).edit().putString("vapid", key).apply()
            a.runOnUiThread {
                if (key.isBlank()) { setState(a, State.OFF_SERVER); return@runOnUiThread }
                runCatching {
                    UnifiedPush.tryUseCurrentOrDefaultDistributor(a) { ok ->
                        if (ok) register(a) else setState(a, State.NO_DISTRIBUTOR)
                    }
                }.onFailure { setState(a, State.NO_DISTRIBUTOR) }
            }
        }.start()
    }

    private fun register(c: Context) {
        val key = prefs(c).getString("vapid", "").orEmpty()
        if (key.isBlank()) return
        runCatching { UnifiedPush.register(c, INSTANCE, null, key) }.onFailure { setState(c, State.FAILED) }
    }

    /** The person picks the distributor (when there are several), from Settings. */
    fun choose(a: Activity, then: () -> Unit) {
        val list = distributors(a)
        if (list.isEmpty()) { setState(a, State.NO_DISTRIBUTOR); then(); return }
        val names = list.map { pkg -> runCatching { a.packageManager.getApplicationLabel(a.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg) }
        AlertDialog.Builder(a).setTitle(R.string.airanis_push_distributor)
            .setItems(names.toTypedArray()) { _, i ->
                UnifiedPush.saveDistributor(a, list[i]); register(a); then()
            }.show()
    }

    /** Stops the notifications of this phone (sign out: [token] is the session's, taken before it is forgotten). */
    fun stop(c: Context, token: String?) {
        val endpoint = prefs(c).getString("endpoint", "").orEmpty()
        if (endpoint.isNotBlank()) Thread { runCatching {
            Gateway.json(Gateway.request("${Airanis.config.storePath}/push/unsubscribe").apply { if (token != null) header("Authorization", "Bearer $token") }
                .post(Gateway.body(JSONObject().put("endpoint", endpoint))))
        } }.start()
        if (!endpoint.startsWith("fcm:")) runCatching { UnifiedPush.unregister(c, INSTANCE) }
        prefs(c).edit().remove("endpoint").remove("device").remove("off").remove("hidden").apply()
        setState(c, State.WAITING)
    }

    /** A token of the [provider] (Firebase): also called when it changes. */
    fun subscribeToken(c: Context, token: String) {
        if (!Auth(c).isSignedIn) return
        Thread {
            val ok = runCatching { subscribe(c, JSONObject().put("fcm", token), "fcm:$token") }.isSuccess
            setState(c, if (ok) State.ON else State.FAILED)
        }.start()
    }

    /** Whether pushes come through the [provider] rather than UnifiedPush (for Settings). */
    fun viaProvider(c: Context) = prefs(c).getString("endpoint", "").orEmpty().startsWith("fcm:")

    internal fun subscribe(c: Context, endpoint: PushEndpoint) {
        val keys = endpoint.pubKeySet ?: run { Log.w(TAG, "endpoint without keys"); setState(c, State.FAILED); return }
        val sub = JSONObject().put("endpoint", endpoint.url).put("keys", JSONObject().put("p256dh", keys.pubKey).put("auth", keys.auth))
        Thread {
            val ok = runCatching { subscribe(c, sub, endpoint.url) }.isSuccess
            setState(c, if (ok) State.ON else State.FAILED)
        }.start()
    }

    /** What the store sent: see airanis_store (types message, mention, notification, sync). */
    fun received(c: Context, payload: JSONObject) {
        val title = payload.optString("title")
        val body = payload.optString("body")
        // Firebase carries no content: the notification and the sync take theirs from the store.
        if (!payload.has("title") && !payload.has("body")) {
            when (payload.optString("type")) {
                "message" -> Thread { runCatching {
                    val m = StoreApi.list("message").firstOrNull { it.id == payload.optString("id") }?.data ?: return@runCatching
                    Notifier.message(c, payload.optString("tag").ifBlank { "message" }, m.optString("fromName"), m.optString("text").take(140))
                } }.start()
                "mention" -> mentioned(c)
            }
            Background.syncSoon(c)                // shows "notification" documents, syncs reminders and deliveries
            return
        }
        when (payload.optString("type")) {
            "notification" -> Notifier.fromDocument(c, payload.optString("id"),
                JSONObject().put("title", title).put("body", body).put("conversationId", payload.optString("conversationId")).put("category", payload.optString("category")))
            "message" -> Notifier.message(c, payload.optString("tag").ifBlank { "message" }, title, body)
            "mention" -> mentioned(c)
            "sync" -> Unit
        }
        Background.syncSoon(c)
    }

    /** Read from the store: shown once, and not when the person has the conversation on screen. */
    private fun mentioned(c: Context) = Thread { runCatching { Sharing.refreshMentions(c) } }.start()

    private const val TAG = "AiranisPush"
}

/** Receives the endpoint and the messages from the UnifiedPush distributor. */
class AiranisPushService : PushService() {
    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) = Push.subscribe(this, endpoint)

    override fun onMessage(message: PushMessage, instance: String) {
        val payload = runCatching { JSONObject(String(message.content, Charsets.UTF_8)) }.getOrNull() ?: return
        Push.received(this, payload)
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) = Push.setState(this, Push.State.FAILED)

    override fun onUnregistered(instance: String) = Push.setState(this, Push.State.WAITING)
}
