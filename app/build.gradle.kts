import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val spenAar = file("libs/spen-remote.aar")
val spenJars = fileTree("libs") { include("spenremote-*.jar") }
val samsungSdkJars = fileTree("libs") { include("sdk-*.jar") }
val withSpenSdk = spenAar.isFile || !spenJars.isEmpty

android {
    namespace = "io.github.kindlespen"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.kindlespen"
        minSdk = 28
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
    }

    sourceSets.named("main") {
        java.srcDir(if (withSpenSdk) "src/spenSdk/kotlin" else "src/noSpenSdk/kotlin")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    if (spenAar.isFile) {
        implementation(files(spenAar))
    } else if (withSpenSdk) {
        implementation(spenJars)
    }
    if (withSpenSdk) {
        implementation(samsungSdkJars)
    }
}
