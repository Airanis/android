package org.airanis.core

import okhttp3.Call
import org.json.JSONArray
import org.json.JSONObject

/** The assistant: models, tool groups and the chat (streamed NDJSON, see Airanis Harness loop.py). */
object HarnessApi {
    data class ToolGroup(val id: String, val label: String, val description: String, val category: String = "other",
                         val tools: List<Pair<String, String>> = emptyList())     // (name, description) of its functions
    data class Models(val default: String, val models: List<String>)

    sealed class Event {
        data class Text(val text: String) : Event()
        data class Status(val status: String, val detail: String) : Event()
        /** [context]: how full the model's context was (null from an old server or a recovered answer). */
        data class Done(val toolsUsed: List<String>, val context: ContextGauge.Reading? = null) : Event()
        data class Failed(val message: String) : Event()
        /** A tool asks the device for a picture or a barcode ([kind] "photo" or "barcode"), after the answer. */
        data class Ask(val kind: String, val prompt: String) : Event()
        /** A tool was called (what with, whether it worked, what it answered): listed under the answer. */
        data class Called(val call: ToolCall) : Event()
        /** A file a tool made for the person (kept in their Creations), to show under the answer. */
        data class Made(val creation: Creation) : Event()
        /** A result to draw under the answer (a chart, a table, a tablature…). */
        data class Shown(val widget: Widget) : Event()
        /** An action to run on this phone (a timer, the flashlight, a call made ready…): DeviceActions. */
        data class Device(val action: JSONObject) : Event()
    }

    private val base get() = Airanis.config.harnessPath

    fun models(): Models {
        if (Airanis.config.local) return LocalHarness.models(Airanis.context)
        val j = Gateway.json(Gateway.request("$base/models"))
        val list = j.optJSONArray("models") ?: JSONArray()
        return Models(j.optString("default"), (0 until list.length()).map { list.optString(it) }.filter { it.isNotBlank() })
    }

    /** Publishing artifacts (harness builtin/artifacts.py): {"enabled", "url"}. */
    fun publishing(): JSONObject = if (Airanis.config.local) JSONObject() else Gateway.json(Gateway.request("$base/artifacts/publishing"))

    /** Publishes the latest version of an artifact (or replaces its copy, same address): {"slug", "url", "version", "at"}. */
    fun publish(id: String): JSONObject = Gateway.json(Gateway.request("$base/artifacts/${android.net.Uri.encode(id)}/publish").post(Gateway.body(JSONObject())))

    fun unpublish(id: String): JSONObject = Gateway.json(Gateway.request("$base/artifacts/${android.net.Uri.encode(id)}/publish").delete())

    fun toolGroups(): List<ToolGroup> {
        if (Airanis.config.local) return emptyList()       // local mode: its few tools are always there (LocalHarness)
        val j = Gateway.json(Gateway.request("$base/tools"))
        return j.keys().asSequence().map { id ->
            val g = j.optJSONObject(id) ?: JSONObject()
            val fns = g.optJSONArray("tools") ?: JSONArray()
            ToolGroup(id, g.optString("label").ifBlank { id }, g.optString("description"), g.optString("category").ifBlank { "other" },
                (0 until fns.length()).mapNotNull { fns.optJSONObject(it) }.map { it.optString("name") to it.optString("description") })
        }.filter { it.id != "memory" }.sortedBy { it.label.lowercase() }.toList()
    }

    /**
     * Sends the conversation and calls [onEvent] for each event, on the calling thread (Dispatchers.IO).
     * Returns when the answer ends; [onCall] receives the Call so the user can stop it.
     */
    fun chat(messages: List<Message>, options: ChatOptions, onCall: (Call) -> Unit, onEvent: (Event) -> Unit): Unit =
        chat(messages, options, if (options.memory) Airanis.config.chatMemories() else emptyList(), "", onCall = onCall, onEvent = onEvent)

