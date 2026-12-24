package org.airanis.core

import android.content.Context
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * The tools of local mode besides the memory and the phone's actions:
 *  - the planner, on the phone (tasks, notes, calendar, reminders: the same documents as their screens);
 *  - the web, from the phone (a search, a page read, Wikipedia, the weather): what they send leaves the phone, so they
 *    get the arguments as the model wrote them, ANONYMIZED (a hidden name stays a token; [outward]), and each request
 *    is written in [Outgoing].
 * Their descriptions are for the model, in English (every model reads it), never shown to the person.
 */
object LocalTools {
    /** The tools whose arguments leave the phone: never given the hidden values back. */
    val outward = setOf("web_search", "web_read", "wikipedia", "weather")

    private fun prefs(c: Context) = c.getSharedPreferences("airanis_local", Context.MODE_PRIVATE)
    fun web(c: Context) = prefs(c).getBoolean("web", true)
    fun setWeb(c: Context, on: Boolean) = prefs(c).edit().putBoolean("web", on).apply()
    /** A SearXNG address (its JSON answers); empty: DuckDuckGo's page without script. */
    fun searchUrl(c: Context) = prefs(c).getString("search_url", "").orEmpty()
    fun setSearchUrl(c: Context, v: String) = prefs(c).edit().putString("search_url", v.trim()).apply()

