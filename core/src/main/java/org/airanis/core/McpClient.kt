package org.airanis.core

import android.content.Context
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Outside services (MCP servers) without a server of the installation: the phone calls them itself, over streamable HTTP,
 * and signs in to them (OAuth, as the MCP specification describes it). Kept on this phone only, their keys sealed
 * ([TokenVault]). The web and desktop apps do the same (js/mcp.js). Every call blocks: Dispatchers.IO.
 */
object McpClient {
    private const val PROTOCOL = "2025-06-18"
    private const val PORT = 47813
    private const val MOST = 20
    private const val MOST_TOOLS = 60
    private const val MAX_ANSWER = 40_000
    private const val MAX_BODY = 4_000_000L
    private const val SIGN_IN_MINUTES = 5L
    private val JSON = "application/json".toMediaType()

    /** The return address to declare in a service that wants an application made by hand. */
    const val REDIRECT = "http://127.0.0.1:$PORT/connected"

    private class SignIn(val www: String) : IOException("signed out")
    private class Refused(message: String, val gone: Boolean) : IOException(message)
    private class Session(val id: String) { @Volatile var version = "" }
    private class Waiting(val id: String, val verifier: String, val back: String, val oauth: JSONObject, val issuer: String)

    private val sessions = ConcurrentHashMap<String, Session>()
    private val waiting = ConcurrentHashMap<String, Waiting>()
    private val last = AtomicInteger()

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("airanis_connections", Context.MODE_PRIVATE)
    private fun text(id: Int, vararg a: Any) = Airanis.context.getString(id, *a)

    // Kept on the phone ------------------------------------------------------------------------------------------------

    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    private fun records(c: Context): List<JSONObject> = runCatching { JSONArray(prefs(c).getString("list", "[]")) }.getOrNull().objects()
    private fun record(c: Context, id: String) = records(c).firstOrNull { it.optString("id") == id }
    /** Changes the kept record; one removed meanwhile stays removed. */
    @Synchronized private fun keep(c: Context, rec: JSONObject, new: Boolean = false) {
        val all = records(c).toMutableList()
        val i = all.indexOfFirst { it.optString("id") == rec.optString("id") }
        if (i >= 0) all[i] = rec else if (new) all += rec else return
        prefs(c).edit().putString("list", JSONArray(all).toString()).apply()
    }
    private fun secrets(c: Context, id: String): JSONObject =
        prefs(c).getString("s:$id", null)?.let(TokenVault::open)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
    private fun keepSecrets(c: Context, id: String, s: JSONObject) = prefs(c).edit().putString("s:$id", TokenVault.seal(s.toString())).apply()

    private fun shown(r: JSONObject, authorize: String = "") = ConnectionsApi.Connection(r.optString("id"), r.optString("label"), r.optString("url"),
        r.optString("state"), r.optString("error"), r.optJSONArray("tools").objects().map { it.optString("name") }, authorize, r.optBoolean("real"))

    // HTTP -------------------------------------------------------------------------------------------------------------

    /** https anywhere; http for the home network only. Never with a password in the address. */
    private fun allowed(url: HttpUrl) = url.username.isEmpty() && url.password.isEmpty() && (url.isHttps || CloudApi.homeHttp(url.toString()))
    private fun address(url: String): HttpUrl = url.trim().toHttpUrlOrNull()?.takeIf(::allowed) ?: throw IOException(text(R.string.airanis_connection_https))