    /** [memories]: the memories this conversation reads (the first one also receives what it learns);
     *  [instructions]: a project's instructions, sent after the personal ones. */
    fun chat(messages: List<Message>, options: ChatOptions, memories: List<String>, instructions: String,
             conversationId: String = "", assistant: String = "", capture: Boolean = false, files: JSONArray? = null,
             research: Boolean = false, projectId: String = "", command: Commands.Call? = null,
             onTurn: (String) -> Unit = {}, onCall: (Call) -> Unit, onEvent: (Event) -> Unit) {
        // No server: the phone's own harness answers, with the same events.
        if (Airanis.config.local) {
            KeepAliveService.around(Airanis.context) {
                LocalHarness.chat(messages, options, if (options.temporary) emptyList() else memories, instructions,
                    conversationId, assistant, capture, projectId, onCall = onCall, onEvent = onEvent)
            }
            return
        }
        val body = JSONObject()
            .put("messages", JSONArray().apply {
                // Personal instructions (Settings), as a system message after the server's own.
                // Then what the person sealed and chose to join (Seal).
                val joined = if (capture || conversationId.isBlank() && !options.temporary) "" else Seal.joined(Airanis.context, conversationId)
                val system = listOf(options.instructions, instructions, joined).filter { it.isNotBlank() }.joinToString("\n\n")
                if (system.isNotBlank()) put(JSONObject().put("role", "system").put("content", system))
                messages.forEach { put(JSONObject().put("role", it.role).put("content", it.modelContent())) }
            })
            .put("model", options.model)
            .put("think", options.think)
            .put("tools", JSONArray(options.tools.toList()))
            .apply { if (!options.routing) put("routing", false).put("only_tools", true) }   // a mini-app's chat: its own tools only
            .put("memories", JSONArray(if (options.temporary) emptyList() else memories))
            // Memories the person's groups share (the gateway checks membership), with their own.
            .put("shared", JSONArray(if (options.temporary || memories.isEmpty() || options.memoryMode == "explicit") emptyList()
                else SharedMemories.names(Airanis.context)))
            .apply { if (options.memoryMode.isNotBlank()) put("memory", options.memoryMode) }   // "explicit": only when asked
            .put("provenance", when { capture -> "capture"; assistant.isBlank() -> "android"; else -> "voice" })
            .put("capture", capture)                  // quick capture: act and confirm in a line, no conversation
            .put("conversation", conversationId)      // links the work it starts (Work in progress)
            .put("project", projectId)                // its project: the harness offers the work document
            .put("assistant", assistant)              // voice assistant: its name, the server adds the spoken style
        UserLocation.current(Airanis.context)?.let { body.put("location", it) }   // "around me" needs no question
        options.temperature()?.let { body.put("temperature", it) }
        files?.takeIf { it.length() > 0 }?.let { body.put("files", it) }   // whole files for the tools (never the model)
        if (research) body.put("research", true)            // deep research: planned searches, report with sources
        // A third-party model (Settings › Models): the server anonymizes, sends it there and restores the answer.
        if (!capture && CloudApi.active(Airanis.context)) body.put("cloud", true).put("cloud_api", CloudApi.payload(Airanis.context))
        // An id for this answer: if the connection drops (network change), the harness finishes it and keeps it.
        val turn = java.util.UUID.randomUUID().toString()
        body.put("turn", turn)
        onTurn(turn)
        val asked = messages.lastOrNull { it.role == "user" }
        asked?.images?.takeIf { it.isNotEmpty() }?.let { body.put("images", JSONArray(it)) }
        asked?.zone?.takeIf { asked.images.isNotEmpty() }?.let { body.put("zone", it.toJson()) }
        if (options.live.isNotBlank()) body.put("live", options.live)
        // A tool called with "/": it runs without the model, on its own files.
        command?.let { body.put("command", it.id).put("creations", JSONArray(it.creations)).put("images", JSONArray(it.images)).put("files", it.files).put("implied", it.implied) }
        val call = Gateway.http.newCall(Gateway.request("$base/chat").post(Gateway.body(body)).build())
        onCall(call)
        // The app may leave the screen meanwhile: kept running until the answer (or its recovery) ends.
        KeepAliveService.around(Airanis.context) { stream(call, turn, onEvent) }
    }

