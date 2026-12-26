import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

/*
 * Everything that makes this app yours, without touching code:
 *  - airanis.properties (copy airanis.properties.example): app id, name, welcome message, server, sign-in;
 *  - branding/logo.(png|webp|xml): the logo of the home page and the drawer;
 *  - branding/icon.(png|webp): the launcher icon (inset in the adaptive icon), or icon.xml: a vector drawn as an
 *    adaptive icon's foreground (108 dp), used as it is; without one, the Airanis mark.
 *  - branding/banner.(png|webp|xml): the TV launcher's banner (320 × 180 dp); without one, the icon on its colour.
 * Several apps from one checkout: AIRANIS_PROPERTIES=<file> and AIRANIS_BRANDING=<folder> (environment) replace
 * airanis.properties and branding/ for one build.
 */
fun envFile(name: String) = System.getenv(name)?.takeIf { it.isNotBlank() }?.let { file(it) }
val props = Properties().apply {
    val own = envFile("AIRANIS_PROPERTIES") ?: rootProject.file("airanis.properties")
    (if (own.exists()) own else rootProject.file("airanis.properties.example")).inputStream().use { load(it.reader(Charsets.UTF_8)) }
}
fun prop(key: String, default: String = ""): String = props.getProperty(key, default).trim()

val brandingDir = envFile("AIRANIS_BRANDING") ?: rootProject.file("branding")

/* Firebase (optional): a google-services.json (fcm.google_services in airanis.properties, else branding/ or app/)
 * adds the fcm module: instant notifications without a distributor app. Without it the app has no Google code. */
val googleServices = listOf(prop("fcm.google_services"), File(brandingDir, "google-services.json").path, file("google-services.json").path)
    .filter { it.isNotBlank() }.map { file(it) }.firstOrNull { it.exists() }
@Suppress("UNCHECKED_CAST")
val firebase: Map<String, String>? = googleServices?.let { f ->
    val json = groovy.json.JsonSlurper().parse(f) as Map<String, Any?>
    val info = json["project_info"] as Map<String, Any?>
    val appId = prop("app.id", "org.airanis.example")
    val client = (json["client"] as List<Map<String, Any?>>).firstOrNull {
        ((it["client_info"] as Map<String, Any?>)["android_client_info"] as Map<String, Any?>)["package_name"] == appId
    } ?: throw GradleException("${f.path}: no Android app $appId in this Firebase project")
    mapOf("fcmAppId" to (client["client_info"] as Map<String, Any?>)["mobilesdk_app_id"].toString(),
        "fcmApiKey" to ((client["api_key"] as List<Map<String, Any?>>).first()["current_key"]).toString(),
        "fcmProjectId" to info["project_id"].toString(),
        "fcmSenderId" to info["project_number"].toString())
}
val generatedRes = layout.buildDirectory.dir("generated/branding/res").get().asFile
val generatedAssets = layout.buildDirectory.dir("generated/branding/assets").get().asFile

fun androidString(s: String) = s.replace("\\", "\\\\").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    .replace("'", "\\'").replace("\"", "\\\"").replace("\n", "\\n")

/** Branding resources, for the default language and each translated one (so the library's translations never win
 *  over your text). Written at configuration time: they only depend on the properties and the branding/ folder. */
