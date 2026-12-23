package org.airanis.core

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The sign-in session is encrypted on the phone with an AES-256-GCM key kept in the Android Keystore (never
 * exportable). Copied out of the app (backup, USB debugging), tokens stay unreadable; restored on another phone,
 * the user simply signs in again.
 */
object TokenVault {
    private const val ALIAS = "airanis_oidc_session"
    private const val PREFIX = "kv1:"
    private const val IV_BYTES = 12

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build())
        return generator.generateKey()
    }

    fun seal(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return PREFIX + Base64.encodeToString(cipher.iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    /** null when the value cannot be decrypted (key gone, data altered, or not sealed). */
    fun open(sealed: String): String? {
        if (!sealed.startsWith(PREFIX)) return null
        // Each decryption goes through the system's keystore (several calls to another process): the session is read
        // at nearly every screen and request, so the last few results are kept for the process, keyed by the sealed
        // text (a new value, sealed again, is decrypted once).
        synchronized(opened) { opened[sealed]?.let { return it } }
        return runCatching {
            val raw = Base64.decode(sealed.removePrefix(PREFIX), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw, 0, IV_BYTES))
            String(cipher.doFinal(raw, IV_BYTES, raw.size - IV_BYTES), Charsets.UTF_8)
        }.getOrNull()?.also { plain -> synchronized(opened) { opened[sealed] = plain } }
    }

    private val opened = object : LinkedHashMap<String, String>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 8
    }
}
