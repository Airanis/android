package org.airanis.core

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Opening the vault with a fingerprint: the vault code is encrypted on the phone with an AES-256-GCM key of the
 * Android Keystore that only a strong biometric unlocks, and that the system drops when a fingerprint is added or
 * removed. The server never knows: it still receives the code. Kept for one account; another account signing in on
 * the phone does not find it.
 */
object VaultFingerprint : SecretFingerprint("airanis_vault_code", "airanis_vault_fingerprint")

/** The same for the passphrase of a tool server's collections (PictureCollections), kept apart from the vault's code. */
class CollectionsFingerprint(group: String, title: String) : SecretFingerprint("airanis_collections_" + tidy(group), "airanis_collections_fp_" + tidy(group), title,
    R.string.airanis_col_passphrase, R.string.airanis_col_fingerprint_changed) {
    private companion object { fun tidy(s: String) = s.replace(Regex("[^A-Za-z0-9_-]"), "_") }
}

/** One secret behind the fingerprint: its Keystore key [ALIAS], its encrypted copy in [PREFS]; [title], [other] (the button
 *  to type it instead) and [changed] are what the person reads. */
open class SecretFingerprint(private val ALIAS: String, private val PREFS: String, private val title: String = "",
                             private val other: Int = R.string.airanis_vault_code, private val changed: Int = R.string.airanis_vault_fingerprint_changed) {
    private companion object {
        const val KEY_SEALED = "sealed"
        const val KEY_ACCOUNT = "account"
        const val KEY_DECLINED = "declined"
        const val IV_BYTES = 12
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun account(c: Context) = Auth(c).profile?.username.orEmpty()

    /** The phone has a strong biometric enrolled. */
    fun available(c: Context) = BiometricManager.from(c).canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    /** A code is kept for the signed-in account. */
    fun enabled(c: Context): Boolean {
        val p = prefs(c)
        return p.getString(KEY_SEALED, null) != null && p.getString(KEY_ACCOUNT, null) == account(c)
    }

    /** The person said no to the offer after opening with the code (asked again only from the vault's settings). */
    fun declined(c: Context) = prefs(c).getBoolean(KEY_DECLINED, false)
    fun decline(c: Context) = prefs(c).edit().putBoolean(KEY_DECLINED, true).apply()

    fun disable(c: Context) {
        prefs(c).edit().remove(KEY_SEALED).remove(KEY_ACCOUNT).apply()
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
    }

    private fun key(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        if (!create) return null
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                else @Suppress("DEPRECATION") setUserAuthenticationValidityDurationSeconds(-1)
            }
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    /** onFail(null) when the person cancelled or chose the code. */
    private fun prompt(a: FragmentActivity, heading: Int, cipher: Cipher, onOk: (Cipher) -> Unit, onFail: (String?) -> Unit) {
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(a.getString(heading))
            .setSubtitle(title.ifBlank { a.getString(R.string.airanis_vault) })
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .setNegativeButtonText(a.getString(other))
            .build()
        BiometricPrompt(a, ContextCompat.getMainExecutor(a), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                result.cryptoObject?.cipher?.let(onOk) ?: onFail(a.getString(R.string.airanis_unavailable))
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                val cancelled = errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON || errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_CANCELED
                onFail(if (cancelled) null else errString.toString())
            }
        }).authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    /** Keeps the code behind the fingerprint (one touch confirms). done(ok, reason): reason null when cancelled. */
    fun enable(a: FragmentActivity, code: String, done: (Boolean, String?) -> Unit) {
        disable(a)
        val cipher = runCatching { Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(true)) } }
            .getOrElse { done(false, it.message); return }
        val account = account(a)
        runCatching {
            prompt(a, R.string.airanis_vault_fingerprint_confirm, cipher, { c ->
                runCatching {
                    val out = c.iv + c.doFinal(code.toByteArray(Charsets.UTF_8))
                    prefs(a).edit().putString(KEY_SEALED, Base64.encodeToString(out, Base64.NO_WRAP))
                        .putString(KEY_ACCOUNT, account).remove(KEY_DECLINED).apply()
                }.onSuccess { done(true, null) }.onFailure { done(false, it.message) }
            }, { done(false, it) })
        }.onFailure { done(false, it.message) }
    }

    /** Fingerprint → code. onFail(null) when cancelled; a message otherwise (fingerprints changed, error…). */
    fun read(a: FragmentActivity, onCode: (String) -> Unit, onFail: (String?) -> Unit) {
        if (!enabled(a)) return onFail(null)
        val raw = Base64.decode(prefs(a).getString(KEY_SEALED, null), Base64.NO_WRAP)
        val cipher = try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key(false) ?: throw KeyPermanentlyInvalidatedException(), GCMParameterSpec(128, raw, 0, IV_BYTES))
            }
        } catch (e: KeyPermanentlyInvalidatedException) {
            disable(a); return onFail(a.getString(changed))
        } catch (e: Exception) {
            return onFail(e.message)
        }
        prompt(a, R.string.airanis_vault_fingerprint_open, cipher, { c ->
            runCatching { String(c.doFinal(raw, IV_BYTES, raw.size - IV_BYTES), Charsets.UTF_8) }.onSuccess(onCode).onFailure { onFail(it.message) }
        }, onFail)
    }
}
