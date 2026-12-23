package org.airanis.core.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.AssistantApi
import org.airanis.core.AssistantConfig
import org.airanis.core.AssistantSettings
import org.airanis.core.Auth
import org.airanis.core.ChatOptions
import org.airanis.core.WakeModel
import org.airanis.core.Persona
import org.airanis.core.PersonaRule
import org.airanis.core.R
import org.airanis.core.VoiceApi

/** Server voices, loaded once per screen: (id, label), those of a group after the others, under its name. */
private suspend fun serverVoices(): List<Pair<String, String>>? = withContext(Dispatchers.IO) {
    runCatching { VoiceApi.offer() }.getOrNull()?.takeIf { it.tts }?.voices?.sortedBy { it.group.isNotBlank() }
        ?.map { it.id to listOf(it.group, it.label, it.lang).filter(String::isNotBlank).joinToString(" · ") }
}

/**
 * The assistant's settings, the Assistant tab of Settings. For everyone: name, wake word, recognition, voice (of
 * the phone or of the server, chosen in the same list) and rate. For administrators: the personalities, which give
 * the assistant a name, a voice and instructions for everyone or for some people.
 */
class AssistantPanel(private val host: AppCompatActivity, private val changed: () -> Unit) {
    private val a by lazy { AssistantSettings(host) }
    private var config: AssistantConfig? = null
    private var configFailed = false
    private val admin get() = Auth(host).profile?.profile == "admin"

    private fun s(id: Int, vararg args: Any) = host.getString(id, *args)

    /** Reads the personality and, for administrators, the personalities; [changed] when done. */
    fun load() {
        if (!Auth(host).isSignedIn) return
        host.lifecycleScope.launch(Dispatchers.IO) {
            runCatching { a.refresh() }
            val got = if (admin) runCatching { AssistantApi.config() }.getOrNull() else null
            withContext(Dispatchers.Main) { configFailed = admin && got == null; config = got; changed() }
        }
    }

    private fun sync() = host.lifecycleScope.launch(Dispatchers.IO) { runCatching { a.sync() } }

    private fun engineLabel(e: String) = s(if (e == AssistantSettings.SERVER) R.string.airanis_engine_server else R.string.airanis_engine_android)

