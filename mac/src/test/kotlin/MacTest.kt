package com.offlinetranscriber

import android.net.Uri
import androidx.sqlite.execSQL
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.offlinetranscriber.audio.AudioDecoder
import com.offlinetranscriber.audio.MicCapture
import com.offlinetranscriber.audio.Wav
import com.offlinetranscriber.audio.WavPcmSource
import com.offlinetranscriber.data.JobStatus
import com.offlinetranscriber.transcription.TranscriptionService
import com.offlinetranscriber.live.LiveTranscriptionService
import com.offlinetranscriber.ui.Speech
import com.offlinetranscriber.util.MacNative
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.lang.reflect.Proxy
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.TargetDataLine

/** What only the Mac version has: its microphone, its database calls, and reading aloud. */
@RunWith(AndroidJUnit4::class)
class MacTest {
    private val app = ApplicationProvider.getApplicationContext<OfflineTranscriberApp>()
    private val jfk = File(javaClass.getResource("/jfk.wav")!!.toURI())

    /** A microphone that plays [samples] at once and then gives no more sound; [broken]: it throws, as an unplugged one can. */
    private fun line(samples: FloatArray, closed: () -> Unit = {}, broken: Boolean = false): TargetDataLine {
        val pcm = ByteArray(samples.size * 2) { i -> val v = (samples[i / 2] * 32767).toInt(); (if (i % 2 == 0) v else v shr 8).toByte() }
        var at = 0
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(TargetDataLine::class.java)) { _, m, a ->
            when (m.name) {
                "getFormat" -> AudioFormat(16_000f, 16, 1, true, false)
                "available" -> if (broken && at > 0) throw IllegalStateException("gone") else pcm.size - at
                "read" -> { val n = minOf(a[2] as Int, pcm.size - at); pcm.copyInto(a[0] as ByteArray, a[1] as Int, at, at + n); at += n; n }
                "close" -> { closed(); null }
                else -> null
            }
        } as TargetDataLine
    }

    @Test fun `version 2_3's texts and people stay after the update`() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        val schema = org.json.JSONObject(File("schemas/com.offlinetranscriber.data.AppDatabase/4.json").readText()).getJSONObject("database")
        androidx.sqlite.driver.bundled.BundledSQLiteDriver().open(File(dir, "voxnote.db").path).let { db ->
            val tables = schema.getJSONArray("entities")
            for (i in 0 until tables.length()) {
                val t = tables.getJSONObject(i)
                fun sql(q: String) = db.execSQL(q.replace("\${TABLE_NAME}", t.getString("tableName")))
                sql(t.getString("createSql"))
                t.optJSONArray("indices")?.let { a -> for (k in 0 until a.length()) sql(a.getJSONObject(k).getString("createSql")) }
            }
            schema.getJSONArray("setupQueries").let { a -> for (k in 0 until a.length()) db.execSQL(a.getString(k)) }
            db.execSQL("INSERT INTO voices (name, prints, size, createdAt, updatedAt) VALUES ('Jack', x'0000803f00000000', 2, 1, 1)")
            db.execSQL("INSERT INTO keywords (phrase, phraseKey, alternatives, category, priority, hitCount, createdAt, updatedAt) VALUES ('Thermo Fisher', 'thermofisher', '', 'Work', 1, 3, 1, 1)")
            db.execSQL("PRAGMA user_version = 4")
            db.close()
        }
        val db = androidx.room.Room.databaseBuilder<com.offlinetranscriber.data.AppDatabase>(File(dir, "voxnote.db").path).let(com.offlinetranscriber.data.AppDatabase::open)
        runBlocking {
            assertEquals("Thermo Fisher", db.keywords().all().single().phrase)
            val v = com.offlinetranscriber.data.VoiceRepository(db.voices()).list().single()
            assertEquals(listOf("Jack", true, 1, 0), listOf(v.name, v.named, v.prints.size, v.about.conversations))
        }
        db.close()
        dir.deleteRecursively()
    }

    @Test fun `microphone is opened again after it was unplugged`() {
        for (broken in listOf(false, true)) {
            val states = CopyOnWriteArrayList<MicCapture.Silence>()
            val want = if (broken) 1600 + 4800 else 8000   // what the broken one did not give any more is lost
            var heard = 0
            var closed = 0
            val lines = ArrayDeque(listOf<TargetDataLine?>(line(FloatArray(3200) { .1f }, { closed++ }, broken), null, line(FloatArray(4800) { .1f }, { closed++ })))
            val mic = MicCapture(app, "", { heard += it.size }, { error(it) }, { states.add(it) }, { lines.removeFirstOrNull() })
            assertTrue(mic.start())
            val end = System.currentTimeMillis() + 10_000
            while (heard < want && System.currentTimeMillis() < end) Thread.sleep(20)
            assertTrue(mic.stop())
            assertEquals("broken=$broken", want, heard)
            assertEquals(listOf(MicCapture.Silence.TAKEN, MicCapture.Silence.NONE), states.take(2))
            assertEquals(2, closed)
        }
    }

    @Test fun `no microphone is reported and listening ends`() = runBlocking {
        val c = app.container
        LiveTranscriptionService.microphone = { ctx, m, f, e, s -> MicCapture(ctx, m, f, e, s) { null } }
        LiveTranscriptionService.start(app)
        withTimeout(20_000) { assertTrue(c.live.problem.first { it != null }!!.startsWith("No microphone")); c.live.source.first { it == null } }
        Unit
    }

    @Test fun `speech into the microphone becomes saved text`() = runBlocking {
        val c = app.container
        c.startup()
        var closed = false
        LiveTranscriptionService.microphone = { ctx, m, f, e, s -> MicCapture(ctx, m, f, e, s) { line(WavPcmSource(jfk).use { it.read(0, it.sampleCount.toInt()) }, { closed = true }) } }
        LiveTranscriptionService.start(app)
        withTimeout(60_000) { c.live.text.first { it.plain().contains("country", true) } }
        LiveTranscriptionService.stop(app)
        withTimeout(60_000) { c.live.source.first { it == null } }
        assertTrue(closed)
        assertEquals(1, c.transcriptions.history.first().size)
    }

    @Test fun `deleting everything and a long silence both close the microphone`() = runBlocking {
        val c = app.container
        c.startup()
        for (delete in listOf(true, false)) {
            var open = 0
            LiveTranscriptionService.microphone = { ctx, m, f, e, s -> MicCapture(ctx, m, f, e, s) { open++; line(FloatArray(160_000), { open-- }) } }
            var now = System.currentTimeMillis()
            c.live.clock = { now }
            c.live.tickMs = 20
            LiveTranscriptionService.start(app)
            withTimeout(20_000) { c.live.source.first { it != null }; while (open == 0) delay(20) }
            if (delete) c.deleteAllData() else now += 11 * 60_000
            withTimeout(30_000) { c.live.source.first { it == null } }
            assertEquals(0, open)
            if (!delete) assertTrue(c.live.problem.value!!.contains("nobody spoke for 10 minutes"))
        }
    }

    @Test fun `an audio file becomes text`() = runBlocking {
        val c = app.container
        c.startup()
        val id = c.transcriptions.importAudio(Uri(jfk))
        c.transcriptions.queue(id, null, "en", emptyList())
        TranscriptionService.start(app)
        val done = withTimeout(60_000) { c.transcriptions.history.first { l -> l.any { it.id == id && it.status in listOf(JobStatus.COMPLETED, JobStatus.FAILED) } } }.single()
        assertEquals(done.error, JobStatus.COMPLETED, done.status)
        assertTrue(c.transcriptions.segmentsOf(id).joinToString(" ") { it.text }.contains("your country", true))
    }

    @Test fun `delete all data leaves nothing behind`() = runBlocking {
        val c = app.container
        c.startup()
        c.vocabulary.save(null, "Obeya", emptyList(), "Custom", null, null, false)
        c.settings.update { it.copy(liveTextSize = 50) }
        c.live.addTyped("Hello")
        c.live.exportDocument()
        assertEquals(1, c.transcriptions.history.first().size)
        c.deleteAllData()
        assertTrue(c.transcriptions.history.first().isEmpty())
        assertTrue(c.vocabulary.all.first().isEmpty())
        assertFalse(c.settings.current().liveTextSize == 50)
        assertEquals(1, c.models.models.first().size)
    }

    @Test fun `voice fits the language and the country`() {
        val list = "Alice               it_IT    # Salve\nEllen               nl_BE    # Hallo\nXander              nl_NL    # Hallo\nBad News            en_US    # Hi\nDaniel (English (UK)) en_GB  # Hello\n"
        assertEquals("Ellen", Speech.voiceFor(list, "nl", Locale("fr", "BE")))
        assertEquals("Xander", Speech.voiceFor(list, "nl", Locale("nl", "NL")))
        assertEquals("Daniel (English (UK))", Speech.voiceFor(list, "en", Locale.UK))
        assertNull(Speech.voiceFor(list, "tr", Locale.UK))
    }

    @Test fun `macOS decodes compressed audio`() {
        assumeTrue(MacNative.isMac)
        val m4a = File(app.cacheDir, "-speech.m4a")
        assertEquals(0, ProcessBuilder("/usr/bin/afconvert", "-f", "m4af", "-d", "aac", jfk.path, m4a.path).inheritIO().start().waitFor())
        val r = AudioDecoder.toWhisperWav(m4a, File(app.cacheDir, "out.wav"), { false }, {})
        assertTrue(r.decoded && Wav.readInfo(r.wav)!!.isWhisperReady)
        assertEquals(11_000.0, r.durationMs.toDouble(), 200.0)
    }

    @Test fun `mac functions are in the library`() {
        assumeTrue(MacNative.isMac)
        MacNative.micAllowed()
        MacNative.awake(true); MacNative.awake(false)
    }
}
