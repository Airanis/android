plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// Optional: Firebase Cloud Messaging for instant notifications without a distributor app. The app includes this
// module only when it is given a google-services.json (see app/build.gradle.kts); core stays free of Google code.
android {
    namespace = "org.airanis.fcm"
    compileSdk = 34
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
}

dependencies {
    implementation(project(":core"))
    implementation("com.google.firebase:firebase-messaging:24.0.3")
}