    private fun stream(call: Call, turn: String, onEvent: (Event) -> Unit) {
        var received = 0                                   // characters of the answer already given to onEvent
        val made = mutableSetOf<String>()                  // creations already given
        try {
            call.execute().use { r ->
                if (!r.isSuccessful) {
                    onEvent(Event.Failed(runCatching { JSONObject(r.body!!.string()).optString("detail") }.getOrNull().orEmpty().ifBlank { "HTTP ${r.code}" }))
                    return
                }
                val source = r.body!!.source()
                while (!source.exhausted()) {
                    val line = source.readUtf8Line() ?: break
                    if (line.isBlank()) continue
                    val e = runCatching { JSONObject(line) }.getOrNull() ?: continue
                    when {
                        e.has("error") -> { onEvent(Event.Failed(e.optString("error"))); return }
                        e.optBoolean("done") -> {
                            val used = e.optJSONArray("tools_used") ?: JSONArray()
                            onEvent(Event.Done((0 until used.length()).map { used.optString(it) }, ContextGauge.Reading.from(e.optJSONObject("context")))); return
                        }
                        e.has("message") -> e.optJSONObject("message")?.optString("content")?.takeIf { it.isNotEmpty() }?.let {
                            received += it.length; onEvent(Event.Text(it))
                        }
                        e.has("device") -> e.optJSONObject("device")?.let { onEvent(Event.Device(it)) }
                        e.has("ask") -> e.optJSONObject("ask")?.let { onEvent(Event.Ask(it.optString("kind"), it.optString("prompt"))) }
                        e.has("tool_call") -> e.optJSONObject("tool_call")?.let { onEvent(Event.Called(ToolCall.from(it))) }
                        e.has("creation") -> e.optJSONObject("creation")?.let { made += it.optString("id"); onEvent(Event.Made(Creation.from(it))) }
                        e.has("widget") -> e.optJSONObject("widget")?.let { made += "w:" + it.optString("id"); onEvent(Event.Shown(Widget.from(it))) }
                        e.has("status") -> onEvent(Event.Status(e.optString("status"), e.optString("text")))
                        // What the anonymizer hid before the message left: {"summary": {"PERSON": 2, …}}.
                        e.has("anonymized") -> e.optJSONObject("anonymized")?.optJSONObject("summary")?.let { s ->
                            onEvent(Event.Status("anonymized", s.keys().asSequence().sumOf { s.optInt(it) }.toString()))
                        }
                    }
                }
            }
        } catch (e: java.io.IOException) {
            if (call.isCanceled()) throw e
        }
        // The stream ended without "done": the connection dropped. The harness goes on; fetch the answer from it.
        recover(turn, received, made, onEvent)
    }

    /** An answer whose reader is gone (the app was closed, another chat opened): read from the server, which finished it
     *  by itself and keeps it an hour. Blocking; ends early once [wanted] is false. */
    fun resume(turn: String, wanted: () -> Boolean, onEvent: (Event) -> Unit) =
        KeepAliveService.around(Airanis.context) { recover(turn, 0, mutableSetOf(), onEvent, wanted) }

