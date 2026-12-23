package org.airanis.core

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * The server of a generic app: an APK built without gateway.url asks for it at the first launch (ServerActivity).
 * Two steps, so that nothing but the way to sign in is public: GET /app/sign-in (the issuer, the client), then, once
 * signed in, GET /app/config (memory names, groups, panels), read again at each start. Both are kept here. The person
 * may also choose no server at all ([saveLocal]): local mode, everything on the phone. An APK built for one
 * installation, or for local mode only, never comes here.
 */
object ServerConfig {
    private const val PREFS = "airanis_server"
    private const val KEY_URL = "url"
    private const val KEY_SIGN_IN = "sign_in"
    private const val KEY_CONFIG = "config"
    private const val KEY_LOCAL = "local"

    /** How to sign in to the server, as its public /app/sign-in gave it. */
    data class Found(val url: String, val json: JSONObject)

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** For the app's Application: [base] (the build's values) completed by the chosen server, if one was chosen.
     *  Without one, the result has no gatewayUrl and the app shows ServerActivity. */
    fun apply(c: Context, base: AiranisConfig): AiranisConfig {
        if (base.gatewayUrl.isNotBlank() || base.local) return base
        val p = prefs(c)
        if (p.getBoolean(KEY_LOCAL, false)) return base.copy(local = true, serverChoice = true)
        val url = p.getString(KEY_URL, null) ?: return base.copy(serverChoice = true)
        fun read(key: String) = p.getString(key, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val signIn = read(KEY_SIGN_IN) ?: return base.copy(serverChoice = true)
        return merge(c, base, url, signIn, read(KEY_CONFIG) ?: signIn)
    }

    /** How to sign in comes only from [signIn], the answer the person confirmed (issuer shown): the settings read
     *  later never move the sign-in to another provider, which would hand that provider's tokens to this server. */
    private fun merge(c: Context, base: AiranisConfig, url: String, signIn: JSONObject, j: JSONObject): AiranisConfig {
        fun set(a: org.json.JSONArray?) = a?.let { (0 until it.length()).map(it::optString).filter(String::isNotBlank).toSet() }
        val oidc = signIn.optJSONObject("oidc") ?: JSONObject()
        val profiles = j.optJSONObject("profiles") ?: JSONObject()
        val memory = j.optJSONObject("memory") ?: JSONObject()
        val settings = j.optJSONObject("settings") ?: JSONObject()
        val updates = j.optJSONObject("updates") ?: JSONObject()
        // The server's APK only when it is this app's own package: a generic app never installs another one.
        val updatesPath = updates.optString("path").takeIf { it.isNotBlank() && updates.optString("package") == c.packageName }.orEmpty()
        return base.copy(
            gatewayUrl = url,
            oidcIssuer = oidc.optString("issuer").trimEnd('/'),
            oidcClientId = oidc.optString("client_id").ifBlank { base.oidcClientId },
            deviceClientId = oidc.optString("device_client_id"),
            scopes = oidc.optString("scopes").ifBlank { base.scopes },
            adminGroups = set(profiles.optJSONArray("admin_groups")) ?: base.adminGroups,
            childGroups = set(profiles.optJSONArray("child_groups")) ?: base.childGroups,
            memoryName = memory.optString("name").ifBlank { base.memoryName },
            documentsMemory = memory.optString("documents").ifBlank { base.documentsMemory },
            settingsTab = settings.optString("path").takeIf { it.isNotBlank() }
                ?.let { SettingsTab(settings.optString("tab").ifBlank { c.getString(R.string.airanis_server) }, it) },
            colouredIcons = j.optJSONObject("look")?.optBoolean("coloured_icons", base.colouredIcons) ?: base.colouredIcons,
            updatesPath = updatesPath,
            serverChoice = true,
        )
    }

    /** "example.org", "https://api.example.org/airanis/"… → "https://…" without the trailing slash; null if unusable
     *  (http:// included). */
    fun normalize(input: String): String? {
        var s = input.trim().trimEnd('/')
        if (s.isEmpty()) return null
        if (!s.contains("://")) s = "https://$s"
        val u = runCatching { URI(s) }.getOrNull() ?: return null
        if (u.scheme != "https" || u.host.isNullOrBlank()) return null      // never a sign-in over plain HTTP
        return s
    }

    /** Blocking (Dispatchers.IO): asks the gateway at [url] how to sign in. A client of its own, never the
     *  signed-in one: a server not yet trusted gets no token. */
    fun fetch(url: String): Found {
        val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false).build()
        val j = http.newCall(Request.Builder().url("$url/app/sign-in").build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiError(r.code, "HTTP ${r.code}")
            JSONObject(r.body?.string().orEmpty())
        }
        val issuer = j.optJSONObject("oidc")?.optString("issuer").orEmpty()
        if (j.optInt("airanis") < 1 || runCatching { URI(issuer) }.getOrNull()?.let { it.scheme == "https" && !it.host.isNullOrBlank() } != true)
            throw ApiError(0, "not an Airanis server")
        return Found(url, j)
    }

    fun host(url: String): String = runCatching { URI(url).host }.getOrNull().orEmpty()

    /** The sign-in provider of a server found by [fetch]. */
    fun issuerHost(found: Found): String = host(found.json.optJSONObject("oidc")?.optString("issuer").orEmpty())

    /** Server and provider under the same domain (api.example.org and auth.example.org): the usual case. When they
     *  differ, the app warns: a server could send the person to sign in at someone else's provider and collect the
     *  tokens. Last two labels, so example.co.uk is seen as co.uk: only ever a warning, never a refusal. */
    fun sameDomain(a: String, b: String): Boolean {
        fun d(h: String) = h.lowercase().trimEnd('.').split('.').takeLast(2).joinToString(".")
        return a.isNotBlank() && d(a) == d(b)
    }

    /** Keeps the server and connects the app to it now (enough to sign in; the rest comes with [refresh]). */
    fun save(c: Context, found: Found) {
        prefs(c).edit().putString(KEY_URL, found.url).putString(KEY_SIGN_IN, found.json.toString()).remove(KEY_CONFIG).remove(KEY_LOCAL).commit()
        Airanis.reconfigure(merge(c, Airanis.config, found.url, found.json, found.json))
    }

    /** No server: the assistant, its memory and the chats on this phone (AiranisConfig.local), from now on. */
    fun saveLocal(c: Context) {
        prefs(c).edit().clear().putBoolean(KEY_LOCAL, true).commit()
        Airanis.reconfigure(Airanis.config.copy(gatewayUrl = "", local = true, serverChoice = true))
    }

    /** Blocking (Dispatchers.IO): reads the rest of the settings, signed in. True when something changed. */
    fun refresh(c: Context): Boolean {
        if (!Airanis.config.serverChoice || Airanis.config.local || Airanis.needsServer || !Auth(c).isSignedIn) return false
        val j = runCatching { Gateway.json(Gateway.request("/app/config")) }.getOrNull() ?: return false
        if (j.optInt("airanis") < 1) return false
        val p = prefs(c)
        if (p.getString(KEY_CONFIG, null) == j.toString()) return false
        val url = p.getString(KEY_URL, null) ?: return false
        val signIn = p.getString(KEY_SIGN_IN, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return false
        p.edit().putString(KEY_CONFIG, j.toString()).apply()
        val before = Airanis.config
        Airanis.reconfigure(merge(c, before, url, signIn, j))
        return Airanis.config != before
    }
}
