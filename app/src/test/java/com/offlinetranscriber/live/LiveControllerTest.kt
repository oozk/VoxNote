package com.offlinetranscriber.live

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.offlinetranscriber.OfflineTranscriberApp
import com.offlinetranscriber.audio.WavPcmSource
import com.offlinetranscriber.engine.tiny.TinyAsrNative
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/** Starting over, deleting and replying during a live transcription, with the real recogniser and database. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
class LiveControllerTest {
    private val c get() = ApplicationProvider.getApplicationContext<OfflineTranscriberApp>().container
    private val live get() = c.live

    @Before fun setUp() {
        val lib = System.getProperty("tiny.lib.path")
        assumeTrue(lib != null && System.getProperty("tiny.models.path") != null)
        TinyAsrNative.loadFrom(lib!!)
        runBlocking { c.settings.update { it.copy(myLanguages = listOf("en"), soundLabels = false) } }
    }

    private val jfk = WavPcmSource(File(javaClass.classLoader!!.getResource("jfk.wav")!!.toURI())).use { it.read(0, it.sampleCount.toInt()) }

    private fun waitFor(what: String, f: suspend () -> Boolean) {
        val end = System.currentTimeMillis() + 30_000
        while (!runBlocking { f() }) { assertTrue("timed out: $what; ${live.text.value}", System.currentTimeMillis() < end); Thread.sleep(20) }
    }
    private fun say() {
        waitFor("ready") { live.text.value.ready }
        for (i in jfk.indices step 1600) { live.feed(jfk.copyOfRange(i, minOf(i + 1600, jfk.size))); Thread.sleep(8) }
        repeat(25) { live.feed(FloatArray(1600)); Thread.sleep(8) }
        waitFor("text") { live.text.value.plain().contains("for your country") }
    }
    private suspend fun history() = c.transcriptions.history.first()
    private suspend fun texts() = history().map { h -> c.transcriptions.segmentsOf(h.id).joinToString(" ") { it.text } }

    @Test fun deletingHistoryWhileListeningStartsOver() {
        runBlocking { assertTrue(live.begin(LiveSource.MICROPHONE)) }
        say()
        runBlocking { live.exportDocument() }   // saves at once, as every ten seconds
        assertEquals(1, runBlocking { history() }.size)

        runBlocking { history().forEach { c.transcriptions.delete(it.id) } }
        waitFor("empty screen") { live.text.value.isEmpty }
        assertEquals(LiveSource.MICROPHONE, live.source.value)

        say()
        runBlocking { live.end() }
        val saved = runBlocking { texts() }
        println("AFTER DELETE: $saved")
        assertEquals(1, saved.size)
        assertEquals("the deleted text must not come back", 1, Regex("fellow Americans", RegexOption.IGNORE_CASE).findAll(saved.single()).count())
    }

    @Test fun deletingAfterStopAndListeningAgain() {
        runBlocking { assertTrue(live.begin(LiveSource.MICROPHONE)) }
        say()
        runBlocking { live.end(); history().forEach { c.transcriptions.delete(it.id) } }
        waitFor("empty screen") { live.text.value.isEmpty }
        runBlocking { assertTrue(live.begin(LiveSource.MICROPHONE)) }
        assertTrue(live.text.value.isEmpty)
        runBlocking { live.end() }
        assertTrue(runBlocking { texts() }.isEmpty())
    }

    @Test fun clearKeepsBothConversationsInHistoryAndRepliesAreSaved() {
        runBlocking { live.addTyped("Please speak slowly"); assertTrue(live.begin(LiveSource.MICROPHONE)) }
        say()
        assertTrue(live.text.value.plain().startsWith("Please speak slowly"))
        runBlocking { live.clear() }
        waitFor("empty screen") { live.text.value.isEmpty }
        live.deaf = true
        say0()
        assertTrue("does not hear its own voice", live.text.value.isEmpty)
        live.deaf = false
        say()
        runBlocking { live.addTyped("Thank you") }
        waitFor("reply") { live.text.value.plain().endsWith("Thank you") }
        runBlocking { live.end() }
        val saved = runBlocking { texts() }
        println("AFTER CLEAR: $saved")
        assertEquals(2, saved.size)
        saved.forEach { assertTrue("also the sentence that was still open: $it", it.contains("what you can do for your country")) }
        assertEquals(1, saved.count { it.startsWith("Please speak slowly") && !it.contains("Thank you") })
        assertEquals(1, saved.count { it.endsWith("Thank you") && !it.contains("slowly") })
        assertFalse(live.text.value.isEmpty)
    }

    private fun play(x: FloatArray, seconds: Int) {
        waitFor("ready") { live.text.value.ready }
        for (i in 0 until minOf(x.size, seconds * 16_000) step 1600) { while (live.waitingMs > 1000) Thread.sleep(5); live.feed(x.copyOfRange(i, minOf(i + 1600, x.size))); Thread.sleep(8) }
        repeat(25) { live.feed(FloatArray(1600)); Thread.sleep(8) }
    }

    @Test fun somebodyWithoutANameIsRecognisedAndNamedLater() {
        // softly recorded, and short: played louder and more than once
        val other = wav("fleurs_nl.wav").let { w -> FloatArray(w.size) { w[it] * 30 } }
        runBlocking { c.settings.update { it.copy(myLanguages = listOf("nl")) }; assertTrue(live.begin(LiveSource.MICROPHONE)) }
        play(other, 30)
        play(other, 30)
        play(other, 30)
        waitFor("a voice") { live.text.value.paragraphs.any { it.speaker == 1 } }
        runBlocking { live.end() }
        val kept = runBlocking { c.voices.list() }.single()
        assertEquals(false to "Voice ${kept.id}", kept.named to kept.name)
        assertEquals(runBlocking { history() }.single().title, kept.about.heardIn)
        assertTrue("its own conversation shows a number", live.text.value.names.isEmpty())

        runBlocking { live.clear(); assertTrue(live.begin(LiveSource.MICROPHONE)) }
        play(other, 30)
        waitFor("the voice is recognised") { live.text.value.names == mapOf(1 to kept.name) }
        runBlocking { live.end() }
        assertEquals(kept.name, runBlocking { history() }.maxByOrNull { it.id }!!.speakerName(1))
        assertEquals(2, runBlocking { c.voices.list() }.single().about.conversations)
        // the name also goes to the saved text, without touching what was typed there by hand
        runBlocking { live.renameKnown(kept.id, "Els") }
        waitFor("name on screen") { live.text.value.names == mapOf(1 to "Els") }
        assertEquals("Els", runBlocking { history() }.maxByOrNull { it.id }!!.speakerName(1))

        // not this person after all: the register remembers that too
        runBlocking { live.nameSpeaker(1, "", remember = true) }
        assertTrue(live.text.value.names.isEmpty())
        assertEquals(1, runBlocking { c.voices.list() }.single().not.size)
        runBlocking { c.settings.update { it.copy(keepVoices = false) }; live.clear(); assertTrue(live.begin(LiveSource.MICROPHONE)) }
        play(other, 30)
        runBlocking { live.end() }
        assertTrue("not called Els again", live.text.value.names.isEmpty())
        assertEquals("and not kept, because that is switched off", 1, runBlocking { c.voices.list() }.size)
    }

    @Test fun namedVoicesAreRecognisedInTheNextConversation() {
        val other = wav("fleurs_nl.wav")
        runBlocking { c.settings.update { it.copy(myLanguages = listOf("en")) }; assertTrue(live.begin(LiveSource.MICROPHONE)) }
        play(jfk, 11)
        play(other, 30)
        waitFor("two voices") { live.text.value.paragraphs.mapNotNull { it.speaker }.distinct().size == 2 }
        runBlocking { live.nameSpeaker(1, " Jack ", remember = true) }
        waitFor("name on screen") { live.text.value.names == mapOf(1 to "Jack") }
        runBlocking { live.addTyped("Hello"); live.end() }
        println("FIRST: ${live.text.value.plain()}")
        val first = runBlocking { history() }.single()
        assertEquals("Me", first.speakerName(com.offlinetranscriber.data.TranscriptionRepository.TYPED_SPEAKER))
        assertEquals("Jack", first.speakerName(1))
        val doc = runBlocking { c.transcriptions.exportDocument(first.id) }
        assertEquals(listOf("Jack", "Speaker 2", "Me"), doc.segments.map { it.speaker }.distinct())
        // naming after the stop changes the saved text too
        runBlocking { live.nameSpeaker(2, "Els", remember = false) }
        assertEquals("Els", runBlocking { history() }.single().speakerName(2))

        runBlocking { live.clear(); assertTrue(live.begin(LiveSource.MICROPHONE)) }
        play(other, 30)
        play(jfk, 11)
        play(FloatArray(16_000 * 6), 6)   // the microphone goes on
        waitFor("Jack is recognised") { live.text.value.names.values.toList() == listOf("Jack") }
        runBlocking { live.end() }
        println("SECOND: ${live.text.value.plain()}")
        assertEquals("numbers start again, and Els was not to be remembered", 2, live.text.value.names.keys.single())
        assertEquals("Jack", runBlocking { history() }.maxByOrNull { it.id }!!.speakerName(2))

        val anna = runBlocking { c.voices.list() }
        assertEquals("both conversations count, and too little of Els was heard to keep", listOf(true to 2), anna.map { it.named to it.about.conversations })
        runBlocking { c.voices.list().forEach { c.voices.forget(it.id) } }
        waitFor("forgotten on screen") { live.knownAs(2) == null && live.knownAs(1) == null }
        // the same person under two numbers
        runBlocking { live.sameSpeaker(2, 1) }
        assertEquals(1, live.text.value.paragraphs.mapNotNull { it.speaker }.distinct().size)
        val id = runBlocking { history() }.maxByOrNull { it.id }!!.id
        assertEquals(1, runBlocking { c.transcriptions.segmentsOf(id) }.mapNotNull { it.speaker }.distinct().size)
    }

    @Test fun withoutSpeakers() {
        runBlocking { c.settings.update { it.copy(liveSpeakers = false) }; assertTrue(live.begin(LiveSource.MICROPHONE)) }
        say()
        runBlocking { live.end() }
        assertTrue(live.text.value.paragraphs.all { it.speaker == null })
    }

    private fun say0() { for (i in jfk.indices step 1600) live.feed(jfk.copyOfRange(i, minOf(i + 1600, jfk.size))); Thread.sleep(300) }

    private val app get() = ApplicationProvider.getApplicationContext<OfflineTranscriberApp>()
    private fun idle() = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    private fun mics() = Thread.getAllStackTraces().keys.count { it.name == "mic-capture" && it.isAlive }
    private fun alerts() = org.robolectric.Shadows.shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).allNotifications.map { it.extras.getString("android.title") }

    @Test fun stopsWhenNobodySpeaksAndClosesTheMicrophone() {
        var now = 1_000_000L
        live.clock = { now }; live.tickMs = 20
        var closed = 0
        runBlocking { assertTrue(live.begin(LiveSource.MICROPHONE)) }
        assertTrue(live.attach { closed++ })
        say()
        Thread.sleep(200)
        now += 9 * 60_000
        Thread.sleep(300)
        assertEquals("still listening after nine minutes", LiveSource.MICROPHONE, live.source.value)
        now += 10 * 60_000   // on a busy computer the last words can be noticed only now
        waitFor("stopped") { now += 60_000; live.source.value == null }
        assertEquals(1, closed)
        assertFalse("nothing may open the microphone now", live.attach { })
        assertTrue(live.problem.value!!.contains("10 minutes"))
        assertEquals(1, runBlocking { texts() }.size)
        // opening the app again starts a new conversation
        runBlocking { assertTrue(live.begin(LiveSource.MICROPHONE, opened = true)) }
        assertTrue(live.text.value.isEmpty)
        runBlocking { live.end() }
    }

    @Test fun withoutALimitALongSilenceStartsANewConversation() {
        var now = 1_000_000L
        live.clock = { now }; live.tickMs = 20
        runBlocking { c.settings.update { it.copy(stopAfterMinutes = 0) }; assertTrue(live.begin(LiveSource.MICROPHONE)) }
        say()
        Thread.sleep(200)
        now += 31 * 60_000
        waitFor("new conversation") { now += 60_000; live.text.value.isEmpty }
        assertEquals(LiveSource.MICROPHONE, live.source.value)
        say()
        runBlocking { live.end() }
        assertEquals(2, runBlocking { texts() }.size)
    }

    @Test fun aCallIsMarkedAndDoesNotCountAsSilence() {
        var now = 1_000_000L
        live.clock = { now }; live.tickMs = 20
        runBlocking { assertTrue(live.begin(LiveSource.MICROPHONE)) }
        say()
        live.silenced(LiveController.MIC_TAKEN)
        Thread.sleep(100)   // a check for silence that began before the call must not see the new time
        now += 20 * 60_000
        Thread.sleep(300)
        assertEquals(LiveSource.MICROPHONE, live.source.value)
        live.silenced(null)
        waitFor("mark") { live.text.value.plain().contains("[No sound for 20 minutes") }
        runBlocking { live.end() }
        assertTrue(runBlocking { texts() }.single().contains("[No sound for 20 minutes"))
    }

    @Test fun silenceIsNotSavedAgainAndAgain() {
        live.tickMs = 20
        runBlocking { assertTrue(live.begin(LiveSource.MICROPHONE)) }
        say()
        repeat(40) { live.feed(FloatArray(1600)); Thread.sleep(5) }
        Thread.sleep(500)
        val at = runBlocking { history() }.single().updatedAt
        repeat(20) { live.feed(FloatArray(1600)); Thread.sleep(40) }
        assertEquals(at, runBlocking { history() }.single().updatedAt)
        runBlocking { live.end() }
    }

    @Test fun anEditInHistoryStaysWhileListening() {
        runBlocking { assertTrue(live.begin(LiveSource.MICROPHONE)) }
        say()
        runBlocking {
            live.exportDocument()
            val h = history().single()
            c.transcriptions.editSegment(c.transcriptions.segmentsOf(h.id).last().id, "MY CORRECTION")
        }
        say()
        runBlocking { live.end() }
        val t = runBlocking { texts() }.single()
        println("AFTER EDIT: $t")
        assertTrue(t, t.contains("MY CORRECTION"))
        assertEquals(t, 1, Regex("fellow Americans", RegexOption.IGNORE_CASE).findAll(t).count())
    }

    @Test fun deletingAllDataClosesTheMicrophone() {
        val s = org.robolectric.Robolectric.buildService(LiveTranscriptionService::class.java, android.content.Intent(app, LiveTranscriptionService::class.java)).create().startCommand(0, 1)
        waitFor("listening") { idle(); live.source.value != null && mics() == 1 }
        val job = Thread { runBlocking { c.deleteAllData() } }.apply { start() }
        waitFor("closed") { idle(); !job.isAlive && mics() == 0 && live.source.value == null }
        waitFor("service ended") { idle(); org.robolectric.Shadows.shadowOf(s.get()).isStoppedBySelf }
        assertFalse("the user asked for it", "VoxNote is not listening" in alerts())
    }

    @Test fun saysSoWhenListeningEndsByItself() {
        live.tickMs = 20
        var now = System.currentTimeMillis()
        live.clock = { now }
        org.robolectric.Robolectric.buildService(LiveTranscriptionService::class.java, android.content.Intent(app, LiveTranscriptionService::class.java)).create().startCommand(0, 1)
        waitFor("listening") { idle(); live.source.value != null && mics() == 1 }
        now += 11 * 60_000
        waitFor("notification") { now += 60_000; idle(); mics() == 0 && "VoxNote is not listening" in alerts() }
    }

    @Test fun saysSoWhenAndroidEndedTheApp() {
        val s = org.robolectric.Robolectric.buildService(LiveTranscriptionService::class.java).create()
        assertEquals(android.app.Service.START_NOT_STICKY, s.get().onStartCommand(null, 0, 1))
        assertTrue("VoxNote is not listening" in alerts())
    }

    @Test fun moreKeywordsThanTheRecogniserTakesAreAllUsed() {
        val lines = listOf("Americans | fellows") + (1..700).map { "Zorblat$it" }
        runBlocking {
            c.vocabulary.commit(c.vocabulary.preview(com.offlinetranscriber.vocab.KeywordImport.parseAuto(lines.joinToString("\n"), null)), null)
            c.vocabulary.save(null, "Kountry", listOf("country"), "Custom", null, null, false)   // an exact spelling, whatever the recogniser listens for
            assertTrue(live.begin(LiveSource.MICROPHONE))
        }
        assertEquals(TinyBoost.MAX_PHRASES, live.active.value.ids.size)
        waitFor("ready") { live.text.value.ready }
        for (i in jfk.indices step 1600) { live.feed(jfk.copyOfRange(i, minOf(i + 1600, jfk.size))); Thread.sleep(8) }
        runBlocking { live.end() }
        assertTrue(live.text.value.plain(), live.text.value.plain().contains("for your Kountry", ignoreCase = true))
        assertTrue(runBlocking { history() }.single().vocabularyNote!!.contains("listened for 500"))
    }
}
