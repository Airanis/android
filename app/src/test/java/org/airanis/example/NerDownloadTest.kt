package org.airanis.example

import okhttp3.OkHttpClient
import okhttp3.Request
import org.airanis.core.Airanis
import org.airanis.core.anonymize.NerModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The name finder's archive: installed when it is the expected one, else nothing of it stays and the old one is kept. */
@RunWith(RobolectricTestRunner::class)
class NerDownloadTest {
    private fun archive(text: String) = ByteArrayOutputStream().also { o ->
        ZipOutputStream(o).use { z -> for (n in listOf("NOTICE.txt", "model.onnx", "model.onnx.data", "tokenizer.json")) {
            z.putNextEntry(ZipEntry("folder/$n")); z.write("$text $n".toByteArray()); z.closeEntry() } }
    }.toByteArray()

    private fun install(data: ByteArray, sha: String) = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
        Thread { runCatching { server.accept().use { s ->
            s.getInputStream().bufferedReader().let { r -> while (!r.readLine().isNullOrEmpty()) { } }
            s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(data); flush() }
        } } }.start()
        NerModel.install(Airanis.context, OkHttpClient().newCall(Request.Builder().url("http://127.0.0.1:${server.localPort}/").build()), sha) { }
    }

    @Test fun onlyTheExpectedArchive() {
        val c = Airanis.context
        val good = archive("one")
        val sha = MessageDigest.getInstance("SHA-256").digest(good).joinToString("") { "%02x".format(it) }
        assertFalse(NerModel.ready(c))
        assertTrue(runCatching { install(archive("other"), sha) }.isFailure)
        assertFalse(NerModel.ready(c))
        install(good, sha)
        assertTrue(NerModel.ready(c))
        assertTrue(runCatching { install(archive("other"), sha) }.isFailure)
        assertEquals("one model.onnx", File(NerModel.dir(c), "model.onnx").readText())
        assertFalse(File(NerModel.dir(c).parentFile, "${NerModel.NAME}.tmp").exists())
        NerModel.delete(c)
    }
}
