package org.airanis.core

import android.content.Context
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/**
 * A third-party model chosen in Settings › Models (an OpenAI or Claude API address, a model, a key), for testing:
 * when it is on, each message goes to the server, which anonymizes it with its local model, sends it to that API and
 * restores the answer. The key is sealed on the phone (TokenVault) and sent with each request, never kept by the
 * server. Children never use it (the server refuses them too).
 */
object CloudApi {
    private fun prefs(c: Context) = c.getSharedPreferences("airanis_cloud", Context.MODE_PRIVATE)

    fun enabled(c: Context) = prefs(c).getBoolean("enabled", false)
    fun url(c: Context) = prefs(c).getString("url", "").orEmpty()
    fun model(c: Context) = prefs(c).getString("model", "").orEmpty()
    fun key(c: Context): String = prefs(c).getString("key", "").orEmpty().let { if (it.isBlank()) "" else TokenVault.open(it).orEmpty() }
    fun hasKey(c: Context) = prefs(c).getString("key", "").orEmpty().isNotBlank()

    fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean("enabled", on).apply()
    fun setUrl(c: Context, v: String) = prefs(c).edit().putString("url", v.trim()).apply()
    fun setModel(c: Context, v: String) = prefs(c).edit().putString("model", v.trim()).apply()
    fun setKey(c: Context, v: String) = prefs(c).edit().putString("key", if (v.isBlank()) "" else TokenVault.seal(v.trim())).apply()

    /** Claude's API (the model may stay empty: the server picks Claude's default) or any OpenAI-compatible one. */
    fun isClaude(url: String) = Regex("""^https://([^/]+\.)?anthropic\.com(/|$)""").containsMatchIn(url.trim())

    /** Plain HTTP only stays on the phone or the home network (a private address, or a name only it knows): over the
     *  internet, the key and the messages could be read on the way. */
    fun homeHttp(url: String): Boolean {
        val u = url.trim().toHttpUrlOrNull() ?: return false
        if (u.isHttps) return false
        val h = u.host.lowercase()
        if (h == "localhost" || ('.' !in h && ':' !in h) || listOf(".local", ".lan", ".home", ".home.arpa", ".internal").any(h::endsWith)) return true
        val literal = ':' in h || Regex("[0-9.]+").matches(h)
        return literal && runCatching { Net.isPrivate(java.net.InetAddress.getByName(h)) }.getOrDefault(false)
    }

    /** Local mode (no server: the phone calls the API itself) also takes a model on the home network over plain HTTP,
     *  without a key (an Ollama…), and an empty model: the first one the API lists (LocalLlm.OpenAi). */
    fun ready(c: Context) = if (Airanis.config.local)
        (url(c).startsWith("https://") || homeHttp(url(c))) && (hasKey(c) || !isClaude(url(c)))
    else url(c).startsWith("https://") && hasKey(c) && (model(c).isNotBlank() || isClaude(url(c)))

    /** Used for this message: on, filled in, and not a child's profile. */
    fun active(c: Context) = enabled(c) && ready(c) && !ParentalControl.isChild(c)

    /** What the chat request carries: {"url", "model", "key"}. */
    fun payload(c: Context): JSONObject = JSONObject().put("url", url(c)).put("model", model(c)).put("key", key(c))
}
