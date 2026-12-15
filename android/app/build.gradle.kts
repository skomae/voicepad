import java.net.URI
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipFile
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// ---------------------------------------------------------------------------
// Locally provisioned model cache
// ---------------------------------------------------------------------------
// The artifacts fetched below are far too big for git, and every fresh clone,
// wiped `app/libs`, or *additional worktree* re-downloads them from github.com:
// minutes of waiting per tree, on endpoints that are simply unreachable from
// some networks. So each one is kept in a gitignored `models/` directory at the
// repository root instead — one copy, shared by every worktree. (`git clean
// -xdf` deletes it too; `git clean -df` spares ignored files.)
//
//   models/build/sherpa-onnx-2.0.3.aar   the sherpa-onnx AAR (50 MB)
//   models/build/silero_vad.onnx         the Silero VAD model (630 KB)
//   models/build/zh_dict.dat             the built Chinese dictionary (4 MB)
//
// Nothing here is committed (see .gitignore) and nothing here is required:
// each provisioning task copies the cached file when it is there, downloads it
// when it is not, and saves whatever it downloaded back into the cache. A clean
// clone with an empty `models/` takes exactly the download path it always did,
// which is what CI does.
//
// The same directory holds the on-device packs under `models/packs/` (speech
// models, the note LLM, the voices) in the layout of the app's model folder, so
// they can be saved off a phone once and pushed back instead of re-downloaded;
// see android/README.md, "Keeping the models".
//
// Put the cache somewhere else — a mirror, an external disk — with
// `-PmodelCache=<dir>` or `VOICEPAD_MODEL_CACHE=<dir>`.
val modelCacheDir: File = (findProperty("modelCache") as String?)?.let(::File)
    ?: System.getenv("VOICEPAD_MODEL_CACHE")?.let(::File)
    ?: rootProject.projectDir.parentFile.resolve("models")

/** Copies between the local model cache and the paths the build consumes. */
class ModelCache(private val dir: File, private val logger: org.gradle.api.logging.Logger) {
    /**
     * Copies the cached copy at [relative] to [target] and returns true when
     * there was one. A cache entry only counts once it is whole: it is written
     * to a `.part` sibling and renamed, so a half-copied entry never looks real.
     */
    fun take(relative: String, target: File): Boolean {
        val cached = File(dir, relative)
        if (!cached.exists()) return false
        target.parentFile?.mkdirs()
        if (cached.isDirectory) cached.copyRecursively(target, overwrite = true) else cached.copyTo(target, overwrite = true)
        logger.lifecycle("model cache: $relative -> ${target.path}")
        return true
    }

    /** Keeps a copy of [source] as [relative], best effort: a read-only tree must not fail a build. */
    fun keep(source: File, relative: String) {
        val cached = File(dir, relative)
        if (cached.exists() || !source.exists()) return
        runCatching {
            cached.parentFile.mkdirs()
            val part = File(cached.parentFile, cached.name + ".part")
            if (source.isDirectory) source.copyRecursively(part, overwrite = true) else source.copyTo(part, overwrite = true)
            check(part.renameTo(cached)) { "could not move ${part.path} into place" }
            logger.lifecycle("model cache: kept a copy of ${source.path} at $relative")
        }.onFailure { logger.warn("model cache: could not keep $relative (${it.message}); the next build downloads it again") }
    }
}

val modelCache = ModelCache(modelCacheDir, logger)

// sherpa-onnx (on-device Whisper / Parakeet) ships as an AAR on GitHub
// Releases rather than Maven, so fetch it once into app/libs.
val sherpaOnnxVersion = "2.0.3"
val sherpaOnnxAar = layout.projectDirectory.file("libs/sherpa-onnx-$sherpaOnnxVersion.aar")

