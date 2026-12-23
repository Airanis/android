package org.airanis.core

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Parental control on a child's phone (the account's profile is "child"): a parent code, kept as a salted hash on
 * the phone only, that guards Settings. Once typed it opens them for [UNLOCK_MS]. What a child may use on the server
 * (tool groups, mini-apps, routes) is the server's business: profiles in the harness, store and gateway; this only
 * keeps the phone's own settings (account, server, models…) away from the child.
 */
object ParentalControl {
    const val UNLOCK_MS = 10 * 60 * 1000L
    private fun prefs(c: Context) = c.getSharedPreferences("airanis_parental", Context.MODE_PRIVATE)

    fun isChild(c: Context) = Auth(c).profile?.profile == "child"
    fun hasCode(c: Context) = prefs(c).getString("code", "").orEmpty().isNotBlank()

    /** A child's phone with a code that was not typed in the last minutes. */
    fun locked(c: Context) = isChild(c) && hasCode(c) && System.currentTimeMillis() > prefs(c).getLong("until", 0)

    fun setCode(c: Context, code: String) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        prefs(c).edit().putString("code", "$salt:${hash(salt, code)}").putLong("until", System.currentTimeMillis() + UNLOCK_MS).apply()
    }

    fun clearCode(c: Context) = prefs(c).edit().remove("code").remove("until").apply()

    /** True when [code] is the parent code; it then opens Settings for a while. */
    fun unlock(c: Context, code: String): Boolean {
        val (salt, kept) = prefs(c).getString("code", "").orEmpty().split(":", limit = 2).let { it.getOrElse(0) { "" } to it.getOrElse(1) { "" } }
        val ok = kept.isNotBlank() && MessageDigest.isEqual(hash(salt, code).toByteArray(), kept.toByteArray())
        if (ok) prefs(c).edit().putLong("until", System.currentTimeMillis() + UNLOCK_MS).apply()
        return ok
    }

    fun lockNow(c: Context) = prefs(c).edit().putLong("until", 0).apply()

    private fun hash(salt: String, code: String): String =
        MessageDigest.getInstance("SHA-256").digest("airanis-parent:$salt:${code.trim()}".toByteArray())
            .joinToString("") { "%02x".format(it) }
}
