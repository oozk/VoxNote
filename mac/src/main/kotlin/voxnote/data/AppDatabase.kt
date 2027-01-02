package com.offlinetranscriber.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.immediateTransaction
import androidx.room.migration.Migration
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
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
    version = 5,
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
        /** The same step as Android's automatic one. */
        private val TO_5 = object : Migration(4, 5) {
            override fun migrate(connection: SQLiteConnection) = listOf(
                "ALTER TABLE segments ADD COLUMN alsoSpeaker INTEGER DEFAULT NULL",
                "ALTER TABLE voices ADD COLUMN named INTEGER NOT NULL DEFAULT 1",
                "ALTER TABLE voices ADD COLUMN notPrints BLOB DEFAULT NULL",
                "ALTER TABLE voices ADD COLUMN seconds INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE voices ADD COLUMN conversations INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE voices ADD COLUMN heardIn TEXT DEFAULT NULL").forEach { connection.execSQL(it) }
        }

        fun create(context: Context, inMemory: Boolean = false): AppDatabase {
            val b = if (inMemory) Room.inMemoryDatabaseBuilder<AppDatabase>() else Room.databaseBuilder<AppDatabase>(File(context.filesDir, "voxnote.db").path)
            return open(b)
        }
        internal fun open(b: Builder<AppDatabase>) = b.setDriver(BundledSQLiteDriver()).setQueryCoroutineContext(Dispatchers.IO).addMigrations(TO_5).build()
    }
}