val downloadSherpaOnnx by tasks.registering {
    description = "Downloads the sherpa-onnx Android library."
    val target = sherpaOnnxAar.asFile
    outputs.file(target)
    onlyIf { !target.exists() }
    doLast {
        if (modelCache.take("build/sherpa-onnx-$sherpaOnnxVersion.aar", target)) return@doLast
        target.parentFile.mkdirs()
        val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaOnnxVersion/sherpa-onnx-$sherpaOnnxVersion.aar"
        logger.lifecycle("Downloading $url")
        val tmp = File(target.path + ".part")
        URI(url).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        tmp.renameTo(target)
        modelCache.keep(target, "build/sherpa-onnx-$sherpaOnnxVersion.aar")
    }
}
// Silero voice-activity detector (MIT, ~640 KB), bundled so silence trimming
// and pause detection work offline from the very first recording.
val sileroVad = layout.projectDirectory.file("src/main/assets/silero_vad.onnx")
val downloadSileroVad by tasks.registering {
    description = "Downloads the Silero VAD model into assets."
    val target = sileroVad.asFile
    outputs.file(target)
    onlyIf { !target.exists() }
    doLast {
        if (modelCache.take("build/silero_vad.onnx", target)) return@doLast
        target.parentFile.mkdirs()
        val url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
        logger.lifecycle("Downloading $url")
        val tmp = File(target.path + ".part")
        URI(url).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        tmp.renameTo(target)
        modelCache.keep(target, "build/silero_vad.onnx")
    }
}
// llama.cpp and the Snapdragon NPU engine, from voicepad-core's releases
// (https://github.com/skomae/voicepad-core, android/engine). To try a local build, run
// ./gradlew :engine:assembleRelease there and put the AAR at this path.
val engineVersion = "0.2.0"
// The release's SHA-256, from the .sha256 file beside it. Change it together with the version.
val engineSha256 = "661818d19224a88a4108833eff7d15f06309b29918a1131aede1eec5889623cb"
val engineAar = layout.projectDirectory.file("libs/voicepad-engine-$engineVersion.aar")

val downloadEngine by tasks.registering {
    description = "Downloads the shared on-device model library."
    val target = engineAar.asFile
    outputs.file(target)
    onlyIf { !target.exists() }
    doLast {
        target.parentFile.mkdirs()
        val url = "https://github.com/skomae/voicepad-core/releases/download/engine-v$engineVersion/${target.name}"
        logger.lifecycle("Downloading $url")
        val tmp = File(target.path + ".part")
        URI(url).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        val sha = MessageDigest.getInstance("SHA-256").digest(tmp.readBytes()).joinToString("") { "%02x".format(it) }
        check(sha == engineSha256) { "${target.name} isn't the expected file: SHA-256 $sha, not $engineSha256." }
        tmp.renameTo(target)
    }
}
// The shared recorder, from voicepad-core's releases (android/recorder): capture,
// pause/resume, a stalled stream rebuilt, file splitting and mic-contention
// detection. To try a local build, run ./gradlew :recorder:assembleRelease there.
val recorderVersion = "0.1.0"
// The release's SHA-256 (the AAR asset's digest). Change it together with the version.
val recorderSha256 = "49dafa457bd9484f17612ffa731c669fb7ad58cb57d2f13986d5796e70262660"
val recorderAar = layout.projectDirectory.file("libs/voicepad-recorder-$recorderVersion.aar")

val downloadRecorder by tasks.registering {
    description = "Downloads the shared microphone recorder library."
    val target = recorderAar.asFile
    outputs.file(target)
    onlyIf { !target.exists() }
    doLast {
        target.parentFile.mkdirs()
        val url = "https://github.com/skomae/voicepad-core/releases/download/recorder-v$recorderVersion/${target.name}"
        logger.lifecycle("Downloading $url")
        val tmp = File(target.path + ".part")
        URI(url).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        val sha = MessageDigest.getInstance("SHA-256").digest(tmp.readBytes()).joinToString("") { "%02x".format(it) }
        check(sha == recorderSha256) { "${target.name} isn't the expected file: SHA-256 $sha, not $recorderSha256." }
        tmp.renameTo(target)
    }
}

