package org.airanis.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Keys made from what a person types (the backup's password, the vault's code), slow on purpose: guessing takes long. */
object Passwords {
    const val ROUNDS = 600_000
    fun key(password: String, salt: ByteArray, rounds: Int): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, rounds, 256)
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded } finally { spec.clearPassword() }
    }
}

/**
 * Everything local mode keeps on the phone, in one encrypted file the person puts where they want: chats, memory, tasks,
 * notes, calendar, documents, pages, the vault (still under its own code), widgets and settings. Not in it: the
 * third-party API's key (sealed by this phone), the models (downloaded again) and the list of what was sent.
 *
 * The file: "AIRBAK1\n", 16 bytes of salt, the rounds of PBKDF2 (4 bytes), then the zip in pieces of 1 MB, each its
 * length (4 bytes) and AES-256-GCM (the piece's number and "last" are its nonce, the head is authenticated): a piece
 * changed, moved or missing is refused. Restoring reads and checks the whole file before it touches anything.
 */
object Backup {
    private const val PIECE = 1 shl 20
    private val MAGIC = "AIRBAK1\n".toByteArray()
    private const val STAGE = "restore.new"
    private const val OLD = "restore.old"
    private const val DONE = "restore.done"

    class WrongPassword : IOException("wrong password, or a damaged file")
    class NotABackup : IOException("not an Airanis backup")

    /** In filesDir but not the person's: rebuilt, or only about this phone. */
    private val LEFT_OUT = setOf(STAGE, OLD, DONE, "vosk-fr", "vosk-fr.tmp", "outbox", "deliveries", "airanis-outgoing.jsonl", "airanis-last-crash.txt", "profileInstalled")
    /** Settings that make sense on another phone. */
    private val SETTINGS = listOf("airanis_assistant", "airanis_local", "airanis_chat", "airanis_cloud", "airanis_tuner", "airanis_look", "airanis_interpreter",
        "airanis_tasks", "airanis_hints", "airanis_drawer", "airanis_location", "airanis_widgets", "airanis_local_model")
    /** In those, what belongs to this phone: a key it sealed, a running download, the widgets' places. */
    private fun ofThisPhone(file: String, key: String) = (file == "airanis_cloud" && key == "key") || (file == "airanis_local_model" && key != "mode") ||
        (file == "airanis_local" && key == "calendars") || (file == "airanis_widgets" && !key.startsWith("def:"))

    private fun prefs(c: Context) = c.getSharedPreferences("airanis_backup", Context.MODE_PRIVATE)
    /** When the last one was made (0: never). */
    fun last(c: Context) = prefs(c).getLong("last", 0)

    // ---- the encrypted stream ------------------------------------------------------------------------------------------

