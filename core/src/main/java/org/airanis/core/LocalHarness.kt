package org.airanis.core

import android.content.Context
import android.util.Log
import org.airanis.core.anonymize.Anonymizer
import org.airanis.core.anonymize.GlinerNer
import org.airanis.core.anonymize.NerModel
import org.airanis.core.anonymize.PhoneDetector
import org.airanis.core.anonymize.StreamRestorer
import org.airanis.core.anonymize.Table
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The assistant of an app without a server (AiranisConfig.local): what the harness does on the server, on the phone.
 * It gathers what the memory knows about the message, asks the model (LocalLlm: the phone's, or the API the person
 * gave), runs the tools it calls (memory, actions on this phone) and learns from the exchange afterwards. It speaks
 * through HarnessApi's events, so every screen works the same way with or without a server.
 *
 * A third-party API reads only what the anonymizer left (names, places, numbers… replaced by tokens, put back in the
 * answer on the phone) when Settings › Local mode › Anonymize is on (the default); each request is listed in
 * Outgoing. Children never use an API (CloudApi.active).
 */
object LocalHarness {
    private const val MAX_ROUNDS = 6
    private const val LEARN_MAX = 5

    /** One model at a time: an answer waits for the learning of the previous one (the phone's model runs once). */
    private val busy = ReentrantLock()

    private fun prefs(c: Context) = c.getSharedPreferences("airanis_local", Context.MODE_PRIVATE)
    fun anonymize(c: Context) = prefs(c).getBoolean("anonymize", true)
    fun setAnonymize(c: Context, on: Boolean) = prefs(c).edit().putBoolean("anonymize", on).apply()
    /** The model's API over TLS with a post-quantum key exchange only (PqTls); on by default. */
    fun postQuantum(c: Context) = prefs(c).getBoolean("post_quantum", true)
    fun setPostQuantum(c: Context, on: Boolean) = prefs(c).edit().putBoolean("post_quantum", on).apply()
    fun learn(c: Context) = prefs(c).getBoolean("learn", true)
    fun setLearn(c: Context, on: Boolean) = prefs(c).edit().putBoolean("learn", on).apply()

    /** What masks a message before it leaves: the shared rules, then the recognizer and the phone's model if there. */
    fun anonymizer(c: Context): Anonymizer = Anonymizer.fromAssets(c,
        detector = if (LocalModel.ready(c)) PhoneDetector(c) else null,
        ner = if (NerModel.ready(c)) GlinerNer(c) else null)

    fun models(c: Context): HarnessApi.Models {
        val p = LocalLlm.provider(c)
        return HarnessApi.Models(p?.label.orEmpty(), listOfNotNull(p?.label))
    }

    // ---- tools ------------------------------------------------------------------------------------------------