// The shared capability library, from voicepad-core's releases (android/capability): the
// speech-engine ladder (which model reads which languages, which rung is lighter without
// losing one), the static tier gate, and the real-time-factor / backlog arithmetic.
// Pure Kotlin, no native code and no manifest permissions. To try a local build, run
// ./gradlew :capability:assembleRelease there.
val capabilityVersion = "0.2.0"
// The release's SHA-256 (the AAR asset's digest). Change it together with the version.
val capabilitySha256 = "58b30419608a0e0d50d89fafac86eb1b28b3348a42804e4c430e5981b6857203"
val capabilityAar = layout.projectDirectory.file("libs/voicepad-capability-$capabilityVersion.aar")

val downloadCapability by tasks.registering {
    description = "Downloads the shared device-capability library."
    val target = capabilityAar.asFile
    outputs.file(target)
    onlyIf { !target.exists() }
    doLast {
        target.parentFile.mkdirs()
        val url = "https://github.com/skomae/voicepad-core/releases/download/capability-v$capabilityVersion/${target.name}"
        logger.lifecycle("Downloading $url")
        val tmp = File(target.path + ".part")
        URI(url).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        val sha = MessageDigest.getInstance("SHA-256").digest(tmp.readBytes()).joinToString("") { "%02x".format(it) }
        check(sha == capabilitySha256) { "${target.name} isn't the expected file: SHA-256 $sha, not $capabilitySha256." }
        tmp.renameTo(target)
    }
}

// The shared speech-output library, from voicepad-core's releases (android/speechoutput):
// playback of spoken replies (request queue, MediaPlayer, WAV clip cache, phone-TTS fallback,
// voice-download state machine) with the app's own voices/wording behind its interfaces.
// To try a local build, run ./gradlew :speechoutput:assembleRelease there.
val speechoutputVersion = "0.1.0"
// The release's SHA-256 (the AAR asset's digest). Change it together with the version.
val speechoutputSha256 = "97180e7e85bced231a75c8a0cbb454c01880b679cca27ca3dc75f162b056a960"
val speechoutputAar = layout.projectDirectory.file("libs/voicepad-speechoutput-$speechoutputVersion.aar")

val downloadSpeechoutput by tasks.registering {
    description = "Downloads the shared speech-output library."
    val target = speechoutputAar.asFile
    outputs.file(target)
    onlyIf { !target.exists() }
    doLast {
        target.parentFile.mkdirs()
        val url = "https://github.com/skomae/voicepad-core/releases/download/speechoutput-v$speechoutputVersion/${target.name}"
        logger.lifecycle("Downloading $url")
        val tmp = File(target.path + ".part")
        URI(url).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        val sha = MessageDigest.getInstance("SHA-256").digest(tmp.readBytes()).joinToString("") { "%02x".format(it) }
        check(sha == speechoutputSha256) { "${target.name} isn't the expected file: SHA-256 $sha, not $speechoutputSha256." }
        tmp.renameTo(target)
    }
}

// Model downloads that resume, and the check behind a model already in use, from the same
// releases (android/models there).
val modelsVersion = "0.2.0"
val modelsSha256 = "c4358aab20fa85f7d16542a6ed3c714dde37581d6e2c8ac531d31207584ab29b"
val modelsAar = layout.projectDirectory.file("libs/voicepad-models-$modelsVersion.aar")

val downloadModels by tasks.registering {
    description = "Downloads the shared model download library."
    val target = modelsAar.asFile
    outputs.file(target)
    onlyIf { !target.exists() }
    doLast {
        target.parentFile.mkdirs()
        val url = "https://github.com/skomae/voicepad-core/releases/download/models-v$modelsVersion/${target.name}"
        logger.lifecycle("Downloading $url")
        val tmp = File(target.path + ".part")
        URI(url).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        val sha = MessageDigest.getInstance("SHA-256").digest(tmp.readBytes()).joinToString("") { "%02x".format(it) }
        check(sha == modelsSha256) { "${target.name} isn't the expected file: SHA-256 $sha, not $modelsSha256." }
        tmp.renameTo(target)
    }
}

