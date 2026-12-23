package org.airanis.core

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

/** Requests by email (Airanis Store, [email] in store.toml): the messages received and who may write. */
object EmailApi {
    data class Mail(val id: String, val sender: String, val subject: String, val status: String, val receivedAt: Double,
                    val conversationId: String, val error: String, val attachments: List<String>, val body: String = "", val response: String = "")
    data class Sender(val email: String, val label: String, val enabled: Boolean)
    data class Settings(val address: String, val trigger: String, val senders: List<Sender>)

    private val base get() = Airanis.config.storePath + "/email"

    private fun mail(j: JSONObject) = Mail(j.optString("id"), j.optString("sender"), j.optString("subject"), j.optString("status"),
        j.optDouble("receivedAt", 0.0), j.optString("conversationId").takeIf { it != "null" }.orEmpty(),
        j.optString("error").takeIf { it != "null" }.orEmpty(),
        j.optJSONArray("attachments")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
        j.optString("body"), j.opt("response")?.let { if (it is JSONObject) it.optString("text") else it.toString() }?.takeIf { it != "null" }.orEmpty())

    fun messages(): List<Mail> {
        val arr = Gateway.json(Gateway.request("$base/messages")).optJSONArray("items") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map(::mail)
    }

    fun message(id: String): Mail = mail(Gateway.json(Gateway.request("$base/messages/${Uri.encode(id)}")))

    fun retry(id: String) { Gateway.json(Gateway.request("$base/messages/${Uri.encode(id)}/retry").post(Gateway.body(JSONObject()))) }

    fun delete(id: String) { Gateway.json(Gateway.request("$base/messages/${Uri.encode(id)}").delete()) }

    fun settings(): Settings {
        val j = Gateway.json(Gateway.request("$base/settings"))
        val arr = j.optJSONArray("senders") ?: JSONArray()
        return Settings(j.optString("inboundAddress"), j.optString("trigger"), (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            .map { Sender(it.optString("email"), it.optString("label"), it.optBoolean("enabled", true)) })
    }

    fun saveSenders(senders: List<Sender>) {
        val arr = JSONArray().apply { senders.forEach { put(JSONObject().put("email", it.email).put("label", it.label).put("enabled", it.enabled)) } }
        Gateway.json(Gateway.request("$base/settings").put(Gateway.body(JSONObject().put("senders", arr))))
    }
}
