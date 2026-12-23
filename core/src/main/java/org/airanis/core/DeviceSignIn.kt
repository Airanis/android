package org.airanis.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import net.openid.appauth.AuthState
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.TokenRequest
import net.openid.appauth.TokenResponse
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Sign-in with a code (OAuth 2.0 device authorization grant, RFC 8628), for a device without a browser or a keyboard:
 * a TV, a shared screen. The device shows a code and a link (and its QR code); the person opens it on their phone or
 * computer, signs in there (with their second factor) and accepts. The device then gets its own session.
 *
 * The client is `oidc.device_client_id` (default: the app's own client); the provider must allow it the device_code
 * grant, and the gateway must list it in `[oidc] audiences`. AppAuth renews only sessions opened in a browser, so
 * the renewal of these is done here, with the same care as Auth (written at once, a real refusal signs out).
 */
object DeviceSignIn {
    private const val GRANT = "urn:ietf:params:oauth:grant-type:device_code"
    private val http by lazy { Gateway.httpsOnly(OkHttpClient.Builder()).connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build() }

    data class Code(val deviceCode: String, val userCode: String, val url: String, val urlComplete: String,
                    val interval: Int, val expiresAt: Long, val config: AuthorizationServiceConfiguration, val clientId: String)

    /** [reason]: why it stopped, for the screen ("denied", "expired", "unsupported", "server", "cancelled"). */
    class Refused(val reason: String, message: String = reason) : Exception(message)

    private val cfg get() = Airanis.config
    val clientId: String get() = cfg.deviceClientId.ifBlank { cfg.oidcClientId }

    private fun discovery(): JSONObject =
        http.newCall(Request.Builder().url("${cfg.oidcIssuer}/.well-known/openid-configuration").build()).execute().use { r ->
            if (!r.isSuccessful) throw Refused("server", "discovery ${r.code}")
            JSONObject(r.body?.string().orEmpty())
        }

    private fun configuration(doc: JSONObject) = AuthorizationServiceConfiguration(
        Uri.parse(doc.getString("authorization_endpoint")), Uri.parse(doc.getString("token_endpoint")))

    /** Blocking (network): a code to show. */
    fun request(): Code {
        val doc = discovery()
        // Standard name, else Authelia's path (older versions do not announce it).
        val endpoint = doc.optString("device_authorization_endpoint").ifBlank { "${cfg.oidcIssuer}/api/oidc/device-authorization" }
        val body = FormBody.Builder().add("client_id", clientId).add("scope", cfg.scopes).build()
        val json = http.newCall(Request.Builder().url(endpoint).post(body).build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw Refused(if (r.code in 400..499) "unsupported" else "server", "${r.code} $text".take(300))
            JSONObject(text)
        }
        return Code(json.getString("device_code"), json.getString("user_code"), json.getString("verification_uri"),
            json.optString("verification_uri_complete").ifBlank { json.getString("verification_uri") },
            json.optInt("interval", 5).coerceAtLeast(5), System.currentTimeMillis() + json.optLong("expires_in", 600) * 1000,
            configuration(doc), clientId)
    }

    /** Blocking: waits for the person to accept, then keeps the session. Throws [Refused]. */
    fun await(context: Context, code: Code, cancelled: () -> Boolean) {
        var pause = code.interval
        while (!cancelled()) {
            if (System.currentTimeMillis() > code.expiresAt) throw Refused("expired")
            Thread.sleep(pause * 1000L)
            if (cancelled()) break
            val body = FormBody.Builder().add("grant_type", GRANT).add("device_code", code.deviceCode).add("client_id", code.clientId).build()
            val (status, text) = http.newCall(Request.Builder().url(code.config.tokenEndpoint.toString()).post(body).build())
                .execute().use { it.code to it.body?.string().orEmpty() }
            if (status == 200) {
                val req = TokenRequest.Builder(code.config, code.clientId).setGrantType(GRANT)
                    .setAdditionalParameters(mapOf("device_code" to code.deviceCode)).build()
                val state = AuthState(code.config).apply { update(TokenResponse.Builder(req).fromResponseJsonString(text).build(), null) }
                Auth(context).keepDeviceSession(state, code.clientId)
                return
            }
            when (runCatching { JSONObject(text).optString("error") }.getOrDefault("")) {
                "authorization_pending" -> Unit
                "slow_down" -> pause += 5
                "access_denied" -> throw Refused("denied")
                "expired_token" -> throw Refused("expired")
                else -> throw Refused("server", "$status $text".take(300))
            }
        }
        throw Refused("cancelled")
    }

    /** Blocking: renews a session opened with a code, in place. null when renewed, else AppAuth's error. */
    fun refresh(state: AuthState, clientId: String): AuthorizationException? = runCatching {
        val config = state.authorizationServiceConfiguration ?: configuration(discovery())
        val refresh = state.refreshToken ?: return@runCatching AuthorizationException.TokenRequestErrors.INVALID_GRANT
        val body = FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refresh).add("client_id", clientId).build()
        val (status, text) = http.newCall(Request.Builder().url(config.tokenEndpoint.toString()).post(body).build())
            .execute().use { it.code to it.body?.string().orEmpty() }
        when {
            status == 200 -> {
                val req = TokenRequest.Builder(config, clientId).setGrantType("refresh_token").setRefreshToken(refresh).build()
                state.update(TokenResponse.Builder(req).fromResponseJsonString(text).build(), null)
                null
            }
            runCatching { JSONObject(text).optString("error") }.getOrDefault("") == "invalid_grant" ->
                AuthorizationException.TokenRequestErrors.INVALID_GRANT
            else -> AuthorizationException.GeneralErrors.SERVER_ERROR
        }
    }.getOrElse { AuthorizationException.GeneralErrors.NETWORK_ERROR }

    /** No browser to sign in with (a TV, most of the time): the code is the only way. */
    fun browserless(context: Context): Boolean {
        val tv = (context.getSystemService(Context.UI_MODE_SERVICE) as? android.app.UiModeManager)?.currentModeType ==
            android.content.res.Configuration.UI_MODE_TYPE_TELEVISION || context.packageManager.hasSystemFeature("android.software.leanback")
        return tv || Intent(Intent.ACTION_VIEW, Uri.parse("https://example.org")).addCategory(Intent.CATEGORY_BROWSABLE)
            .resolveActivity(context.packageManager) == null
    }
}
