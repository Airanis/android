package org.airanis.core

import org.airanis.core.ui.Notice
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.CodeVerifierUtil
import net.openid.appauth.ResponseTypeValues
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Sign-in with OpenID Connect (authorization code + PKCE, AppAuth). Only the ID token goes to the gateway, which
 * checks it; the session is kept encrypted (TokenVault) and renewed silently with the refresh token.
 *
 * Lessons kept from a production app: the renewed state is written at once (providers such as Authelia rotate
 * refresh tokens and revoke the whole session when an old one is replayed), a refusal caused by a parallel renewal
 * does not sign out, and a real revocation does, with a notice instead of looking like a server failure.
 */
class Auth(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("airanis_auth", Context.MODE_PRIVATE)
    private val cfg get() = Airanis.config

    data class Profile(val username: String, val name: String, val groups: List<String>) {
        val profile: String get() = when {
            groups.any { it in Airanis.config.adminGroups } -> "admin"
            groups.any { it in Airanis.config.childGroups } -> "child"
            else -> "user"
        }
    }

    /** From the last ID token, even expired (enough to adapt the interface; the gateway decides access). */
    val profile: Profile? get() = if (cfg.local) Profile("local", "", emptyList()) else readState()?.idToken?.let(::claims)?.let { c ->
        val username = sequenceOf("preferred_username", "email", "sub").map { c.optString(it).trim() }.firstOrNull { it.isNotBlank() }
            ?: return@let null
        val arr = c.optJSONArray("groups")
        val groups = if (arr != null) (0 until arr.length()).map { arr.optString(it) }
            else c.optString("groups").split(',').map { it.trim() }.filter { it.isNotEmpty() }
        Profile(username, c.optString("name").trim().ifBlank { username }, groups)
    }

    val isSignedIn: Boolean get() = cfg.local || readState()?.let { !it.refreshToken.isNullOrBlank() || usable(it.idToken) } == true

    /** Token for the gateway, or null when it must be renewed first. */
    val token: String? get() = readState()?.idToken?.takeIf(::usable)

    val sessionExpiredNotice: Boolean get() = !isSignedIn && prefs.getLong(KEY_EXPIRED, 0L) > 0L

    fun clearNotice() = prefs.edit().remove(KEY_EXPIRED).apply()

    fun signOut() {
        Seal.close(app)
        runCatching { Push.stop(app, token) }          // this phone stops receiving the account's notifications
        prefs.edit().clear().apply()
        app.sendBroadcast(Intent(ACTION_CHANGED).setPackage(app.packageName))
    }

    fun begin(activity: Activity) {
        if (cfg.local) return                       // local mode: nobody to sign in to
        if (Airanis.needsServer) {                  // a generic app opened by another way than its icon: the server first
            activity.startActivity(Intent(activity, org.airanis.core.ui.ServerActivity::class.java)); return
        }
        // No browser (a TV): the code shown here is accepted on a phone (DeviceSignIn).
        if (DeviceSignIn.browserless(activity)) { beginWithCode(activity); return }
        AuthorizationServiceConfiguration.fetchFromIssuer(Uri.parse(cfg.oidcIssuer)) { config, ex ->
            if (config == null || ex != null) {
                activity.runOnUiThread {
                    Notice.makeText(activity, R.string.airanis_sign_in_unreachable, android.widget.Toast.LENGTH_LONG).show()
                }
                return@fetchFromIssuer
            }
            val request = AuthorizationRequest.Builder(config, cfg.oidcClientId, ResponseTypeValues.CODE, Uri.parse(cfg.redirectUri))
                .setScope(cfg.scopes)
                .setCodeVerifier(CodeVerifierUtil.generateRandomCodeVerifier())
                .build()
            // Saved before the browser opens: the answer may come back to a new instance of the app.
            prefs.edit().putString(KEY_STATE, TokenVault.seal(AuthState(config).jsonSerializeString()))
                .putString(KEY_REQUEST, TokenVault.seal(request.jsonSerializeString())).apply()
            // AppAuth adds the answer to this PendingIntent: it must be mutable on Android 12+.
            val flags = PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val callback = PendingIntent.getActivity(activity, request.hashCode(),
                Intent(activity, AuthRedirectActivity::class.java), flags)
            AuthorizationService(activity).performAuthorizationRequest(request, callback)
        }
    }

    /** Sign-in with a code shown on this device, accepted on another one (DeviceSignInActivity). */
    fun beginWithCode(activity: Activity) =
        activity.startActivity(Intent(activity, org.airanis.core.ui.DeviceSignInActivity::class.java))

    /** The session a sign-in with a code opened: kept like the others, renewed by DeviceSignIn. */
    fun keepDeviceSession(state: AuthState, clientId: String) {
        prefs.edit().putString(KEY_STATE, TokenVault.seal(state.jsonSerializeString())).putString(KEY_DEVICE_CLIENT, clientId)
            .remove(KEY_EXPIRED).commit()
        app.sendBroadcast(Intent(ACTION_CHANGED).setPackage(app.packageName))
    }

    fun complete(context: Context, intent: Intent, onComplete: (Boolean) -> Unit) {
        val state = secret(KEY_STATE)?.let { runCatching { AuthState.jsonDeserialize(it) }.getOrNull() } ?: return onComplete(false)
        val response = AuthorizationResponse.fromIntent(intent) ?: runCatching {
            val request = AuthorizationRequest.jsonDeserialize(secret(KEY_REQUEST) ?: return@runCatching null)
            intent.data?.let { AuthorizationResponse.Builder(request).fromUri(it).build() }
        }.getOrNull() ?: return onComplete(false)
        state.update(response, AuthorizationException.fromIntent(intent))
        val service = AuthorizationService(context)
        service.performTokenRequest(response.createTokenExchangeRequest()) { tokens, ex ->
            state.update(tokens, ex)
            val ok = tokens != null && ex == null
            if (ok) {
                prefs.edit().putString(KEY_STATE, TokenVault.seal(state.jsonSerializeString())).remove(KEY_EXPIRED).remove(KEY_DEVICE_CLIENT).commit()
                app.sendBroadcast(Intent(ACTION_CHANGED).setPackage(app.packageName))
            }
            service.dispose()
            onComplete(ok)
        }
    }

    fun refreshIfNeeded(force: Boolean = false, onComplete: (Boolean) -> Unit = {}) {
        val state = readState() ?: return onComplete(false)
        if (!force && usable(state.idToken)) return onComplete(true)
        if (state.refreshToken.isNullOrBlank()) return onComplete(false)
        synchronized(lock) {
            callbacks += onComplete
            if (inFlight) return
            inFlight = true
        }
        val used = state.refreshToken
        val done: (AuthorizationException?) -> Unit = { ex ->
            var ok = ex == null && usable(state.idToken)
            if (ex == null) {
                prefs.edit().putString(KEY_STATE, TokenVault.seal(state.jsonSerializeString())).commit()
            } else if (ex == AuthorizationException.TokenRequestErrors.INVALID_GRANT) {
                val stored = readState()
                if (stored != null && !stored.refreshToken.isNullOrBlank() && stored.refreshToken != used) {
                    ok = usable(stored.idToken)         // renewed meanwhile by another call: session intact
                } else {
                    prefs.edit().clear().putLong(KEY_EXPIRED, System.currentTimeMillis()).commit()
                    app.sendBroadcast(Intent(ACTION_CHANGED).setPackage(app.packageName))
                }
            }
            val waiting = synchronized(lock) { inFlight = false; callbacks.toList().also { callbacks.clear() } }
            waiting.forEach { it(ok) }
        }
        val deviceClient = prefs.getString(KEY_DEVICE_CLIENT, null)
        if (deviceClient != null) {
            // Opened with a code: AppAuth cannot renew it (no browser authorization behind it).
            Thread { done(DeviceSignIn.refresh(state, deviceClient)) }.apply { name = "airanis-device-refresh" }.start()
            return
        }
        val service = AuthorizationService(app)
        state.setNeedsTokenRefresh(true)   // the gateway reads the ID token: renew it with the access token
        state.performActionWithFreshTokens(service) { _, _, ex -> service.dispose(); done(ex) }
    }

    /** From an OkHttp thread only: a fresh token after a 401, or null. */
    fun refreshBlocking(): String? {
        val latch = CountDownLatch(1)
        var ok = false
        refreshIfNeeded(force = true) { ok = it; latch.countDown() }
        return if (latch.await(15, TimeUnit.SECONDS) && ok) token else null
    }

    private fun secret(key: String): String? = prefs.getString(key, null)?.let(TokenVault::open)

    /** A session from another issuer (the server moved) is ignored: the user signs in once more. */
    private fun readState(): AuthState? = secret(KEY_STATE)?.let { runCatching { AuthState.jsonDeserialize(it) }.getOrNull() }
        ?.takeIf { s -> s.authorizationServiceConfiguration?.tokenEndpoint?.host.let { it == null || it == Uri.parse(cfg.oidcIssuer).host } }

    private fun claims(jwt: String): JSONObject? = runCatching {
        val part = jwt.split('.')[1]
        JSONObject(String(android.util.Base64.decode(part, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP), Charsets.UTF_8))
    }.getOrNull()

    /** Renewed five minutes early, so a long answer or upload never meets an expired token. */
    private fun usable(jwt: String?): Boolean = jwt != null && (claims(jwt)?.optLong("exp", 0L) ?: 0L) > System.currentTimeMillis() / 1000 + 300

    companion object {
        const val ACTION_CHANGED = "org.airanis.core.AUTH_CHANGED"
        private const val KEY_STATE = "state"
        private const val KEY_REQUEST = "request"
        private const val KEY_EXPIRED = "session_expired_at"
        private const val KEY_DEVICE_CLIENT = "device_client"
        private val lock = Any()
        private var inFlight = false
        private val callbacks = mutableListOf<(Boolean) -> Unit>()
    }
}

/** Receives the browser's answer (AppAuth), finishes the sign-in and goes back to the chat. */
class AuthRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        Auth(this).complete(this, intent) {
            runOnUiThread {
                startActivity(Intent(this, org.airanis.core.ui.ChatActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                finish()
            }
        }
    }
}