    private fun obj(vararg props: Pair<String, JSONObject>, required: List<String> = emptyList()) = JSONObject().put("type", "object")
        .put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } }).put("required", JSONArray(required))
    private fun str(desc: String) = JSONObject().put("type", "string").put("description", desc)
    private fun int(desc: String) = JSONObject().put("type", "integer").put("description", desc)
    private fun bool(desc: String) = JSONObject().put("type", "boolean").put("description", desc)

    fun specs(c: Context): List<LocalLlm.ToolSpec> = buildList {
        add(LocalLlm.ToolSpec("tasks_list", "The person's to-do list (open tasks; done ones too if asked), with their ids.",
            obj("done" to bool("Include the tasks already done"))))
        add(LocalLlm.ToolSpec("task_add", "Adds a task to the person's to-do list.",
            obj("title" to str("What to do"), "category" to str("Optional group, e.g. Shopping, Work"), "description" to str("Optional details"),
                required = listOf("title"))))
        add(LocalLlm.ToolSpec("task_done", "Marks a task done (or open again), by its id or its title.",
            obj("task" to str("The id or the title"), "done" to bool("false to open it again"), required = listOf("task"))))
        add(LocalLlm.ToolSpec("notes_search", "Searches the person's notes by words (empty: the latest ones). Gives ids and the beginning of each.",
            obj("query" to str("Words to look for"))))
        add(LocalLlm.ToolSpec("note_read", "The whole text of a note, by its id.", obj("id" to str("The note's id"), required = listOf("id"))))
        add(LocalLlm.ToolSpec("note_write", "Writes a new note, or adds to the end of one (with its id).",
            obj("text" to str("The text"), "title" to str("Optional title of a new note"), "id" to str("A note to add to"),
                required = listOf("text"))))
        add(LocalLlm.ToolSpec("calendar_list", "The events of the person's calendar over some days, repeating ones expanded.",
            obj("start" to str("First day, YYYY-MM-DD (default today)"), "days" to int("How many days (default 7, at most 62)"))))
        add(LocalLlm.ToolSpec("event_add", "Adds an event to the person's calendar (local time).",
            obj("title" to str("What"), "start" to str("YYYY-MM-DDTHH:MM, or YYYY-MM-DD for a whole day"),
                "end" to str("Optional end, same form (default one hour later)"), "location" to str("Optional place"),
                "notes" to str("Optional notes"), "repeat" to JSONObject().put("type", "string").put("enum", JSONArray(listOf("", "daily", "weekly", "monthly", "yearly")))
                    .put("description", "Optional repetition"),
                required = listOf("title", "start"))))
        add(LocalLlm.ToolSpec("reminder_add", "A reminder on this phone at a given time: a notification, or an alarm that rings.",
            obj("text" to str("What to remind"), "at" to str("YYYY-MM-DDTHH:MM, local time"), "alarm" to bool("Ring like an alarm clock"),
                required = listOf("text", "at"))))
        add(LocalLlm.ToolSpec("calculate", "Computes an arithmetic expression exactly. Use it for any calculation.",
            obj("expression" to str("e.g. (12.5 + 3) * 4, 20% * 85, sqrt(2)"), required = listOf("expression"))))
        if (web(c)) {
            add(LocalLlm.ToolSpec("web_search", "Searches the web: titles, addresses and extracts of the first results. The query leaves the phone.",
                obj("query" to str("What to search"), required = listOf("query"))))
            add(LocalLlm.ToolSpec("web_read", "The text of a web page (http or https address).", obj("url" to str("The address"), required = listOf("url"))))
            add(LocalLlm.ToolSpec("wikipedia", "The introduction of the Wikipedia articles that match.",
                obj("query" to str("Subject"), "lang" to str("Language code, e.g. fr, en (default the person's)"), required = listOf("query"))))
            add(LocalLlm.ToolSpec("weather", "Weather now and for the next days at a place (Open-Meteo).",
                obj("place" to str("A town (with its country if ambiguous)"), "days" to int("Days of forecast, 1 to 7 (default 3)"),
                    required = listOf("place"))))
        }
    }

    /** Runs [name]; null when it is not one of these tools. Throws with a message the model can read. */
    fun run(c: Context, name: String, a: JSONObject, conversation: String): String? = when (name) {
        "tasks_list" -> {
            val all = TaskStore(c).list().filter { a.optBoolean("done") || !it.done }
            if (all.isEmpty()) "No task." else all.joinToString("\n") { t ->
                "- [${if (t.done) "x" else " "}] ${t.title}" + (if (t.category.isNotBlank()) " (${t.category})" else "") + " · id ${t.id}" +
                    (if (t.description.isNotBlank()) "\n  " + t.description.take(300) else "")
            }
        }
        "task_add" -> {
            val title = a.optString("title").trim().also { require(it.isNotBlank()) { "title missing" } }
            val t = Task(title = title.take(300), category = a.optString("category").trim().take(60), description = a.optString("description").trim().take(4000))
            TaskStore(c).save(t)
            "Added (id ${t.id})."
        }
        "task_done" -> {
            val key = a.optString("task").trim()
            val store = TaskStore(c)
            val t = store.task(key) ?: store.list().let { l -> l.firstOrNull { it.title.equals(key, true) } ?: l.firstOrNull { it.title.contains(key, true) } }
                ?: error("no task \"$key\"")
            store.save(t.copy(done = a.optBoolean("done", true)))
            "Done: ${t.title}."
        }
        "notes_search" -> {
            val q = a.optString("query").trim()
            val words = LocalMemory.words(q)
            val notes = NoteStore(c).list().sortedByDescending { it.updatedAt }.let { l ->
                if (words.isEmpty()) l.take(10)
                else l.map { n -> n to LocalMemory.words(n.title + " " + n.text).let { w -> words.count { it in w } } }
                    .filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }.take(10)
            }
            if (notes.isEmpty()) "No note." else notes.joinToString("\n") { "- ${it.heading()} · id ${it.id}\n  ${it.text.take(300).replace("\n", " ")}" }
        }
        "note_read" -> NoteStore(c).note(a.optString("id").trim())?.let { "${it.heading()}\n\n${it.text}" } ?: error("no such note")
        "note_write" -> {
            val text = a.optString("text").trim().also { require(it.isNotBlank()) { "text missing" } }
            val store = NoteStore(c)
            val id = a.optString("id").trim()
            if (id.isNotBlank()) {
                val n = store.note(id) ?: error("no such note")
                store.save(n.copy(text = n.text.trimEnd() + "\n\n" + text)); "Added to \"${n.heading()}\"."
            } else {
                val n = Note(title = a.optString("title").trim().take(200), text = text)
                store.save(n); "Written (id ${n.id})."
            }
        }
        "calendar_list" -> {
            val start = a.optString("start").trim().ifBlank { day.get().format(Date()) }
            val from = day.get().parse(start)?.time ?: error("start: YYYY-MM-DD")
            val days = a.optInt("days", 7).coerceIn(1, 62)
            val to = Calendar.getInstance().apply { timeInMillis = from; add(Calendar.DAY_OF_MONTH, days) }.timeInMillis
            val list = CalendarApi.kept(c, from, to)
            val f = SimpleDateFormat("EEE yyyy-MM-dd HH:mm", Locale.ENGLISH)
            if (list.isEmpty()) "Nothing between $start and ${day.get().format(Date(to - 1))}."
            else list.joinToString("\n") { o ->
                "- " + (if (o.allDay) day.get().format(Date(o.start)) + " (all day)" else f.format(Date(o.start)) + "–" + SimpleDateFormat("HH:mm", Locale.ENGLISH).format(Date(o.end))) +
                    " ${o.title}" + (if (o.location.isNotBlank()) " @ ${o.location}" else "") + (if (o.recurrent) " (repeats)" else "") + (if (o.eventId.startsWith(PhoneCalendar.PREFIX)) " (the phone's calendar, read only)" else "")
            }
        }
        "event_add" -> {
            val (start, allDay) = moment(a.optString("start"))
            val end = a.optString("end").takeIf { it.isNotBlank() }?.let { moment(it).first } ?: if (allDay) start + 86_400_000L - 1 else start + 3600_000L
            require(end >= start) { "end before start" }
            val rule = when (a.optString("repeat")) { "daily" -> "FREQ=DAILY"; "weekly" -> "FREQ=WEEKLY"; "monthly" -> "FREQ=MONTHLY"; "yearly" -> "FREQ=YEARLY"; else -> "" }
            val e = Event(title = a.optString("title").trim().take(300).also { require(it.isNotBlank()) { "title missing" } }, start = start,
                end = if (allDay && a.optString("end").isNotBlank()) end + 86_400_000L - 1 else end, allDay = allDay,
                location = a.optString("location").trim().take(300), notes = a.optString("notes").trim().take(4000), rrule = rule)
            EventStore(c).save(e)
            "Added (id ${e.id})."
        }
        "reminder_add" -> {
            val (at, _) = moment(a.optString("at"))
            require(at > System.currentTimeMillis()) { "that time is past" }
            val r = Reminder(text = a.optString("text").trim().take(500).also { require(it.isNotBlank()) { "text missing" } }, at = at,
                alarm = a.optBoolean("alarm"), conversationId = conversation)
            ReminderStore(c).save(r)
            Alarms.schedule(c)
            "Set for ${SimpleDateFormat("EEE yyyy-MM-dd HH:mm", Locale.ENGLISH).format(Date(at))}."
        }
        "calculate" -> a.optString("expression").let { "$it = ${Calculator.text(Calculator.eval(it))}" }
        "web_search" -> search(c, a.optString("query").trim().also { require(it.isNotBlank()) { "query missing" } })
        "web_read" -> read(c, a.optString("url").trim())
        "wikipedia" -> wikipedia(c, a.optString("query").trim(), a.optString("lang").trim().ifBlank { Locale.getDefault().language })
        "weather" -> weather(c, a.optString("place").trim(), a.optInt("days", 3).coerceIn(1, 7))
        else -> null
    }

    private val day = ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd", Locale.US) }

    /** "YYYY-MM-DDTHH:MM" (seconds allowed, a space too) or "YYYY-MM-DD" (a whole day): (milliseconds, whole day). */
    fun moment(s: String): Pair<Long, Boolean> {
        val v = s.trim().replace(' ', 'T')
        Regex("""^(\d{4}-\d{2}-\d{2})$""").matchEntire(v)?.let { return (day.get().parse(it.groupValues[1])?.time ?: error("date")) to true }
        val m = Regex("""^(\d{4}-\d{2}-\d{2})T(\d{2}):(\d{2})""").find(v) ?: error("time: YYYY-MM-DDTHH:MM")
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US)
        return (f.parse("${m.groupValues[1]}T${m.groupValues[2]}:${m.groupValues[3]}")?.time ?: error("time")) to false
    }

    // ---- the web ------------------------------------------------------------------------------------------------

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).followRedirects(true).build()
    }
    /** For addresses the model gives: the address really connected to is checked, at each redirect too, before
     *  anything is sent (a page could send the phone on to the home network, or its name change its mind). */
    val publicHttp: OkHttpClient by lazy {
        http.newBuilder().addNetworkInterceptor { chain ->
            val route = chain.connection()?.route()
            // Through the phone's proxy, the address connected to is the proxy's: the site's name is looked up instead.
            val to = if (route?.proxy?.type() == java.net.Proxy.Type.DIRECT) listOfNotNull(route.socketAddress.address)
                else InetAddress.getAllByName(chain.request().url.host).toList()
            if (to.isEmpty() || to.any(Net::isPrivate)) throw java.io.IOException("not a public address")
            chain.proceed(chain.request())
        }.build()
    }
    private const val AGENT = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"

    private fun get(c: Context, req: Request, max: Int = 2_000_000, client: OkHttpClient = http): String {
        Outgoing.log(c, req.url.host, false, 0, "${req.method} ${req.url}")
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) error("${req.url.host}: HTTP ${r.code}")
            val body = r.body ?: error("empty")
            val bytes = body.source().let { s -> s.request(max.toLong()); s.buffer.readByteArray(minOf(s.buffer.size, max.toLong())) }
            return String(bytes, body.contentType()?.charset() ?: Charsets.UTF_8)
        }
    }

    private fun search(c: Context, q: String): String {
        val searx = searchUrl(c)
        if (searx.isNotBlank()) {
            val url = (searx.trimEnd('/').removeSuffix("/search") + "/search").toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("q", q)?.addQueryParameter("format", "json")?.build() ?: error("search address")
            val j = JSONObject(get(c, Request.Builder().url(url).header("User-Agent", AGENT).build()))
            val res = j.optJSONArray("results") ?: JSONArray()
            return (0 until minOf(8, res.length())).map { res.getJSONObject(it) }
                .joinToString("\n\n") { "${it.optString("title")}\n${it.optString("url")}\n${it.optString("content").take(400)}" }
                .ifBlank { "Nothing found." }
        }
        // DuckDuckGo's pages without script: the "html" one, then the "lite" one (each refuses at times, a VPN's address
        // most of all). Links and extracts found by their classes.
        val lang = Locale.getDefault().let { "${it.country.lowercase()}-${it.language}" }
        val html = runCatching { get(c, Request.Builder().url("https://html.duckduckgo.com/html/").header("User-Agent", AGENT)
            .post(FormBody.Builder().add("q", q).add("kl", lang).build()).build()) }.getOrDefault("")
        val links = Regex("""<a[^>]+class="result__a"[^>]+href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).findAll(html).toList()
        val snippets = Regex("""class="result__snippet"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).findAll(html).map { text(it.groupValues[1]) }.toList()
        val found = links.take(8).mapIndexed { i, m -> Triple(text(m.groupValues[2]), target(m.groupValues[1]), snippets.getOrElse(i) { "" }) }.ifEmpty {
            val url = "https://lite.duckduckgo.com/lite/".toHttpUrlOrNull()!!.newBuilder().addQueryParameter("q", q).addQueryParameter("kl", lang).build()
            val lite = runCatching { get(c, Request.Builder().url(url).header("User-Agent", AGENT).build()) }.getOrDefault("")
            val l = Regex("""<a[^>]+href="([^"]+)"[^>]+class=['"]result-link['"][^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL).findAll(lite).toList()
            val sn = Regex("""class=['"]result-snippet['"][^>]*>(.*?)</td>""", RegexOption.DOT_MATCHES_ALL).findAll(lite).map { text(it.groupValues[1]) }.toList()
            l.take(8).mapIndexed { i, m -> Triple(text(m.groupValues[2]), target(m.groupValues[1]), sn.getOrElse(i) { "" }) }
        }
        if (found.isEmpty()) return "The search engine gave nothing (it refuses at times): try again later, or ask the person to set a SearXNG address in Settings."
        return found.joinToString("\n\n") { (title, url, extract) -> "$title\n$url\n${extract.take(400)}" }
    }

    /** The real address behind a DuckDuckGo link (//duckduckgo.com/l/?uddg=…). */
    private fun target(href: String): String {
        val h = href.replace("&amp;", "&")
        return Regex("""[?&]uddg=([^&]+)""").find(h)?.groupValues?.get(1)?.let { java.net.URLDecoder.decode(it, "UTF-8") }
            ?: if (h.startsWith("//")) "https:$h" else h
    }

    private fun read(c: Context, address: String): String {
        val url = address.toHttpUrlOrNull() ?: error("not an http(s) address")
        // Not the home network nor the phone itself: a page could ask for them.
        val ip = runCatching { InetAddress.getAllByName(url.host) }.getOrNull().orEmpty()
        require(ip.isNotEmpty() && ip.none(Net::isPrivate)) { "not a public address" }
        val page = get(c, Request.Builder().url(url).header("User-Agent", AGENT).build(), client = publicHttp)
        val title = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).find(page)?.groupValues?.get(1)?.let(::text).orEmpty()
        val body = text(page.replace(Regex("""<(script|style|noscript|svg|nav|footer|header)[\s\S]*?</\1>""", RegexOption.IGNORE_CASE), " "))
        return (if (title.isNotBlank()) "$title\n\n" else "") + body.take(12_000)
    }

    /** Text of some HTML: tags out, entities read, blanks folded (paragraphs kept). */
    fun text(html: String): String = html
        .replace(Regex("""<(br|/p|/div|/li|/h\d|/tr)[^>]*>""", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#x27;", "'").replace("&#39;", "'")
        .replace(Regex("&#(\\d+);")) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: "" }
        .replace(Regex("[ \\t\\x0B\\f\\r]+"), " ").replace(Regex(" *\\n[ \\n]*"), "\n").trim()

    private fun wikipedia(c: Context, q: String, lang: String): String {
        require(q.isNotBlank()) { "query missing" }
        val l = lang.lowercase().takeIf { Regex("[a-z]{2,3}").matches(it) } ?: "en"
        val url = "https://$l.wikipedia.org/w/api.php".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("action", "query").addQueryParameter("format", "json").addQueryParameter("generator", "search")
            .addQueryParameter("gsrsearch", q).addQueryParameter("gsrlimit", "3").addQueryParameter("prop", "extracts|info")
            .addQueryParameter("exintro", "1").addQueryParameter("explaintext", "1").addQueryParameter("inprop", "url").build()
        val pages = JSONObject(get(c, Request.Builder().url(url).header("User-Agent", "Airanis (local mode)").build()))
            .optJSONObject("query")?.optJSONObject("pages") ?: return "Nothing found."
        return pages.keys().asSequence().map { pages.getJSONObject(it) }.sortedBy { it.optInt("index") }
            .joinToString("\n\n") { "${it.optString("title")} (${it.optString("fullurl")})\n${it.optString("extract").take(2500)}" }
    }

    /** Blocking (network): the weather now and the next days at [place], from Open-Meteo. */
    fun forecast(c: Context, place: String, days: Int): Forecast {
        require(place.isNotBlank()) { "place missing" }
        val geo = "https://geocoding-api.open-meteo.com/v1/search".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("name", place.substringBefore(',').trim()).addQueryParameter("count", "5")
            .addQueryParameter("language", Locale.getDefault().language).build()
        val found = JSONObject(get(c, Request.Builder().url(geo).build())).optJSONArray("results") ?: error("unknown place \"$place\"")
        val wanted = place.substringAfter(',', "").trim()
        val p = (0 until found.length()).map { found.getJSONObject(it) }
            .firstOrNull { wanted.isBlank() || it.optString("country").contains(wanted, true) || it.optString("admin1").contains(wanted, true) }
            ?: found.getJSONObject(0)
        val url = "https://api.open-meteo.com/v1/forecast".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("latitude", p.optDouble("latitude").toString()).addQueryParameter("longitude", p.optDouble("longitude").toString())
            .addQueryParameter("current", "temperature_2m,apparent_temperature,weather_code,wind_speed_10m,precipitation")
            .addQueryParameter("daily", "weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,precipitation_probability_max")
            .addQueryParameter("timezone", "auto").addQueryParameter("forecast_days", days.toString()).build()
        val w = JSONObject(get(c, Request.Builder().url(url).build()))
        val now = w.optJSONObject("current") ?: error("no forecast")
        val d = w.optJSONObject("daily") ?: JSONObject()
        fun at(k: String, i: Int) = d.optJSONArray(k)?.optDouble(i, 0.0) ?: 0.0
        return Forecast(p.optString("name"), listOf(p.optString("admin1"), p.optString("country")).filter { it.isNotBlank() }.joinToString(", "),
            System.currentTimeMillis(), now.optDouble("temperature_2m", 0.0), now.optDouble("apparent_temperature", 0.0), now.optInt("weather_code"),
            now.optDouble("wind_speed_10m", 0.0), now.optDouble("precipitation", 0.0), (0 until (d.optJSONArray("time")?.length() ?: 0)).map { i ->
                Forecast.Day(d.getJSONArray("time").optString(i), at("weather_code", i).toInt(), at("temperature_2m_min", i), at("temperature_2m_max", i),
                    at("precipitation_sum", i), at("precipitation_probability_max", i).toInt()) })
    }

    private fun weather(c: Context, place: String, days: Int): String = forecast(c, place, days).let { f ->
        "${f.place}, ${f.region}\nNow: ${f.now} °C (feels ${f.feels} °C), ${wmo(f.code)}, wind ${f.wind} km/h, precipitation ${f.wet} mm\n" +
            f.days.joinToString("\n") { "${it.date}: ${wmo(it.code)}, ${it.min}–${it.max} °C, rain ${it.wet} mm (${it.rain} %)" }
    }

    private fun wmo(code: Int) = when (code) {
        0 -> "clear"; 1 -> "mainly clear"; 2 -> "partly cloudy"; 3 -> "overcast"; 45, 48 -> "fog"
        51, 53, 55 -> "drizzle"; 56, 57 -> "freezing drizzle"; 61, 63, 65 -> "rain"; 66, 67 -> "freezing rain"
        71, 73, 75 -> "snow"; 77 -> "snow grains"; 80, 81, 82 -> "showers"; 85, 86 -> "snow showers"
        95 -> "thunderstorm"; 96, 99 -> "thunderstorm with hail"; else -> "code $code"
    }
}