    private val http: OkHttpClient by lazy {
        // Each redirect is checked too; the key never goes to another host (OkHttp drops it).
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS)
            .addNetworkInterceptor { chain -> if (!allowed(chain.request().url)) throw IOException(text(R.string.airanis_connection_https)); chain.proceed(chain.request()) }.build()
    }

    private fun execute(r: Request, call: LocalCall? = null): Response = try {
        http.newCall(r).also { call?.attach(it) }.execute()
    } catch (e: IOException) {
        call?.check()
        throw IOException(text(if (e is java.io.InterruptedIOException) R.string.airanis_connection_slow else R.string.airanis_connection_down, r.url.host), e)
    }

    private fun Response.limited(): String = body?.source()?.let { s ->
        if (s.request(MAX_BODY + 1)) throw IOException("${request.url.host}: too long an answer")
        s.buffer.readUtf8()
    }.orEmpty()

    /** The JSON-RPC answer [id]: JSON, or the event of a stream that carries it. */
    private fun answer(r: Response, id: Int): JSONObject? {
        fun mine(raw: String): JSONObject? = when (val v = runCatching { JSONTokener(raw).nextValue() }.getOrNull()) {
            is JSONObject -> listOf(v); is JSONArray -> v.objects(); else -> emptyList()
        }.firstOrNull { it.opt("id")?.toString() == id.toString() && (it.has("result") || it.has("error")) }
        if (r.header("Content-Type")?.contains("text/event-stream", true) != true) return mine(r.limited())
        val source = r.body?.source() ?: return null
        val data = StringBuilder()
        var total = 0L
        while (true) {
            val line = source.readUtf8Line()
            if (line != null) { total += line.length; if (total > MAX_BODY) throw IOException("${r.request.url.host}: too long an answer") }
            if (line != null && line.startsWith("data:")) { if (data.isNotEmpty()) data.append('\n'); data.append(line.substring(5).removePrefix(" ")) }
            else if (line.isNullOrEmpty() && data.isNotEmpty()) { mine(data.toString())?.let { return it }; data.clear() }
            if (line == null) return null
        }
    }

    private fun send(c: Context, rec: JSONObject, message: JSONObject, call: LocalCall?, again: Boolean = false): Response {
        val id = rec.optString("id")
        var s = secrets(c, id)
        fun renewable() = s.optString("token").isEmpty() && s.optString("refresh").isNotEmpty()
        val until = s.optLong("expires")
        if (renewable() && until in 1 until System.currentTimeMillis()) { renew(c, rec, s.optString("access")); s = secrets(c, id) }
        val bearer = s.optString("token").ifEmpty { s.optString("access") }
        val session = sessions[id]
        val r = execute(Request.Builder().url(address(rec.optString("url"))).header("Accept", "application/json, text/event-stream").apply {
            if (bearer.isNotEmpty()) header("Authorization", "Bearer $bearer")
            if (!session?.id.isNullOrEmpty()) header("Mcp-Session-Id", session!!.id)
            if (!session?.version.isNullOrEmpty()) header("MCP-Protocol-Version", session!!.version)
        }.post(message.toString().toRequestBody(JSON)).build(), call)
        if (r.code != 401) return r
        val www = r.header("WWW-Authenticate").orEmpty()
        r.close()
        if (renewable() && !again) { renew(c, rec, s.optString("access")); return send(c, rec, message, call, again = true) }
        throw SignIn(www)
    }

    private fun rpc(c: Context, rec: JSONObject, method: String, params: JSONObject, call: LocalCall? = null, again: Boolean = false): JSONObject {
        val key = rec.optString("id")
        if (method != "initialize" && !sessions.containsKey(key)) start(c, rec, call)
        val id = last.incrementAndGet()
        val host = rec.optString("url").toHttpUrlOrNull()?.host.orEmpty()
        val r = send(c, rec, JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params), call)
        val j = r.use {
            // The session ended on their side: a new one, once.
            if (it.code == 404 && !sessions[key]?.id.isNullOrEmpty() && !again) { sessions.remove(key); null }
            else {
                if (!it.isSuccessful) throw IOException("$host: HTTP ${it.code}")
                if (method == "initialize") sessions[key] = Session(it.header("Mcp-Session-Id").orEmpty())
                try { answer(it, id) } catch (e: IOException) { call?.check(); throw e } ?: throw IOException(text(R.string.airanis_connection_not_mcp, host))
            }
        } ?: return rpc(c, rec, method, params, call, again = true)
        j.optJSONObject("error")?.let { throw IOException(it.optString("message").ifBlank { "error ${it.optInt("code")}" }.take(500)) }
        return j.optJSONObject("result") ?: JSONObject()
    }

    private fun start(c: Context, rec: JSONObject, call: LocalCall? = null): JSONObject {
        val key = rec.optString("id")
        sessions.remove(key)
        try {
            val got = rpc(c, rec, "initialize", JSONObject().put("protocolVersion", PROTOCOL).put("capabilities", JSONObject())
                .put("clientInfo", JSONObject().put("name", "airanis").put("version", "1")), call)
            sessions[key]?.version = got.optString("protocolVersion").ifBlank { PROTOCOL }
            send(c, rec, JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized"), call).close()
            return got
        } catch (e: Exception) { sessions.remove(key); throw e }
    }

    // Sign-in (OAuth 2.1 with PKCE) ------------------------------------------------------------------------------------

    private fun random() = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))

    private fun document(urls: List<String?>): JSONObject? = urls.filterNotNull().firstNotNullOfOrNull { u ->
        runCatching { execute(Request.Builder().url(address(u)).header("Accept", "application/json").build()).use { r -> if (r.isSuccessful) JSONObject(r.limited()) else null } }.getOrNull()
    }

    private fun HttpUrl.origin() = "$scheme://$host" + if (port == HttpUrl.defaultPort(scheme)) "" else ":$port"
    private fun HttpUrl.path() = encodedPath.trimEnd('/')
    private fun JSONArray?.strings() = if (this == null) emptyList() else (0 until length()).map { optString(it) }

    /** Where a server's sign-in is: RFC 9728, then RFC 8414 (or OpenID Connect): (server, resource, scope). */
    private fun discover(rec: JSONObject, www: String): Triple<JSONObject, String, String> {
        val at = address(rec.optString("url"))
        fun notMcp(host: String) = IOException(text(R.string.airanis_connection_not_mcp, host))
        val found = document(listOf(Regex("resource_metadata=\"([^\"]+)\"", RegexOption.IGNORE_CASE).find(www)?.groupValues?.get(1),
            at.path().takeIf { it.isNotEmpty() }?.let { "${at.origin()}/.well-known/oauth-protected-resource$it" }, "${at.origin()}/.well-known/oauth-protected-resource"))
        val resource = found?.optString("resource").orEmpty()
        if (resource.isNotEmpty() && resource.toHttpUrlOrNull()?.origin() != at.origin()) throw notMcp(at.host)
        val issuer = address(found?.optJSONArray("authorization_servers").strings().firstOrNull() ?: at.origin())
        val o = issuer.origin(); val p = issuer.path()
        val server = document(listOf("$o/.well-known/oauth-authorization-server$p", "$o/.well-known/openid-configuration$p",
            if (p.isEmpty()) null else "$o$p/.well-known/openid-configuration"))
            ?: JSONObject().put("authorization_endpoint", "$o/authorize").put("token_endpoint", "$o/token").put("registration_endpoint", "$o/register")
        if (server.has("code_challenge_methods_supported") && "S256" !in server.optJSONArray("code_challenge_methods_supported").strings()) throw notMcp(issuer.host)
        for (k in listOf("authorization_endpoint", "token_endpoint")) address(server.optString(k))
        val scope = Regex("scope=\"([^\"]+)\"", RegexOption.IGNORE_CASE).find(www)?.groupValues?.get(1) ?: found?.optJSONArray("scopes_supported").strings().joinToString(" ")
        return Triple(server, resource.ifEmpty { rec.optString("url") }, scope)
    }

    /** Prepares the sign-in and waits for it in the background; gives the page to open. */
    private fun authorize(c: Context, rec: JSONObject, www: String): String {
        val id = rec.optString("id")
        val (server, resource, scope) = discover(rec, www)
        val loopback = InetAddress.getByName("127.0.0.1")
        // Another free port when that one is taken: only for a service that registers the app by itself.
        val given = secrets(c, id).optJSONObject("given")
        listener?.let { runCatching { it.close() } }
        val socket = runCatching { ServerSocket(PORT, 5, loopback) }.getOrElse { if (given != null) throw it; ServerSocket(0, 5, loopback) }
        listener = socket
        try {
            val back = "http://127.0.0.1:${socket.localPort}/connected"
            val client = given ?: run {
                fun needed() = IOException(text(R.string.airanis_connection_needs_client, REDIRECT))
                val register = server.optString("registration_endpoint").ifBlank { throw needed() }
                execute(Request.Builder().url(address(register)).post(JSONObject().put("client_name", "Airanis").put("redirect_uris", JSONArray(listOf(back)))
                    .put("grant_types", JSONArray(listOf("authorization_code", "refresh_token"))).put("response_types", JSONArray(listOf("code")))
                    .put("token_endpoint_auth_method", "none").apply { if (scope.isNotBlank()) put("scope", scope) }.toString().toRequestBody(JSON)).build())
                    .use { r -> if (!r.isSuccessful) throw needed(); JSONObject(r.limited()) }
            }
            val verifier = random(); val state = random()
            val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
            val page = address(server.getString("authorization_endpoint")).newBuilder().apply {
                for ((k, v) in listOf("response_type" to "code", "client_id" to client.optString("client_id"), "redirect_uri" to back, "state" to state,
                    "code_challenge" to challenge, "code_challenge_method" to "S256", "resource" to resource, "scope" to scope)) if (v.isNotEmpty()) setQueryParameter(k, v)
            }.build()
            waiting.clear()                                            // one sign-in at a time: the listener is one
            waiting[state] = Waiting(id, verifier, back, JSONObject().put("client", client).put("token_endpoint", server.getString("token_endpoint")).put("resource", resource),
                server.optString("issuer"))
            keep(c, rec.put("state", "authorize").put("error", ""))
            // The browser is in front meanwhile: held awake, or Android may freeze the app before the answer comes.
            Thread({ KeepAliveService.around(c) { listen(c, socket, id) } }, "airanis-sign-in").start()
            return page.toString()
        } catch (e: Exception) { runCatching { socket.close() }; throw e }
    }

    @Volatile private var listener: ServerSocket? = null

    /** Answers the browser that comes back from the service's page, on this phone only (127.0.0.1). */
    private fun listen(c: Context, socket: ServerSocket, id: String) {
        val end = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(SIGN_IN_MINUTES)
        socket.use { server ->
            while (waiting.values.any { it.id == id }) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) break
                server.soTimeout = left.toInt()
                val s = try { server.accept() } catch (e: IOException) { break }
                s.use {
                    runCatching {
                        it.soTimeout = 5000
                        val path = it.getInputStream().bufferedReader().readLine().orEmpty().split(' ').getOrElse(1) { "" }
                        val url = "http://127.0.0.1$path".toHttpUrlOrNull()
                        val w = url?.takeIf { u -> u.encodedPath == "/connected" }?.queryParameter("state")?.let(waiting::remove)
                        val said = text(if (w != null) R.string.airanis_connection_back else R.string.airanis_unavailable)
                        val html = ("<!DOCTYPE html><meta charset=utf-8><meta name=viewport content=\"width=device-width\"><meta name=color-scheme content=\"light dark\">" +
                            "<body style=\"font:18px sans-serif;margin:3em 1.5em\"><p>${android.text.Html.escapeHtml(said)}</p>").toByteArray()
                        it.getOutputStream().apply {
                            write(("HTTP/1.1 ${if (w != null) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.size}\r\n" +
                                "Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nContent-Security-Policy: default-src 'none'; style-src 'unsafe-inline'\r\nConnection: close\r\n\r\n").toByteArray())
                            write(html); flush()
                        }
                        if (w != null) finish(c, w, url)
                    }
                }
            }
        }
        // Nobody came back: "Sign in" offers it again.
        waiting.entries.removeAll { it.value.id == id }
        if (listener === socket) record(c, id)?.takeIf { it.optString("state") == "authorize" }?.let { keep(c, it.put("state", "signed_out")) }
    }

    private fun finish(c: Context, w: Waiting, url: HttpUrl) {
        val rec = record(c, w.id) ?: return
        try {
            val code = url.queryParameter("code").orEmpty(); val iss = url.queryParameter("iss").orEmpty()
            if (url.queryParameter("error") != null || code.isEmpty() || (iss.isNotEmpty() && w.issuer.isNotEmpty() && iss != w.issuer)) throw IOException(text(R.string.airanis_connection_refused))
            tokens(c, rec, w.oauth, mapOf("grant_type" to "authorization_code", "code" to code, "redirect_uri" to w.back, "code_verifier" to w.verifier))
            connect(c, rec)
        } catch (e: Exception) { keep(c, rec.put("state", "failed").put("error", if (e is SignIn) text(R.string.airanis_connection_refused) else e.message.orEmpty())) }
    }

    private fun tokens(c: Context, rec: JSONObject, oauth: JSONObject, fields: Map<String, String>) {
        val client = oauth.getJSONObject("client")
        val id = client.optString("client_id"); val secret = client.optString("client_secret")
        val basic = secret.isNotEmpty() && client.optString("token_endpoint_auth_method") == "client_secret_basic"
        val form = FormBody.Builder().apply {
            fields.forEach { (k, v) -> add(k, v) }
            add("client_id", id); add("resource", oauth.optString("resource"))
            if (secret.isNotEmpty() && !basic) add("client_secret", secret)
        }.build()
        fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
        val (code, j) = execute(Request.Builder().url(address(oauth.optString("token_endpoint"))).header("Accept", "application/json")
            .apply { if (basic) header("Authorization", okhttp3.Credentials.basic(enc(id), enc(secret))) }.post(form).build())
            .use { r -> r.code to (runCatching { JSONObject(r.limited()) }.getOrNull() ?: JSONObject()) }
        val access = j.optString("access_token")
        if (code !in 200..299 || access.isEmpty()) throw Refused(text(R.string.airanis_connection_refused), code == 400 || code == 401)
        val s = secrets(c, rec.optString("id"))
        j.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { s.put("refresh", it) }
        val seconds = j.optLong("expires_in")
        keepSecrets(c, rec.optString("id"), s.put("access", access).put("expires", if (seconds > 0) System.currentTimeMillis() + (seconds - 30) * 1000 else 0L).put("oauth", oauth))
    }

    private val renewing = Any()

    /** Two calls at once: a refresh token often works once, so the second finds what the first one got. */
    private fun renew(c: Context, rec: JSONObject, used: String) = synchronized(renewing) {
        val s = secrets(c, rec.optString("id"))
        if (s.optString("access") != used) return@synchronized
        try { tokens(c, rec, s.getJSONObject("oauth"), mapOf("grant_type" to "refresh_token", "refresh_token" to s.optString("refresh"))) }
        catch (e: Refused) { throw if (e.gone) SignIn("") else e }
    }

    // What the app uses ------------------------------------------------------------------------------------------------

    private fun connect(c: Context, rec: JSONObject) {
        val about = start(c, rec)
        val tools = mutableListOf<JSONObject>()
        var cursor = ""
        for (n in 0 until 10) {
            val got = rpc(c, rec, "tools/list", JSONObject().apply { if (cursor.isNotEmpty()) put("cursor", cursor) })
            tools += got.optJSONArray("tools").objects()
            cursor = got.optString("nextCursor")
            if (cursor.isEmpty() || tools.size >= MOST_TOOLS) break
        }
        rec.put("tools", JSONArray(tools.filter { it.optString("name").isNotBlank() }.take(MOST_TOOLS).map { t ->
            JSONObject().put("name", t.optString("name")).put("description", t.optString("description").ifBlank { t.optString("title") }.take(1000))
                .put("parameters", t.optJSONObject("inputSchema") ?: JSONObject().put("type", "object").put("properties", JSONObject()))
                .put("readOnly", t.optJSONObject("annotations")?.optBoolean("readOnlyHint") == true)
        }))
        if (!rec.optBoolean("named")) about.optJSONObject("serverInfo").let { i ->
            rec.put("label", (i?.optString("title").orEmpty().ifBlank { i?.optString("name").orEmpty() }.ifBlank { rec.optString("url").toHttpUrlOrNull()?.host.orEmpty() }).take(60)) }
        keep(c, rec.put("state", "connected").put("error", ""))
    }

    /** Connects, or gives the page where to sign in ([ConnectionsApi.Connection.authorize]). */
    private fun open(c: Context, rec: JSONObject): ConnectionsApi.Connection = try {
        connect(c, rec); shown(rec)
    } catch (e: SignIn) {
        if (secrets(c, rec.optString("id")).optString("token").isNotEmpty()) throw IOException(text(R.string.airanis_connection_refused))
        val page = authorize(c, rec, e.www)
        shown(rec, page)
    }

    fun list(c: Context): List<ConnectionsApi.Connection> = records(c).map {
        // The app was closed during a sign-in: nothing listens any more.
        if (it.optString("state") == "authorize" && waiting.values.none { w -> w.id == it.optString("id") } && listener?.isClosed != false) it.put("state", "signed_out")
        shown(it)
    }

    fun add(c: Context, form: JSONObject): ConnectionsApi.Connection {
        val url = address(form.optString("url"))
        if (records(c).size >= MOST) throw IOException(text(R.string.airanis_connection_many, MOST))
        val label = form.optString("label").trim().take(60)
        val rec = JSONObject().put("id", UUID.randomUUID().toString()).put("url", url.toString()).put("label", label.ifEmpty { url.host })
            .put("named", label.isNotEmpty()).put("state", "connecting").put("tools", JSONArray())
        val id = rec.getString("id")
        keepSecrets(c, id, JSONObject().put("token", form.optString("token").trim()).apply {
            form.optString("client_id").trim().takeIf { it.isNotEmpty() }?.let { put("given", JSONObject().put("client_id", it).put("client_secret", form.optString("client_secret").trim())) } })
        keep(c, rec, new = true)
        return try { open(c, rec) } catch (e: Exception) { remove(c, id); throw e }        // refused: nothing kept, to correct
    }

    fun again(c: Context, id: String): ConnectionsApi.Connection {
        val rec = record(c, id) ?: throw IOException(text(R.string.airanis_unavailable))
        return try { open(c, rec) } catch (e: Exception) { keep(c, rec.put("state", "failed").put("error", e.message.orEmpty())); throw e }
    }

    @Synchronized fun remove(c: Context, id: String) {
        sessions.remove(id)
        waiting.entries.removeAll { it.value.id == id }
        prefs(c).edit().remove("s:$id").putString("list", JSONArray(records(c).filter { it.optString("id") != id }).toString()).apply()
    }

    /** [real]: this service receives the real values that the model only sees as tokens. */
    fun setReal(c: Context, id: String, real: Boolean) { record(c, id)?.let { keep(c, it.put("real", real)) } }

    /** A tool of a connected service: [spec] is what the model gets, [name] the service's own. */
    class Tool(val spec: LocalLlm.ToolSpec, val connection: String, val name: String, val label: String, val host: String, val real: Boolean, val readOnly: Boolean)

    private fun plain(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace(Regex("[^A-Za-z0-9]+"), "_").trim('_')
    fun prefix(label: String) = plain(label).ifEmpty { "service" }.lowercase().take(20)

    fun tools(c: Context): List<Tool> {
        val names = HashSet<String>()
        return records(c).filter { it.optString("state") == "connected" }.flatMap { r ->
            r.optJSONArray("tools").objects().map { t ->
                val own = t.optString("name")
                val base = "${prefix(r.optString("label"))}__${own.replace(Regex("[^A-Za-z0-9_-]"), "_")}".take(60)
                val name = generateSequence(1) { it + 1 }.map { if (it == 1) base else "${base}_$it" }.first(names::add)
                Tool(LocalLlm.ToolSpec(name, "[${r.optString("label")}] ${t.optString("description")}", t.optJSONObject("parameters") ?: JSONObject().put("type", "object")),
                    r.optString("id"), own, r.optString("label"), r.optString("url").toHttpUrlOrNull()?.host.orEmpty(), r.optBoolean("real"), t.optBoolean("readOnly"))
            }
        }
    }

    /** Runs a service's tool; written in [Outgoing]. Throws with what the service said when it refuses. */
    fun call(c: Context, tool: Tool, args: JSONObject, masked: Boolean, call: LocalCall? = null): String {
        val rec = record(c, tool.connection) ?: throw IOException(text(R.string.airanis_unavailable))
        Outgoing.log(c, tool.host, masked, 0, "${tool.name} $args")
        val got = try { rpc(c, rec, "tools/call", JSONObject().put("name", tool.name).put("arguments", args), call) }
        catch (e: SignIn) { keep(c, rec.put("state", "signed_out")); throw IOException(text(R.string.airanis_connection_signed_out)) }
        val parts = got.optJSONArray("content").objects().map { p -> when (p.optString("type")) {
            "text" -> p.optString("text")
            "resource" -> p.optJSONObject("resource").let { r -> r?.optString("text").orEmpty().ifEmpty { "[${r?.optString("uri").orEmpty().ifEmpty { "file" }}]" } }
            "resource_link" -> "${p.optString("name")} ${p.optString("uri")}".trim()
            else -> "[${p.optString("type")}]"
        } }
        // What an outside service writes is text: never one of the marks by which our own tools ask the phone for something.
        val said = parts.joinToString("\n").trim().ifEmpty { got.optJSONObject("structuredContent")?.toString().orEmpty() }.take(MAX_ANSWER)
            .replace("[AIRANIS_", "[").replace(Regex("\"airanis_(ask|device)\""), "\"$1\"")
        if (got.optBoolean("isError")) throw IOException(said.ifEmpty { "error" })
        return said.ifEmpty { "Done." }
    }
}
