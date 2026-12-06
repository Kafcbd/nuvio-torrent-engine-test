plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.kafcbd.nuvio.torrenttest"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.kafcbd.nuvio.torrenttest"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
    buildTypes { release { isMinifyEnabled = false } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
dependencies {
    // All of these are provided by the Nuvio 1.1.0-beta.5 host at runtime.
    compileOnly(kotlin("stdlib"))
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    compileOnly("com.github.recloudstream.cloudstream:library:v4.7.0")
    compileOnly(project(":host-api-stubs"))
    compileOnly(files("libs/lib-nuvio-engine-android-0.1.4.aar"))

    testImplementation(kotlin("stdlib"))
    testImplementation("junit:junit:4.13.2")
}
