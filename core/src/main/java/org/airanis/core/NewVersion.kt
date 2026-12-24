package org.airanis.core

import android.content.Context
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * A new version of the published app, shown beside the installed one in Settings › About. Nothing is asked by itself:
 * without a server, the phone reads the public list of versions on GitHub ([AiranisConfig.releasesRepo]) when the person
 * touches "Check for updates", or once a week if they turned that on. GitHub sees the phone's address; the installed
 * version is compared here and never sent. With a server the phone never asks GitHub: the server does, if its
 * administrator turned it on, and tells administrators ([server]). Nothing is downloaded or installed.
 */
object NewVersion {
    private const val WEEK_MS = 7 * 86_400_000L
    private const val RETRY_MS = 86_400_000L
    private val NUMBER = Regex("^v?(\\d{1,6})\\.(\\d{1,6})\\.(\\d{1,6})$")

    @Volatile private var busy = false

    private fun prefs(c: Context) = c.getSharedPreferences("airanis_new_version", Context.MODE_PRIVATE)

    /** This app is published on GitHub (one built for a server has its own versions). */
    val published: Boolean get() = Airanis.config.releasesRepo.isNotBlank()

    /** This phone may ask GitHub itself. */
    val direct: Boolean get() = published && Airanis.config.local

    fun weekly(c: Context) = prefs(c).getBoolean("weekly", false)
    fun setWeekly(c: Context, on: Boolean) = prefs(c).edit().putBoolean("weekly", on).apply()

    fun installed(c: Context) = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull().orEmpty()

    /** "v0.10.2" → [0, 10, 2]; null for a tag that is not a version. */
    internal fun number(v: String): List<Int>? = NUMBER.find(v)?.groupValues?.drop(1)?.map { it.toInt() }

    fun newer(a: String, than: String): Boolean {
        val x = number(a) ?: return false
        val y = number(than) ?: return false
        return x.zip(y).firstOrNull { (i, j) -> i != j }?.let { (i, j) -> i > j } ?: false
    }

    /** The last version in GitHub's list of releases (drafts and other files published there apart); "" if none. */
    fun newest(releases: JSONArray): String = (0 until releases.length()).mapNotNull { releases.optJSONObject(it) }
        .filter { !it.optBoolean("draft") }.map { it.optString("tag_name") }.filter { number(it) != null }
        .reduceOrNull { a, b -> if (newer(b, a)) b else a }.orEmpty().removePrefix("v")

    /** The version to show beside the installed one, as last read; "" when up to date or never checked. */
    fun available(c: Context): String = if (!published) "" else
        prefs(c).getString("latest", "").orEmpty().takeIf { newer(it, installed(c)) }.orEmpty()

    fun page(version: String) = "https://github.com/${Airanis.config.releasesRepo}/releases/tag/v$version"

    /** Blocking (network). Throws when GitHub cannot be reached. */
    fun check(c: Context) {
        check(direct) { "not published" }
        val url = "https://api.github.com/repos/${Airanis.config.releasesRepo}/releases?per_page=30"
        Outgoing.log(c, "api.github.com", false, 0, "GET $url")         // Settings lists what left the phone
        val http = LocalLlm.http.newBuilder().callTimeout(30, TimeUnit.SECONDS).build()
        val latest = http.newCall(Request.Builder().url(url).header("Accept", "application/vnd.github+json").build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            newest(JSONArray(r.body?.string().orEmpty()))
        }
        prefs(c).edit().putString("latest", latest).putLong("next", System.currentTimeMillis() + WEEK_MS).apply()
    }

    fun due(c: Context, now: Long = System.currentTimeMillis()): Boolean =
        direct && weekly(c) && prefs(c).getLong("next", 0).let { now >= it || it - now > WEEK_MS }        // (a clock set back)

    /** When a screen resumes: does nothing unless the person turned the weekly check on and a week has passed. */
    fun checkIfDue(c: Context) {
        val app = c.applicationContext
        if (busy || !due(app)) return
        busy = true
        Thread {
            runCatching { check(app) }.onFailure { prefs(app).edit().putLong("next", System.currentTimeMillis() + RETRY_MS).apply() }
            busy = false
        }.start()
    }

    class Service(val name: String, val installed: String, val latest: String, val url: String)

    /** Blocking (network): the server's services that have a new version, for its administrator; empty when the server
     *  does not check (or is older than this). Keeps the published app's last version for [available]. */
    fun server(c: Context): List<Service> {
        val j: JSONObject = Gateway.json(Gateway.request("/app/releases"))
        if (published) prefs(c).edit().putString("latest", j.optString("android")).apply()
        val a = j.optJSONArray("services") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map {
            Service(it.optString("name"), it.optString("installed"), it.optString("latest"), it.optString("url")) }
            .filter { it.url.startsWith("https://github.com/") }
    }
}