fun writeBranding() {
    generatedRes.deleteRecursively()
    generatedAssets.deleteRecursively()
    // branding/menus.json replaces the library's menus (core/src/main/assets/airanis/menus.json); checked here, so a
    // typo fails the build instead of emptying the menus on the phone.
    // branding/menus-local.json: the same for local mode (app.mode=local).
    for (menusName in listOf("menus.json", "menus-local.json")) File(brandingDir, menusName).takeIf { it.exists() }?.let { menus ->
        runCatching { groovy.json.JsonSlurper().parse(menus) }.onFailure { throw GradleException("branding/$menusName: ${it.message}") }
        menus.copyTo(File(generatedAssets, "airanis/$menusName"), overwrite = true)
    }
    val name = prop("app.name", "Airanis")
    for (lang in listOf("", "fr")) {
        val suffix = if (lang.isEmpty()) "" else ".$lang"
        fun localized(key: String, default: String) = prop("$key$suffix").ifEmpty { prop(key, default) }
        val dir = File(generatedRes, if (lang.isEmpty()) "values" else "values-$lang").apply { mkdirs() }
        val welcomeDefault = if (lang == "fr") "Comment puis-je vous aider ?" else "How can I help?"
        File(dir, "branding.xml").writeText("""<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="airanis_app_name">${androidString(localized("app.name", name))}</string>
    <string name="airanis_welcome_title">${androidString(localized("app.welcome_title", localized("app.name", name)))}</string>
    <string name="airanis_welcome_message">${androidString(localized("app.welcome", welcomeDefault))}</string>
</resources>
""")
    }
    File(generatedRes, "values/branding_colors.xml").writeText("""<?xml version="1.0" encoding="utf-8"?>
<resources>
    <color name="airanis_icon_background">${prop("app.icon_background", "#121214")}</color>
</resources>
""")
    val drawables = File(generatedRes, "drawable").apply { mkdirs() }
    val logo = listOf("png", "webp", "xml").map { File(brandingDir, "logo.$it") }.firstOrNull { it.exists() }
    logo?.copyTo(File(drawables, "airanis_logo.${logo.extension}"), overwrite = true)
    val icon = listOf("png", "webp", "xml").map { File(brandingDir, "icon.$it") }.firstOrNull { it.exists() }
    if (icon?.extension == "xml") {
        // A vector drawn for an adaptive icon (108 dp, its safe zone the central 66): the foreground as it is.
        icon.copyTo(File(drawables, "airanis_ic_launcher_foreground.xml"), overwrite = true)
    } else if (icon != null) {
        icon.copyTo(File(drawables, "airanis_brand_icon.${icon.extension}"), overwrite = true)
        File(drawables, "airanis_ic_launcher_foreground.xml").writeText("""<?xml version="1.0" encoding="utf-8"?>
<inset xmlns:android="http://schemas.android.com/apk/res/android" android:drawable="@drawable/airanis_brand_icon" android:inset="${prop("app.icon_inset", "18%")}" />
""")
    }
    // The TV launcher's banner (16:9): branding/banner.(png|webp|xml), else the icon on its background colour.
    val banner = listOf("png", "webp", "xml").map { File(brandingDir, "banner.$it") }.firstOrNull { it.exists() }
    listOf("png", "webp", "xml").forEach { File(drawables, "airanis_tv_banner.$it").delete() }
    if (banner != null) banner.copyTo(File(drawables, "airanis_tv_banner.${banner.extension}"), overwrite = true)
    else File(drawables, "airanis_tv_banner.xml").writeText("""<?xml version="1.0" encoding="utf-8"?>
<layer-list xmlns:android="http://schemas.android.com/apk/res/android">
    <item android:width="320dp" android:height="180dp"><shape><solid android:color="@color/airanis_icon_background" /></shape></item>
    <item android:width="180dp" android:height="180dp" android:gravity="center" android:drawable="@drawable/airanis_ic_launcher_foreground" />
</layer-list>
""")
}
writeBranding()

