import java.net.URI
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// Main engine: TinyASR (Telegram's open-source streaming recogniser, Rust) for live transcription.
android {
    namespace = "com.offlinetranscriber.engine.tiny"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        minSdk = 26
        ndk { abiFilters += (findProperty("voxnote.abis") as String).split(",") }
        externalNativeBuild {
            cmake { arguments += listOf("-DANDROID_STL=c++_shared", "-DCMAKE_BUILD_TYPE=Release") }
        }
        consumerProguardFiles("consumer-rules.pro")
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

/**
 * The model files are too large for git, so the build downloads them once (from the pinned upstream commit),
 * checks their SHA-256 and packs them into the APK. The app itself never goes online.
 * Choose the bundled language packs with -Pvoxnote.packs=en-ru-uk,tr-az (names as in docs/MODELS.md).
 */
abstract class FetchTinyAsrModels : DefaultTask() {
    @get:Input abstract val files: MapProperty<String, String>
    @get:Input abstract val baseUrl: Property<String>
    @get:Internal abstract val cacheDir: DirectoryProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @TaskAction fun run() {
        val out = outputDir.get().asFile.resolve("tinyasr")
        out.deleteRecursively(); out.mkdirs()
        val cache = cacheDir.get().asFile.apply { mkdirs() }
        for ((name, sha) in files.get()) {
            val f = cache.resolve(name)
            if (!f.exists() || sha256(f) != sha) {
                logger.lifecycle("Downloading TinyASR model $name")
                val tmp = cache.resolve("$name.part")
                URI("${baseUrl.get()}/$name").toURL().openStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                val got = sha256(tmp)
                if (got != sha) { tmp.delete(); throw GradleException("$name: SHA-256 is $got, expected $sha") }
                if (!tmp.renameTo(f)) throw GradleException("Could not save $f")
            }
            // unpacked: the app reads them where they are in the APK, so each is on the phone once
            GZIPInputStream(f.inputStream().buffered()).use { i -> out.resolve(name.removeSuffix(".gz")).outputStream().use { i.copyTo(it) } }
        }
    }
}

val packSha = mapOf(
    "am" to "51a75b6df8bdc1b1d220015c5a9849499dfe63b8e1c59b7e9d4fa5777f6bb827",
    "ar" to "5fe1ead077de58c3ad899b9ca8f25bf64797872ca8f8a380d41a8ed927e8cbb4",
    "be" to "550c75a2e67f7d9a8f9a294a30d174ea3d4e6823035ce7905581f034c406f744",
    "bg-sr-hr-bs-sl-mk" to "633afa5ce0d5f8395bf340c40d74135e8c688e9039d7a29b2f3793ceb1fe55a9",
    "bn" to "acf676cdf33b97072f83224a5af7af105f1a4d86d7e448b6a4afc5d387cba791",
    "el" to "d3f8672c1908d2bcc34c92ee33b32ea89deea0c0e94559b923d5b4a7f3cc2361",
    "en-es-it-pt" to "7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20",
    "en-fa" to "026ec5da9f9eede7619f2c18e1fe2766a389dd6368f998572d2edc7cb9e36411",
    "en-km" to "3c967ecf85208ef859f8610084df306b844f01a82f072aeda1413f960774d590",
    "en-ru-uk" to "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53",
    "fa" to "aaec798b1752cac92070a21f76ade1eb5773d118990345006f92891978a81514",
    "fr-de" to "bad824503ae2250abab9004e36e863746e540209e01200a2294314e185a6b226",
    "gu-bn-pa-si-or-as" to "5199fb8981ed019731d7baa1b078043607814b9c10ee76f0ef741a4583d9c83d",
    "he" to "dcda824d137c690816796803af6dfccaab82beb3a1d9387e446803b12aa2d365",
    "hi-mr-ur" to "5f537351717b1770462a9d5b5c073e02a8f861b7610afcf517f7b7127cff3840",
    "hu-fi-et" to "1a9748a89206e1dd0d34111d36e9c26e6ce81118da9258287601adcaaebca353",
    "id-ms" to "6182c427226c7ac59e92690fb86cde8414eba8ecb41af1d048bfb19d0e552756",
    "ja" to "a45ae9ceefd835f445129186d305162ee40a2c7603b2c8bd762e4a51cbb303d7",
    "ka-hy" to "28977ea8f4dae34968e1bc8f717dc8c34773fdbad97e5991c4fa369e22e5d73b",
    "kk-ky" to "8cebf29c2f128fbbeed46a93681f47303dc80d0418a723671ba56fe2c2da1f06",
    "ko" to "90628502ceb88b0d06f7d47a0d01f2a2c5be7ff5df940050c8a58837396a24f0",
    "ku" to "9036cad19914bbdef6e57e75632c397bfea8a38fa2c247ac07098deb73e4b04a",
    "lt-lv" to "908d833e27a77289c20ff114b9567e45836d33eb7b79af037df649906b7d6991",
    "mn" to "4ad0c074a4996f2e7de27a96504b5967fb53dc218b1c701c7c7b34d87f50f295",
    "my" to "d0deec7b8c745e5f66424c3b98e745d300b0c5f881372a040216dfcbdffda7ce",
    "nl-sv-no-da-is-af" to "f3953e13b986071c11fc333ae6d9ca973fc0a67e9364fb5203e4ac7082e8d234",
    "pl-cs-sk" to "571550b959e5214de3d8426db75cf108eda63bb532795200c32f0838fbb91849",
    "ro-sq" to "3ded1e7a2330cf38ebabbf1521d90f91ab6f3c32fbf01be009910fc190546d91",
    "ta-te-kn-ml" to "650a602c38c3472f0edc7aed79419fa059dc1b8887dc2e49e2333503add04853",
    "tg" to "33eaf337b15c98673606e8865be06aa5847c329aed16fd623ac80cdf46592785",
    "th-lo" to "eb8454822468b5d6b84846cd51ad92b1714278d435cefb818f8b43de68916e5c",
    "tk" to "17c8a03f92f6a80f3d20536fea81b685b8fe801f7b2226c767cf0f27fb27c967",
    "tr-az" to "84120b4649fa4d0d44888ef149d03cac9e4cdfd895d3dd17739f07cc63c85f67",
    "tt-ba" to "ef115fb5378a2dfed47504c39383fb64a57561fdc417044e1732a2959b7feb7c",
    "uz" to "525696fb30a35ca5adb5615faec55553f451b9c2aa5401b33fa15bec2ae833b6",
    "vi" to "3181dd5e2382c447fb09e204b90dd43f5cf93d44dab32ee20bb2b162cee139bb",
    "yue" to "8e7cce5aed5c546930259bb7f0eb5073b72194c2a403775b5b30e00c32fec29e",
    "zh" to "5c381dab6ed388ac485c957835e3fe0d67edaebf00c98163b0666dabab478eea",
)
val helperSha = mapOf(
    "silero_vad.onnx.gz" to "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13",
    "tinylid.bin.gz" to "3c5a84e8ef21c8245f07a9fe1f3ea2c0bf1366b2a2db7ecc26668d491ecf8e79",
)
val bundledPacks = (findProperty("voxnote.packs") as String).split(',').map { it.trim() }.filter { it.isNotEmpty() }

val fetchModels = tasks.register<FetchTinyAsrModels>("fetchTinyAsrModels") {
    baseUrl.set("https://raw.githubusercontent.com/dkaraush/tinyasr/82df8aaa266baacd80f54f80459028dd24e55b31/models")
    files.set(helperSha + bundledPacks.associate { p ->
        "$p.tzf.gz" to (packSha[p] ?: throw GradleException("voxnote.packs: unknown language pack \"$p\". Known: ${packSha.keys}"))
    })
    cacheDir.set(File(gradle.gradleUserHomeDir, "caches/voxnote-tinyasr"))
}
androidComponents.onVariants { v -> v.sources.assets?.addGeneratedSourceDirectory(fetchModels, FetchTinyAsrModels::outputDir) }
