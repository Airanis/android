package org.airanis.core.ui

import android.text.format.DateUtils
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.airanis.core.R
import org.airanis.core.StoreApi
import org.airanis.core.StoreApi.PeopleGroup
import org.airanis.core.StoreApi.PersonInfo

/**
 * Settings › People, for administrators: the groups one shares with (made, renamed, deleted, who is in them) and
 * everyone who uses the server, with their profile and their devices. A profile comes from the sign-in: shown, not
 * changed here. [redraw] when something was read.
 */
class PeoplePanel(private val a: AppCompatActivity, private val redraw: () -> Unit) {
    private var people: List<PersonInfo> = emptyList()
    private var groups: List<PeopleGroup> = emptyList()
    private var read = false
    private var failed: String? = null
    private var access: StoreApi.Access? = null       // null: this server cannot cut an access
    private var me = ""

    fun load() = run { }

    /** Runs [change] (a call to the store), then reads everything again; what was refused is said. */
    private fun run(change: () -> Unit) {
        a.lifecycleScope.launch(Dispatchers.IO) {
            val refused = runCatching(change).exceptionOrNull()
            val got = runCatching { StoreApi.people() }
            val cut = runCatching { StoreApi.access() }.getOrNull()
            if (cut != null && me.isEmpty()) me = runCatching { StoreApi.me() }.getOrDefault("")
            withContext(Dispatchers.Main) {
                if (a.isFinishing) return@withContext
                got.onSuccess { show(it.first, it.second); access = cut }.onFailure { failed = it.message.orEmpty() }
                if (refused != null) Toast.makeText(a, a.getString(R.string.airanis_people_failed, refused.message.orEmpty()), Toast.LENGTH_LONG).show()
                redraw()
            }
        }
    }

    internal fun show(people: List<PersonInfo>, groups: List<PeopleGroup>) { this.people = people; this.groups = groups; read = true; failed = null }

    internal fun accessIs(access: StoreApi.Access?, me: String) { this.access = access; this.me = me }

    private fun isCut(p: PersonInfo) = access?.cut?.contains(p.id) == true
    /** Never one's own: nobody would be left to give it back. */
    private fun canCut(p: PersonInfo) = access?.editable == true && me.isNotEmpty() && p.id != me

    private fun cut(p: PersonInfo, on: Boolean) = run {
        if (!StoreApi.setAccess(p.id, on).background) a.runOnUiThread { Toast.makeText(a, R.string.airanis_people_cut_partly, Toast.LENGTH_LONG).show() }
    }

    private fun name(id: String) = people.firstOrNull { it.id == id }?.name ?: id.substringAfter(':')

    private fun note(s: String): View = Ui.text(a, s, Ui.T.SMALL, Ui.muted(a)).apply { setPadding(Ui.dp(a, 6), 0, Ui.dp(a, 6), Ui.dp(a, 8)) }

    fun render(page: LinearLayout) {
        if (!read) {
            page.addView(Ui.group(a, Ui.listRow(a, failed?.let { a.getString(R.string.airanis_people_failed, it) } ?: a.getString(R.string.airanis_loading))),
                Ui.lp().apply { topMargin = Ui.dp(a, 12) })
            return
        }
        page.addView(Ui.section(a, a.getString(R.string.airanis_people_groups)))
        page.addView(note(a.getString(R.string.airanis_people_groups_hint)))
        page.addView(Ui.group(a, *(groups.map { g ->
            Ui.listRow(a, g.label, g.members.joinToString(", ") { name(it) }.ifEmpty { a.getString(R.string.airanis_people_group_empty) }) { edit(g) }
        } + Ui.listRow(a, a.getString(R.string.airanis_people_group_new), color = Ui.accent(a)) { make() }).toTypedArray()), Ui.lp())

        page.addView(Ui.section(a, a.getString(R.string.airanis_people)))
        page.addView(note(a.getString(R.string.airanis_people_hint)))
        page.addView(Ui.group(a, *people.map { p -> Ui.listRow(a, p.name, about(p)) { person(p) } }.toTypedArray()), Ui.lp())
    }

    private fun profile(p: PersonInfo) = if (p.profile.isBlank() && p.lastSeen == 0L) a.getString(R.string.airanis_people_never) else SettingsActivity.profileLabel(a, p.profile)

