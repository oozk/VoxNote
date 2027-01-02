package com.offlinetranscriber.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import java.io.File

/** The same tables as on the phone. */
@Database(
    entities = [
        KeywordEntity::class, CategoryEntity::class, ModelEntity::class, TranscriptionEntity::class,
        SegmentEntity::class, SuggestionEntity::class, SettingEntity::class,
        WordReplacementEntity::class, ModeEntity::class, VoiceEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun keywords(): KeywordDao
    abstract fun categories(): CategoryDao
    abstract fun models(): ModelDao
    abstract fun transcriptions(): TranscriptionDao
    abstract fun segments(): SegmentDao
    abstract fun suggestions(): SuggestionDao
    abstract fun settings(): SettingDao
    abstract fun replacements(): WordReplacementDao
    abstract fun modes(): ModeDao
    abstract fun voices(): VoiceDao

    /** Empties every table. */
    suspend fun clearTables() = useWriterConnection { t ->
        t.immediateTransaction {
            val names = ArrayList<String>()
            usePrepared("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%'") { while (it.step()) names.add(it.getText(0)) }
            usePrepared("PRAGMA defer_foreign_keys = TRUE") { it.step() }
            names.forEach { n -> usePrepared("DELETE FROM `$n`") { it.step() } }
        }
        invalidationTracker.refreshAsync()
    }

    companion object {
        fun create(context: Context, inMemory: Boolean = false): AppDatabase {
            val b = if (inMemory) Room.inMemoryDatabaseBuilder<AppDatabase>() else Room.databaseBuilder<AppDatabase>(File(context.filesDir, "voxnote.db").path)
            return b.setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).build()
        }
    }
}
