import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile

// VoxNote for macOS 12 (Monterey) and newer. A build of its own, so that the Android app does not depend on it.
// It compiles the Android app's own Kotlin files; see docs/MAC.md.
plugins {
    kotlin("jvm") version "2.0.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21"
    id("org.jetbrains.compose") version "1.7.3"
    id("com.google.devtools.ksp") version "2.0.21-1.0.28"
}

val appVersion = Regex("""versionName = "([\d.]+)"""").find(file("../app/build.gradle.kts").readText())!!.groupValues[1]
val androidJava = file("../app/src/main/java/com/offlinetranscriber")
val isMac = System.getProperty("os.name").startsWith("Mac")
/** `-Pnewest`: the version for the newest macOS, which runs on Apple chips only. Without it: for macOS 12 and everything after it. */
val newest = providers.gradleProperty("newest").isPresent
val minimumMacOs = if (newest) "27.0" else "12.0"
val isArm = System.getProperty("os.arch") in setOf("aarch64", "arm64")

// ---- code shared with the Android app ----

/** Files that are used as they are, apart from [wording]. */
val shared = listOf("vocab/**", "export/**", "util/Format.kt", "util/Languages.kt",
    "audio/ChunkPlanner.kt", "audio/EnergyEndpointer.kt", "audio/Resampler.kt", "audio/Wav.kt", "audio/PcmSource.kt",
    "data/Backup.kt", "data/Daos.kt", "data/Entities.kt", "data/LivePlan.kt", "data/Settings.kt", "data/TranscriptionRepository.kt",
    "data/VocabularyRepository.kt", "data/VoiceFile.kt", "data/VoiceRepository.kt", "engine/SpeechEngine.kt",
    "live/ActiveTerms.kt", "live/LiveController.kt", "live/LiveEvents.kt", "live/LiveTranscriber.kt", "live/SecondLook.kt", "live/NameAlert.kt", "live/SoundLabels.kt",
    "live/SpeakerTracker.kt", "live/SpeakerTurns.kt", "live/TinyAsrEngine.kt", "live/TinyAsrRuntime.kt", "live/TinyLiveBackend.kt",
    "live/TinyPacks.kt", "live/VoiceEncoder.kt", "live/Voices.kt",
    "transcription/ChunkedTranscriber.kt", "transcription/SpeakerAssignment.kt", "transcription/TranscriptionRunner.kt",
    "ui/Components.kt", "ui/HistoryScreen.kt", "ui/LegalScreen.kt", "ui/LiveScreen.kt", "ui/PeopleScreen.kt", "ui/TranscribeScreen.kt", "ui/TranscriptScreen.kt", "ui/VocabularyScreen.kt", "ui/theme/Theme.kt")

/** What the screens say on a phone, and what they say on a Mac. The build fails when a text is no longer there. */
val wording = listOf(
    "Allow it in Android Settings › Apps › VoxNote › Permissions." to "Allow it in \${com.offlinetranscriber.util.MacNative.microphoneSettings}, then open VoxNote again.",
    "nothing leaves this phone" to "nothing leaves this Mac",
    "because this phone could not keep up" to "because this Mac could not keep up",
    "seconds missing: this phone could not keep up" to "seconds missing: this Mac could not keep up",
    "Saves a voiceprint on this phone" to "Saves a voiceprint on this Mac",
    "Runs on this phone's processor" to "Runs on this Mac's processor",
    "you can leave the app while it works" to "you can use other apps while it works",
    "Save to phone" to "Save…",
    "tapping a label such as Speaker 1" to "clicking a label such as Speaker 1",
    "Tap your reply to show it" to "Click your reply to show it",
    "Tap Resume to see it" to "Click Resume to see it",
    "Tap Resume to continue" to "Click Resume to continue",
    "tap Resume to continue" to "click Resume to continue",
    "Hold a text to select several" to "Click and hold a text to select several",
    "names to vibrate for" to "names to warn for",
    "const val MIC_MUTED" to "val MIC_MUTED",   // the next text depends on the macOS version
    "Check that it is not blocked in Android's quick settings or switched off on the headset." to
        "Check \${com.offlinetranscriber.util.MacNative.microphoneSettings}, and the input level under Sound › Input.",
    "A call or another app is using the microphone, so VoxNote hears nothing. It goes on by itself when the microphone is free." to
        "The microphone was disconnected or stopped, so VoxNote hears nothing. It goes on by itself when a microphone is there.",
    "the microphone was used by another app or switched off" to "the microphone was disconnected or switched off",
    "WAV, MP3, M4A/AAC, FLAC, OGG, OPUS and video sound tracks are decoded on this device. You can also use \\\"Share\\\" from another app." to
        "WAV, AIFF, MP3, M4A/AAC, FLAC and the sound of MP4 and MOV videos.",
    // Enter sends the reply, Shift+Enter starts a line
    ".focusRequester(focus), maxLines = 4," to ".focusRequester(focus).sendOnEnter { if (s.isNotBlank()) onSend(s.trim()) }, maxLines = 4,",
)

val sharedCode = tasks.register("sharedCode") {
    val files = fileTree(androidJava) { include(shared) }
    val mic = androidJava.resolve("audio/MicCapture.kt")
    val native = file("../engine-tinyasr/src/main/java/com/offlinetranscriber/engine/tiny/TinyAsrNative.kt")
    val settingsScreen = androidJava.resolve("ui/SettingsScreen.kt")
    val vibrate = "Vibrate when a name is said"
    val out = layout.buildDirectory.dir("generated/shared")
    val words = wording
    inputs.files(files, mic, native, settingsScreen)
    inputs.property("wording", words.toString())
    outputs.dir(out)
    doLast {
        val dir = out.get().asFile
        dir.deleteRecursively()
        val unused = words.map { it.first }.toMutableSet()
        files.forEach { f ->
            var s = f.readText()
            for ((phone, mac) in words) if (phone in s) { s = s.replace(phone, mac); unused.remove(phone) }
            dir.resolve(f.relativeTo(androidJava).path).apply { parentFile.mkdirs() }.writeText(s)
        }
        // the parts of the settings screen that both apps show
        val parts = settingsScreen.readText().substringBefore("@Composable\nfun SettingsScreen()").replace("private fun ", "internal fun ")
            .lines().filterNot { it == "import com.offlinetranscriber.util.DeviceInfo" }.joinToString("\n")
        check("fun NameAlerts" in parts && "fun SavedVoices" in parts && vibrate in parts) { "SettingsScreen.kt has changed" }
        dir.resolve("ui/SettingsParts.kt").writeText(parts.replace(vibrate, "Warn with a sound when a name is said"))
        check(unused.isEmpty()) { "These texts are no longer in the Android app, update `wording`: $unused" }
        native.copyTo(dir.resolve("TinyAsrNative.kt"))
        // only the silence detector; the rest of that file is Android's microphone
        val watch = mic.readText().substringAfter("/** Notices a microphone", "").substringBefore("/** The microphones that are connected now")
        check("class SilenceWatch" in watch) { "SilenceWatch is no longer in MicCapture.kt" }
        dir.resolve("SilenceWatch.kt").writeText("package com.offlinetranscriber.audio\n\n/** Notices a microphone$watch")
    }
}
kotlin {
    jvmToolchain(21)
    sourceSets["main"].kotlin.srcDir(sharedCode)
    compilerOptions.freeCompilerArgs.add("-Xsuppress-version-warnings")
}
sourceSets["main"].resources.srcDir("../app/src/main/resources")   // word lists

// ---- models and native library ----

/** Downloads TinyASR's models as the Android build does: same commit, same checksums, same packs. */
abstract class FetchModels : DefaultTask() {
    @get:Input abstract val files: MapProperty<String, String>
    @get:Input abstract val baseUrl: Property<String>
    @get:Internal abstract val cacheDir: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty
    private fun sha256(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
    @TaskAction fun run() {
        val out = outputDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        for ((name, sha) in files.get()) {
            val f = cacheDir.get().asFile.apply { mkdirs() }.resolve(name)
            if (!f.exists() || sha256(f) != sha) {
                logger.lifecycle("Downloading TinyASR model $name")
                val tmp = File(f.path + ".part")
                URI("${baseUrl.get()}/$name").toURL().openStream().use { i -> tmp.outputStream().use { i.copyTo(it) } }
                check(sha256(tmp) == sha) { "$name does not have the expected SHA-256" }
                check(tmp.renameTo(f)) { "Could not save $f" }
            }
            GZIPInputStream(f.inputStream().buffered()).use { i -> out.resolve(name.removeSuffix(".gz")).outputStream().use { i.copyTo(it) } }
        }
    }
}
val engineBuild = file("../engine-tinyasr/build.gradle.kts").readText()
val sums = Regex(""""([\w.-]+)" to "([0-9a-f]{64})"""").findAll(engineBuild).associate { it.groupValues[1] to it.groupValues[2] }
val packs = Regex("""voxnote\.packs=(.+)""").find(file("../gradle.properties").readText())!!.groupValues[1].split(',').map { it.trim() }
val fetchModels = tasks.register<FetchModels>("fetchModels") {
    baseUrl.set(Regex("""baseUrl\.set\("([^"]+)"""").find(engineBuild)!!.groupValues[1])
    files.set(sums.filterKeys { it.endsWith(".gz") } + packs.associate { "$it.tzf.gz" to sums.getValue(it) })
    cacheDir.set(File(gradle.gradleUserHomeDir, "caches/voxnote-tinyasr"))
    outputDir.set(layout.buildDirectory.dir("models"))
}
/** On a Mac: TinyASR and the few things Java cannot do, as one library. On Linux (tests) the host build of the Android module. */
val nativeLibrary = tasks.register<Exec>("nativeLibrary") {
    val out = layout.buildDirectory.dir("native")
    inputs.files(fileTree("../engine-tinyasr/src/main") { exclude("rust/target/**") }, fileTree("native"))
    outputs.dir(out)
    commandLine("bash", file("native/build.sh").path, out.get().asFile.path)
    environment("MACOSX_DEPLOYMENT_TARGET", minimumMacOs)
    inputs.property("minimum", minimumMacOs)
    environment("JAVA_HOME", System.getProperty("java.home"))
}
/** Everything that goes next to the program: in the app it is Contents/app/resources. */
val appFiles = tasks.register<Sync>("appFiles") {
    into(layout.buildDirectory.dir("appFiles"))
    into("common/assets/tinyasr") { from(fetchModels) }
    into("common/assets") { from("../app/src/main/assets") { include("sounds/**", "speakers/**") } }
    into(if (isMac) "macos" else "linux") { from(nativeLibrary) }
}

/** ONNX Runtime comes with libraries for every system, and with debug data. This keeps the one for this computer. */
val onnx = configurations.create("onnx") { isTransitive = false }
val slimOnnx = tasks.register<Jar>("slimOnnx") {
    archiveBaseName.set("onnxruntime-slim")
    destinationDirectory.set(layout.buildDirectory.dir("slim"))
    val keep = "ai/onnxruntime/native/" + (if (isMac) "osx-" else "linux-") + (if (isArm) "aarch64" else "x64") + "/"
    from(provider { zipTree(onnx.singleFile) })
    include { it.isDirectory || !it.path.startsWith("ai/onnxruntime/native/") || it.path.startsWith(keep) && ".dSYM/" !in it.path }
    includeEmptyDirs = false
}

/** The icon library has thousands of icons (38 MB). This keeps the ones that the screens use. */
val icons = configurations.create("icons") { isTransitive = false }
val slimIcons = tasks.register<Jar>("slimIcons") {
    archiveBaseName.set("icons-slim")
    destinationDirectory.set(layout.buildDirectory.dir("slim"))
    val sources = files(sharedCode, fileTree("src/main/kotlin"))
    inputs.files(sources)
    from(provider { zipTree(icons.singleFile) })
    val used by lazy { sources.asFileTree.filter { it.extension == "kt" }.flatMap { f -> Regex("""Icons\.((?:AutoMirrored\.)?\w+)\.(\w+)""").findAll(f.readText()).map { it.groupValues[1].replace('.', '/').lowercase() + "/" + it.groupValues[2] + "Kt.class" } }.toSet() }
    include { it.isDirectory || it.path.endsWith(".kotlin_module") || used.any { u -> it.path.endsWith("/icons/$u") } }
    includeEmptyDirs = false
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.compose.material:material-icons-core:1.7.3")
    icons("org.jetbrains.compose.material:material-icons-extended-desktop:1.7.3")
    implementation(files(slimIcons))
    implementation("org.jetbrains.androidx.navigation:navigation-compose:2.8.0-alpha10")
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.8.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")
    implementation("androidx.room:room-runtime:2.7.2")
    implementation("androidx.sqlite:sqlite-bundled:2.5.2")
    ksp("androidx.room:room-compiler:2.7.2")
    implementation("org.json:json:20240303")
    // Not newer: from 1.20 on it needs macOS 13 or later. checkMinimum below guards this.
    onnx("com.microsoft.onnxruntime:onnxruntime:" + if (newest) "1.23.2" else "1.19.2")
    implementation(files(slimOnnx))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
}
ksp { arg("room.schemaLocation", layout.buildDirectory.dir("schemas").get().asFile.path) }

// ---- tests: those of the Android app, run against the Mac version ----

val androidTests = tasks.register<Sync>("androidTests") {
    from("../app/src/test/java") {
        include("**/vocab/**", "**/export/**", "**/audio/EnergyEndpointerTest.kt", "**/audio/SilenceWatchTest.kt", "**/data/BackupTest.kt", "**/data/LivePlanTest.kt",
            "**/data/TranscriptionRepositoryTest.kt", "**/data/VocabularyRepositoryTest.kt", "**/live/**", "**/transcription/CleanSegmentsTest.kt")
        exclude("**/SpeakerRecordingsTest.kt")
    }
    into(layout.buildDirectory.dir("generated/tests"))
    // the three tests of Android's service; MacTest has their counterparts
    doLast {
        val f = destinationDir.resolve("com/offlinetranscriber/live/LiveControllerTest.kt")
        val s = f.readText()
        val from = s.indexOf("    @Test fun deletingAllDataClosesTheMicrophone")
        val to = s.indexOf("    @Test fun moreKeywordsThanTheRecogniserTakesAreAllUsed")
        check(from in 1 until to) { "LiveControllerTest.kt has changed" }
        f.writeText((s.substring(0, from) + s.substring(to)).lines().filterNot { "org.robolectric.Shadows" in it }.joinToString("\n"))
    }
}
sourceSets["test"].resources.srcDir("../app/src/test/resources")
kotlin.sourceSets["test"].kotlin.srcDir(androidTests)
tasks.test {
    dependsOn(appFiles)
    workingDir = file("../app")
    val files = layout.buildDirectory.dir("appFiles").get().asFile
    systemProperty("voxnote.resources", files.resolve("common").path)
    systemProperty("tiny.lib.path", files.resolve(if (isMac) "macos/libvoxnote.dylib" else "linux/libvoxnote.so").path)
    systemProperty("tiny.models.path", files.resolve("common/assets/tinyasr").path)
    systemProperty("java.awt.headless", "true")
    maxParallelForks = 2
    maxHeapSize = "2g"
    testLogging { events("failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL; showStandardStreams = false }
    afterSuite(KotlinClosure2<TestDescriptor, TestResult, Unit>({ d, r -> if (d.parent == null) println("${r.testCount} tests, ${r.failedTestCount} failed, ${r.skippedTestCount} skipped") }))
}

// ---- the app ----

val versionFile = tasks.register("versionFile") {
    val out = layout.buildDirectory.dir("generated/version")
    val v = appVersion
    // shown in Settings, so that the installed versions can be told apart
    val forMac = (if (newest) "macOS 27" else "macOS 12 to 26") + (if (isArm) ", Apple chip" else ", Intel chip")
    inputs.property("v", v); inputs.property("forMac", forMac); outputs.dir(out)
    doLast { out.get().asFile.resolve("BuildConfig.kt").apply { parentFile.mkdirs() }.writeText("package com.offlinetranscriber\n\nobject BuildConfig { const val VERSION_NAME = \"$v\"; const val FOR_MAC = \"$forMac\" }\n") }
}
kotlin.sourceSets["main"].kotlin.srcDir(versionFile)

/** macOS's own tool makes the icon file: small pictures put in it by hand show as coloured noise in Finder's list. */
val icon = tasks.register<Exec>("icon") {
    val from = file("icon/VoxNote.iconset")
    val out = layout.buildDirectory.file("icon/VoxNote.icns")
    inputs.dir(from); outputs.file(out)
    doFirst { out.get().asFile.parentFile.mkdirs() }
    commandLine("iconutil", "-c", "icns", from.path, "-o", out.get().asFile.path)
}

/**
 * The icon for macOS 26 and newer. Without it they put the small sizes on a grey tile. Only Xcode 26 on macOS 26 can
 * make it, from icon/VoxNote.icon with `actool` (see mac.yml), so it is used when it is there.
 */
val layeredIcon = file("icon/Assets.car")

tasks.matching { it.name == "createDistributable" }.configureEach {
    inputs.files(layeredIcon)
    doLast {
        if (!layeredIcon.exists()) return@doLast
        val app = layout.buildDirectory.dir("compose/binaries/main/app/VoxNote.app").get().asFile
        layeredIcon.copyTo(app.resolve("Contents/Resources/Assets.car"), overwrite = true)
        val sign = ProcessBuilder("codesign", "--force", "--sign", "-", "--preserve-metadata=entitlements,flags", app.path).inheritIO().start()
        check(sign.waitFor() == 0) { "codesign failed" }
    }
}

compose.desktop.application {
    mainClass = "com.offlinetranscriber.MainKt"
    jvmArgs += listOf("-Xmx1g", "-XX:+UseSerialGC", "-Dapple.awt.application.appearance=system")
    nativeDistributions {
        targetFormats(TargetFormat.Dmg)
        packageName = "VoxNote"
        packageVersion = appVersion
        description = "Live speech to text, offline"
        vendor = "Onur Ozkan"
        copyright = "Copyright © 2026–2027 Onur Ozkan. All rights reserved."
        modules("java.instrument", "java.management", "java.net.http", "jdk.unsupported")
        appResourcesRootDir.set(layout.dir(appFiles.map { it.destinationDir }))
        macOS {
            bundleID = "com.offlinetranscriber.mac"
            minimumSystemVersion = minimumMacOs
            appCategory = "public.app-category.productivity"
            if (isMac) iconFile.set(layout.file(icon.map { it.outputs.files.singleFile }))
            infoPlist {
                extraKeysRawXml = """
                    <key>NSMicrophoneUsageDescription</key>
                    <string>VoxNote turns what people say into text on this Mac. The sound is not recorded and not sent anywhere.</string>
                """.trimIndent() + if (layeredIcon.exists()) "\n<key>CFBundleIconName</key>\n<string>VoxNote</string>" else ""
            }
        }
    }
}
// Compose copies these for every kind of run and package
tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(appFiles) }

/** Reads from every library in the finished app which macOS it needs; fails when one needs more than Monterey. */
tasks.register("checkMinimum") {
    val app = layout.buildDirectory.dir("compose/binaries/main/app/VoxNote.app")
    val arm = isArm
    val minimum = minimumMacOs
    doLast {
        val bad = ArrayList<String>()
        var n = 0
        fun look(name: String, b: ByteArray) {
            val d = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            if (b.size < 64 || d.getInt(0) != 0xfeedfacf.toInt()) return
            if ((d.getInt(4) == 0x0100000c) != arm) return
            n++
            var at = 32
            repeat(d.getInt(16)) {
                val v = when (d.getInt(at)) { 0x32 -> d.getInt(at + 12); 0x24 -> d.getInt(at + 8); else -> 0 }
                if (v > (minimum.substringBefore('.').toInt() shl 16)) bad.add("$name needs macOS ${v shr 16}.${v shr 8 and 255}")
                at += d.getInt(at + 4)
            }
        }
        app.get().asFile.walk().filter { it.isFile }.forEach { f ->
            if (f.extension == "jar") ZipFile(f).use { z -> z.entries().asSequence().filter { it.name.endsWith(".dylib") || it.name.endsWith(".jnilib") }.forEach { e -> look("${f.name}/${e.name}", z.getInputStream(e).readBytes()) } }
            else if (f.length() > 64 && (f.extension in setOf("dylib", "jnilib") || f.canExecute())) look(f.name, f.readBytes())
        }
        check(n > 5) { "Only $n libraries found in ${app.get()}" }
        check(bad.isEmpty()) { bad.joinToString("\n") }
        println("$n programs and libraries checked: all run on macOS $minimum")
    }
}
