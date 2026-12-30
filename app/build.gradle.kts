import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.fossabu.mixcarver"
    compileSdk { version = release(36) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "io.github.fossabu.mixcarver"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        // Signed with the test key for trying it out on a phone. A published one needs a key of its own.
        release { isMinifyEnabled = false; signingConfig = signingConfigs.getByName("debug") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    // yt-dlp's Python, ffmpeg and QuickJS are programs, and Android only runs programs that were unpacked at install.
    packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/*.zip.so" } }
    androidResources { noCompress += "bin" }
    lint { checkReleaseBuilds = false; abortOnError = false }
}

// ---------------------------------------------------------------- the engine: separate programs that the app starts, never linked into it

val engine: Configuration by configurations.creating { isTransitive = false }

val ytdlpVersion = "2026.12.12"
val ytdlpHash = "64dc23fcd1838b1c085d20b4e60c63add7d8847f93348f58f28dc91ddf9a07cf"

/** Takes only the programs out of the packages (not their code), and gets the yt-dlp that the first start uses. */
abstract class EngineTask : DefaultTask() {
    @get:InputFiles abstract val packages: ConfigurableFileCollection
    @get:Input abstract val version: Property<String>
    @get:Input abstract val hash: Property<String>
    @get:OutputDirectory abstract val libs: DirectoryProperty
    @get:OutputDirectory abstract val assets: DirectoryProperty
    @get:Inject abstract val files: FileSystemOperations
    @get:Inject abstract val zips: ArchiveOperations

    @TaskAction fun run() {
        files.sync {
            packages.forEach { from(zips.zipTree(it)) { include("jni/arm64-v8a/*.so"); exclude("**/libffprobe.so"); eachFile { path = name }; includeEmptyDirs = false } }
            into(libs.dir("arm64-v8a"))
        }
        val to = assets.file("yt-dlp.bin").get().asFile
        fun sum() = MessageDigest.getInstance("SHA-256").digest(to.readBytes()).joinToString("") { "%02x".format(it) }
        if (to.exists() && sum() == hash.get()) return
        URI("https://github.com/yt-dlp/yt-dlp/releases/download/${version.get()}/yt-dlp").toURL().openStream().use { i -> to.outputStream().use { i.copyTo(it) } }
        check(sum() == hash.get()) { "yt-dlp does not match its published checksum" }
        assets.file("yt-dlp.version").get().asFile.writeText(version.get())
    }
}

val engineFiles = tasks.register<EngineTask>("engineFiles") {
    packages.from(engine)
    version.set(ytdlpVersion); hash.set(ytdlpHash)
    libs.set(layout.buildDirectory.dir("engine/libs"))
    assets.set(layout.buildDirectory.dir("engine/assets"))
}
androidComponents.onVariants { v ->
    v.sources.jniLibs?.addGeneratedSourceDirectory(engineFiles, EngineTask::libs)
    v.sources.assets?.addGeneratedSourceDirectory(engineFiles, EngineTask::assets)
}

dependencies {
    engine("io.github.junkfood02.youtubedl-android:library:0.18.1@aar")
    engine("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1@aar")

    implementation(platform("androidx.compose:compose-bom:2025.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.12.1")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")

    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
