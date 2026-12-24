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
        versionCode = 12
        versionName = "0.8-test3"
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
        // Qualcomm's AI chip loads its library from a file, so the libraries are unpacked when the app is installed.
        jniLibs.useLegacyPackaging = true
        jniLibs.excludes += listOf("**/*avdevice*", "**/*avfilter*", "**/ffmpeg", "**/ffprobe", "**/libLiteRtCompilerPlugin*", "**/libQnnDsp*", "**/libQnnGpu*", "**/libQnnHtpPrepare*") +
            // One library for each generation of the AI chip. V75 is Snapdragon 8 Gen 3, see Models.kt.
            listOf(66, 68, 69, 73, 79, 81, 85).map { "**/libQnn*V$it*" }
        resources.excludes += "META-INF/**"
    }
}

kotlin {
    jvmToolchain(21)
    // LiteRT was built with a newer Kotlin than Frame.
    compilerOptions.freeCompilerArgs.add("-Xskip-metadata-version-check")
}

dependencies {
    // FFmpeg (LGPL build) decodes 10-bit 4:2:2, which many phones have no hardware decoder for.
    implementation("org.bytedeco:ffmpeg:7.1.1-1.5.12")
    implementation("org.bytedeco:ffmpeg:7.1.1-1.5.12:android-arm64")
    implementation("org.bytedeco:javacpp:1.5.12")
    implementation("org.bytedeco:javacpp:1.5.12:android-arm64")
    // Runs the subject mask model. Qualcomm's library must be at least as new as the one the model was made with (2.53).
    for (x in listOf("litert", "litert-api", "litert-gpu", "litert-npu-runtime-qualcomm")) implementation("com.google.ai.edge.litert:$x:2.5.0") { isTransitive = false }
    implementation("com.qualcomm.qti:qnn-runtime:2.53.0")
}
