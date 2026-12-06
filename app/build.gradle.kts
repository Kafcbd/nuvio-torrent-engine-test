plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "dev.kafcbd.nuvio.torrenttest"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.kafcbd.nuvio.torrenttest"
        minSdk = 23
        targetSdk = 28
        versionCode = 1
        versionName = "0.1.0"
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
}
dependencies {
    // These runtime classes are supplied by the Nuvio host app.
    compileOnly(kotlin("stdlib"))
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    compileOnly("com.github.recloudstream.cloudstream:library:v4.7.0")
    compileOnly(project(":host-api-stubs"))
    compileOnly(files("libs/lib-nuvio-engine-android-0.1.7.aar"))
}