    /** Reads the kept answer (GET /chat/turns/{id}) every 5 s for up to 10 min, and gives what was missed. */
    private fun recover(turn: String, already: Int, made: MutableSet<String>, onEvent: (Event) -> Unit, wanted: () -> Boolean = { true }) {
        onEvent(Event.Status("reconnecting", ""))
        var received = already
        repeat(120) { attempt ->
            if (attempt > 0) Thread.sleep(5_000)
            if (!wanted()) return
            val state = try { Gateway.json(Gateway.request("$base/chat/turns/${android.net.Uri.encode(turn)}")) }
                catch (e: ApiError) { if (e.status == 404) { onEvent(Event.Failed("connection lost")); return }; null }
                catch (e: java.io.IOException) { null }
                ?: return@repeat
            val text = state.optString("text")
            if (text.length > received) { onEvent(Event.Text(text.substring(received))); received = text.length }
            val creations = state.optJSONArray("creations") ?: JSONArray()
            for (i in 0 until creations.length()) creations.optJSONObject(i)?.let {
                if (made.add(it.optString("id"))) onEvent(Event.Made(Creation.from(it)))
            }
            val widgets = state.optJSONArray("widgets") ?: JSONArray()
            for (i in 0 until widgets.length()) widgets.optJSONObject(i)?.let {
                if (made.add("w:" + it.optString("id"))) onEvent(Event.Shown(Widget.from(it)))
            }
            if (state.optBoolean("done")) {
                val error = state.optString("error")
                if (error.isNotBlank()) onEvent(Event.Failed(error)) else onEvent(Event.Done(emptyList()))
                return
            }
        }
        onEvent(Event.Failed("connection lost"))
    }
    /** Runs one tool without the model (a mini-app's block): its text and the widgets it gives. [touched]: the person asked
     *  for it by touching something (without a server, the others only read). Blocking. */
    fun toolCall(group: String, tool: String, arguments: JSONObject = JSONObject(), files: JSONArray? = null, miniApp: String = "", touched: Boolean = false): Pair<String, List<Widget>> =
        if (Airanis.config.local) LocalMiniApps.run(Airanis.context, group, tool, arguments, touched) else widgetsOf(Gateway.json(Gateway.request("$base/tool_call")
            .post(JSONObject().put("group", group).put("tool", tool).put("arguments", arguments)
                .apply { if (files != null && files.length() > 0) put("files", files); if (miniApp.isNotBlank()) put("source", "miniapp:$miniApp") }
                .let { if (touched) Gateway.once(it) else Gateway.body(it) })))

    /** One question whose answer is a [widget] (markdown, list, chart…), with these tool groups. Blocking. */
    fun ask(prompt: String, tools: List<String>, widget: String, title: String = "", miniApp: String = ""): Pair<String, List<Widget>> =
        if (Airanis.config.local) LocalHarness.ask(Airanis.context, prompt, tools, title) else widgetsOf(Gateway.json(Gateway.request("$base/ask").post(Gateway.body(JSONObject().put("prompt", prompt)
            .put("tools", JSONArray(tools)).put("widget", widget).put("title", title)
            .apply { if (miniApp.isNotBlank()) put("source", "miniapp:$miniApp") }))))

    /** Registers the blocks of mini-app [app] worked out at night by the server (settings already put in; none:
     *  forgotten) and returns what was: {"blocks": {id: {"at", "widgets"}}, "next"}. Blocking. */
    fun night(app: String, blocks: JSONArray): JSONObject =
        if (Airanis.config.local) JSONObject() else Gateway.json(Gateway.request("$base/miniapps/${android.net.Uri.encode(app)}/night").post(Gateway.body(JSONObject().put("blocks", blocks))))

    /** The screen of a mini-app composed by the model from its description ("generate"): {"config", "key",
     *  "edited"}. [regenerate]: a new one (administrators). Blocking; the first time takes the model's time. */
    fun layout(app: String, label: String, prompt: String, tools: JSONArray, settings: JSONArray, regenerate: Boolean = false): JSONObject =
        Gateway.json(Gateway.request("$base/miniapps/layout").post(Gateway.body(JSONObject().put("app", app).put("label", label)
            .put("prompt", prompt).put("tools", tools).put("settings", settings).put("regenerate", regenerate))))

    private fun widgetsOf(j: JSONObject): Pair<String, List<Widget>> {
        val arr = j.optJSONArray("widgets") ?: JSONArray()
        return j.optString("text") to (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map(Widget::from)
    }
}
