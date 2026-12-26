package org.airanis.example

import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStore
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.SecureRandom
import java.security.Security
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Collections
import java.util.Date
import javax.crypto.KeyGenerator
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey

/** Stands in for Android's keystore on the JVM: one key, in memory (TokenVault seals with it). */
object FakeKeyStore {
    private val key: SecretKey by lazy { KeyGenerator.getInstance("AES", "SunJCE").apply { init(256) }.generateKey() }

    fun install() {
        if (Security.getProvider("AndroidKeyStore") != null) return
        Security.addProvider(object : Provider("AndroidKeyStore", 1.0, "tests") {
            init { put("KeyStore.AndroidKeyStore", Store::class.java.name); put("KeyGenerator.AES", Generator::class.java.name) }
        })
    }

    class Generator : KeyGeneratorSpi() {
        override fun engineInit(r: SecureRandom?) {}
        override fun engineInit(p: AlgorithmParameterSpec?, r: SecureRandom?) {}
        override fun engineInit(n: Int, r: SecureRandom?) {}
        override fun engineGenerateKey(): SecretKey = key
    }

    class Store : KeyStoreSpi() {
        override fun engineGetEntry(alias: String?, p: KeyStore.ProtectionParameter?): KeyStore.Entry = KeyStore.SecretKeyEntry(key)
        override fun engineGetKey(a: String?, p: CharArray?): Key = key
        override fun engineLoad(s: InputStream?, p: CharArray?) {}
        override fun engineGetCertificateChain(a: String?): Array<Certificate>? = null
        override fun engineGetCertificate(a: String?): Certificate? = null
        override fun engineGetCreationDate(a: String?): Date? = null
        override fun engineSetKeyEntry(a: String?, k: Key?, p: CharArray?, c: Array<out Certificate>?) {}
        override fun engineSetKeyEntry(a: String?, k: ByteArray?, c: Array<out Certificate>?) {}
        override fun engineSetCertificateEntry(a: String?, c: Certificate?) {}
        override fun engineDeleteEntry(a: String?) {}
        override fun engineAliases() = Collections.enumeration(listOf<String>())
        override fun engineContainsAlias(a: String?) = true
        override fun engineSize() = 1
        override fun engineIsKeyEntry(a: String?) = true
        override fun engineIsCertificateEntry(a: String?) = false
        override fun engineGetCertificateAlias(c: Certificate?): String? = null
        override fun engineStore(s: OutputStream?, p: CharArray?) {}
    }
}

/** FileProvider remembers the app's folders for the life of the process; each Robolectric test has new ones. */
fun forgetFileProvider() {
    val f = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
    (f.get(null) as MutableMap<*, *>).clear()
}