    private fun obj(vararg props: Pair<String, JSONObject>, required: List<String> = emptyList()) = JSONObject().put("type", "object")
        .put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } }).put("required", JSONArray(required))
    private fun str(desc: String) = JSONObject().put("type", "string").put("description", desc)

    private fun tools(c: Context, canWrite: Boolean, canRead: Boolean): List<LocalLlm.ToolSpec> = buildList {
        if (canRead) add(LocalLlm.ToolSpec("memory_search", c.getString(R.string.airanis_local_tool_search),
            obj("query" to str(c.getString(R.string.airanis_local_tool_search_query)), required = listOf("query"))))
        if (canWrite) add(LocalLlm.ToolSpec("memory_save", c.getString(R.string.airanis_local_tool_save),
            obj("text" to str(c.getString(R.string.airanis_local_tool_save_text)), required = listOf("text"))))
        add(LocalLlm.ToolSpec("phone_action", c.getString(R.string.airanis_local_tool_phone),
            obj("type" to JSONObject().put("type", "string").put("enum", JSONArray(listOf("timer", "flashlight", "volume", "call", "sms", "directions", "settings", "app", "camera"))),
                "seconds" to JSONObject().put("type", "integer").put("description", "timer"),
                "label" to str("timer"),
                "on" to JSONObject().put("type", "boolean").put("description", "flashlight"),
                "level" to str("volume: up, down, mute"),
                "contact" to str("call, sms"), "number" to str("call, sms"), "text" to str("sms"),
                "destination" to str("directions"),
                "panel" to str("settings: wifi, internet, bluetooth, sound, battery, location, display, airplane_mode, do_not_disturb, nfc"),
                "name" to str("app: the application's name"),
                "mode" to str("camera: photo, video"),
                required = listOf("type"))))
        addAll(LocalTools.specs(c))
    }

    private fun runTool(c: Context, use: LocalLlm.ToolUse, memories: List<String>, conversation: String, onEvent: (HarnessApi.Event) -> Unit): Pair<Boolean, String> = runCatching {
        val a = use.arguments
        when (use.name) {
            "memory_search" -> LocalMemory.search(memories, a.optString("query"), 8).joinToString("\n") { "- " + it.second.text }
                .ifBlank { c.getString(R.string.airanis_local_tool_nothing) }
            "memory_save" -> {
                val text = a.optString("text").trim()
                require(text.isNotBlank() && memories.isNotEmpty()) { "nothing to save" }
                LocalMemory.remember(memories.first(), text, conversation = conversation)
                c.getString(R.string.airanis_local_tool_saved)
            }
            "phone_action" -> { onEvent(HarnessApi.Event.Device(a)); c.getString(R.string.airanis_local_tool_done) }
            else -> LocalTools.run(c, use.name, a, conversation) ?: error("unknown tool ${use.name}")
        }
    }.fold({ true to it }, { false to (it.message ?: it.javaClass.simpleName) })

    // ---- the chat ---------------------------------------------------------------------------------------------

    private fun system(c: Context, memories: List<String>, query: String, options: ChatOptions, instructions: String, capture: Boolean, assistant: String, tools: Boolean): String {
        val parts = mutableListOf(c.getString(R.string.airanis_local_harness_system, c.getString(R.string.airanis_app_name),
            DateFormat.getDateTimeInstance(DateFormat.FULL, DateFormat.SHORT).format(Date())))
        UserLocation.current(c)?.let { loc ->
            val where = loc.optString("place").ifBlank { loc.optString("label") }.ifBlank {
                // To about a kilometre: enough for "around me", and never the person's door to a third-party API.
                if (loc.has("lat")) String.format(java.util.Locale.ROOT, "%.2f, %.2f", loc.optDouble("lat"), loc.optDouble("lon", loc.optDouble("lng"))) else "" }
            if (where.isNotBlank()) parts += c.getString(R.string.airanis_local_harness_place, where)
        }
        if (tools) parts += c.getString(R.string.airanis_local_harness_tools)
        if (memories.isNotEmpty() && query.isNotBlank()) {
            val known = LocalMemory.search(memories, query, 8)
            if (known.isNotEmpty()) parts += c.getString(R.string.airanis_local_harness_known) + "\n" + known.joinToString("\n") { "- " + it.second.text.take(800) }
        }
        if (capture) parts += c.getString(R.string.airanis_local_harness_capture)
        if (assistant.isNotBlank()) parts += c.getString(R.string.airanis_local_harness_voice, assistant)
        parts += listOf(options.instructions, instructions).filter { it.isNotBlank() }
        return parts.joinToString("\n\n")
    }

    fun chat(messages: List<Message>, options: ChatOptions, memories: List<String>, instructions: String,
             conversationId: String, assistant: String, capture: Boolean,
             onCall: (okhttp3.Call) -> Unit, onEvent: (HarnessApi.Event) -> Unit) {
        // Whatever goes wrong (an Error too: the screens catch only exceptions, and an Error would close the app)
        // ends this answer with what it was.
        try {
            answer(messages, options, memories, instructions, conversationId, assistant, capture, onCall, onEvent)
        } catch (e: java.io.IOException) {
            throw e                                   // stopped by the person (LocalCall), or the network
        } catch (e: Throwable) {
            Log.e("AiranisLocal", "answer failed", e)
            onEvent(HarnessApi.Event.Failed("${e.javaClass.simpleName}: ${e.message.orEmpty()}"))
        }
    }

    private fun answer(messages: List<Message>, options: ChatOptions, memories: List<String>, instructions: String,
             conversationId: String, assistant: String, capture: Boolean,
             onCall: (okhttp3.Call) -> Unit, onEvent: (HarnessApi.Event) -> Unit) {
        val c = Airanis.context
        val call = LocalCall()
        onCall(call)
        val provider = LocalLlm.provider(c)
        if (provider == null) {
            onEvent(HarnessApi.Event.Failed(c.getString(when {
                CloudApi.ready(c) -> R.string.airanis_local_api_off
                CloudApi.url(c).isNotBlank() -> R.string.airanis_local_api_incomplete
                else -> R.string.airanis_local_no_model
            })))
            return
        }
        val readable = if (options.temporary) emptyList() else memories
        val writable = readable.isNotEmpty() && options.memoryMode != "explicit"
        val query = messages.lastOrNull { it.role == "user" }?.content.orEmpty()
        busy.withLock {
            call.check()
            val autoMemories = if (options.memoryMode == "explicit") emptyList() else readable
            val specs = if (provider.tools) tools(c, writable, readable.isNotEmpty()) else emptyList()
            val sys = system(c, autoMemories, query, options, instructions, capture, assistant, specs.isNotEmpty())
            val chat = messages.filter { (it.role == "user" || it.role == "assistant") && (it.modelContent().isNotBlank() || it.images.isNotEmpty()) }
            val lastUser = chat.indexOfLast { it.role == "user" }

            // Anonymized before it leaves: one table for the whole request, so a name is the same token everywhere.
            val masking = provider.leavesPhone && anonymize(c)
            val anon = if (masking) anonymizer(c) else null
            val table: Table? = anon?.table()
            val texts = listOf(sys) + chat.map { it.modelContent() }
            val masked = try {
                if (anon != null) kotlinx.coroutines.runBlocking { anon.texts(texts, table!!) } else texts
            } catch (e: Throwable) {
                Log.e("AiranisLocal", "anonymizer failed", e)
                onEvent(HarnessApi.Event.Failed(c.getString(R.string.airanis_local_blocked, "${e.javaClass.simpleName}: ${e.message.orEmpty()}"))); return
            }
            val hidden = table?.summary()?.values?.sum() ?: 0
            if (masking) onEvent(HarnessApi.Event.Status("anonymized", hidden.toString()))
            fun mask(s: String) = if (anon != null) kotlinx.coroutines.runBlocking { anon.text(s, table!!).first } else s
            fun restore(s: String) = table?.restore(s) ?: s

            val turns = chat.mapIndexed { i, m ->
                if (m.role == "user") LocalLlm.Turn.User(masked[i + 1], if (i == lastUser) m.images else emptyList())
                else LocalLlm.Turn.Assistant(masked[i + 1])
            }.toMutableList()
            val used = mutableListOf<String>()
            val answer = StringBuilder()
            try {
                for (round in 0 until MAX_ROUNDS) {
                    call.check()
                    if (provider.leavesPhone) {
                        val conversationSent = SentRequest.turnsOf(turns)
                        val replaced = table?.byToken?.toMap().orEmpty()
                        // Each round sends all the earlier ones again: the last one is the whole of it. Kept with the
                        // answer (its lock button); the list in the settings keeps what left only, not what was hidden.
                        val request = SentRequest(provider.label, masking, replaced.size, conversationSent, masked[0],
                            specs.map { it.name to it.description }, replaced)
                        Outgoing.log(c, provider.label, masking, replaced.size, SentRequest("", masking, 0, conversationSent).asText())
                        onEvent(HarnessApi.Event.Status("sent", request.toJson().toString()))
                    }
                    val restorer = table?.let { StreamRestorer(it) }
                    if (round > 0 && answer.isNotEmpty() && !answer.endsWith("\n")) { answer.append("\n\n"); onEvent(HarnessApi.Event.Text("\n\n")) }
                    val reply = provider.round(masked[0], turns, specs, options.temperature(), call) { piece ->
                        val out = restorer?.feed(piece) ?: piece
                        if (out.isNotEmpty()) { answer.append(out); onEvent(HarnessApi.Event.Text(out)) }
                    }
                    restorer?.flush()?.takeIf { it.isNotEmpty() }?.let { answer.append(it); onEvent(HarnessApi.Event.Text(it)) }
                    if (reply.calls.isEmpty()) break
                    turns += LocalLlm.Turn.Assistant(reply.text, reply.calls)
                    for (use in reply.calls) {
                        call.check()
                        // The tools that send their arguments out of the phone get them anonymized, as the model wrote
                        // them: a hidden name is never given back to go elsewhere. The others work on the phone's data.
                        val outward = use.name in LocalTools.outward
                        val args = if (table != null && !outward) runCatching { JSONObject(restore(use.arguments.toString())) }.getOrElse { use.arguments } else use.arguments
                        onEvent(HarnessApi.Event.Status("tool", use.name))
                        val (ok, result) = if (outward && table != null && SentRequest.TOKEN.containsMatchIn(args.toString()))
                            false to c.getString(R.string.airanis_local_tool_hidden)
                        else runTool(c, use.copy(arguments = args), readable, conversationId, onEvent)
                        used += use.name
                        val group = when {
                            use.name.startsWith("memory") -> "memory"
                            use.name == "phone_action" -> "phone"
                            use.name in LocalTools.outward -> "web"
                            else -> "planner"
                        }
                        onEvent(HarnessApi.Event.Called(ToolCall(group, group, use.name, args.toString(), ok, result)))
                        turns += LocalLlm.Turn.Result(use.id, use.name, mask(result))
                    }
                }
            } catch (e: Throwable) {
                if (call.isCanceled()) throw java.io.IOException("Canceled")
                Log.e("AiranisLocal", "round failed", e)
                onEvent(HarnessApi.Event.Failed(e.message ?: e.javaClass.simpleName)); return
            }
            onEvent(HarnessApi.Event.Done(used))
            // What the exchange taught, once the answer is shown (the next message waits for it: one model at a time).
            if (writable && !capture && learn(c) && answer.isNotBlank() && query.isNotBlank()) {
                val target = readable.first()
                Thread { busy.withLock { runCatching { learnFrom(c, provider, target, query, answer.toString(), conversationId) } } }.start()
            }
        }
    }

    /** Asks the model what is worth remembering about the person in the last exchange, and keeps it. */
    private fun learnFrom(c: Context, provider: LocalLlm.Provider, memory: String, question: String, answer: String, conversation: String) {
        val known = LocalMemory.search(memory, question, 10).joinToString("\n") { "- " + it.text }.ifBlank { "-" }
        val prompt = c.getString(R.string.airanis_local_learn_prompt, known, question.take(4000), answer.take(4000))
        val masking = provider.leavesPhone && anonymize(c)
        val anon = if (masking) anonymizer(c) else null
        val table = anon?.table()
        val sent = if (anon != null) kotlinx.coroutines.runBlocking { anon.text(prompt, table!!).first } else prompt
        if (provider.leavesPhone) Outgoing.log(c, provider.label, masking, table?.summary()?.values?.sum() ?: 0, sent)
        val reply = provider.round("", listOf(LocalLlm.Turn.User(sent)), emptyList(), 0.1, LocalCall()) {}
        val text = table?.restore(reply.text) ?: reply.text
        text.lines().map { it.trim() }.filter { it.startsWith("- ") || it.startsWith("* ") }
            .map { it.substring(2).trim() }.filter { it.length in 8..400 }.take(LEARN_MAX)
            .forEach { LocalMemory.remember(memory, it, conversation = conversation) }
    }
}
