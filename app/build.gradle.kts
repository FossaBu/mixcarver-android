import java.net.URI
import java.security.MessageDigest
import java.time.LocalDateTime
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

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
    // The real key stays outside the project. make-key.ps1 creates it and this file.
    val key = file(System.getProperty("user.home") + "/.mixcarver-key/key.properties")
    if (key.isFile) signingConfigs.create("own") {
        val p = Properties().apply { key.reader().use { load(it) } }
        storeFile = key.resolveSibling("mixcarver.jks"); storePassword = p.getProperty("password"); keyAlias = "mixcarver"; keyPassword = p.getProperty("password")
    }
    buildTypes {
        // Unsigned without a key, as F-Droid wants it. -PtestKey signs with the test key, for trying it out on a phone.
        release { isMinifyEnabled = false; signingConfig = signingConfigs.findByName(if (project.hasProperty("testKey")) "debug" else "own") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    // yt-dlp's Python, ffmpeg and QuickJS are programs, and Android only runs programs that were unpacked at install.
    packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/*.zip.so" } }
    androidResources { noCompress += "bin" }
    dependenciesInfo { includeInApk = false; includeInBundle = false } // a list only Google can read, which F-Droid doesn't accept
    lint { checkReleaseBuilds = false; abortOnError = false }
}

// ---------------------------------------------------------------- the engine: separate programs that the app starts, never linked into it

val engine: Configuration by configurations.creating { isTransitive = false }

// yt-dlp and the part of it that reads YouTube's player, as published on PyPI
val ytdlpVersion = "2026.12.12"
val rootWheels = mapOf(
    "https://files.pythonhosted.org/packages/c8/b0/648ddb4e9c0a03af66f85e363f8034def1ca281c48e73118238e00676299/yt_dlp-2026.12.12-py3-none-any.whl" to "76b13e5485f34841bf10807be1103bb9d8e0551c0aef9aedbfd0e8eb69d9d974",
    "https://files.pythonhosted.org/packages/96/5b/283da7401a1450e3da44781dc95c6877ffb66769094e4cccf2a3f5443a66/yt_dlp_ejs-0.9.0-py3-none-any.whl" to "26645e3c6ef8cf9fe1ecd99fbbc56c4e2571ee00d0e405bf042b8ceeed55659b")

/** Takes only the programs out of the packages (not their code), and puts together the yt-dlp that the first start uses. */
abstract class EngineTask : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY) abstract val packages: ConfigurableFileCollection
    @get:Input abstract val version: Property<String>
    @get:Input abstract val wheels: MapProperty<String, String>
    @get:OutputDirectory abstract val libs: DirectoryProperty
    @get:OutputDirectory abstract val assets: DirectoryProperty
    @get:Inject abstract val files: FileSystemOperations
    @get:Inject abstract val zips: ArchiveOperations

    @TaskAction fun run() {
        files.sync {
            packages.forEach { from(zips.zipTree(it)) { include("jni/arm64-v8a/*.so"); exclude("**/libffprobe.so"); eachFile { path = name }; includeEmptyDirs = false } }
            into(libs.dir("arm64-v8a"))
        }
        // One zip in a fixed order and with a fixed time, so that every build gives the same file
        val all = sortedMapOf<String, ByteArray>()
        for ((url, hash) in wheels.get()) {
            val b = URI(url).toURL().openStream().use { it.readBytes() }
            check(MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) } == hash) { "$url does not match its checksum" }
            ZipInputStream(b.inputStream()).use { z ->
                generateSequence { z.nextEntry }.forEach { if (!it.isDirectory && Regex("yt_dlp(_ejs)?/.*|.*/licenses/.*").matches(it.name) && "/__pyinstaller/" !in it.name) all[it.name] = z.readBytes() }
            }
        }
        ZipOutputStream(assets.file("yt-dlp.bin").get().asFile.outputStream()).use { z ->
            for ((name, b) in all) { z.putNextEntry(ZipEntry(name).apply { setTimeLocal(LocalDateTime.of(1980, 1, 1, 0, 0)) }); z.write(b); z.closeEntry() }
        }
        assets.file("yt-dlp.version").get().asFile.writeText(version.get())
    }
}

val engineFiles = tasks.register<EngineTask>("engineFiles") {
    packages.from(engine)
    version.set(ytdlpVersion); wheels.set(rootWheels)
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
