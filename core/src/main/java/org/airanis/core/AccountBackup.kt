package org.airanis.core

import android.content.Context
import android.net.Uri
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStream

/** The person's account on the server in one encrypted file, made and read by the gateway (/auth/backup). Blocking, slow. */
object AccountBackup {
    /** Streamed to [out]; an answer cut on the way throws: the file is then of no use. */
    fun write(out: OutputStream, password: String) {
        Gateway.http.newCall(Gateway.request("/auth/backup").post(Gateway.body(JSONObject().put("password", password))).build()).execute().use { r ->
            if (!r.isSuccessful) throw ApiError(r.code, said(r))
            r.body!!.byteStream().copyTo(out, 1 shl 16); out.flush()
        }
    }

    data class Back(val documents: Int, val files: Int, val memories: Int, val otherVault: Boolean)

    fun restore(c: Context, uri: Uri, password: String): Back {
        val body = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = runCatching { c.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } }.getOrNull() ?: -1L
            override fun writeTo(sink: BufferedSink) { (c.contentResolver.openInputStream(uri) ?: throw IOException("unreadable")).source().use { sink.writeAll(it) } }
        }
        val j = Gateway.json(Gateway.request("/auth/backup").put(body).header("X-Airanis-Password", Uri.encode(password)))
        return Back(j.optInt("restored"), j.optInt("files"), j.optInt("memories"), j.optString("vault") == "another")
    }

    private fun said(r: okhttp3.Response) = runCatching { JSONObject(r.body!!.string()).optString("detail") }.getOrNull()?.ifBlank { null } ?: "HTTP ${r.code}"
}