    fun render(page: LinearLayout) {
        val c = host
        page.addView(Ui.section(c, s(R.string.airanis_assistant_for_me)))
        val nameHint = when {
            a.ownName.isNotBlank() -> s(R.string.airanis_assistant_name_own)
            a.personality.isNotBlank() -> s(R.string.airanis_assistant_name_from, a.personality)
            else -> ""
        }
        page.addView(Ui.group(c,
            Ui.listRow(c, s(R.string.airanis_assistant_name), listOf(a.name, nameHint).filter(String::isNotBlank).joinToString(" · ")) { editName() },
            Ui.listRow(c, s(R.string.airanis_assistant_open), s(R.string.airanis_assistant_open_hint)) { AssistantActivity.open(c) },
            // The phone's assistant (long press on the power button): chosen in Android's settings, not here.
            Ui.listRow(c, s(R.string.airanis_phone_assistant), s(if (org.airanis.core.PhoneAssistant.isDefault(c)) R.string.airanis_phone_assistant_on
                else R.string.airanis_phone_assistant_off)) { org.airanis.core.PhoneAssistant.openSettings(c) }),
            Ui.lp())
        // Speech: the one choice of the app, used by the assistant, dictation, reading aloud and announcements.
        page.addView(Ui.section(c, s(R.string.airanis_speech)))
        page.addView(Ui.text(c, s(R.string.airanis_speech_hint), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), 0, Ui.dp(c, 6), Ui.dp(c, 8)) })
        page.addView(Ui.group(c,
            Ui.listRow(c, s(R.string.airanis_assistant_stt), engineLabel(a.stt)) {
                val ids = listOf(AssistantSettings.ANDROID, AssistantSettings.SERVER)
                AlertDialog.Builder(c).setTitle(R.string.airanis_assistant_stt)
                    .setSingleChoiceItems(ids.map(::engineLabel).toTypedArray(), ids.indexOf(a.stt)) { d, i -> a.stt = ids[i]; d.dismiss(); changed() }.show()
            },
            Ui.listRow(c, s(R.string.airanis_assistant_voice), engineLabel(a.tts) + " · " + a.voice.ifBlank { s(R.string.airanis_voice_default) }) { chooseVoice() },
            Ui.listRow(c, s(R.string.airanis_assistant_rate), "×" + "%.2f".format(a.rate).trimEnd('0').trimEnd('.', ',')) {
                val rates = listOf(0.8f, 0.9f, 1f, 1.1f, 1.25f, 1.5f)
                AlertDialog.Builder(c).setTitle(R.string.airanis_assistant_rate)
                    .setSingleChoiceItems(rates.map { "×$it" }.toTypedArray(), rates.indexOf(a.rate)) { d, i -> a.rate = rates[i]; d.dismiss(); changed() }.show()
            }),
            Ui.lp())
        // Continuous listening: the ear of the assistant; here the wake word, the sensitivity and the speech model.
        page.addView(Ui.section(c, s(R.string.airanis_assistant_continuous)))
        val missing = WakeSetup.missing(host)
        page.addView(Ui.group(c,
            Ui.switchRow(c, s(R.string.airanis_assistant_continuous), when {
                !WakeModel.ready(c) -> s(R.string.airanis_wake_model_needed, WakeModel.SIZE_MB)
                a.continuous && missing.isNotEmpty() -> s(R.string.airanis_wake_missing, missing)
                else -> s(R.string.airanis_wake_hint, a.wakeName.label)
            }, a.continuous) { on -> if (on != a.continuous) WakeSetup.toggle(host) { changed() } else if (on) WakeSetup.permissions(host) },
            Ui.listRow(c, s(R.string.airanis_wake_name), a.wakeName.label) { WakeSetup.chooseName(host) { changed() } },
            Ui.listRow(c, s(R.string.airanis_wake_level), WakeSetup.levelLabel(host, a.wakeThreshold)) { WakeSetup.chooseLevel(host) { changed() } },
            Ui.switchRow(c, s(R.string.airanis_barge_in), s(R.string.airanis_barge_in_hint), a.bargeIn) { a.bargeIn = it }), Ui.lp())

        // My own instructions (every conversation of mine), then the personalities, set by administrators.
        val opts = ChatOptions.load(c)
        page.addView(Ui.section(c, s(R.string.airanis_instructions)))
        page.addView(Ui.group(c, Ui.listRow(c, opts.instructions.ifBlank { s(R.string.airanis_instructions_hint) }, s(R.string.airanis_my_instructions_hint)) {
            val field = Ui.field(c, s(R.string.airanis_instructions_hint), opts.instructions).apply {
                minLines = 5; gravity = android.view.Gravity.TOP or android.view.Gravity.START
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            }
            AlertDialog.Builder(c).setTitle(R.string.airanis_instructions).setView(Ui.column(c).apply {
                setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0)
                addView(Ui.text(c, s(R.string.airanis_preset_pick), Ui.T.SMALL, Ui.muted(c)).apply { setPadding(0, 0, 0, Ui.dp(c, 6)) })
                addView(presetChips(host, field), Ui.lp())
                addView(field, Ui.lp())
            }).setPositiveButton(android.R.string.ok) { _, _ ->
                ChatOptions.save(c, ChatOptions.load(c).copy(instructions = field.text.toString().trim())); changed()
            }.setNegativeButton(android.R.string.cancel, null).show()
        }), Ui.lp())
        page.addView(Ui.section(c, s(R.string.airanis_personalities)))
        if (!admin) {
            page.addView(Ui.group(c, Ui.listRow(c, a.personality.ifBlank { s(R.string.airanis_personality_default) },
                s(R.string.airanis_personalities_admin_only))), Ui.lp())
            return
        }
        page.addView(Ui.text(c, s(R.string.airanis_personalities_hint), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), 0, Ui.dp(c, 6), Ui.dp(c, 8)) })
        val cfg = config
        if (cfg == null) {
            page.addView(Ui.group(c, Ui.listRow(c, s(if (configFailed) R.string.airanis_unavailable else R.string.airanis_loading))), Ui.lp())
            return
        }
        val rows = mutableListOf<View>(Ui.listRow(c, s(R.string.airanis_personality_default), summary(c, cfg.default)) {
            PersonaActivity.open(c, PersonaActivity.DEFAULT)
        })
        cfg.rules.forEachIndexed { i, r ->
            rows += Ui.listRow(c, r.label.ifBlank { targets(c, r, cfg) }, listOf(if (r.label.isBlank()) "" else targets(c, r, cfg), summary(c, r.persona))
                .filter(String::isNotBlank).joinToString("\n")) { PersonaActivity.open(c, i) }
        }
        rows += Ui.listRow(c, "+ " + s(R.string.airanis_personality_add), color = Ui.accent(c)) { PersonaActivity.open(c, PersonaActivity.NEW) }
        page.addView(Ui.group(c, *rows.toTypedArray()), Ui.lp())
    }

    private fun editName() {
        val c = host
        val field = Ui.field(c, a.name, a.ownName)
        AlertDialog.Builder(c).setTitle(R.string.airanis_assistant_name).setMessage(R.string.airanis_assistant_name_hint).setView(FrameLayout(c).apply {
            setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0); addView(field)
        }).setPositiveButton(android.R.string.ok) { _, _ ->
            val v = field.text.toString().trim()
            if (v.isEmpty()) a.clearOwnName() else a.name = v
            sync(); changed()
        }.setNegativeButton(android.R.string.cancel, null).show()
    }

    /**
     * The voice: the phone's or the server's, switched at the top of the same window; the list follows the switch.
     * Choosing a voice also chooses its engine.
     */
    private fun chooseVoice() {
        val c = host
        var engine = a.tts
        val list = Ui.column(c)
        val chips = Ui.row(c).apply { setPadding(Ui.dp(c, 16), Ui.dp(c, 8), Ui.dp(c, 16), Ui.dp(c, 4)) }
        lateinit var dialog: AlertDialog
        fun fill() {
            chips.removeAllViews()
            listOf(AssistantSettings.ANDROID, AssistantSettings.SERVER).forEach { e ->
                chips.addView(Ui.chip(c, engineLabel(e), e == engine) { engine = e; fill() }, Ui.lp(-2).apply { marginEnd = Ui.dp(c, 8) })
            }
            list.removeAllViews()
            list.addView(Ui.listRow(c, s(R.string.airanis_loading), color = Ui.muted(c)))
            val wanted = engine
            fun show(voices: List<Pair<String, String>>?) {
                if (engine != wanted || !dialog.isShowing) return
                list.removeAllViews()
                when {
                    voices == null -> list.addView(Ui.listRow(c, s(R.string.airanis_voice_server_unavailable), color = Ui.muted(c)))
                    voices.isEmpty() -> list.addView(Ui.listRow(c, s(R.string.airanis_no_voices), color = Ui.muted(c)))
                    else -> (listOf("" to s(R.string.airanis_voice_default)) + voices).forEach { (id, label) ->
                        val chosen = engine == a.tts && id == a.voice
                        list.addView(Ui.listRow(c, (if (chosen) "✓  " else "") + label, color = if (chosen) Ui.accent(c) else Ui.fg(c)) {
                            a.tts = wanted; a.voice = id; dialog.dismiss(); changed()
                        })
                    }
                }
            }
            if (wanted == AssistantSettings.ANDROID) AndroidSpeaker.voices(c) { show(it) }
            else host.lifecycleScope.launch { show(serverVoices()) }
        }
        dialog = AlertDialog.Builder(c).setTitle(R.string.airanis_assistant_voice)
            .setView(LinearLayout(c).apply {
                orientation = LinearLayout.VERTICAL
                addView(chips)
                addView(android.widget.ScrollView(c).apply { addView(list) }, LinearLayout.LayoutParams(-1, Ui.dp(c, 360)))
            })
            .setNegativeButton(android.R.string.cancel, null).create()
        dialog.show()
        fill()
    }

    companion object {
        fun summary(c: Context, p: Persona): String = listOfNotNull(
            p.name.takeIf(String::isNotBlank),
            p.voice.takeIf(String::isNotBlank)?.let { c.getString(R.string.airanis_personality_voice_is, it) },
            p.prompt.takeIf(String::isNotBlank)?.replace('\n', ' ')?.take(80),
        ).joinToString(" · ").ifBlank { c.getString(R.string.airanis_personality_empty) }

        fun targets(c: Context, r: PersonaRule, cfg: AssistantConfig): String {
            val names = cfg.users.toMap()
            return (r.users.map { names[it] ?: it.substringAfter(':') } + r.groups +
                r.profiles.map { SettingsActivity.profileLabel(c, it) }).joinToString(", ").ifBlank { c.getString(R.string.airanis_personality_nobody) }
        }

        /** Settings, on the Assistant tab. */
        fun open(c: Context) = c.startActivity(Intent(c, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_TAB, "assistant"))
    }
}

