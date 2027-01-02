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

    private fun say0() { for (i in jfk.indices step 1600) live.feed(jfk.copyOfRange(i, minOf(i + 1600, jfk.size))); Thread.sleep(300) }
}
