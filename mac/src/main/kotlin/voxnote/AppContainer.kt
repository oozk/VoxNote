package com.offlinetranscriber

import android.content.Context
import com.offlinetranscriber.data.AppDatabase
import com.offlinetranscriber.data.Backup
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
import com.offlinetranscriber.util.MacNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

/** The parts of the app, as in the Android app's AppContainer. */
class AppContainer(val context: Context) {
    init { current = this; MacNative.load() }

    val db: AppDatabase = AppDatabase.create(context)
    val storage = AppStorage(context)
    val settings = SettingsRepository(db.settings())
    val tinyPacks = TinyPackStore(File(context.filesDir, "tinyasr"), { context.assets.list("tinyasr").orEmpty().toList() }, { context.assets.path("tinyasr/$it") }, { context.assets.open("tinyasr/$it") })
    val tiny = TinyAsrRuntime(tinyPacks)
    val engines = EngineManager(tiny) { myLanguages() }
    val vocabulary = VocabularyRepository(db)
    val models = ModelRepository(db, settings)
    val transcriptions = TranscriptionRepository(db, storage)
    val runner = TranscriptionRunner(this)
    val voices = VoiceRepository(db.voices())
    val backup = Backup(vocabulary, voices, settings)
    val live = LiveController(this)
    private val startMs = System.currentTimeMillis()
    private val systemLanguages by lazy { MacNative.languages() }

    /** The languages to listen for, likeliest first: the user's choice, else those of the Mac plus English. */
    suspend fun myLanguages(): List<String> {
        val chosen = settings.current().myLanguages.mapNotNull { tinyPacks.resolve(it) }.distinct()
        if (chosen.isNotEmpty()) return chosen
        return (systemLanguages.mapNotNull { tinyPacks.resolve(it) } + listOfNotNull(tinyPacks.resolve("en"))).distinct().ifEmpty { tinyPacks.languages().take(1) }
    }

    /** macOS looks after that by itself. */
    fun tooWarm() = false

    suspend fun languagesChanged() = models.ensureBuiltIn(tinyPacks.languages().map { TinyLang.base(it) }.distinct())

    suspend fun startup() {
        vocabulary.ensureBuiltInCategories()
        languagesChanged()
        transcriptions.markInterrupted(startMs)
        withContext(Dispatchers.IO) { tinyPacks.tidy(); storage.cleanupTemp(transcriptions.workFilesToKeep(), startMs) }
    }

    /** "Delete all app data": texts, audio, languages, vocabulary, voices and settings. */
    suspend fun deleteAllData() = withContext(Dispatchers.IO) {
        runner.cancelCurrent()
        live.end()
        live.clear()
        tiny.trim()
        tinyPacks.deleteAll()
        transcriptions.history.first().forEach { transcriptions.delete(it.id) }
        db.clearTables()
        listOf(storage.audioDir, storage.workDir, storage.exportDir).forEach { it.deleteRecursively() }
        vocabulary.ensureBuiltInCategories()
        languagesChanged()
    }

    companion object { @Volatile lateinit var current: AppContainer }
}