/** One personality: for whom (people, groups and profiles as pills), the name, the voice and the instructions. */
class PersonaActivity : AppCompatActivity() {
    private lateinit var page: LinearLayout
    private var cfg: AssistantConfig? = null
    private var rule = PersonaRule()
    private var voices: List<Pair<String, String>>? = null
    private val index by lazy { intent.getIntExtra(EXTRA_INDEX, NEW) }
    private val isDefault get() = index == DEFAULT
    private val label by lazy { Ui.field(this, getString(R.string.airanis_personality_label)).apply { isSingleLine = true } }
    private val name by lazy { Ui.field(this, getString(R.string.airanis_personality_name)).apply { isSingleLine = true } }
    private val prompt by lazy {
        Ui.field(this, getString(R.string.airanis_personality_prompt_hint)).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 6; gravity = Gravity.TOP or Gravity.START
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = Ui.scrollScreen(this, Ui.topBar(this, getString(if (isDefault) R.string.airanis_personality_default else R.string.airanis_personality)))
        page.addView(Ui.group(this, Ui.listRow(this, getString(R.string.airanis_loading))), Ui.lp())
        lifecycleScope.launch {
            val got = withContext(Dispatchers.IO) { runCatching { AssistantApi.config() }.getOrNull() }
            voices = serverVoices()
            if (got == null) { Toast.makeText(this@PersonaActivity, R.string.airanis_unavailable, Toast.LENGTH_LONG).show(); finish(); return@launch }
            cfg = got
            rule = when {
                isDefault -> PersonaRule(persona = got.default)
                index in got.rules.indices -> got.rules[index]
                else -> PersonaRule()
            }
            label.setText(rule.label); name.setText(rule.persona.name); prompt.setText(rule.persona.prompt)
            render()
        }
    }

