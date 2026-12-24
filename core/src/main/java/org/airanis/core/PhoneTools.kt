package org.airanis.core

import org.json.JSONObject
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * The tools shown to the phone's own model: a model of one or two billion parameters lost among twenty-five tools calls
 * none, or says it did. So only those the person's words point to, each with an example of its call. The words are
 * French and English ones; with the phone in another language, every tool is given, without this help.
 */
object PhoneTools {
    /** [words]: roots of words, accents aside. [say], [call]: the example (null: the description is enough). */
    private class Hint(words: String, val fr: String = "", val en: String = "", val call: ((String) -> JSONObject)? = null) {
        val regex = Regex("(?<![a-z0-9])(?:$words)")
    }
    private fun String.t(fr: String, en: String) = if (this == "fr") fr else en
    private fun o(vararg p: Pair<String, Any>) = JSONObject().apply { p.forEach { (k, v) -> put(k, v) } }
    private fun day(ahead: Int) = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, ahead) }.time)
    private fun tomorrow() = day(1)

    private const val TASKS = "tache|a faire|courses|acheter|ajoute|coche|fini|task|to-?do|shopping|buy|add |done"
    private const val EVENTS = "agenda|calendrier|rendez|rdv|evenement|semaine|aujourd|demain|planning|calendar|event|appointment|meeting|week|today|tomorrow"
    private const val DOCS = "document|fichier|pdf|bail|contrat|notice|facture|file|manual|contract|lease|invoice"
    private val HINTS: Map<String, Hint> = linkedMapOf(
        "home_widget" to Hint("widget|ecran d.?accueil|home ?screen", "Fais-moi un widget avec mes tâches et la météo à Quimper", "Make me a widget with my tasks and the weather in Quimper") {
            l -> o("title" to l.t("Ma journée", "My day"), "blocks" to org.json.JSONArray().put(o("type" to "tasks")).put(o("type" to "weather", "place" to "Quimper"))) },
        "reminder_add" to Hint("rappel|reveil|alarme|n.oublie|remind|alarm|wake", "Rappelle-moi demain à 9h d'accorder le piano", "Remind me tomorrow at 9 to tune the piano") {
            l -> o("text" to l.t("Accorder le piano", "Tune the piano"), "at" to "${tomorrow()} 09:00") },
        "schedule_add" to Hint("chaque|tous les|toutes les|planifi|every|each|daily|weekly", "Chaque matin à 8h, résume ma journée", "Every morning at 8, sum up my day") {
            l -> o("title" to l.t("Matin", "Morning"), "prompt" to l.t("Résume ma journée", "Sum up my day"), "frequency" to "daily", "time" to "08:00") },
        "schedule_list" to Hint("planifi|programme|scheduled"), "schedule_delete" to Hint("planifi|programme|scheduled"),
        "event_add" to Hint(EVENTS, "Note une visite du phare demain à 14h", "Add a visit to the lighthouse tomorrow at 2 pm") { l -> o("title" to l.t("Visite du phare", "Visit to the lighthouse"), "start" to "${tomorrow()} 14:00") },
        "calendar_list" to Hint(EVENTS, "Qu'est-ce que j'ai cette semaine ?", "What do I have this week?") { o("days" to 7) },
        "task_add" to Hint(TASKS, "Ajoute repeindre la clôture à mes tâches", "Add paint the fence to my tasks") { l -> o("title" to l.t("Repeindre la clôture", "Paint the fence")) },
        "tasks_list" to Hint(TASKS, "Quelles sont mes tâches ?", "What are my tasks?") { o() },
        "task_done" to Hint("coche|fini|fait|termine|done|finished|tick"),
        "phone_action" to Hint("minuteur|minuterie|chrono|lampe|torche|volume|son |appel|telephone|sms|texto|message|itineraire|gps|wi-?fi|bluetooth|ouvre|lance|appli|photo|selfie|" +
            "timer|flashlight|torch|call|text|directions|navigate|open|launch|camera", "Mets un minuteur de 10 minutes", "Set a 10 minute timer") { o("type" to "timer", "seconds" to 600) },
        "calculate" to Hint("calcul|combien font|pourcent|fois|divis|racine|percent|times|\\d[\\d.,\\s]*(?:[-+*/x×÷%^]|fois|plus|moins|sur|times|minus|by)\\s*\\d", "Combien font 12 fois 8 ?", "What is 12 times 8?") { o("expression" to "12 * 8") },
        "weather" to Hint("meteo|quel temps|il fera|pluie|pleu|temperature|weather|rain|forecast|sunny", "Quel temps fera-t-il à Lyon demain ?", "What will the weather be in Lyon tomorrow?") { o("place" to "Lyon", "days" to 2) },
        "checklist" to Hint("liste a cocher|cocher|valise|bagage|checklist|packing|suitcase|a list ", "Fais une liste à cocher pour la plage", "Make a checklist for the beach") {
            l -> o("title" to l.t("Plage", "Beach"), "items" to org.json.JSONArray(l.t("Serviette,Crème solaire", "Towel,Sunscreen").split(","))) },
        "note_write" to Hint("note|ecris|write", "Note que le code du portail est 12B", "Write down that the gate code is 12B") { l -> o("text" to l.t("Code du portail : 12B", "Gate code: 12B")) },
        "notes_search" to Hint("note"), "note_read" to Hint("note"),
        "memory_save" to Hint("souviens|retiens|retenir|memorise|remember|keep in mind", "Retiens que je suis végétarien", "Remember that I am a vegetarian") { l -> o("text" to l.t("La personne est végétarienne", "The person is a vegetarian")) },
        "memory_search" to Hint("sais[- ]tu|tu sais|souviens|do you know|remember"),
        "document_read" to Hint(DOCS), "documents_list" to Hint(DOCS),
        "workdoc_read" to Hint("document|plan|brouillon|draft"), "workdoc_write" to Hint("document|plan|brouillon|redige|ecris|draft|write"),
        "wikipedia" to Hint("wikipedia|qui est|qui etait|c.est quoi|qu.est[- ]ce|who is|who was|what is|histoire d|history of", "Qui était Ada Lovelace ?", "Who was Ada Lovelace?") { o("query" to "Ada Lovelace") },
        "web_search" to Hint("cherche|recherche|internet|web|site|actualite|prix|horaire|search|look up|news|price|opening", "Cherche les horaires du Louvre", "Search for the opening hours of the Louvre") { l -> o("query" to l.t("horaires du Louvre", "Louvre opening hours")) },
        "web_read" to Hint("https?:|www\\.|site|page"))
    private const val MOST = 7

    private fun plain(s: String) = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace('’', '\'')
    fun known(language: String) = language in setOf("fr", "en")

    /** Those of [all] that [said] (the person's last words) points to; every one for a language it does not know. */
    fun pick(all: List<LocalLlm.ToolSpec>, said: String, language: String = Locale.getDefault().language): List<LocalLlm.ToolSpec> {
        if (!known(language)) return all
        val p = plain(said)
        val wanted = HINTS.filterValues { it.regex.containsMatchIn(p) }.keys.take(MOST)
        return wanted.mapNotNull { n -> all.firstOrNull { it.name == n } }
    }

    /** One call shown for each tool that has an example, in the person's language. */
    fun examples(tools: List<LocalLlm.ToolSpec>, language: String = Locale.getDefault().language): String = if (!known(language)) "" else
        tools.mapNotNull { t -> HINTS[t.name]?.let { h -> h.call?.let { c -> "\"${if (language == "fr") h.fr else h.en}\" -> ${ToolText.call(LocalLlm.ToolUse("", t.name, c(language)))}" } } }
            .takeIf { it.isNotEmpty() }?.joinToString("\n", prefix = "Today is ${day(0)}, tomorrow is ${day(1)}. In a call, write what the person asks for, in their words and language.\nExamples of calls, about other things:\n").orEmpty()

    /** The model copied an example instead of reading the person: true when [use] is one, word for word, about
     *  something that [said] does not speak of. */
    fun copied(use: LocalLlm.ToolUse, said: String): Boolean {
        val p = plain(said)
        return listOf("fr", "en").any { l ->
            val example = HINTS[use.name]?.call?.invoke(l) ?: return false
            val k = listOf("title", "text", "query", "prompt", "place").firstOrNull { example.optString(it).isNotEmpty() } ?: return false
            val v = plain(example.getString(k))
            plain(use.arguments.optString(k)).trim() == v && v.split(Regex("[^a-z0-9]+")).none { it.length > 3 && it in p }
        }
    }

    /** Every example, for the tests: the tool and its arguments. */
    fun calls(language: String = "fr"): Map<String, JSONObject> = HINTS.mapNotNull { (n, h) -> h.call?.let { n to it(language) } }.toMap()
}
