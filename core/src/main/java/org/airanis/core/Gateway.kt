package org.airanis.core

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class ApiError(val status: Int, message: String) : IOException(message)

/** HTTP client of the gateway: adds the token, renews it before it expires and once more after a 401. */
object Gateway {
    val JSON = "application/json; charset=utf-8".toMediaType()

    /** Local mode, or a generic app whose server is not chosen yet. */
    private val serverless get() = Airanis.config.local || Airanis.config.gatewayUrl.isBlank()

    /** For every client that carries a sign-in: HTTPS only, redirects included, even in an app whose manifest allows
     *  plain HTTP (a generic app: local mode may use a model on the home network). */
    fun httpsOnly(b: OkHttpClient.Builder): OkHttpClient.Builder =
        b.connectionSpecs(listOf(okhttp3.ConnectionSpec.MODERN_TLS)).followSslRedirects(false)

    private val authInterceptor = Interceptor { chain ->
        // Local mode: there is no server; whatever asks for one fails at once, as offline would.
        if (serverless) throw IOException("no server")
        val auth = Auth(Airanis.context)
        val token = auth.token ?: auth.refreshBlocking()
        fun send(t: String?): Response = chain.proceed(chain.request().newBuilder()
            .apply { if (t != null) header("Authorization", "Bearer $t") }.build())
        val first = send(token)
        if (first.code != 401 || token == null) return@Interceptor first
        first.close()
        send(auth.refreshBlocking())
    }

    val http: OkHttpClient by lazy {
        httpsOnly(OkHttpClient.Builder())
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)      // streamed answers can be long; calls are cancelled by the caller
            // A message carries the conversation's sounds and documents (up to 20 MB): a slow mobile upload may pause
            // longer than OkHttp's 10 s default without being lost.
            .writeTimeout(120, TimeUnit.SECONDS)
            .addInterceptor(authInterceptor)
            .build()
    }

    /** Local mode has no server: a valid address that never resolves (.invalid), so a request is refused by the
     *  interceptor as an IOException (like being offline) instead of an IllegalArgumentException when it is built,
     *  which closed the app from a background thread. */
    fun url(path: String) = (if (serverless) "https://airanis.invalid" else Airanis.config.gatewayUrl) + path

    fun request(path: String) = Request.Builder().url(url(path))

    /** Blocking: call from Dispatchers.IO. */
    fun json(builder: Request.Builder): JSONObject = http.newCall(builder.build()).execute().use { r ->
        val body = r.body?.string().orEmpty()
        if (!r.isSuccessful) throw ApiError(r.code, runCatching { JSONObject(body).optString("detail") }.getOrNull()?.ifBlank { null } ?: "HTTP ${r.code}")
        if (body.isBlank()) JSONObject() else JSONObject(body)
    }

    fun body(json: JSONObject) = json.toString().toRequestBody(JSON)
    /** A body sent once: the connection lost while waiting for the answer, the HTTP client does not send it again by itself
     *  (what adds or removes something would be done twice). */
    fun once(json: JSONObject): okhttp3.RequestBody = body(json).let { b -> object : okhttp3.RequestBody() {
        override fun contentType() = b.contentType()
        override fun contentLength() = b.contentLength()
        override fun isOneShot() = true
        override fun writeTo(sink: okio.BufferedSink) = b.writeTo(sink)
    } }
    fun body(json: JSONArray) = json.toString().toRequestBody(JSON)
}
