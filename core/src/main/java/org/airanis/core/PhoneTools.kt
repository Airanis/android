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
    private fun String.t(fr: String, en: String) = if (this == "fr") fr else OTHERS[this]?.said?.get(en) ?: en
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

    /** Another language: the roots of words that point to each tool, and the examples above in it (by their English). */
    private class Other(words: Map<String, String>, val said: Map<String, String>) {
        val words = words.mapValues { (_, w) -> Regex("(?<![a-z0-9])(?:$w)") }
    }
    private fun other(vararg words: Pair<String, String>, said: Map<String, String>): Other {
        val w = words.toMap()
        fun of(k: String) = w.getValue(k)
        return Other(mapOf("home_widget" to of("widget"), "reminder_add" to of("reminder"), "schedule_add" to of("every"), "schedule_list" to of("schedule"), "schedule_delete" to of("schedule"),
            "event_add" to of("event"), "calendar_list" to of("event"), "task_add" to of("task"), "tasks_list" to of("task"), "task_done" to of("done"), "phone_action" to of("phone"),
            "calculate" to of("sum") + "|\\d[\\d.,\\s]*(?:[-+*/x×÷%^])\\s*\\d", "weather" to of("weather"), "checklist" to of("list"), "note_write" to of("note"), "notes_search" to of("note"), "note_read" to of("note"),
            "memory_save" to of("remember"), "memory_search" to of("know"), "document_read" to of("document"), "documents_list" to of("document"), "workdoc_read" to of("draft"), "workdoc_write" to of("draft"),
            "wikipedia" to "wikipedia|" + of("who"), "web_search" to "internet|web|" + of("search"), "web_read" to "https?:|www\\.|web"), said)
    }
    private val OTHERS: Map<String, Other> = mapOf(
        "de" to other("widget" to "widget|startbildschirm", "reminder" to "erinner|wecker|weck|vergiss nicht", "every" to "jede|taglich|wochentlich|plane", "schedule" to "geplant|plan",
            "event" to "kalender|termin|verabred|woche|heute|morgen|treffen|besprechung", "task" to "aufgabe|zu tun|einkauf|kaufen|erledig|hinzu|fug|setz", "done" to "erledigt|fertig|hak|abgehakt",
            "phone" to "timer|taschenlampe|lampe|lautstarke|ton |ruf|anruf|telefon|sms|nachricht|weg nach|route|navigier|wlan|wi-?fi|bluetooth|offne|start|app|foto|selfie|kamera", "sum" to "rechne|wie viel|prozent|mal |geteilt|wurzel|plus|minus",
            "weather" to "wetter|regn|regen|temperatur|sonnig|warm|kalt", "list" to "checkliste|abhak|koffer|gepack|packliste", "note" to "notiz|notier|schreib|aufschreib", "remember" to "merk|behalt", "know" to "weisst du|kennst du|erinnerst",
            "document" to "dokument|datei|pdf|vertrag|mietvertrag|anleitung|rechnung", "draft" to "dokument|plan|entwurf|schreib", "who" to "wer ist|wer war|was ist|geschichte", "search" to "such|nachricht|preis|offnungszeit|website|seite",
            said = mapOf("Make me a widget with my tasks and the weather in Quimper" to "Mach mir ein Widget mit meinen Aufgaben und dem Wetter in Quimper", "My day" to "Mein Tag", "Remind me tomorrow at 9 to tune the piano" to "Erinnere mich morgen um 9 daran, das Klavier zu stimmen",
                "Tune the piano" to "Klavier stimmen", "Every morning at 8, sum up my day" to "Fass jeden Morgen um 8 meinen Tag zusammen", "Morning" to "Morgen", "Sum up my day" to "Fass meinen Tag zusammen", "Add a visit to the lighthouse tomorrow at 2 pm" to "Trag morgen um 14 Uhr einen Besuch am Leuchtturm ein",
                "Visit to the lighthouse" to "Besuch am Leuchtturm", "What do I have this week?" to "Was habe ich diese Woche vor?", "Add paint the fence to my tasks" to "Setz Zaun streichen auf meine Aufgaben", "Paint the fence" to "Zaun streichen", "What are my tasks?" to "Was sind meine Aufgaben?",
                "Set a 10 minute timer" to "Stell einen Timer auf 10 Minuten", "What is 12 times 8?" to "Wie viel ist 12 mal 8?", "What will the weather be in Lyon tomorrow?" to "Wie wird das Wetter morgen in Lyon?", "Make a checklist for the beach" to "Mach eine Checkliste für den Strand",
                "Beach" to "Strand", "Towel,Sunscreen" to "Handtuch,Sonnencreme", "Write down that the gate code is 12B" to "Notier, dass der Torcode 12B ist", "Gate code: 12B" to "Torcode: 12B", "Remember that I am a vegetarian" to "Merk dir, dass ich mich vegetarisch ernähre",
                "The person is a vegetarian" to "Die Person ernährt sich vegetarisch", "Who was Ada Lovelace?" to "Wer war Ada Lovelace?", "Search for the opening hours of the Louvre" to "Such die Öffnungszeiten des Louvre", "Louvre opening hours" to "Öffnungszeiten Louvre")),
        "es" to other("widget" to "widget|pantalla de inicio", "reminder" to "recuerdame|recordatorio|alarma|despierta|no olvides", "every" to "cada|todos los|todas las|programa", "schedule" to "programad",
            "event" to "agenda|calendario|cita|evento|reunion|semana|hoy|manana", "task" to "tarea|por hacer|compra|anade|agrega|apunta", "done" to "marca|hecho|hecha|terminad",
            "phone" to "temporizador|minutos|linterna|volumen|sonido|llama|telefono|sms|mensaje|como llegar|ruta|gps|wi-?fi|bluetooth|abre|app|aplicacion|foto|selfie|camara", "sum" to "calcul|cuanto|por ciento|porcentaje|dividido|raiz|mas |menos",
            "weather" to "que tiempo|el tiempo|lluv|llover|temperatura|sol |frio|calor", "list" to "lista|maleta|equipaje", "note" to "nota|anota|apunta|escribe", "remember" to "recuerda|acuerdate|memoriza", "know" to "sabes|te acuerdas|recuerdas",
            "document" to "documento|archivo|pdf|contrato|manual|factura", "draft" to "documento|plan|borrador|redacta|escribe", "who" to "quien es|quien fue|que es|historia de", "search" to "busca|noticia|precio|horario|sitio|pagina",
            said = mapOf("Make me a widget with my tasks and the weather in Quimper" to "Hazme un widget con mis tareas y el tiempo en Quimper", "My day" to "Mi día", "Remind me tomorrow at 9 to tune the piano" to "Recuérdame mañana a las 9 que afine el piano",
                "Tune the piano" to "Afinar el piano", "Every morning at 8, sum up my day" to "Cada mañana a las 8, resume mi día", "Morning" to "Mañana", "Sum up my day" to "Resume mi día", "Add a visit to the lighthouse tomorrow at 2 pm" to "Añade una visita al faro mañana a las 14 h",
                "Visit to the lighthouse" to "Visita al faro", "What do I have this week?" to "¿Qué tengo esta semana?", "Add paint the fence to my tasks" to "Añade pintar la valla a mis tareas", "Paint the fence" to "Pintar la valla", "What are my tasks?" to "¿Cuáles son mis tareas?",
                "Set a 10 minute timer" to "Pon un temporizador de 10 minutos", "What is 12 times 8?" to "¿Cuánto es 12 por 8?", "What will the weather be in Lyon tomorrow?" to "¿Qué tiempo hará mañana en Lyon?", "Make a checklist for the beach" to "Haz una lista para la playa",
                "Beach" to "Playa", "Towel,Sunscreen" to "Toalla,Crema solar", "Write down that the gate code is 12B" to "Anota que el código del portal es 12B", "Gate code: 12B" to "Código del portal: 12B", "Remember that I am a vegetarian" to "Recuerda que soy vegetariano",
                "The person is a vegetarian" to "La persona es vegetariana", "Who was Ada Lovelace?" to "¿Quién fue Ada Lovelace?", "Search for the opening hours of the Louvre" to "Busca el horario del Louvre", "Louvre opening hours" to "horario Louvre")),
        "it" to other("widget" to "widget|schermata home", "reminder" to "ricordami|promemoria|sveglia|svegliami|non dimenticare", "every" to "ogni|tutti i|tutte le|pianifica", "schedule" to "pianificat|programmat",
            "event" to "agenda|calendario|appuntament|evento|riunione|settimana|oggi|domani", "task" to "attivita|da fare|compiti|compra|spesa|aggiungi", "done" to "spunta|fatto|fatta|finit|completat",
            "phone" to "timer|torcia|volume|suono|chiama|telefon|sms|messaggio|indicazioni|portami|gps|wi-?fi|bluetooth|apri|avvia|app|foto|selfie|fotocamera", "sum" to "calcol|quanto fa|per cento|percentual|diviso|radice|piu |meno",
            "weather" to "meteo|che tempo|piov|pioggia|temperatura|sole|freddo|caldo", "list" to "elenco|lista|valigia|bagagli|spuntare", "note" to "nota|annota|scrivi|segna", "remember" to "ricorda|ricordati|memorizza", "know" to "sai |sai che|ti ricordi",
            "document" to "document|file|pdf|contratto|manuale|fattura|bolletta", "draft" to "document|piano|bozza|scrivi", "who" to "chi e|chi era|cos.e|che cos|storia d", "search" to "cerca|notizi|prezzo|orari|sito|pagina",
            said = mapOf("Make me a widget with my tasks and the weather in Quimper" to "Creami un widget con le mie attività e il meteo a Quimper", "My day" to "La mia giornata", "Remind me tomorrow at 9 to tune the piano" to "Ricordami domani alle 9 di accordare il pianoforte",
                "Tune the piano" to "Accordare il pianoforte", "Every morning at 8, sum up my day" to "Ogni mattina alle 8, riassumi la mia giornata", "Morning" to "Mattina", "Sum up my day" to "Riassumi la mia giornata", "Add a visit to the lighthouse tomorrow at 2 pm" to "Aggiungi una visita al faro domani alle 14",
                "Visit to the lighthouse" to "Visita al faro", "What do I have this week?" to "Cosa ho questa settimana?", "Add paint the fence to my tasks" to "Aggiungi dipingere la staccionata alle mie attività", "Paint the fence" to "Dipingere la staccionata", "What are my tasks?" to "Quali sono le mie attività?",
                "Set a 10 minute timer" to "Imposta un timer di 10 minuti", "What is 12 times 8?" to "Quanto fa 12 per 8?", "What will the weather be in Lyon tomorrow?" to "Che tempo farà domani a Lione?", "Make a checklist for the beach" to "Crea un elenco da spuntare per la spiaggia",
                "Beach" to "Spiaggia", "Towel,Sunscreen" to "Asciugamano,Crema solare", "Write down that the gate code is 12B" to "Annota che il codice del cancello è 12B", "Gate code: 12B" to "Codice del cancello: 12B", "Remember that I am a vegetarian" to "Ricorda che sono vegetariano",
                "The person is a vegetarian" to "La persona è vegetariana", "Who was Ada Lovelace?" to "Chi era Ada Lovelace?", "Search for the opening hours of the Louvre" to "Cerca gli orari di apertura del Louvre", "Louvre opening hours" to "orari Louvre")))

    private fun plain(s: String) = Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace('’', '\'')
    fun known(language: String) = language == "fr" || language == "en" || language in OTHERS

    /** Those of [all] that [said] (the person's last words) points to; every one for a language it does not know. */
    fun pick(all: List<LocalLlm.ToolSpec>, said: String, language: String = Locale.getDefault().language): List<LocalLlm.ToolSpec> {
        if (!known(language)) return all
        val p = plain(said)
        val wanted = HINTS.filter { (n, h) -> (OTHERS[language]?.words?.get(n) ?: h.regex).containsMatchIn(p) }.keys.take(MOST)
        return wanted.mapNotNull { n -> all.firstOrNull { it.name == n } }
    }

    /** One call shown for each tool that has an example, in the person's language. */
    fun examples(tools: List<LocalLlm.ToolSpec>, language: String = Locale.getDefault().language): String = if (!known(language)) "" else
        tools.mapNotNull { t -> HINTS[t.name]?.let { h -> h.call?.let { c -> "\"${language.t(h.fr, h.en)}\" -> ${ToolText.call(LocalLlm.ToolUse("", t.name, c(language)))}" } } }
            .takeIf { it.isNotEmpty() }?.joinToString("\n", prefix = "Today is ${day(0)}, tomorrow is ${day(1)}. In a call, write what the person asks for, in their words and language.\nExamples of calls, about other things:\n").orEmpty()

    /** The model copied an example instead of reading the person: true when [use] is one, word for word, about
     *  something that [said] does not speak of. */
    fun copied(use: LocalLlm.ToolUse, said: String): Boolean {
        val p = plain(said)
        return (listOf("fr", "en") + OTHERS.keys).any { l ->
            val example = HINTS[use.name]?.call?.invoke(l) ?: return false
            val k = listOf("title", "text", "query", "prompt", "place").firstOrNull { example.optString(it).isNotEmpty() } ?: return false
            val v = plain(example.getString(k))
            plain(use.arguments.optString(k)).trim() == v && v.split(Regex("[^a-z0-9]+")).none { it.length > 3 && it in p }
        }
    }

    /** Every example, for the tests: the tool and its arguments. */
    fun calls(language: String = "fr"): Map<String, JSONObject> = HINTS.mapNotNull { (n, h) -> h.call?.let { n to it(language) } }.toMap()
}
