plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "org.airanis.core"
    compileSdk = 34

    defaultConfig {
        minSdk = 26
        // AppAuth's manifest is merged while this reusable library's unit tests are built too.  Applications replace
        // this with their own scheme; the generic value only makes the library independently testable.
        manifestPlaceholders["appAuthRedirectScheme"] = "org.airanis.example"
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
    testOptions { unitTests { isIncludeAndroidResources = true } }
}

dependencies {
    api("androidx.core:core-ktx:1.13.1")
    // Text of PDF files for the library (Apache License 2.0).
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // TLS with a post-quantum key exchange (X25519MLKEM768) for the model's API in local mode (PqTls.kt); the same
    // version for every Bouncy Castle module (pdfbox brings 1.72).
    implementation("org.bouncycastle:bctls-jdk15to18:1.87")
    implementation("org.bouncycastle:bcprov-jdk15to18:1.87")
    implementation("org.bouncycastle:bcutil-jdk15to18:1.87")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.87")
    api("androidx.appcompat:appcompat:1.7.0")
    // Fingerprint opening of the vault (Apache License 2.0).
    implementation("androidx.biometric:biometric:1.1.0")
    api("com.google.android.material:material:1.12.0")
    api("androidx.activity:activity-ktx:1.9.2")
    api("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    api("androidx.recyclerview:recyclerview:1.3.2")
    // Swiping from one file to the next (MediaViewer; Apache License 2.0).
    implementation("androidx.viewpager2:viewpager2:1.1.0-beta02")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    api("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("net.openid:appauth:0.11.1")
    // Wake word heard on the phone (continuous listening): Vosk (Apache License 2.0) and JNA (Apache License 2.0).
    implementation("com.alphacephei:vosk-android:0.3.47@aar")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    // Background sync, offline queue (Apache License 2.0).
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // Instant notifications without Google: UnifiedPush (Apache License 2.0). 3.0.x: the last built with Kotlin 2.0,
    // which this project's Kotlin (1.9) still reads.
    // Tink's Android build (protobuf lite, like MediaPipe) instead of the JVM one: both in one app clash.
    implementation("org.unifiedpush.android:connector:3.0.10") { exclude(group = "com.google.crypto.tink", module = "tink") }
    implementation("com.google.crypto.tink:tink-android:1.17.0")
    // Barcode scanner without Google services (the shopping tools ask for one; the "+" menu offers it).
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    // The camera shown to the assistant while talking (ui/AssistantActivity; Apache License 2.0).
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    // The phone's own language model (LocalModel): runs on the device, nothing sent anywhere.
    implementation("com.google.mediapipe:tasks-genai:0.10.27")
    // Gemma 4 on the phone, which also sees pictures (LiteRtModel): LiteRT-LM, Apache License 2.0.
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.21.0")
    // The anonymizer's recognizer (GLiNER, NerModel): onnxruntime, MIT license; runs on the device.
    // Not above 1.28.0: from 1.29 the published library sends telemetry to Microsoft, started with the app (a provider in
    // its manifest), with an identifier of the device. tools/build-generic.sh refuses an APK that contains it.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.28.0")
    implementation("io.noties.markwon:core:4.6.2")
    implementation("io.noties.markwon:ext-tables:4.6.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}
