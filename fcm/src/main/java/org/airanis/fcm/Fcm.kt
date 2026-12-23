package org.airanis.fcm

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import org.airanis.core.Push
import org.json.JSONObject

/**
 * Firebase as a [Push.Provider]: the phone gets a token from Google, the store sends to it. Google carries only a type
 * and an identifier (the store strips the rest); the app fetches what it shows from the store.
 */
object FcmProvider : Push.Provider {
    override fun token(c: Context, done: (String?) -> Unit) {
        runCatching {
            FirebaseMessaging.getInstance().token.addOnCompleteListener { t -> done(if (t.isSuccessful) t.result else null) }
        }.onFailure { Log.w("AiranisFcm", "token", it); done(null) }
    }
}

/** Runs before Application.onCreate: sets Firebase up from the manifest's values, then offers it to core. */
class FcmInit : ContentProvider() {
    override fun onCreate(): Boolean {
        val c = context ?: return false
        runCatching {
            val meta = c.packageManager.getApplicationInfo(c.packageName, PackageManager.GET_META_DATA).metaData
            fun v(k: String) = meta?.getString("org.airanis.fcm.$k").orEmpty()
            if (v("app_id").isBlank()) return true
            if (FirebaseApp.getApps(c).isEmpty()) FirebaseApp.initializeApp(c, FirebaseOptions.Builder()
                .setApplicationId(v("app_id")).setApiKey(v("api_key")).setProjectId(v("project_id")).setGcmSenderId(v("sender_id")).build())
            Push.provider = FcmProvider
        }.onFailure { Log.w("AiranisFcm", "setup", it) }
        return true
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}

class AiranisFcmService : FirebaseMessagingService() {
    override fun onNewToken(token: String) = Push.subscribeToken(this, token)

    override fun onMessageReceived(message: RemoteMessage) = Push.received(this, JSONObject(message.data as Map<*, *>))
}
