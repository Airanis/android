package org.airanis.core

import android.app.Activity
import android.content.Context

/**
 * Where an app built on Airanis says who it talks to. Call [Airanis.init] once, in Application.onCreate.
 *
 * Branding (name, logo, launcher icon, welcome message) is not here: it lives in resources the app overrides
 * (`airanis_app_name`, `airanis_welcome_title`, `airanis_welcome_message`, `@drawable/airanis_logo`,
 * `@mipmap/ic_launcher`), so it can also be translated. The example app generates them from airanis.properties
 * and the branding/ folder.
 */
data class AiranisConfig(
    val gatewayUrl: String,                         // e.g. "https://api.example.org"
    val oidcIssuer: String,                         // e.g. "https://auth.example.org"
    val oidcClientId: String,                       // e.g. "airanis-android"
    val redirectUri: String,                        // e.g. "org.airanis.example://oauth2redirect"
    val scopes: String = "openid profile email groups offline_access",
    val deviceClientId: String = "",                // sign-in with a code (a TV): its client; empty = oidcClientId
    val harnessPath: String = "/api/harness",       // gateway routes (see gateway.example.toml)
    val storePath: String = "/api/store",
    val memoryPath: String = "/api/memory",
    val adminGroups: Set<String> = setOf("admins"), // only to adapt the interface: the gateway decides access
    val childGroups: Set<String> = emptySet(),
    val memoryName: String = "chat",                // the user's chat memory (the gateway makes it per user)
    // Passages of the documents (Library, captures, shared files) and documents kept by the chat: apart from what
    // the assistant knows about the person, searched by the chat too.
    val documentsMemory: String = "documents",
    val updatesPath: String = "/app/android",       // in-app updates from the gateway; empty = none
    val releasesRepo: String = "",                  // GitHub repository of the published app ("Airanis/android"): NewVersion
    val settingsTab: SettingsTab? = null,           // a tab of Settings the server describes (ServerPanel)
    val colouredIcons: Boolean = false,             // coloured icons until the person chooses (Settings › Appearance)
    // A generic app: built without a gateway, the person chooses the server (ServerConfig, ServerActivity) and may
    // change it from Settings › About.
    val serverChoice: Boolean = false,
    // No server at all: the assistant, its memory and the chats live on the phone (LocalHarness, LocalMemory); the
    // model is the phone's or a third-party API given in Settings (LocalLlm).
    val local: Boolean = false,
)

/** The memories a chat outside a project reads: the person's own (it also receives what is learnt), then the documents. */
fun AiranisConfig.chatMemories(): List<String> = listOf(memoryName, documentsMemory).filter { it.isNotBlank() }.distinct()

/** A tab of Settings for the options of one installation: its [title], and the gateway [path] of its panel. */
data class SettingsTab(val title: String, val path: String)

/** A mini-app shown in the grid behind the logo. [open] starts it (usually an Activity). [iconPath]: its own icon,
 *  SVG path data on a 24×24 grid (a mini-app of the catalog draws it), drawn instead of [iconRes]. */
data class MiniApp(
    val id: String,
    val label: CharSequence,
    val iconRes: Int,
    val profiles: Set<String> = setOf("admin", "user", "child"),
    val iconPath: String = "",
    val open: (Activity) -> Unit,
)

object Airanis {
    lateinit var config: AiranisConfig
        private set
    lateinit var context: Context
        private set
    private val apps = LinkedHashMap<String, MiniApp>()

    fun init(context: Context, config: AiranisConfig) {
        this.context = context.applicationContext
        CrashLog.install(this.context)
        runCatching { Backup.recover(this.context) }        // before anything is read
        reconfigure(config)
        // On a TV, every screen shows the focus and starts with something focused (the remote: Tv.kt).
        (context.applicationContext as? android.app.Application)?.let { org.airanis.core.ui.Look.install(it); org.airanis.core.ui.Tv.install(it) }
        // Mini-apps of Airanis itself, before the app's own: remove one with unregister(id).
        register(MiniApp("interpreter", context.getString(R.string.airanis_interpreter), R.drawable.airanis_ic_translate) {
            org.airanis.core.ui.InterpreterActivity.open(it)
        })
    }

    /** No server yet (a generic app at its first launch): the launcher screen shows ServerActivity. */
    val needsServer: Boolean get() = config.gatewayUrl.isBlank() && !config.local

    /** Connects the app to a server (ServerConfig.save, once the person has chosen it). */
    fun reconfigure(config: AiranisConfig) {
        this.config = config.copy(gatewayUrl = config.gatewayUrl.trimEnd('/'), oidcIssuer = config.oidcIssuer.trimEnd('/'))
            // Local mode: nothing that needs a server (in-app updates, a server's Settings tab).
            .let { if (it.local) it.copy(updatesPath = "", settingsTab = null) else it }
    }

    /** Adds a native mini-app to the grid. Others come from the store's catalog (config.url, config.blocks). */
    fun register(app: MiniApp) { apps[app.id] = app }

    /** Takes a mini-app out of the grid (one of Airanis's own the app does not want). */
    fun unregister(id: String) { apps.remove(id) }

    val miniApps: List<MiniApp> get() = apps.values.toList()
}
