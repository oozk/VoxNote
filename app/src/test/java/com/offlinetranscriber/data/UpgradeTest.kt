package com.offlinetranscriber.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** Installing a new version over an old one keeps the word list and the texts. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33], application = android.app.Application::class)
class UpgradeTest {
    @Test fun from21() = upgrade(2)

    @Test fun from22() = upgrade(3)

    @Test fun from23() = upgrade(4)

    private fun upgrade(version: Int) {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val name = "offline_transcriber.db"
        ctx.deleteDatabase(name)
        val schema = JSONObject(File("schemas/com.offlinetranscriber.data.AppDatabase/$version.json").readText()).getJSONObject("database")
        val f = ctx.getDatabasePath(name).apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(f, null).use { db ->
            val tables = schema.getJSONArray("entities")
            for (i in 0 until tables.length()) {
                val t = tables.getJSONObject(i)
                fun sql(s: String) = db.execSQL(s.replace("\${TABLE_NAME}", t.getString("tableName")))
                sql(t.getString("createSql"))
                t.optJSONArray("indices")?.let { a -> for (k in 0 until a.length()) sql(a.getJSONObject(k).getString("createSql")) }
            }
            schema.getJSONArray("setupQueries").let { a -> for (k in 0 until a.length()) db.execSQL(a.getString(k)) }
            db.execSQL("INSERT INTO keywords (phrase, phraseKey, alternatives, category, priority, hitCount, createdAt, updatedAt) VALUES ('Thermo Fisher', 'thermofisher', '', 'Work', 1, 3, 1, 1)")
            db.execSQL("INSERT INTO settings VALUES ('liveTextSize', '40')")
            db.execSQL("INSERT INTO word_replacements (find, replace, wholeWord, matchCase, enabled, createdAt) VALUES ('acme', 'ACME', 1, 0, 1, 1)")
            if (version >= 3) db.execSQL("INSERT INTO voices (name, prints, size, createdAt, updatedAt) VALUES ('Jack', ?, 4, 1, 1)", arrayOf(ByteArray(16)))
            db.version = version
        }
        val db = AppDatabase.create(ctx)
        runBlocking {
            assertEquals("Thermo Fisher", db.keywords().all().single().phrase)
            assertEquals("40", db.settings().all().single().value)
            assertEquals("ACME", db.replacements().enabled().single().replace)
            val voices = VoiceRepository(db.voices())
            if (version >= 3) { assertEquals("Jack", voices.list().single().name); assertEquals(true, voices.list().single().named); voices.forget(voices.list().single().id) }
            val print = FloatArray(4) { if (it == 1) 1f else 0f }
            val id = voices.remember("Anna", print)
            assertEquals(id, voices.remember("anna", FloatArray(4) { if (it == 2) 1f else 0f }))
            assertEquals(2, voices.list().single().prints.size)
            assertEquals(1f, voices.list().single().likeness(print), 1e-6f)
        }
        db.close()
    }
}
