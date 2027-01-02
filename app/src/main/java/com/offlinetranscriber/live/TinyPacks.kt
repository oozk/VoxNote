package com.offlinetranscriber.live

import com.offlinetranscriber.engine.tiny.TinyAsrNative
import com.offlinetranscriber.util.Languages
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

/** One TinyASR model file and the languages it recognises (default variant first). */
data class TinyPack(val name: String, val languages: List<String>, val downloadMb: Int) {
    val downloadUrl get() = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/$name.tzf.gz?download=true"
}

object TinyPackCatalogue {
    /** From TinyASR's models.json (library version 10). */
    val all = listOf(
        TinyPack("en-ru-uk", listOf("en", "ru", "uk"), 33),
        TinyPack("en-es-it-pt", listOf("es", "it", "pt"), 32),
        TinyPack("fr-de", listOf("fr", "de"), 32),
        TinyPack("pl-cs-sk", listOf("pl", "cs", "sk"), 32),
        TinyPack("nl-sv-no-da-is-af", listOf("nl", "sv", "no-Bokmål", "no-Nynorsk", "da", "is", "af"), 38),
        TinyPack("ro-sq", listOf("ro", "sq"), 37),
        TinyPack("hu-fi-et", listOf("hu", "fi", "et"), 38),
        TinyPack("el", listOf("el"), 36),
        TinyPack("bg-sr-hr-bs-sl-mk", listOf("bg", "sr", "sr-Latn", "hr", "bs", "sl", "mk"), 37),
        TinyPack("be", listOf("be"), 37),
        TinyPack("lt-lv", listOf("lt", "lv"), 37),
        TinyPack("hi-mr-ur", listOf("hi", "hi-Deva", "mr", "mr-Deva", "ur"), 32),
        TinyPack("bn", listOf("bn"), 36),
        TinyPack("gu-bn-pa-si-or-as", listOf("gu", "pa", "si", "or", "as"), 38),
        TinyPack("ta-te-kn-ml", listOf("ta", "te", "kn", "ml"), 39),
        TinyPack("zh", listOf("zh-Hans", "zh-Hant"), 37),
        TinyPack("ja", listOf("ja", "ja-Hira", "ja-Kana"), 39),
        TinyPack("yue", listOf("yue"), 40),
        TinyPack("ko", listOf("ko"), 38),
        TinyPack("ar", listOf("ar", "ar-EG", "ar-Levantine", "ar-Gulf", "ar-IQ", "ar-MA", "ar-DZ", "ar-TN", "ar-LY", "ar-SD", "ar-YE", "ar-MR"), 31),
        TinyPack("fa", listOf("fa"), 36),
        TinyPack("am", listOf("am"), 37),
        TinyPack("ku", listOf("ku-Kurmanji", "ku-Sorani"), 37),
        TinyPack("he", listOf("he"), 38),
        TinyPack("id-ms", listOf("id", "ms"), 31),
        TinyPack("vi", listOf("vi"), 37),
        TinyPack("th-lo", listOf("th", "lo"), 37),
        TinyPack("my", listOf("my"), 36),
        TinyPack("en-km", listOf("km"), 30),
        TinyPack("tr-az", listOf("tr", "az"), 31),
        TinyPack("uz", listOf("uz-Latn", "uz-Latin-Russian", "uz-Cyrl"), 34),
        TinyPack("kk-ky", listOf("kk", "ky"), 38),
        TinyPack("tg", listOf("tg"), 37),
        TinyPack("tk", listOf("tk"), 37),
        TinyPack("mn", listOf("mn"), 37),
        TinyPack("tt-ba", listOf("tt", "ba"), 38),
        TinyPack("ka-hy", listOf("ka", "hy"), 37),
    )
    fun byName(name: String) = all.firstOrNull { it.name == name }
}

object TinyLang {
    fun base(code: String) = code.substringBefore('-').substringBefore('_').lowercase()

    /** "Norwegian (Bokmål)" when a language comes in several variants, else just its name. */
    fun label(code: String): String {
        val variant = code.substringAfter('-', "")
        val name = Languages.name(base(code))
        return if (variant.isEmpty()) name else "$name (${when (variant) { "Latn" -> "Latin"; "Cyrl" -> "Cyrillic"; "Deva" -> "Devanagari"; else -> variant }})"
    }
}

/**
 * Finds the TinyASR files: the packs that come with the app, which are read where they are, and packs the user imported.
 * Paths are as the native library takes them: a file, or "file|first byte|length" for a part of the APK. No network is involved.
 */