    private fun about(p: PersonInfo): String = listOf(
        listOfNotNull(if (isCut(p)) a.getString(R.string.airanis_people_cut) else null, profile(p), groups.filter { p.id in it.members }.joinToString(", ") { it.label }.ifEmpty { null }).joinToString(" · "),
        p.devices.joinToString(", ") { it.name }).filter { it.isNotBlank() }.joinToString("\n")

    private fun ago(at: Long) = if (at > 0) DateUtils.getRelativeTimeSpanString(at).toString() else ""

    /** One person: their devices, and a switch for each group. */
    private fun person(p: PersonInfo) {
        Sheet.open(a, p.name, listOf(if (isCut(p)) a.getString(R.string.airanis_people_cut) else "", profile(p), ago(p.lastSeen)).filter { it.isNotBlank() }.joinToString(" · ")) { sheet ->
            addView(Ui.section(a, a.getString(R.string.airanis_people_devices)))
            addView(Ui.group(a, *p.devices.map { Ui.listRow(a, it.name, ago(it.seenAt)) }
                .ifEmpty { listOf(Ui.listRow(a, a.getString(R.string.airanis_people_no_device))) }.toTypedArray()), Ui.lp())
            if (groups.isNotEmpty()) {
                addView(Ui.section(a, a.getString(R.string.airanis_people_groups)))
                addView(Ui.group(a, *groups.map { g ->
                    Ui.switchRow(a, g.label, "", p.id in g.members) { on -> run { StoreApi.setMember(g.name, p.id, on) } }
                }.toTypedArray()), Ui.lp())
            }
            if (canCut(p)) addView(Ui.group(a, if (isCut(p)) Ui.listRow(a, a.getString(R.string.airanis_people_cut_back)) { sheet.dismiss(); cut(p, false) }
                else Ui.listRow(a, a.getString(R.string.airanis_people_cut_do), color = Ui.danger(a)) {
                    sheet.dismiss()
                    AlertDialog.Builder(a).setTitle(a.getString(R.string.airanis_people_cut_title, p.name)).setMessage(R.string.airanis_people_cut_confirm)
                        .setPositiveButton(R.string.airanis_people_cut_do) { _, _ -> cut(p, true) }.setNegativeButton(android.R.string.cancel, null).show()
                }), Ui.lp().apply { topMargin = Ui.dp(a, 14) })
        }
    }

    /** One group: a switch for each person, its name, its end. */
    private fun edit(g: PeopleGroup) {
        Sheet.open(a, g.label, a.getString(R.string.airanis_people_group_explain)) {
            val all = (people.map { it.id } + g.members).distinct()
            addView(Ui.group(a, *all.map { id ->
                Ui.switchRow(a, name(id), people.firstOrNull { it.id == id }?.let(::profile).orEmpty(), id in g.members) { on -> run { StoreApi.setMember(g.name, id, on) } }
            }.toTypedArray()), Ui.lp().apply { topMargin = Ui.dp(a, 14) })
            val rows = mutableListOf(Ui.listRow(a, a.getString(R.string.airanis_rename)) { it.dismiss(); ask(g.label) { label -> run { StoreApi.renameGroup(g.name, label) } } })
            if (!g.fromFile) rows += Ui.listRow(a, a.getString(R.string.airanis_people_group_delete), color = Ui.danger(a)) {
                it.dismiss()
                AlertDialog.Builder(a).setTitle(g.label).setMessage(R.string.airanis_people_group_delete_confirm)
                    .setPositiveButton(R.string.airanis_delete) { _, _ -> run { StoreApi.deleteGroup(g.name) } }
                    .setNegativeButton(android.R.string.cancel, null).show()
            }
            addView(Ui.group(a, *rows.toTypedArray()), Ui.lp().apply { topMargin = Ui.dp(a, 14) })
        }
    }

    private fun make() = ask("") { label -> run { StoreApi.makeGroup(label, emptyList()) } }

    private fun ask(value: String, done: (String) -> Unit) {
        val field = Ui.field(a, a.getString(R.string.airanis_people_group_name), value)
        AlertDialog.Builder(a).setTitle(if (value.isEmpty()) R.string.airanis_people_group_new else R.string.airanis_rename)
            .setView(Ui.column(a).apply { setPadding(Ui.dp(a, 20), Ui.dp(a, 8), Ui.dp(a, 20), 0); addView(field, Ui.lp()) })
            .setPositiveButton(R.string.airanis_save) { _, _ -> field.text.toString().trim().takeIf { it.isNotEmpty() && it != value }?.let(done) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }
}
