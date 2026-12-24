plugins { kotlin("jvm") version "2.2.21" }
repositories { mavenCentral(); google() }
val androidAll = "org.robolectric:android-all:16-robolectric-13921718"
val ffmpeg = "7.1.1-1.5.12"
val aar by configurations.creating
dependencies {
    aar("androidx.test:monitor:1.7.2@aar")
    testImplementation(files(provider { zipTree(aar.singleFile).matching { include("classes.jar") }.files }))
    compileOnly(androidAll)
    implementation("org.bytedeco:ffmpeg:$ffmpeg")
    implementation("org.bytedeco:javacpp:1.5.12")
    testImplementation(androidAll)
    testRuntimeOnly("org.bytedeco:ffmpeg:$ffmpeg:linux-x86_64")
    testRuntimeOnly("org.bytedeco:javacpp:1.5.12:linux-x86_64")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("org.lwjgl:lwjgl:3.3.5")
    testImplementation("org.lwjgl:lwjgl-egl:3.3.5")
    testImplementation("org.lwjgl:lwjgl-opengles:3.3.5")
    testRuntimeOnly("org.lwjgl:lwjgl:3.3.5:natives-linux")
    testRuntimeOnly("org.lwjgl:lwjgl-opengles:3.3.5:natives-linux")
}
kotlin { jvmToolchain(21) }
sourceSets { main { kotlin.srcDir("../../app/src/main/java"); if (project.hasProperty("core")) kotlin.exclude("**/ui/**", "**/Jobs.kt", "**/Project.kt"); java.srcDir(providers.gradleProperty("gen").getOrElse("/tmp/apk/gen")) } }
tasks.test { listOf("robolectric.dependency.repo.url").forEach { k -> System.getProperty(k)?.let { systemProperty(k, it) } }; jvmArgs("--add-opens=java.base/java.io=ALL-UNNAMED"); environment("EGL_PLATFORM", "surfaceless"); environment("LIBGL_ALWAYS_SOFTWARE", "1"); maxHeapSize = "3g"; testLogging { showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL } }
