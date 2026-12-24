package org.airanis.core

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/**
 * The vault of local mode, on the phone. A pair of keys: the public one seals each file under a key of its own (so files
 * go in while the vault is closed), the private one opens them and is itself sealed twice, by the code and by the
 * recovery key (PBKDF2, AES-256-GCM). The names are sealed too. Only an open vault has the private key, in memory.
 */
internal object LocalVault {
    private val OAEP = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
    private const val LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"       // none that look alike
    private const val WRAPPED = 384
    var rounds = Passwords.ROUNDS

    @Volatile private var key: PrivateKey? = null
    private val c: Context get() = Airanis.context
    private val dir get() = File(c.filesDir, "vault")
    private val head get() = File(dir, "vault.json")

    val exists get() = head.isFile
    val open get() = key != null

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun raw(s: String) = Base64.decode(s, Base64.NO_WRAP)
    private fun random(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
    private fun seal(k: ByteArray, plain: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES")); iv + doFinal(plain) }
    private fun unseal(k: ByteArray, b: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, b, 0, 12)); doFinal(b, 12, b.size - 12) }

    private fun lock(secret: String, private: ByteArray): JSONObject {
        val salt = random(16)
        return JSONObject().put("salt", b64(salt)).put("rounds", rounds).put("key", b64(seal(Passwords.key(secret, salt, rounds), private)))
    }
    private fun unlock(secret: String, j: JSONObject): ByteArray =
        try { unseal(Passwords.key(secret, raw(j.getString("salt")), j.getInt("rounds")), raw(j.getString("key"))) }
        catch (e: AEADBadTagException) { throw ApiError(403, "wrong code") }

    private fun put(f: File, b: ByteArray) {
        val t = File(f.path + ".tmp"); t.writeBytes(b)
        check(t.renameTo(f)) { "cannot write" }
    }
    private fun readHead() = if (exists) JSONObject(head.readText()) else throw ApiError(409, "no vault yet")
    private fun recoveryOf(s: String) = s.uppercase().filter { it.isLetterOrDigit() }

    fun create(code: String): String {
        if (exists) throw ApiError(409, "a vault exists")
        dir.mkdirs()
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(WRAPPED * 8) }.generateKeyPair()
        val r = SecureRandom()
        val recovery = (1..6).joinToString("-") { (1..4).map { LETTERS[r.nextInt(LETTERS.length)] }.joinToString("") }
        put(head, JSONObject().put("public", b64(pair.public.encoded)).put("code", lock(code, pair.private.encoded))
            .put("recovery", lock(recoveryOf(recovery), pair.private.encoded)).toString().toByteArray())
        key = pair.private
        return recovery
    }

    fun open(code: String, recovery: String) {
        val h = readHead()
        val p = if (recovery.isNotBlank()) unlock(recoveryOf(recovery), h.getJSONObject("recovery")) else unlock(code, h.getJSONObject("code"))
        key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(p))
    }

    fun close() { key = null }
    fun destroy() { mine(); dir.deleteRecursively(); key = null }
    private fun mine() = key ?: throw ApiError(401, "the vault is closed")

    fun changeCode(code: String) { val k = mine(); put(head, readHead().put("code", lock(code, k.encoded)).toString().toByteArray()) }

    private fun items() = File(dir, "items").apply { mkdirs() }
    private fun rsa(mode: Int, k: java.security.Key) = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding").apply { init(mode, k, OAEP) }

    /** id.info: the file's key under the public key, then the sealed description; id.data: the sealed content. */
    fun add(name: String, type: String, source: String, bytes: ByteArray) {
        val public = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(raw(readHead().getString("public"))))
        val k = random(32); val id = UUID.randomUUID().toString()
        val info = JSONObject().put("name", name).put("type", type).put("source", source).put("size", bytes.size).put("at", System.currentTimeMillis())
        put(File(items(), "$id.data"), seal(k, bytes))
        put(File(items(), "$id.info"), rsa(Cipher.ENCRYPT_MODE, public).doFinal(k) + seal(k, info.toString().toByteArray()))
    }

    private fun read(id: String): Pair<ByteArray, JSONObject> {
        val b = File(items(), "${File(id).name}.info").readBytes()
        val k = rsa(Cipher.DECRYPT_MODE, mine()).doFinal(b, 0, WRAPPED)
        return k to JSONObject(String(unseal(k, b.copyOfRange(WRAPPED, b.size))))
    }

    fun list(): List<Vault.Item> { mine(); return items().listFiles { f -> f.extension == "info" }.orEmpty().mapNotNull { f ->
        runCatching { read(f.nameWithoutExtension).second }.getOrNull()?.let { Vault.Item(f.nameWithoutExtension, it.optString("name"), it.optString("type"), it.optLong("size"), it.optLong("at"), it.optString("source")) }
    }.sortedByDescending { it.at } }

    fun get(id: String): ByteArray = unseal(read(id).first, File(items(), "${File(id).name}.data").readBytes())
    fun delete(id: String) { mine(); for (e in listOf("info", "data")) File(items(), "${File(id).name}.$e").delete() }
}
