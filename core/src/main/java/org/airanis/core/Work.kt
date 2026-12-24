package org.airanis.core

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * One piece of work in progress on the server: a tool call or a long job of an MCP server (GET <harness>/jobs).
 * [title]: what the tool does, in words; [subject]: what it was about (a voice's name, a search…); [fields]: the
 * request as label → value. Older servers give only [label].
 */
data class Job(val id: String, val label: String, val group: String, val status: String, val progress: Double?,
               val message: String, val result: String, val conversation: String, val startedAt: Long, val updatedAt: Long,
               val title: String = "", val subject: String = "", val groupLabel: String = "",
               val fields: List<Pair<String, String>> = emptyList(), val temporary: Boolean = false) {
    val running get() = status == "running"
    val failed get() = status == "failed"
    val heading get() = title.ifBlank { label }

    companion object {
        fun from(j: JSONObject) = Job(j.optString("id"), j.optString("label"), j.optString("group"), j.optString("status"),
            if (j.isNull("progress")) null else j.optDouble("progress"), j.optString("message"), j.optString("result"),
            j.optString("conversation"), j.optLong("startedAt"), j.optLong("updatedAt"),
            j.optString("title"), j.optString("subject"), j.optString("groupLabel"),
            j.optJSONArray("fields")?.let { a -> (0 until a.length()).mapNotNull { i ->
                a.optJSONArray(i)?.let { it.optString(0) to it.optString(1) } } }.orEmpty(),
            j.optJSONObject("meta")?.optBoolean("temporary") == true)
    }
}

object JobsApi {
    private val base get() = Airanis.config.harnessPath

    /** Blocking (Dispatchers.IO). Running first, then the most recent. */
    fun list(): List<Job> {
        val items = Gateway.json(Gateway.request("$base/jobs")).optJSONArray("items") ?: JSONArray()
        return (0 until items.length()).map { Job.from(items.getJSONObject(it)) }
    }

    /** Forgets one finished job, or all of them ([id] blank). */
    fun clear(id: String = "") {
        Gateway.json(Gateway.request("$base/jobs" + if (id.isBlank()) "" else "?id=$id").delete())
    }
}

/**
 * An instruction the assistant carries out on its own (kind "scheduled_task", run by the harness, see
 * airanis_harness/builtin/schedule.py). [frequency]: once ([date]), daily or weekly ([weekdays] MO…SU).
 */
data class ScheduledTask(
    val id: String = UUID.randomUUID().toString().take(12),
    val title: String = "",
    val prompt: String = "",
    val frequency: String = "daily",
    val time: String = "08:00",
    val weekdays: List<String> = emptyList(),
    val date: String = "",
    val enabled: Boolean = true,
    val lastRunAt: Long = 0,
    val nextRunAt: Long = 0,
    val conversationId: String = "",
    val lastError: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val extra: JSONObject = JSONObject(),
) {
    fun toJson(): JSONObject = JSONObject(extra.toString()).put("id", id).put("title", title).put("prompt", prompt)
        .put("frequency", frequency).put("time", time).put("weekdays", JSONArray(weekdays)).put("date", date)
        .put("enabled", enabled).put("lastRunAt", lastRunAt).put("nextRunAt", nextRunAt).put("conversationId", conversationId)
        .put("lastError", lastError).put("createdAt", createdAt).put("updatedAt", updatedAt)

    companion object {
        val DAYS = listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")

        fun from(j: JSONObject) = ScheduledTask(j.optString("id"), j.optString("title"), j.optString("prompt"),
            j.optString("frequency", "once"), j.optString("time", "08:00"),
            j.optJSONArray("weekdays")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(),
            j.optString("date"), j.optBoolean("enabled", true), j.optLong("lastRunAt"), j.optLong("nextRunAt"),
            j.optString("conversationId"), j.optString("lastError"), j.optLong("createdAt"), j.optLong("updatedAt"), j)
    }
}

class ScheduledTaskStore(context: Context) : EntityStore(context, "scheduled_task") {
    fun list(): List<ScheduledTask> = all().map(ScheduledTask::from).filter { it.id.isNotBlank() }.sortedBy { it.title.lowercase() }
    fun save(t: ScheduledTask) = save(t.copy(updatedAt = System.currentTimeMillis()).toJson())

    companion object {
        /** Blocking: asks the harness to carry the task out now. */
        fun runNow(id: String) {
            if (Airanis.config.local) { LocalSchedule.enqueue(Airanis.context, id); return }
            Gateway.json(Gateway.request("${Airanis.config.harnessPath}/schedule/run/$id").post(Gateway.body(JSONObject())))
        }
    }
}

/** Server-side speech (GET/POST <harness>/voice…): offered voices, recognition, synthesis. */
object VoiceApi {
    data class Voice(val id: String, val label: String, val lang: String, val group: String = "")
    data class Offer(val stt: Boolean, val tts: Boolean, val voices: List<Voice>, val defaultVoice: String)

    private val base get() = Airanis.config.harnessPath

    fun offer(): Offer {
        val j = Gateway.json(Gateway.request("$base/voice"))
        val v = j.optJSONArray("voices") ?: JSONArray()
        return Offer(j.optBoolean("stt"), j.optBoolean("tts"), (0 until v.length()).map {
            val o = v.getJSONObject(it); Voice(o.optString("id"), o.optString("label").ifBlank { o.optString("id") }, o.optString("lang"), o.optString("group"))
        }, j.optString("default_voice"))
    }

    fun transcribe(audio: File, language: String = ""): String {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", audio.name, audio.asRequestBody("audio/mp4".toMediaType())).build()
        val q = if (language.isBlank()) "" else "?language=$language"
        return Gateway.json(Gateway.request("$base/voice/transcribe$q").post(body)).optString("text").trim()
    }

    /** Writes the spoken [text] to [out]; true when it worked. */
    fun speak(text: String, voice: String, speed: Float, out: File, language: String = ""): Boolean {
        val req = Gateway.request("$base/voice/speak").post(Gateway.body(JSONObject().put("text", text).put("voice", voice)
            .put("speed", speed.toDouble()).apply { if (language.isNotBlank()) put("language", language) }))
        Gateway.http.newCall(req.build()).execute().use { r ->
            if (!r.isSuccessful) return false
            out.outputStream().use { o -> r.body!!.byteStream().copyTo(o) }
        }
        return true
    }
}

/** Translation of one turn of a spoken conversation (harness POST /interpret): the interpreter's server side. */
object InterpretApi {
    fun translate(text: String, source: String, target: String, sourceName: String, targetName: String, context: List<String>): String =
        if (Airanis.config.local) local(text, sourceName, targetName, context) else Gateway.json(Gateway.request("${Airanis.config.harnessPath}/interpret").post(Gateway.body(JSONObject()
            .put("text", text).put("source", source).put("target", target).put("source_name", sourceName)
            .put("target_name", targetName).put("context", JSONArray(context.takeLast(4)))))).optString("translation").trim()

    /** Without a server: the same instructions (harness texts, [interpret]) to the model of the settings. */
    private fun local(text: String, source: String, target: String, context: List<String>): String {
        val c = Airanis.context
        val before = context.takeLast(4).filter { it.isNotBlank() }.joinToString("\n") { "- " + it.take(300) }
        return LocalHarness.once(c, c.getString(R.string.airanis_local_interpret_system),
            c.getString(R.string.airanis_local_interpret, source, target, text.take(3000)) +
                (if (before.isEmpty()) "" else "\n\n" + c.getString(R.string.airanis_local_interpret_context) + "\n" + before), 0.2).trim().trim('"', '«', '»', '“', '”', ' ')
    }
}

/**
 * The voice assistant's settings. Its name (also the wake word) is kept in the store, the same on every phone of the
 * account (kind "preference", id "assistant"); engines and voice depend on the phone and stay on it.
 */
class AssistantSettings(context: Context) : EntityStore(context, "preference") {
    private val prefs = context.applicationContext.getSharedPreferences("airanis_assistant", Context.MODE_PRIVATE)

    /** Own name if the person chose one, else the one their personality gives (GET /assistant), else the default. */
    var name: String
        get() = get(ID)?.optString("name").orEmpty().ifBlank { prefs.getString("server_name", "").orEmpty() }
            .ifBlank { app.getString(R.string.airanis_assistant_default_name) }
        set(v) = save((get(ID) ?: JSONObject().put("id", ID)).put("name", v.trim().take(40)).put("updatedAt", System.currentTimeMillis()))

    /** The wake word of continuous listening (Airanis by default), and how sure the phone must be (0..1). */
    var wakeName: WakeName
        get() = WakeName.of(prefs.getString("wake_name", WakeName.DEFAULT).orEmpty())
        set(v) = prefs.edit().putString("wake_name", v.id).apply()

    var wakeThreshold: Float
        get() = prefs.getFloat("wake_threshold", 0.5f)
        set(v) = prefs.edit().putFloat("wake_threshold", v).apply()

    /** Continuous listening (the assistant's ear, off by default): the phone hears the wake word ([WakeService]). */
    var continuous: Boolean
        get() = prefs.getBoolean("continuous", false)
        set(v) = prefs.edit().putBoolean("continuous", v).apply()

    /** Speaking while the assistant talks stops it and listens (on by default). */
    var bargeIn: Boolean
        get() = prefs.getBoolean("barge_in", true)
        set(v) = prefs.edit().putBoolean("barge_in", v).apply()

    /** "android" (the phone's recognizer) or "server" (the harness's). */
    var stt: String
        get() = prefs.getString("stt", ANDROID) ?: ANDROID
        set(v) = prefs.edit().putString("stt", v).apply()

    var tts: String
        get() = prefs.getString("tts", ANDROID) ?: ANDROID
        set(v) = prefs.edit().putString("tts", v).apply()

    /** Android voice name or server voice id, depending on [tts]; blank = default. */
    var voice: String
        get() = prefs.getString("voice_$tts", "").orEmpty().ifBlank { if (tts == SERVER) serverVoice else "" }
        set(v) = prefs.edit().putString("voice_$tts", v).apply()

    /** Name chosen on this account (blank: the personality's or the default). */
    val ownName: String get() = get(ID)?.optString("name").orEmpty()

    fun clearOwnName() = save((get(ID) ?: JSONObject().put("id", ID)).put("name", "").put("updatedAt", System.currentTimeMillis()))

    /** The server voice the personality gives, used when no voice was chosen on the phone. */
    val serverVoice: String get() = prefs.getString("server_voice", "").orEmpty()
    val personality: String get() = prefs.getString("server_rule", "").orEmpty()

    /** Blocking: reads the person's personality (name, voice) from the server. */
    fun refresh() {
        val j = AssistantApi.mine()
        prefs.edit().putString("server_name", j.optString("name")).putString("server_voice", j.optString("voice"))
            .putString("server_rule", j.optString("rule")).apply()
    }

    var rate: Float
        get() = prefs.getFloat("rate", 1f)
        set(v) = prefs.edit().putFloat("rate", v).apply()

    companion object {
        const val ANDROID = "android"
        const val SERVER = "server"
        private const val ID = "assistant"
    }
}

/** Action mode (POST/GET <harness>/agent/tasks…, airanis_harness/builtin/agent.py). */
data class AgentTask(val id: String, val objective: String, val status: String, val steps: List<Step>, val step: Int,
                     val waiting: Waiting?, val log: List<String>, val result: String, val conversationId: String,
                     val jobId: String, val updatedAt: Long) {
    data class Step(val title: String, val state: String, val result: String)
    data class Waiting(val label: String, val arguments: String)
    val active get() = status == "planning" || status == "running"
    val ended get() = status == "done" || status == "failed" || status == "cancelled"

    companion object {
        fun from(j: JSONObject): AgentTask {
            val steps = j.optJSONArray("steps") ?: JSONArray()
            val log = j.optJSONArray("log") ?: JSONArray()
            val w = j.optJSONObject("waiting")
            return AgentTask(j.optString("id"), j.optString("objective"), j.optString("status"),
                (0 until steps.length()).map { steps.getJSONObject(it).let { s -> Step(s.optString("title"), s.optString("state"), s.optString("result")) } },
                j.optInt("step"), w?.let { Waiting(it.optString("label"), it.optJSONObject("arguments")?.toString(2).orEmpty()) },
                (0 until log.length()).map { log.getJSONObject(it).optString("text") }, j.optString("result"),
                j.optString("conversationId"), j.optString("jobId"), j.optLong("updatedAt"))
        }
    }
}

object AgentApi {
    private val base get() = "${Airanis.config.harnessPath}/agent/tasks"

    fun start(objective: String): AgentTask =
        AgentTask.from(Gateway.json(Gateway.request(base).post(Gateway.body(JSONObject().put("objective", objective)))))

    fun list(): List<AgentTask> {
        val items = Gateway.json(Gateway.request(base)).optJSONArray("items") ?: JSONArray()
        return (0 until items.length()).map { AgentTask.from(items.getJSONObject(it)) }
    }

    fun get(id: String): AgentTask = AgentTask.from(Gateway.json(Gateway.request("$base/$id")))

    fun decide(id: String, approve: Boolean): AgentTask =
        AgentTask.from(Gateway.json(Gateway.request("$base/$id/confirm").post(Gateway.body(JSONObject().put("approve", approve)))))

    fun cancel(id: String): AgentTask = AgentTask.from(Gateway.json(Gateway.request("$base/$id/cancel").post(Gateway.body(JSONObject()))))
}

/** Help (GET <harness>/help): the tool groups the person may use, with sentences to try. */
object HelpApi {
    data class Group(val id: String, val label: String, val description: String, val examples: List<String>)
    data class Help(val groups: List<Group>, val pending: Int)

    fun get(): Help {
        if (Airanis.config.local) return local()
        val j = Gateway.json(Gateway.request("${Airanis.config.harnessPath}/help"))
        val g = j.optJSONArray("groups") ?: JSONArray()
        return Help((0 until g.length()).map { i ->
            val o = g.getJSONObject(i)
            val ex = o.optJSONArray("examples") ?: JSONArray()
            Group(o.optString("id"), o.optString("label"), o.optString("description"), (0 until ex.length()).map { ex.optString(it) })
        }, j.optInt("pending"))
    }
}

/** Local mode's help: what its tools do, with sentences to try. */
private fun local(): HelpApi.Help {
    val r = Airanis.context.resources
    // Each line: id | label | description | examples…
    return HelpApi.Help(r.getStringArray(R.array.airanis_local_help).filter { !it.startsWith("web|") || LocalTools.web(Airanis.context) }.map { l ->
        l.split('|').let { HelpApi.Group(it[0], it[1], it[2], it.drop(3)) } }, 0)
}

/** The assistant's personalities (GET/PUT <harness>/assistant…, airanis_harness/personas.py). */
data class Persona(val name: String = "", val voice: String = "", val prompt: String = "") {
    fun toJson(): JSONObject = JSONObject().put("name", name).put("voice", voice).put("prompt", prompt)
    companion object { fun from(j: JSONObject?) = Persona(j?.optString("name").orEmpty(), j?.optString("voice").orEmpty(), j?.optString("prompt").orEmpty()) }
}

data class PersonaRule(val id: String = "", val label: String = "", val users: List<String> = emptyList(),
                       val groups: List<String> = emptyList(), val profiles: List<String> = emptyList(),
                       val persona: Persona = Persona()) {
    fun toJson(): JSONObject = persona.toJson().put("id", id).put("label", label).put("users", JSONArray(users))
        .put("groups", JSONArray(groups)).put("profiles", JSONArray(profiles))
    companion object {
        private fun strings(a: JSONArray?) = a?.let { (0 until it.length()).map(it::optString) }.orEmpty()
        fun from(j: JSONObject) = PersonaRule(j.optString("id"), j.optString("label"), strings(j.optJSONArray("users")),
            strings(j.optJSONArray("groups")), strings(j.optJSONArray("profiles")), Persona.from(j))
    }
}

data class AssistantConfig(val default: Persona, val rules: List<PersonaRule>, val users: List<Pair<String, String>>,
                           val groups: List<String>, val profiles: List<String>)

object AssistantApi {
    private val base get() = Airanis.config.harnessPath

    data class Preset(val id: String, val label: String, val prompt: String)

    /** Blocking. Ready-made instructions (personal organisation, family, homework…), in the server's language. */
    fun presets(): List<Preset> {
        val a = Gateway.json(Gateway.request("$base/assistant/presets")).optJSONArray("presets") ?: JSONArray()
        return (0 until a.length()).map { a.getJSONObject(it) }.map { Preset(it.optString("id"), it.optString("label"), it.optString("prompt")) }
    }

    /** Blocking. {name, voice, rule}: the caller's personality. */
    fun mine(): JSONObject = Gateway.json(Gateway.request("$base/assistant"))

    /** Blocking, administrators. */
    fun config(): AssistantConfig {
        val j = Gateway.json(Gateway.request("$base/assistant/config"))
        val rules = j.optJSONArray("rules") ?: JSONArray()
        val users = j.optJSONArray("users") ?: JSONArray()
        fun strings(a: JSONArray?) = a?.let { (0 until it.length()).map(it::optString) }.orEmpty()
        return AssistantConfig(Persona.from(j.optJSONObject("default")), (0 until rules.length()).map { PersonaRule.from(rules.getJSONObject(it)) },
            (0 until users.length()).map { users.getJSONObject(it).let { u -> u.optString("id") to u.optString("name") } },
            strings(j.optJSONArray("groups")), strings(j.optJSONArray("profiles")))
    }

    fun save(default: Persona, rules: List<PersonaRule>) {
        Gateway.json(Gateway.request("$base/assistant/config").put(Gateway.body(JSONObject().put("default", default.toJson())
            .put("rules", JSONArray(rules.map { it.toJson() })))))
    }
}
