plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "app.frame"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.frame"
        minSdk = 34
        targetSdk = 36
        versionCode = 6
        versionName = "0.5.1"
        ndk { abiFilters += "arm64-v8a" }
    }
    // The key stays out of the repository. Point these at it in ~/.gradle/gradle.properties to build updates that
    // install over an existing copy; without them, debug builds use Android's own debug key.
    val key = providers.gradleProperty("frameKey").orNull
    if (key != null) signingConfigs.create("frame") {
        storeFile = file(key)
        storePassword = providers.gradleProperty("frameKeyPassword").get()
        keyAlias = "frame"
        keyPassword = storePassword
    }
    buildTypes {
        debug { signingConfigs.findByName("frame")?.let { signingConfig = it } }
        release {
            isMinifyEnabled = true
            proguardFiles("proguard-rules.pro")
            signingConfig = signingConfigs.findByName("frame")
        }
    }
    packaging {
        jniLibs.excludes += listOf("**/*avdevice*", "**/*avfilter*")
        resources.excludes += "META-INF/**"
    }
}

kotlin { jvmToolchain(21) }

dependencies {
    // FFmpeg (LGPL build) decodes 10-bit 4:2:2, which many phones have no hardware decoder for.
    implementation("org.bytedeco:ffmpeg:7.1.1-1.5.12")
    implementation("org.bytedeco:ffmpeg:7.1.1-1.5.12:android-arm64")
    implementation("org.bytedeco:javacpp:1.5.12")
    implementation("org.bytedeco:javacpp:1.5.12:android-arm64")
}