    private fun nonce(n: Long, last: Boolean) = ByteBuffer.allocate(12).putLong(n).putInt(if (last) 1 else 0).array()
    private fun cipher(mode: Int, key: ByteArray, n: Long, last: Boolean, head: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(n, last))); updateAAD(head) }

    private class Sealer(private val out: OutputStream, private val key: ByteArray, private val head: ByteArray) : OutputStream() {
        private val buf = ByteArray(PIECE); private var used = 0; private var n = 0L; private var closed = false
        private fun piece(last: Boolean) {
            val sealed = cipher(Cipher.ENCRYPT_MODE, key, n++, last, head).doFinal(buf, 0, used)
            out.write(ByteBuffer.allocate(4).putInt(if (last) -sealed.size else sealed.size).array()); out.write(sealed); used = 0
        }
        override fun write(b: Int) = write(byteArrayOf(b.toByte()))
        override fun write(b: ByteArray, off: Int, len: Int) {
            var from = off; var left = len
            while (left > 0) {
                if (used == PIECE) piece(false)
                val k = minOf(left, PIECE - used)
                System.arraycopy(b, from, buf, used, k); used += k; from += k; left -= k
            }
        }
        override fun close() { if (closed) return; closed = true; piece(true); out.flush() }
    }

    private class Opener(input: InputStream, private val key: ByteArray, private val head: ByteArray) : InputStream() {
        private val src = DataInputStream(input); private var piece = ByteArray(0); private var at = 0; private var n = 0L; private var end = false
        private fun next(): Boolean {
            while (at >= piece.size) {
                if (end) return false
                val size = src.readInt(); val last = size < 0; val k = Math.abs(size)
                if (k !in 16..PIECE + 16) throw WrongPassword()
                val sealed = ByteArray(k).also(src::readFully)
                piece = try { cipher(Cipher.DECRYPT_MODE, key, n++, last, head).doFinal(sealed) } catch (e: AEADBadTagException) { throw WrongPassword() }
                at = 0; end = last
            }
            return true
        }
        override fun read(): Int = if (next()) piece[at++].toInt() and 255 else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!next()) return -1
            val k = minOf(len, piece.size - at); System.arraycopy(piece, at, b, off, k); at += k; return k
        }
        /** To the last piece: a file cut short is refused even if the zip looked whole. */
        fun finish() { val b = ByteArray(8192); while (read(b) >= 0) { /* checked */ } }
    }

    // ---- making one ----------------------------------------------------------------------------------------------------

    /** Blocking, slow. [out] is closed by the caller. */
    fun write(c: Context, out: OutputStream, password: String, rounds: Int = Passwords.ROUNDS) {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val head = MAGIC + salt + ByteBuffer.allocate(4).putInt(rounds).array()
        out.write(head)
        ZipOutputStream(Sealer(out, Passwords.key(password, salt, rounds), head)).use { zip ->
            fun text(name: String, s: String) { zip.putNextEntry(ZipEntry(name)); zip.write(s.toByteArray()); zip.closeEntry() }
            text("about.json", JSONObject().put("format", 1).put("at", System.currentTimeMillis()).put("files", c.filesDir.path).toString())
            text("settings.json", settings(c).toString())
            text("memory.json", LocalMemory.dump().toString())
            c.filesDir.listFiles().orEmpty().filter { it.name !in LEFT_OUT }.forEach { top ->
                top.walkTopDown().filter { it.isFile }.forEach { f ->
                    // A file deleted meanwhile is left out; one that cannot be read stops the backup, which would lie.
                    if (f.exists()) f.inputStream().use { i ->
                        zip.putNextEntry(ZipEntry("files/" + f.relativeTo(c.filesDir).invariantSeparatorsPath).apply { time = f.lastModified() })
                        i.copyTo(zip); zip.closeEntry()
                    }
                }
            }
        }
        out.flush()
    }

    /** Told once the file is really closed. */
    fun done(c: Context) = prefs(c).edit().putLong("last", System.currentTimeMillis()).apply()

    private fun settings(c: Context) = JSONObject().apply {
        for (name in SETTINGS) put(name, JSONObject().apply {
            c.getSharedPreferences(name, Context.MODE_PRIVATE).all.filterKeys { !ofThisPhone(name, it) }.forEach { (k, v) ->
                val (type, value) = when (v) {
                    is Boolean -> "b" to v; is Int -> "i" to v; is Long -> "l" to v; is Float -> "f" to v.toDouble(); is String -> "s" to v
                    is Set<*> -> "S" to JSONArray(v.toList()); else -> return@forEach
                }
                put(k, JSONObject().put("t", type).put("v", value))
            }
        })
    }

    // ---- restoring one -------------------------------------------------------------------------------------------------

    /**
     * Blocking, slow: puts back what [input] holds, in place of what the phone keeps. Nothing is touched unless the
     * whole file was read and checked. The app must start again afterwards (what screens and stores hold is old).
     */
    fun restore(c: Context, input: InputStream, password: String) {
        val stage = File(c.filesDir, STAGE).apply { deleteRecursively(); mkdirs() }
        try {
            val head = ByteArray(MAGIC.size + 20)
            try { DataInputStream(input).readFully(head) } catch (e: java.io.EOFException) { throw NotABackup() }
            if (!head.copyOf(MAGIC.size).contentEquals(MAGIC)) throw NotABackup()
            val rounds = ByteBuffer.wrap(head, MAGIC.size + 16, 4).int
            if (rounds !in 1..10_000_000) throw NotABackup()
            val opener = Opener(input, Passwords.key(password, head.copyOfRange(MAGIC.size, MAGIC.size + 16), rounds), head)
            val texts = mutableMapOf<String, String>()
            try {
                val zip = ZipInputStream(opener)
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (!e.name.startsWith("files/")) { texts[e.name] = zip.readBytes().toString(Charsets.UTF_8); continue }
                    val f = File(stage, e.name)
                    if (!f.canonicalPath.startsWith(File(stage, "files").canonicalPath + File.separator)) throw NotABackup()
                    f.parentFile!!.mkdirs()
                    f.outputStream().use { zip.copyTo(it) }
                    if (e.time > 0) f.setLastModified(e.time)
                }
                opener.finish()
            } catch (e: java.io.EOFException) { throw WrongPassword() }
            val about = JSONObject(texts["about.json"] ?: throw NotABackup())
            if (about.optInt("format") != 1) throw IOException("made by a newer version of the app")
            val settings = JSONObject(texts["settings.json"] ?: throw NotABackup())
            val memory = JSONArray(texts["memory.json"] ?: throw NotABackup())
            val files = File(stage, "files").apply { mkdirs() }
            moved(files, about.optString("files"), c.filesDir.path)
            swap(c, files) { LocalMemory.load(memory) }
            apply(c, settings)
        } finally { stage.deleteRecursively() }
    }

    /** Messages name their pictures by path: the app's folder may not be the same on this phone. */
    private fun moved(files: File, from: String, to: String) {
        if (from.isBlank() || from == to) return
        fun json(s: String) = s.replace("/", "\\/")         // as JSONObject writes it
        files.walkTopDown().filter { it.isFile && it.extension == "json" && it.relativeTo(files).path.startsWith("conversations") }.forEach { f ->
            val s = f.readText()
            val t = s.replace("$from/", "$to/").replace(json("$from/"), json("$to/"))
            if (t != s) { val at = f.lastModified(); f.writeText(t); f.setLastModified(at) }
        }
    }

    /** The present files aside, the new ones in, [then]; everything back as it was if any of it fails. */
    private fun swap(c: Context, files: File, then: () -> Unit) {
        recover(c)
        val old = File(c.filesDir, OLD).apply { mkdirs() }
        fun move(a: File, b: File) { if (!a.renameTo(b)) throw IOException("cannot move ${a.name}") }
        try {
            c.filesDir.listFiles().orEmpty().filter { it.name !in LEFT_OUT }.forEach { move(it, File(old, it.name)) }
            files.listFiles().orEmpty().filter { it.name !in LEFT_OUT }.forEach { move(it, File(c.filesDir, it.name)) }
            then()
            move(old, File(c.filesDir, DONE).apply { deleteRecursively() })        // from here on, the new files are the ones
        } catch (e: Throwable) { recover(c); throw e }
        File(c.filesDir, DONE).deleteRecursively()
    }

    /** At each start: a restore cut in the middle (the phone switched off) is undone. */
    fun recover(c: Context) {
        val old = File(c.filesDir, OLD)
        if (!old.isDirectory) return
        val before = old.listFiles().orEmpty()
        // The files set aside come back; the new ones beside them go only once theirs is there to take their place.
        before.forEach { f -> File(c.filesDir, f.name).deleteRecursively(); f.renameTo(File(c.filesDir, f.name)) }
        old.delete()
    }

    private fun apply(c: Context, settings: JSONObject) {
        for (name in SETTINGS) {
            val o = settings.optJSONObject(name) ?: continue
            val p = c.getSharedPreferences(name, Context.MODE_PRIVATE)
            p.edit().apply {
                p.all.keys.filter { !ofThisPhone(name, it) }.forEach { remove(it) }
                o.keys().asSequence().filter { !ofThisPhone(name, it) }.forEach { k ->
                    val v = o.getJSONObject(k)
                    when (v.optString("t")) {
                        "b" -> putBoolean(k, v.getBoolean("v")); "i" -> putInt(k, v.getInt("v")); "l" -> putLong(k, v.getLong("v"))
                        "f" -> putFloat(k, v.getDouble("v").toFloat()); "s" -> putString(k, v.getString("v"))
                        "S" -> putStringSet(k, v.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) } }.toSet())
                    }
                }
            }.commit()
        }
    }

    /** After a restore: a new process, which knows only the restored files. */
    fun startAgain(a: android.app.Activity) {
        runCatching { Alarms.schedule(a) }
        a.packageManager.getLaunchIntentForPackage(a.packageName)?.let {
            a.startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)) }
        a.finishAffinity()
        Runtime.getRuntime().exit(0)
    }
}