/** The weather at a place, as asked [at] that time. Codes are WMO's; a day's [Day.rain] is its probability (%), [Day.wet] in mm. */
data class Forecast(val place: String, val region: String, val at: Long, val now: Double, val feels: Double, val code: Int,
                    val wind: Double, val wet: Double, val days: List<Day>) {
    data class Day(val date: String, val code: Int, val min: Double, val max: Double, val wet: Double, val rain: Int)

    fun toJson(): JSONObject = JSONObject().put("place", place).put("region", region).put("at", at).put("now", now).put("feels", feels).put("code", code)
        .put("wind", wind).put("wet", wet).put("days", JSONArray(days.map { JSONObject().put("date", it.date).put("code", it.code).put("min", it.min)
            .put("max", it.max).put("wet", it.wet).put("rain", it.rain) }))

    companion object {
        fun from(j: JSONObject) = Forecast(j.optString("place"), j.optString("region"), j.optLong("at"), j.optDouble("now"), j.optDouble("feels"), j.optInt("code"),
            j.optDouble("wind"), j.optDouble("wet"), j.getJSONArray("days").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                .map { Day(it.optString("date"), it.optInt("code"), it.optDouble("min"), it.optDouble("max"), it.optDouble("wet"), it.optInt("rain")) })
    }
}