class TinyPackStore(
    private val dir: File,
    private val assetNames: () -> List<String>,
    /** Where a bundled file is; null when it cannot be read in place. */
    private val locate: (String) -> String?,
    private val openAsset: (String) -> InputStream,
) {
    data class Installed(val name: String, val languages: List<String>, val bundled: Boolean)

    private val importedDir get() = File(dir, "imported")

    fun installed(): List<Installed> {
        val bundled = assetNames().filter { it.endsWith(PACK_ASSET) }.map { it.removeSuffix(PACK_ASSET) }
        val imported = importedDir.listFiles().orEmpty().filter { it.name.endsWith(".tzf") }.map { it.name.removeSuffix(".tzf") } - bundled.toSet()
        // catalogue order, so English comes first
        return (bundled.map { Installed(it, languagesOf(it), true) } + imported.map { Installed(it, languagesOf(it), false) })
            .sortedBy { p -> TinyPackCatalogue.all.indexOfFirst { it.name == p.name }.let { if (it < 0) Int.MAX_VALUE else it } }
    }

    private fun languagesOf(name: String): List<String> = TinyPackCatalogue.byName(name)?.languages
        ?: File(importedDir, "$name.langs").takeIf { it.exists() }?.readText()?.split(',')?.filter { it.isNotBlank() }.orEmpty()

    /** All language codes that can be recognised now. */
    fun languages(): List<String> = installed().flatMap { it.languages }.distinct()

    /** The exact installed code for "en", "en-US", "no", "sr-Latn"… or null when no pack has it. */
    fun resolve(code: String): String? {
        val all = languages()
        val c = code.replace('_', '-')
        return all.firstOrNull { it.equals(c, true) } ?: all.firstOrNull { TinyLang.base(it) == TinyLang.base(c).let { b -> if (b == "nb" || b == "nn") "no" else b } }
    }

    /** The model file that recognises [code] (an exact code from [languages]). */
    @Synchronized fun pathFor(code: String): String {
        val p = installed().firstOrNull { code in it.languages } ?: throw IllegalStateException("No language pack for ${TinyLang.label(code)} is installed.")
        return if (p.bundled) bundled(p.name + PACK_ASSET) else File(importedDir, "${p.name}.tzf").path
    }

    val vad: String @Synchronized get() = bundled("silero_vad.onnx")
    val lid: String @Synchronized get() = bundled("tinylid.bin")

    private val located = HashMap<String, String>()

    private fun bundled(name: String): String = located.getOrPut(name) { locate(name) ?: copy(name) }

    /** Only where a file cannot be read in place. */
    private fun copy(name: String): String {
        val f = File(File(dir, "copy-$REVISION").apply { mkdirs() }, name)
        if (!f.exists()) {
            val tmp = File(f.parentFile, "$name.part")
            openAsset(name).use { i -> tmp.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
            check(tmp.renameTo(f)) { "Could not copy $name" }
        }
        return f.path
    }

    /** Removes what earlier versions of the app unpacked and no longer need (up to 165 MB), and imports that broke off. */
    @Synchronized fun tidy() {
        dir.listFiles().orEmpty().filter { it.name != importedDir.name && it.name != "copy-$REVISION" }.forEach { it.deleteRecursively() }
        importedDir.listFiles().orEmpty().filter { it.name.endsWith(".part") }.forEach { it.delete() }
    }

    /** Adds a downloaded pack (.tzf.gz or .tzf). It is loaded once to prove it works. */
    fun import(fileName: String, input: InputStream): Installed {
        importedDir.mkdirs()
        // browsers rename repeated downloads: "ja.tzf (1).gz"
        val name = fileName.substringBefore(".tzf").trim().replace(Regex("""[^\p{L}\p{N}-]"""), "").ifEmpty { "pack" }
        val tmp = File(importedDir, "$name.part")
        try {
            BufferedInputStream(input).use { b ->
                b.mark(4)
                val gz = b.read() == 0x1f && b.read() == 0x8b
                b.reset()
                (if (gz) GZIPInputStream(b, 1 shl 16) else b).use { i -> tmp.outputStream().use { o -> i.copyTo(o, 1 shl 16) } }
            }
            TinyAsrNative.ensureLoaded()
            val h = try { TinyAsrNative.nativeLoad(tmp.path, vad, 1) } catch (e: IllegalStateException) {
                throw IllegalArgumentException("This is not a TinyASR language pack (.tzf.gz): ${e.message}")
            }
            val langs = try { TinyAsrNative.nativeLanguages(h) } finally { TinyAsrNative.nativeFree(h) }
            File(importedDir, "$name.langs").writeText(langs)
            val dest = File(importedDir, "$name.tzf")
            dest.delete()
            check(tmp.renameTo(dest)) { "Could not save the language pack" }
            return Installed(name, languagesOf(name), false)
        } finally { tmp.delete() }
    }

    fun remove(name: String) { File(importedDir, "$name.tzf").delete(); File(importedDir, "$name.langs").delete() }

    @Synchronized fun deleteAll() { dir.deleteRecursively(); located.clear() }

    companion object {
        const val PACK_ASSET = ".tzf"
        /** Changes whenever the bundled model files change. */
        const val REVISION = "82df8aa"
    }
}
