package com.offlinetranscriber

import android.content.Context
import com.offlinetranscriber.data.AppDatabase
import com.offlinetranscriber.data.ModelRepository
import com.offlinetranscriber.data.SettingsRepository
import com.offlinetranscriber.data.TranscriptionRepository
import com.offlinetranscriber.data.VocabularyRepository
import com.offlinetranscriber.data.VoiceRepository
import com.offlinetranscriber.engine.EngineManager
import com.offlinetranscriber.live.LiveController
import com.offlinetranscriber.live.TinyAsrRuntime
import com.offlinetranscriber.live.TinyLang
import com.offlinetranscriber.live.TinyPackStore
import com.offlinetranscriber.transcription.TranscriptionRunner
import com.offlinetranscriber.util.AppStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Manual dependency container (no DI framework needed for an app of this size). */
class AppContainer(val context: Context) {
    val db: AppDatabase = AppDatabase.create(context)
    val storage = AppStorage(context)
    val settings = SettingsRepository(db.settings())
    /** TinyASR: the language packs in the APK plus imported ones, and the models in memory. */
    val tinyPacks = TinyPackStore(File(context.filesDir, "tinyasr"), { context.assets.list("tinyasr").orEmpty().toList() }, ::inApk, { context.assets.open("tinyasr/$it") })
    val tiny = TinyAsrRuntime(tinyPacks)
    val engines = EngineManager(context, tiny) { myLanguages() }
    val vocabulary = VocabularyRepository(db)
    val models = ModelRepository(context, db, storage, engines, settings)
    val transcriptions = TranscriptionRepository(db, storage)
    val runner = TranscriptionRunner(this)
    val voices = VoiceRepository(db.voices())
    val backup = com.offlinetranscriber.data.Backup(vocabulary, voices, settings)
    val live = LiveController(this)
    /** The app is on screen, so a message there is enough. */
    @Volatile var onScreen = false

    private val processStartMs = System.currentTimeMillis()

    /**
     * The languages to listen for, likeliest first: the user's choice, else the phone's languages plus
     * English. A short list matters: the fewer the candidates, the fewer the mistakes.
     */
    suspend fun myLanguages(): List<String> {
        val chosen = settings.current().myLanguages.mapNotNull { tinyPacks.resolve(it) }.distinct()
        if (chosen.isNotEmpty()) return chosen
        val locales = context.resources.configuration.locales
        val phone = (0 until locales.size()).mapNotNull { tinyPacks.resolve(locales[it].toLanguageTag()) }
        return (phone + listOfNotNull(tinyPacks.resolve("en"))).distinct().ifEmpty { tinyPacks.languages().take(1) }
    }

    /** Where a model is within the APK, which holds it as it is: "file|first byte|length". */
    private fun inApk(name: String): String? = runCatching {
        context.assets.openFd("tinyasr/$name").use { f ->
            val apk = java.nio.file.Files.readSymbolicLink(java.nio.file.Paths.get("/proc/self/fd/${f.parcelFileDescriptor.fd}")).toString()
            "$apk|${f.startOffset}|${f.length}".takeIf { f.length > 0 && File(apk).let { a -> a.canRead() && a.length() >= f.startOffset + f.length } }
        }
    }.getOrNull()

    /** Android slows the phone down or soon will: leave out what can wait. */
    fun tooWarm(): Boolean = android.os.Build.VERSION.SDK_INT >= 29 &&
        (context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.let { it.currentThermalStatus >= android.os.PowerManager.THERMAL_STATUS_SEVERE } == true

    /** After a language pack was added or removed. */
    suspend fun languagesChanged() = models.ensureBuiltIn(tinyPacks.languages().map { TinyLang.base(it) }.distinct())

    /** Runs at startup: seed categories, recover interrupted jobs, remove stale temp files. */
    suspend fun startup() {
        vocabulary.ensureBuiltInCategories()
        languagesChanged()
        transcriptions.markInterrupted(processStartMs)
        withContext(Dispatchers.IO) { tinyPacks.tidy(); storage.cleanupTemp(transcriptions.workFilesToKeep(), processStartMs) }
    }

    /** "Delete all application data": recordings, transcripts, models, vocabulary and settings. */
    suspend fun deleteAllData() = withContext(Dispatchers.IO) {
        runner.cancelCurrent()
        live.end()
        live.clear()
        engines.release()
        tiny.trim()
        tinyPacks.deleteAll()
        db.clearAllTables()
        listOf(storage.modelsDir, storage.audioDir, storage.workDir, storage.exportDir, storage.tempDir).forEach { it.deleteRecursively() }
        File(context.cacheDir.absolutePath).listFiles()?.forEach { it.deleteRecursively() }
        vocabulary.ensureBuiltInCategories()
        languagesChanged()
    }
}