/** Repeating events expanded on the phone (local mode has no harness): the RRULEs the apps and the harness write —
 *  FREQ DAILY/WEEKLY/MONTHLY/YEARLY, INTERVAL, BYDAY (weekly), UNTIL, COUNT. */
object LocalCalendar {
    fun occurrences(events: List<Event>, from: Long, to: Long): List<Occurrence> =
        events.flatMap { e -> expand(e, from, to) }.sortedBy { it.start }

    private val days = listOf("SU", "MO", "TU", "WE", "TH", "FR", "SA")

    fun expand(e: Event, from: Long, to: Long): List<Occurrence> {
        val one = Occurrence.of(e)
        if (e.rrule.isBlank()) return if (e.end >= from && e.start < to) listOf(one) else emptyList()
        val parts = e.rrule.removePrefix("RRULE:").split(';').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].uppercase() to it[1] } }.toMap()
        val freq = parts["FREQ"]?.uppercase() ?: return listOf(one)
        val interval = parts["INTERVAL"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val count = parts["COUNT"]?.toIntOrNull() ?: 0
        val until = parts["UNTIL"]?.let(::untilMs) ?: Long.MAX_VALUE
        val byDay = parts["BYDAY"]?.split(',')?.map { it.takeLast(2).uppercase() }?.mapNotNull { days.indexOf(it).takeIf { i -> i >= 0 }?.plus(1) }.orEmpty()
        val length = e.end - e.start
        val out = mutableListOf<Occurrence>()
        var n = 0
        val cal = Calendar.getInstance().apply { timeInMillis = e.start }
        val startDay = cal.get(Calendar.DAY_OF_MONTH)
        var step = 0
        while (step < 20_000) {
            val base = Calendar.getInstance().apply { timeInMillis = e.start }
            when (freq) {
                "DAILY" -> base.add(Calendar.DAY_OF_MONTH, step * interval)
                "WEEKLY" -> base.add(Calendar.WEEK_OF_YEAR, step * interval)
                "MONTHLY" -> { base.set(Calendar.DAY_OF_MONTH, 1); base.add(Calendar.MONTH, step * interval)
                    if (startDay > base.getActualMaximum(Calendar.DAY_OF_MONTH)) { step++; continue }; base.set(Calendar.DAY_OF_MONTH, startDay) }
                "YEARLY" -> { base.add(Calendar.YEAR, step * interval); if (base.get(Calendar.DAY_OF_MONTH) != startDay) { step++; continue } }
                else -> return listOf(one)
            }
            step++
            // A week's days: those of BYDAY in the week of this step (from its Monday), else the start's own day.
            val starts = if (freq == "WEEKLY" && byDay.isNotEmpty()) {
                val monday = (base.clone() as Calendar).apply { val dow = get(Calendar.DAY_OF_WEEK); add(Calendar.DAY_OF_MONTH, -((dow + 5) % 7)) }
                byDay.map { d -> (monday.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, (d + 5) % 7) }.timeInMillis }.sorted().filter { it >= e.start }
            } else listOf(base.timeInMillis)
            for (s in starts) {
                if (s > until || (count in 1..n) || s >= to) return out
                n++
                if (s + length >= from) out += one.copy(start = s, end = s + length)
            }
        }
        return out
    }

    private fun untilMs(v: String): Long? {
        val s = v.trim()
        return runCatching {
            when {
                s.length == 8 -> SimpleDateFormat("yyyyMMdd", Locale.US).parse(s)!!.time + 86_400_000L - 1
                s.endsWith("Z") -> SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(s)!!.time
                else -> SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).parse(s)!!.time
            }
        }.getOrNull()
    }
}