// Chinese–English dictionary for the word breakdown, bundled as an asset so
// it works offline. Built once from two downloads and kept out of git (like
// the sherpa-onnx AAR and the Silero VAD model):
//
// - CC-CEDICT (CC BY-SA 4.0, https://cc-cedict.org): words, readings, meanings.
// - jieba's word list (MIT, https://github.com/fxsjy/jieba): word frequencies,
//   used to split sentences into words and rank meanings.
//
// Output: assets/zh_dict.dat, CC-CEDICT's lines each prefixed with the
// word's jieba frequency and a tab (see ZhDictionary). Being derived from
// CC-CEDICT, the file is under CC BY-SA 4.0 too; its header says so.
//
// It is gzipped but deliberately not named *.gz: the asset merger gunzips
// assets by that extension and ships them under the stripped name, so
// `assets/zh_dict.txt.gz` arrived in the APK as `assets/zh_dict.txt` and the
// app (which opens the .gz) reported the dictionary as missing.

val zhDictionary = layout.projectDirectory.file("src/main/assets/zh_dict.dat")
val downloadChineseDictionary by tasks.registering {
    description = "Downloads CC-CEDICT and jieba's word frequencies and merges them into the dictionary asset."
    val target = zhDictionary.asFile
    outputs.file(target)
    onlyIf { !target.exists() }
    doLast {
        if (modelCache.take("build/zh_dict.dat", target)) return@doLast
        fun fetch(url: String): ByteArray {
            logger.lifecycle("Downloading $url")
            val connection = URI(url).toURL().openConnection()
            connection.connectTimeout = 30_000
            connection.readTimeout = 120_000
            return connection.getInputStream().use { it.readBytes() }
        }
        // MDBG hosts CC-CEDICT; the Zhongwen browser extension keeps a current copy on GitHub.
        val cedict = runCatching {
            GZIPInputStream(fetch("https://www.mdbg.net/chinese/export/cedict/cedict_1_0_ts_utf-8_mdbg.txt.gz").inputStream())
                .use { it.readBytes() }
        }.recoverCatching {
            logger.warn("MDBG download failed (${it.message}); trying the GitHub copy.")
            fetch("https://raw.githubusercontent.com/cschiller/zhongwen/master/data/cedict_ts.u8")
        }.getOrThrow().toString(Charsets.UTF_8)
        check(cedict.lineSequence().count { !it.startsWith("#") } > 100_000) { "CC-CEDICT download looks incomplete." }

        val jieba = fetch("https://raw.githubusercontent.com/fxsjy/jieba/v0.42.1/jieba/dict.txt").toString(Charsets.UTF_8)
        val frequency = HashMap<String, Int>(400_000)
        jieba.lineSequence().forEach { line ->
            val parts = line.split(' ')
            if (parts.size >= 2) parts[1].toIntOrNull()?.let { frequency[parts[0]] = it }
        }
        check(frequency.size > 100_000) { "jieba word list looks incomplete." }

        target.parentFile.mkdirs()
        val tmp = File(target.path + ".part")
        GZIPOutputStream(tmp.outputStream()).bufferedWriter(Charsets.UTF_8).use { out ->
            out.write("# VoicePad Chinese dictionary: CC-CEDICT with jieba word frequencies.\n")
            out.write("# CC-CEDICT: https://cc-cedict.org, licensed CC BY-SA 4.0; so is this file.\n")
            out.write("# jieba word frequencies: https://github.com/fxsjy/jieba (MIT).\n")
            cedict.lineSequence().forEach { line ->
                if (line.startsWith("#!")) out.write("$line\n") // version and date
                if (line.isBlank() || line.startsWith("#")) return@forEach
                val simplified = line.substringBefore(" [").split(' ').getOrNull(1) ?: return@forEach
                out.write("${frequency[simplified] ?: 0}\t$line\n")
            }
        }
        tmp.renameTo(target)
        modelCache.keep(target, "build/zh_dict.dat")
    }
}

tasks.named("preBuild") { dependsOn(downloadSherpaOnnx, downloadSileroVad, downloadEngine, downloadModels, downloadRecorder, downloadCapability, downloadSpeechoutput, downloadChineseDictionary) }