    private fun current() = rule.copy(label = label.text.toString().trim(),
        persona = rule.persona.copy(name = name.text.toString().trim(), prompt = prompt.text.toString().trim()))

    private fun render() {
        val c = this
        val cfg = cfg ?: return
        rule = current()
        page.removeAllViews()
        fun detach(v: View) { (v.parent as? android.view.ViewGroup)?.removeView(v) }
        listOf(label, name, prompt).forEach(::detach)
        if (!isDefault) {
            page.addView(Ui.section(c, getString(R.string.airanis_personality_label)))
            page.addView(label, Ui.lp())
            page.addView(Ui.section(c, getString(R.string.airanis_personality_for)))
            val users = cfg.users.toMap()
            page.addView(FlowLayout(c).apply {
                rule.users.forEach { id -> addView(pill(users[id] ?: id.substringAfter(':')) { rule = current().copy(users = rule.users - id); render() }) }
                rule.groups.forEach { g -> addView(pill(getString(R.string.airanis_personality_group_pill, g)) { rule = current().copy(groups = rule.groups - g); render() }) }
                rule.profiles.forEach { p -> addView(pill(SettingsActivity.profileLabel(c, p)) { rule = current().copy(profiles = rule.profiles - p); render() }) }
                addView(Ui.chip(c, "+ " + getString(R.string.airanis_personality_person), false) { addPeople() })
                addView(Ui.chip(c, "+ " + getString(R.string.airanis_personality_group), false) { addGroup() })
                addView(Ui.chip(c, "+ " + getString(R.string.airanis_personality_profile), false) { addProfile() })
            }, Ui.lp())
            page.addView(Ui.text(c, getString(R.string.airanis_personality_for_hint), Ui.T.SMALL, Ui.muted(c)).apply {
                setPadding(Ui.dp(c, 6), Ui.dp(c, 6), Ui.dp(c, 6), 0) })
        } else page.addView(Ui.text(c, getString(R.string.airanis_personality_default_hint), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), Ui.dp(c, 4), Ui.dp(c, 6), 0) })
        page.addView(Ui.section(c, getString(R.string.airanis_personality_name)))
        name.hint = if (isDefault) getString(R.string.airanis_assistant_default_name) else cfg.default.name.ifBlank { getString(R.string.airanis_assistant_default_name) }
        page.addView(name, Ui.lp())
        page.addView(Ui.section(c, getString(R.string.airanis_assistant_voice)))
        val voiceLabel = voices?.firstOrNull { it.first == rule.persona.voice }?.second ?: rule.persona.voice
        page.addView(Ui.group(c, Ui.listRow(c, voiceLabel.ifBlank { getString(if (isDefault) R.string.airanis_voice_default else R.string.airanis_personality_inherit) },
            getString(R.string.airanis_personality_voice_hint)) { chooseVoice() }), Ui.lp())
        page.addView(Ui.section(c, getString(R.string.airanis_personality_prompt)))
        page.addView(presetChips(this, prompt), Ui.lp())
        page.addView(prompt, Ui.lp())
        page.addView(Ui.text(c, getString(if (isDefault) R.string.airanis_personality_prompt_default_hint else R.string.airanis_personality_prompt_rule_hint), Ui.T.SMALL, Ui.muted(c)).apply {
            setPadding(Ui.dp(c, 6), Ui.dp(c, 6), Ui.dp(c, 6), 0) })
        page.addView(Ui.button(c, getString(R.string.airanis_save)) { save(delete = false) }, Ui.lp().apply { topMargin = Ui.dp(c, 20) })
        if (!isDefault && index in cfg.rules.indices) page.addView(Ui.button(c, getString(R.string.airanis_delete), primaryStyle = false) {
            AlertDialog.Builder(c).setMessage(R.string.airanis_personality_delete_confirm)
                .setPositiveButton(R.string.airanis_delete) { _, _ -> save(delete = true) }.setNegativeButton(android.R.string.cancel, null).show()
        }, Ui.lp().apply { topMargin = Ui.dp(c, 10) })
    }

    private fun pill(text: String, remove: () -> Unit) = Ui.chip(this, "$text  ×", true) { remove() }

    private fun addPeople() {
        val cfg = cfg ?: return
        val people = cfg.users.filter { it.first !in rule.users }
        if (people.isEmpty()) { Toast.makeText(this, R.string.airanis_personality_no_people, Toast.LENGTH_LONG).show(); return }
        val picked = BooleanArray(people.size)
        AlertDialog.Builder(this).setTitle(R.string.airanis_personality_person)
            .setMultiChoiceItems(people.map { "${it.second}  (${it.first.substringAfter(':')})" }.toTypedArray(), picked) { _, i, on -> picked[i] = on }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                rule = current().copy(users = rule.users + people.filterIndexed { i, _ -> picked[i] }.map { it.first }); render()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun addGroup() {
        val cfg = cfg ?: return
        val c = this
        val known = cfg.groups.filter { it !in rule.groups }
        val field = Ui.field(c, getString(R.string.airanis_personality_group_name)).apply { isSingleLine = true }
        val b = AlertDialog.Builder(c).setTitle(R.string.airanis_personality_group)
        if (known.isNotEmpty()) b.setItems(known.toTypedArray()) { _, i -> rule = current().copy(groups = rule.groups + known[i]); render() }
        else b.setView(FrameLayout(c).apply { setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0); addView(field) })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                field.text.toString().trim().takeIf(String::isNotEmpty)?.let { rule = current().copy(groups = rule.groups + it); render() }
            }
        if (known.isNotEmpty()) b.setNeutralButton(R.string.airanis_personality_group_other) { _, _ ->
            AlertDialog.Builder(c).setTitle(R.string.airanis_personality_group).setView(FrameLayout(c).apply {
                setPadding(Ui.dp(c, 20), Ui.dp(c, 8), Ui.dp(c, 20), 0); addView(field) })
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    field.text.toString().trim().takeIf(String::isNotEmpty)?.let { rule = current().copy(groups = rule.groups + it); render() }
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
        b.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun addProfile() {
        val cfg = cfg ?: return
        val left = cfg.profiles.filter { it !in rule.profiles }
        if (left.isEmpty()) return
        AlertDialog.Builder(this).setTitle(R.string.airanis_personality_profile)
            .setItems(left.map { SettingsActivity.profileLabel(this, it) }.toTypedArray()) { _, i -> rule = current().copy(profiles = rule.profiles + left[i]); render() }
            .show()
    }

    private fun chooseVoice() {
        val list = voices
        if (list == null) { AlertDialog.Builder(this).setMessage(R.string.airanis_voice_server_unavailable).show(); return }
        val all = listOf("" to getString(if (isDefault) R.string.airanis_voice_default else R.string.airanis_personality_inherit)) + list
        AlertDialog.Builder(this).setTitle(R.string.airanis_assistant_voice)
            .setSingleChoiceItems(all.map { it.second }.toTypedArray(), all.indexOfFirst { it.first == rule.persona.voice }) { d, i ->
                rule = current().let { r -> r.copy(persona = r.persona.copy(voice = all[i].first)) }; d.dismiss(); render()
            }.show()
    }

    private fun save(delete: Boolean) {
        val cfg = cfg ?: return
        val r = current()
        if (!delete && !isDefault && r.users.isEmpty() && r.groups.isEmpty() && r.profiles.isEmpty()) {
            Toast.makeText(this, R.string.airanis_personality_nobody_error, Toast.LENGTH_LONG).show(); return
        }
        val rules = when {
            isDefault -> cfg.rules
            delete -> cfg.rules.filterIndexed { i, _ -> i != index }
            index in cfg.rules.indices -> cfg.rules.mapIndexed { i, x -> if (i == index) r else x }
            else -> cfg.rules + r
        }
        val default = if (isDefault) r.persona else cfg.default
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { AssistantApi.save(default, rules) }.isSuccess }
            if (ok) finish() else Toast.makeText(this@PersonaActivity, R.string.airanis_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val DEFAULT = -1
        const val NEW = -2
        private const val EXTRA_INDEX = "index"
        fun open(c: Context, index: Int) = c.startActivity(Intent(c, PersonaActivity::class.java).putExtra(EXTRA_INDEX, index))
    }
}


/**
 * Chips of ready-made instructions above an instructions field: a touch puts the text in the field, to keep as is or
 * to change. Loaded from the server (its language); nothing shows when it cannot be reached.
 */
fun presetChips(a: AppCompatActivity, field: android.widget.EditText): View {
    val flow = FlowLayout(a).apply { setPadding(0, 0, 0, Ui.dp(a, 8)) }
    a.lifecycleScope.launch(Dispatchers.IO) {
        val list = runCatching { AssistantApi.presets() }.getOrDefault(emptyList())
        withContext(Dispatchers.Main) {
            list.forEach { p ->
                flow.addView(Ui.chip(a, p.label, false) {
                    val put = { field.setText(p.prompt); field.setSelection(field.text.length) }
                    if (field.text.isBlank() || field.text.toString() == p.prompt) put()
                    else AlertDialog.Builder(a).setMessage(a.getString(R.string.airanis_preset_replace, p.label))
                        .setPositiveButton(R.string.airanis_preset_use) { _, _ -> put() }.setNegativeButton(android.R.string.cancel, null).show()
                })
            }
        }
    }
    return flow
}
