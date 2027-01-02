package com.offlinetranscriber.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** A backup brings everything to a new phone and harms nothing on a phone in use. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
class BackupTest {
    private class Phone {
        val db = AppDatabase.create(ApplicationProvider.getApplicationContext<Context>(), inMemory = true)
        val words = VocabularyRepository(db)
        val voices = VoiceRepository(db.voices())
        val settings = SettingsRepository(db.settings())
        val backup = Backup(words, voices, settings)
        init { runBlocking { words.ensureBuiltInCategories() } }
    }

    @Test fun restoresAllOfIt() = runBlocking {
        val a = Phone()
        a.words.addCategory("Lab")
        a.words.save(null, "Shimadzu", listOf("she mad zoo", "shimadsu"), "Lab", "SHE-mad-zoo", "a \"note\"\nin two lines", true)
        a.words.saveReplacement(null, "new paragraph", "\n\n", true, false)
        a.words.setReplacementEnabled(a.words.replacements.first().single(), false)
        val print = FloatArray(192) { it / 7f }
        a.voices.remember("Ayşe", print)
        a.settings.update { it.copy(alertNames = listOf("Onur")) }

        val text = a.backup.write(withVoices = true)
        assertTrue(Backup.isBackup(text))
        val b = Phone()
        b.backup.restore(Backup.read(text))
        val k = b.words.all.first().single()
        assertEquals(listOf("Shimadzu", "she mad zoo\nshimadsu", "Lab", "SHE-mad-zoo", "a \"note\"\nin two lines", true), listOf(k.phrase, k.alternatives, k.category, k.pronunciation, k.notes, k.priority))
        val r = b.words.replacements.first().single()
        assertEquals(listOf("new paragraph", "\n\n", true, false, false), listOf(r.find, r.replace, r.wholeWord, r.matchCase, r.enabled))
        assertArrayEquals(print, b.voices.list().single().prints.single(), 0f)
        assertEquals("Ayşe", b.voices.list().single().name)
        assertEquals(listOf("Onur"), b.settings.current().alertNames)

        // once more: nothing double
        b.backup.restore(Backup.read(text))
        assertEquals(listOf(1, 1, 1, 1), listOf(b.words.all.first().size, b.words.replacements.first().size, b.voices.list().size, b.settings.current().alertNames.size))
    }

    @Test fun keepsWhatIsThereAndLeavesVoicesOutWhenAsked() = runBlocking {
        val a = Phone()
        a.words.save(null, "Veeva", listOf("viva"), "Custom", null, "theirs", false)
        a.voices.remember("Anna", FloatArray(4) { 1f })
        val text = a.backup.write(withVoices = false)
        assertFalse(text.contains("Anna"))
        val b = Phone()
        b.words.save(null, "Veeva", listOf("veva"), "Custom", null, "mine", true)
        b.backup.restore(Backup.read(text))
        val k = b.words.all.first().single()
        assertEquals("mine", k.notes)
        assertEquals(listOf("veva", "viva"), k.alternativeList)
    }

    @Test fun refusesOtherFiles() {
        assertFalse(Backup.isBackup("Keyword | alternative"))
        for (t in listOf("{\"app\":\"VoxNote backup\", \"keyw", "{\"app\":\"Other\"}", "{\"app\":\"VoxNote backup\",\"format\":2}"))
            try { Backup.read(t); fail(t) } catch (_: IllegalArgumentException) { }
    }
}