// A missing or renamed asset silently disables the word breakdown (the sheet says
// "the Chinese dictionary isn't included in this build"), so check the packaged APK
// itself rather than the source file.
val verifyZhDictionary by tasks.registering {
    description = "Fails when a built APK is missing the Chinese dictionary asset."
    val apkDir = layout.buildDirectory.dir("outputs/apk")
    doLast {
        val apks = apkDir.get().asFile.walkTopDown().filter { it.isFile && it.extension == "apk" }.toList()
        check(apks.isNotEmpty()) { "No APK was packaged, so the dictionary can't be checked." }
        apks.forEach { apk ->
            ZipFile(apk).use { zip ->
                val entry = zip.getEntry("assets/zh_dict.dat")
                check(entry != null && entry.size > 1_000_000) {
                    "${apk.name} is missing the Chinese dictionary: expected assets/zh_dict.dat (> 1 MB), found ${entry?.size ?: 0} bytes."
                }
            }
        }
    }
}

tasks.matching { it.name == "assembleDebug" || it.name == "assembleRelease" }.configureEach {
    finalizedBy(verifyZhDictionary)
}

// Release signing comes from environment variables (set by CI from repo
// secrets). Without them the release build falls back to the debug key.
val keystorePath: String? = System.getenv("VOICEPAD_KEYSTORE_PATH")

android {
    namespace = "com.voicepad.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.voicepad.app"
        minSdk = 26
        targetSdk = 36
        versionCode = (System.getenv("VOICEPAD_VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("VOICEPAD_VERSION_NAME") ?: "0.1.0"
    }

    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("VOICEPAD_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("VOICEPAD_KEY_ALIAS")
                keyPassword = System.getenv("VOICEPAD_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // x86_64 keeps the emulator working during development.
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
        // The locally built test version. Its own app id and name ("VPNext"), debug
        // signed, so it installs next to the CI/release VoicePad instead of fighting
        // it over signatures (a local debug build cannot replace a release-signed app).
        create("next") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".next"
            resValue("string", "app_name", "VPNext")
        }
        // Purely for NPU and Vulkan work: VoicePad plus NpuTestActivity (src/nputest), beside
        // the other two. Keep it installed and update it; ColorOS is slow to accept new apps.
        create("nputest") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".nputest"
            resValue("string", "app_name", "NPU test")
        }
        release {
            // Every current phone is arm64; leaving out the emulator ABI halves the APK.
            ndk { abiFilters += listOf("arm64-v8a") }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        // Extract native libraries to nativeLibraryDir: llama.cpp loads its CPU
        // backend variants from there at runtime (GGML_BACKEND_DL), the same
        // as upstream's examples/llama.android (extractNativeLibs=true).
        jniLibs.useLegacyPackaging = true
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(files(sherpaOnnxAar))
    implementation(files(engineAar))
    implementation(files(modelsAar))
    implementation(files(recorderAar))
    implementation(files(capabilityAar))
    implementation(files(speechoutputAar))

    implementation(platform("androidx.compose:compose-bom:2025.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    // Even Realities G1 glasses over Bluetooth LE (the vendored Basis protocol in
    // glasses/basis uses the Nordic BLE libraries).
    implementation("no.nordicsemi.android:ble-ktx:2.9.0")
    implementation("no.nordicsemi.android:ble-common:2.9.0")
    implementation("no.nordicsemi.android.support.v18:scanner:1.6.0")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-process:2.10.0")
    implementation("androidx.core:core-ktx:1.18.0")
    // A user-chosen folder that keeps downloaded models across reinstalls.
    implementation("androidx.documentfile:documentfile:1.1.0")
    // Fold state, to open conversation mode when a foldable is unfolded.
    implementation("androidx.window:window:1.5.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.apache.commons:commons-compress:1.28.0")
    // Chinese word segmentation and pinyin for the word breakdown, offline: the
    // portable jar carries its dictionary and pinyin table (~16 MB of assets).
    implementation("com.hankcs:hanlp:portable-1.8.4")
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:language-id:17.0.6")

    // Shizuku: shell-level input injection (type into this device's focused field).
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    testImplementation("junit:junit:4.13.2")
    // Same ICU transforms Android ships, for testing romanisation on the JVM.
    testImplementation("com.ibm.icu:icu4j:78.1")
}