android {
    namespace = "org.airanis.example"
    compileSdk = 34
    // Vosk (wake word): arm64 phones only, the other ABIs would add ~20 MB; elsewhere continuous listening stops cleanly.
    packaging {
        jniLibs {
            excludes += listOf("lib/armeabi-v7a/libvosk.so", "lib/x86/libvosk.so", "lib/x86_64/libvosk.so",
                "lib/armeabi-v7a/libjnidispatch.so", "lib/x86/libjnidispatch.so", "lib/x86_64/libjnidispatch.so",
                // The phone's model (MediaPipe): arm64 too.
                "lib/armeabi-v7a/libllm_inference_engine_jni.so", "lib/x86/libllm_inference_engine_jni.so",
                "lib/x86_64/libllm_inference_engine_jni.so",
                // The anonymizer's name finder (onnxruntime, ~36 MB a platform): arm64 too.
                "lib/armeabi-v7a/libonnxruntime.so", "lib/x86/libonnxruntime.so", "lib/x86_64/libonnxruntime.so",
                "lib/armeabi-v7a/libonnxruntime4j_jni.so", "lib/x86/libonnxruntime4j_jni.so", "lib/x86_64/libonnxruntime4j_jni.so",
                // Gemma 4 (LiteRT-LM): arm64 too. A device takes one platform's folder for everything: a half-filled one breaks the rest.
                "lib/armeabi-v7a/libLiteRt*.so", "lib/armeabi-v7a/liblitert*.so", "lib/x86/libLiteRt*.so", "lib/x86/liblitert*.so",
                "lib/x86_64/libLiteRt*.so", "lib/x86_64/liblitert*.so",
                "lib/x86/libimage_processing_util_jni.so", "lib/x86_64/libimage_processing_util_jni.so")
        }
    }

    defaultConfig {
        applicationId = prop("app.id", "org.airanis.example")
        minSdk = 26
        targetSdk = 34
        versionCode = prop("app.version_code", "1").toInt()
        versionName = prop("app.version_name", "0.1.0")
        buildConfigField("String", "GATEWAY_URL", "\"${prop("gateway.url")}\"")
        buildConfigField("String", "OIDC_ISSUER", "\"${prop("oidc.issuer")}\"")
        buildConfigField("String", "OIDC_CLIENT_ID", "\"${prop("oidc.client_id", "airanis-android")}\"")
        buildConfigField("String", "OIDC_DEVICE_CLIENT_ID", "\"${prop("oidc.device_client_id")}\"")
        buildConfigField("String", "OIDC_REDIRECT_SCHEME", "\"${prop("oidc.redirect_scheme", "org.airanis.example")}\"")
        buildConfigField("String", "ADMIN_GROUPS", "\"${prop("profiles.admin_groups", "admins")}\"")
        buildConfigField("String", "CHILD_GROUPS", "\"${prop("profiles.child_groups")}\"")
        buildConfigField("String", "UPDATES_PATH", "\"${prop("updates.path", "/app/android")}\"")
        buildConfigField("String", "RELEASES_REPO", "\"${prop("updates.github")}\"")
        buildConfigField("String", "MEMORY_NAME", "\"${prop("memory.name", "chat")}\"")
        buildConfigField("String", "DOCUMENTS_MEMORY", "\"${prop("memory.documents", "documents")}\"")
        buildConfigField("String", "SETTINGS_TAB", "\"${prop("settings.tab")}\"")
        buildConfigField("String", "SETTINGS_PATH", "\"${prop("settings.path")}\"")
        // app.mode=local: no server at all, everything on the phone (the model: the phone's or a third-party API).
        buildConfigField("boolean", "LOCAL_MODE", (prop("app.mode") == "local").toString())
        // Local mode may reach a model on the home network over plain HTTP (an Ollama…): allowed when the app can be
        // local (always, or chosen at the first launch: no gateway.url). What carries a sign-in stays HTTPS only
        // (Gateway.httpsOnly), and an API over plain HTTP must be at home (CloudApi.homeHttp).
        manifestPlaceholders["usesCleartext"] = (prop("app.mode") == "local" || prop("gateway.url").isEmpty()).toString()
        buildConfigField("boolean", "COLOURED_ICONS", prop("look.coloured_icons", "false").toBoolean().toString())
        manifestPlaceholders["appAuthRedirectScheme"] = prop("oidc.redirect_scheme", "org.airanis.example")
        firebase?.forEach { (k, v) -> manifestPlaceholders[k] = v }
    }

    sourceSets { getByName("main") { res.srcDir(generatedRes); assets.srcDir(generatedAssets) } }

    signingConfigs {
        getByName("debug") {
            // A fixed debug key lets a new build update an installed one: AIRANIS_DEBUG_KEYSTORE, or
            // debug.keystore in local.properties (not committed). Android refuses an update signed by another key.
            val local = Properties().apply {
                rootProject.file("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
            }
            (System.getenv("AIRANIS_DEBUG_KEYSTORE")?.takeIf { it.isNotBlank() } ?: local.getProperty("debug.keystore"))
                ?.let { storeFile = file(it) }
        }
    }

    // The published APK (assembleRelease: not debuggable) is signed with a key kept out of the repository:
    // AIRANIS_RELEASE_KEY=<file> with storeFile, storePassword, keyAlias, keyPassword. Without it, it stays unsigned.
    val releaseKey = envFile("AIRANIS_RELEASE_KEY")?.takeIf { it.isFile }?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }
    if (releaseKey != null) signingConfigs.create("release") {
        storeFile = file(releaseKey.getProperty("storeFile"))
        storePassword = releaseKey.getProperty("storePassword")
        keyAlias = releaseKey.getProperty("keyAlias")
        keyPassword = releaseKey.getProperty("keyPassword")
    }
    buildTypes { release { isMinifyEnabled = false; signingConfig = signingConfigs.findByName("release") } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    buildFeatures { buildConfig = true }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { it.systemProperty("robolectric.graphicsMode", "NATIVE"); it.maxHeapSize = "2g"
                it.environment("SHOTS_DIR", System.getenv("SHOTS_DIR") ?: "")
                listOf("PQ_OK_HOST", "PQ_NO_HOST").forEach { k -> it.environment(k, System.getenv(k) ?: "") } }
        }
    }
}

dependencies {
    implementation(project(":core"))
    if (firebase != null) implementation(project(":fcm"))
    testImplementation("junit:junit:4.13.2")
    // Robolectric brings Bouncy Castle 1.78 (jdk18on): the app's 1.82 (jdk15to18, same classes) is used instead.
    testImplementation("org.robolectric:robolectric:4.14.1") { exclude(group = "org.bouncycastle", module = "bcprov-jdk18on") }
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("net.openid:appauth:0.11.1")       // SharingTest: a session without a provider
}
