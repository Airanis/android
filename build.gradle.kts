// LiteRT-LM is compiled for Java 25 and Kotlin 2.3: more than the D8/R8 that comes with this Android plugin can read.
buildscript {
    repositories { google(); mavenCentral() }
    dependencies { classpath("com.android.tools:r8:8.13.19") }
}

plugins {
    id("com.android.application") version "8.6.0" apply false
    id("com.android.library") version "8.6.0" apply false
    id("org.jetbrains.kotlin.android") version "2.3.20" apply false
}
