package org.airanis.core

import android.net.Uri
import org.json.JSONObject

/** Documents kept for the user by Airanis Store (conversations, notes…), and the mini-app catalog. */
object StoreApi {
    data class Record(val id: String, val data: JSONObject?, val version: Long, val deleted: Boolean)
    data class CatalogApp(val id: String, val label: String, val icon: String, val url: String,
                          val description: String = "", val config: JSONObject = JSONObject())

    private val base get() = Airanis.config.storePath
    private fun enc(s: String) = Uri.encode(s)
    private fun space(s: String) = if (s.isBlank()) "" else "?space=${enc(s)}"

    /** Local mode: the same documents, on the phone only. */
    private fun phone(kind: String) = if (Airanis.config.local) EntityStore(Airanis.context, kind) else null

    fun list(kind: String, space: String = ""): List<Record> {
        phone(kind)?.let { s -> return s.all().map { Record(it.optString("id"), it, 0, false) } }
        val j = Gateway.json(Gateway.request("$base/entities/${enc(kind)}${space(space)}"))
        val arr = j.optJSONArray("records") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val r = arr.optJSONObject(i) ?: return@mapNotNull null
            Record(r.optString("id"), r.optString("data").takeIf { it.isNotBlank() && it != "null" }?.let { runCatching { JSONObject(it) }.getOrNull() },
                r.optLong("version"), r.optBoolean("deleted"))
        }
    }

    /** What changed since [since] (the `now` of an earlier answer; 0: everything), deletions included, and the
     *  store's `now` for the next call (0 from a store that does not know `since`: it sent everything). */
    fun changes(kind: String, since: Double): Pair<List<Record>, Double> {
        val j = Gateway.json(Gateway.request("$base/entities/${enc(kind)}?records_only=1" +
            // A second earlier: a change made while the last answer was being read is sent again, never missed.
            if (since > 0) "&since=" + String.format(java.util.Locale.ROOT, "%.3f", since - 1) else ""))
        val arr = j.optJSONArray("records") ?: return emptyList<Record>() to 0.0
        return (0 until arr.length()).mapNotNull { i ->
            val r = arr.optJSONObject(i) ?: return@mapNotNull null
            Record(r.optString("id"), r.optString("data").takeIf { it.isNotBlank() && it != "null" }?.let { runCatching { JSONObject(it) }.getOrNull() },
                r.optLong("version"), r.optBoolean("deleted"))
        } to j.optDouble("now", 0.0)
    }

    /** A space shared by several people (the household…), as the store's configuration names it. */
    data class Space(val name: String, val label: String, val readOnly: Boolean)

    /** The shared spaces the caller belongs to. */
    fun spaces(): List<Space> {
        val arr = Gateway.json(Gateway.request("$base/spaces")).optJSONArray("spaces") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.filter { it.optString("name").isNotBlank() }
            .map { Space(it.optString("name"), it.optString("label").ifBlank { it.optString("name") }, it.optBoolean("readOnly")) }
    }

    /** Saves a document; the store keeps the newest by `updatedAt` when no version is given. */
    fun put(kind: String, id: String, data: JSONObject, space: String = "") {
        phone(kind)?.let { it.save(data); return }
        Gateway.json(Gateway.request("$base/entities/${enc(kind)}/${enc(id)}${space(space)}").put(Gateway.body(data)))
    }

    // Sharing (Sharing.kt; the store's README, "Several people in one conversation") --------------------------------------

    data class SharedItem(val kind: String, val id: String, val owner: String, val ownerName: String, val version: Long)

    private fun conversationPath(owner: String, id: String) =
        if (owner.isEmpty()) "$base/entities/conversation/${enc(id)}" else "$base/shared/${enc(owner)}/conversation/${enc(id)}"

    private fun record(j: JSONObject) = Record(j.optString("id"),
        j.optString("data").takeIf { it.isNotBlank() && it != "null" }?.let { runCatching { JSONObject(it) }.getOrNull() },
        j.optLong("version"), j.optBoolean("deleted"))

    /** The app attached to a shared conversation ([SharedApp]). */
    internal fun appPath(owner: String, id: String) = "$base/shared/${enc(owner)}/conversation/${enc(id)}/app"

    /** Writes a conversation, one's own ([owner] blank) or someone else's. [base]: the updatedAt of the copy it comes
     *  from. The answer: {updatedAt, version, merged, data when someone else had written}. */
    fun putConversation(owner: String, id: String, data: JSONObject, base: Long?): JSONObject =
        Gateway.json(Gateway.request(conversationPath(owner, id) + if (base == null) "" else "?base=$base").put(Gateway.body(data)))

    fun one(kind: String, id: String): Record = record(Gateway.json(Gateway.request("$base/entities/${enc(kind)}/${enc(id)}")))

    /** Only over version [known] (blank: only when there is none yet); ApiError 409 otherwise. */
    fun putKnown(kind: String, id: String, data: JSONObject, known: String) {
        Gateway.json(Gateway.request("$base/entities/${enc(kind)}/${enc(id)}${if (known.isEmpty()) "" else "?known=${enc(known)}"}").put(Gateway.body(data)))
    }

    // The person's devices and what each is told (the store's devices.py) -------------------------------------------------

    data class PushDevice(val id: String, val label: String, val kind: String, val off: Set<String>, val hidden: Boolean, val browser: Boolean)

    internal fun pushDevices(j: JSONObject): Pair<List<String>, List<PushDevice>> {
        fun strings(a: org.json.JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.optString(it) }
        val a = j.getJSONArray("devices")
        return strings(j.getJSONArray("types")) to (0 until a.length()).map { a.getJSONObject(it) }.map {
            PushDevice(it.optString("id"), it.optString("label"), it.optString("kind"), strings(it.optJSONArray("off")).toSet(), it.optBoolean("hidden"), it.optBoolean("browser")) }
    }
    fun pushDevices() = pushDevices(Gateway.json(Gateway.request("$base/push/devices")))
    fun setPushDevice(id: String, off: Set<String>, hidden: Boolean) {
        Gateway.json(Gateway.request("$base/push/devices/${enc(id)}").put(Gateway.body(JSONObject().put("off", org.json.JSONArray(off.toList())).put("hidden", hidden))))
    }
    fun removePushDevice(id: String) { Gateway.json(Gateway.request("$base/push/devices/${enc(id)}").delete()) }
    /** False when it cannot be reached now. */
    fun testPushDevice(id: String) = Gateway.json(Gateway.request("$base/push/devices/${enc(id)}/test").post(Gateway.body(JSONObject()))).optBoolean("ok")

    /** Without data when it is still version [known]. */
    fun conversation(owner: String, id: String, known: Long): Record = record(Gateway.json(Gateway.request("${conversationPath(owner, id)}?known=$known")))

    fun sharedWithMe(): List<SharedItem> {
        val a = Gateway.json(Gateway.request("$base/shared?metadata_only=1&kinds=conversation,project,assistant")).getJSONArray("items")
        return (0 until a.length()).map { a.getJSONObject(it) }
            .map { SharedItem(it.optString("kind"), it.optString("id"), it.optString("owner"), it.optString("ownerName"), it.optLong("version")) }
    }

    fun sharedItem(owner: String, kind: String, id: String): Record =
        record(Gateway.json(Gateway.request("$base/shared/${enc(owner)}/${enc(kind)}/${enc(id)}")))

    fun delete(kind: String, id: String, space: String = "") {
        phone(kind)?.let { it.delete(id); return }
        Gateway.json(Gateway.request("$base/entities/${enc(kind)}/${enc(id)}${space(space)}").delete())
    }

    // People and groups, for administrators (the store's people.py) -----------------------------------------------------

    data class PersonDevice(val name: String, val seenAt: Long)
    data class PersonInfo(val id: String, val name: String, val profile: String, val lastSeen: Long, val devices: List<PersonDevice>)
    /** [fromFile]: declared in the server's configuration, so it cannot be deleted here. */
    data class PeopleGroup(val name: String, val label: String, val members: List<String>, val fromFile: Boolean)

    fun people(): Pair<List<PersonInfo>, List<PeopleGroup>> {
        val j = Gateway.json(Gateway.request("$base/admin/people"))
        fun objects(a: org.json.JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }
        return objects(j.optJSONArray("people")).map { p ->
            PersonInfo(p.optString("id"), p.optString("name"), p.optString("profile"), p.optLong("lastSeen"),
                objects(p.optJSONArray("devices")).map { PersonDevice(it.optString("name"), it.optLong("seenAt")) })
        } to objects(j.optJSONArray("groups")).map { g ->
            val m = g.optJSONArray("members")
            PeopleGroup(g.optString("name"), g.optString("label"), (0 until (m?.length() ?: 0)).map { m!!.optString(it) }, g.optBoolean("fromFile"))
        }
    }

    /** Whose access to the server is cut (the gateway's access.py). [editable]: it can be changed from here. */
    data class Access(val editable: Boolean, val cut: Set<String>, val background: Boolean = true)

    private fun access(j: JSONObject) = Access(j.optBoolean("editable"), j.optJSONArray("cut")?.let { a ->
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("id") }.toSet() }.orEmpty(), j.optBoolean("background", true))

    /** Null from a server that does not know it yet. */
    fun access(): Access? = try { access(Gateway.json(Gateway.request("/admin/access"))) }
        catch (e: ApiError) { if (e.status == 404) null else throw e }

    /** Cuts someone's access or gives it back; [Access.background] is false when the store could not be told. */
    fun setAccess(person: String, cut: Boolean): Access =
        access(Gateway.json(Gateway.request("/admin/access/${enc(person)}").put(Gateway.body(JSONObject().put("cut", cut)))))

    /** Someone invited from the apps lately: their account was made at the sign-in provider. */
    data class Invitation(val id: String, val email: String, val name: String, val profile: String, val at: Long)
    data class Invitations(val activation: String, val revocable: Boolean, val recent: List<Invitation>)

    private fun invitation(j: JSONObject) = Invitation(j.optString("id"), j.optString("email"), j.optString("name"), j.optString("profile"), j.optLong("at"))

    /** Null when accounts are made at the sign-in provider only (or the server is older). */
    fun invitations(): Invitations? = try {
        Gateway.json(Gateway.request("/admin/provisioning")).takeIf { it.optBoolean("enabled") }?.let { j ->
            val a = j.optJSONArray("invitations")
            Invitations(j.optString("activation"), j.optBoolean("revocable"), (0 until (a?.length() ?: 0)).map { invitation(a!!.getJSONObject(it)) })
        }
    } catch (e: ApiError) { if (e.status == 404) null else throw e }

    fun invitePerson(email: String, name: String, child: Boolean): Invitation = invitation(Gateway.json(Gateway.request("/admin/provisioning")
        .post(Gateway.body(JSONObject().put("email", email).put("name", name).put("profile", if (child) "child" else "user")))))

    fun takeBack(invitation: String) { Gateway.json(Gateway.request("/admin/provisioning/${enc(invitation)}").delete()) }

    /** This person's own id. */
    fun me(): String = Gateway.json(Gateway.request("/auth/me")).optString("id")

    fun makeGroup(label: String, members: List<String>) {
        Gateway.json(Gateway.request("$base/admin/groups").post(Gateway.body(JSONObject().put("label", label).put("members", org.json.JSONArray(members)))))
    }

    fun renameGroup(name: String, label: String) {
        Gateway.json(Gateway.request("$base/admin/groups/${enc(name)}").put(Gateway.body(JSONObject().put("label", label))))
    }

    fun deleteGroup(name: String) { Gateway.json(Gateway.request("$base/admin/groups/${enc(name)}").delete()) }

    fun setMember(group: String, person: String, on: Boolean) {
        val r = Gateway.request("$base/admin/groups/${enc(group)}/members/${enc(person)}")
        Gateway.json(if (on) r.put(Gateway.body(JSONObject())) else r.delete())
    }

    /** A mini-app as administrators manage it: whether each profile sees it, and the profiles locked out (with why). */
    data class ManagedApp(val id: String, val label: String, val visible: Map<String, Boolean>, val locks: Map<String, String>)

    /** Every mini-app of the catalog with its visibility per profile (administrators). */
    fun manageMiniApps(): List<ManagedApp> {
        val arr = Gateway.json(Gateway.request("$base/miniapps?gestion=1")).optJSONArray("items") ?: return emptyList()
        fun map(o: JSONObject?) = o?.keys()?.asSequence()?.associateWith { o.opt(it) }.orEmpty()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.filter { it.optBoolean("enabled", true) }.map {
            ManagedApp(it.optString("id"), it.optString("label"), map(it.optJSONObject("visibilite")).mapValues { (_, v) -> v == true },
                map(it.optJSONObject("verrous")).mapValues { (_, v) -> v.toString() })
        }
    }

    /** Shows or hides a mini-app for every person of a profile (administrators; a locked profile is refused). */
    fun setMiniAppVisible(id: String, profile: String, visible: Boolean) {
        Gateway.json(Gateway.request("$base/miniapps/${enc(id)}/visibilite").put(Gateway.body(JSONObject().put("profil", profile).put("visible", visible))))
    }

    /** Mini-apps the caller may see (the store applies profiles, groups and the administrator's choices). */
    fun miniApps(): List<CatalogApp> {
        // Local mode: those brought from a file.
        phone(LocalMiniApps.KIND)?.let { s -> return s.all().sortedBy { it.optString("label").lowercase() }.map {
            val config = (it.optJSONObject("config") ?: JSONObject()).apply { it.optString("page").takeIf(String::isNotBlank)?.let { p -> put("page", p) } }
            CatalogApp(it.optString("id"), it.optString("label"), "", config.optString("url"), it.optString("description"), config) } }
        val arr = Gateway.json(Gateway.request("$base/miniapps")).optJSONArray("items") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map {
            val config = it.optJSONObject("config") ?: JSONObject()
            CatalogApp(it.optString("id"), it.optString("label"), it.optString("icon"), config.optString("url"),
                it.optString("description"), config)
        }
    }
}
