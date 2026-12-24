package org.airanis.example

import android.app.Application
import org.airanis.core.Airanis
import org.airanis.core.AiranisConfig

/** Connects the app to its server (values from airanis.properties) (notes, tasks and the calendar are built in). */
class ExampleApp : Application() {
    override fun onCreate() {
        super.onCreate()
        fun groups(s: String) = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        // Without gateway.url the APK is generic: the person chooses the server at the first launch (ServerConfig).
        Airanis.init(this, org.airanis.core.ServerConfig.apply(this, AiranisConfig(
            gatewayUrl = BuildConfig.GATEWAY_URL,
            oidcIssuer = BuildConfig.OIDC_ISSUER,
            oidcClientId = BuildConfig.OIDC_CLIENT_ID,
            deviceClientId = BuildConfig.OIDC_DEVICE_CLIENT_ID,
            redirectUri = "${BuildConfig.OIDC_REDIRECT_SCHEME}://oauth2redirect",
            adminGroups = groups(BuildConfig.ADMIN_GROUPS),
            childGroups = groups(BuildConfig.CHILD_GROUPS),
            updatesPath = BuildConfig.UPDATES_PATH,
            releasesRepo = BuildConfig.RELEASES_REPO,
            memoryName = BuildConfig.MEMORY_NAME,
            documentsMemory = BuildConfig.DOCUMENTS_MEMORY,
            settingsTab = BuildConfig.SETTINGS_PATH.takeIf { it.isNotBlank() }
                ?.let { org.airanis.core.SettingsTab(BuildConfig.SETTINGS_TAB.ifBlank { "Server" }, it) },
            colouredIcons = BuildConfig.COLOURED_ICONS,
            local = BuildConfig.LOCAL_MODE,
        )))
    }
}
