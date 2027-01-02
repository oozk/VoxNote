package com.offlinetranscriber.live

import com.offlinetranscriber.audio.WavPcmSource
import com.offlinetranscriber.engine.tiny.TinyAsrNative
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ApplicationProvider
import com.offlinetranscriber.OfflineTranscriberApp
import java.io.File

/**
 * Measures on real conversations how often the right person is shown for a word: -Pspeakers.path=DIR with
 * NAME.wav (16 kHz mono) and NAME.txt ("start end person" per line, in seconds). See docs/TESTING.md.
 */
@RunWith(AndroidJUnit4::class)
@org.robolectric.annotation.Config(sdk = [33])
class SpeakerRecordingsTest {
    @Test fun rightPersonPerWord() {
        val dir = System.getProperty("speakers.path")
        val lib = System.getProperty("tiny.lib.path")
        assumeTrue(dir != null && lib != null)
        TinyAsrNative.loadFrom(lib!!)
        val app = ApplicationProvider.getApplicationContext<OfflineTranscriberApp>().container
        File(dir!!).listFiles { f -> f.extension == "wav" }!!.sorted().forEach { f ->
            val x = WavPcmSource(f).use { it.read(0, it.sampleCount.toInt()) }
            val truth = File(f.path.removeSuffix("wav") + "txt").readLines().map { it.split(' ') }.map { Triple(it[0].toDouble(), it[1].toDouble(), it[2]) }
            var busy = 0L
            val encoder = voiceEncoder()
            val timed = object : VoiceEncoder { override fun print(pcm: FloatArray): FloatArray { val t = System.nanoTime(); return encoder.print(pcm).also { busy += System.nanoTime() - t } } }
            val tracker = SpeakerTracker(Voices(), { timed }, if (System.getProperty("speakers.once") != null) null else ({
                val s = splitter()
                object : SpeechSplitter { override fun split(pcm: FloatArray): ByteArray { val n = System.nanoTime(); return s.split(pcm).also { busy += System.nanoTime() - n } } }
            }))
            val t = LiveTranscriber(TinyLiveBackend(app.tiny, emptyList(), 0f, lowCpu = true), "en", listOf("en"), speakers = tracker).start()
            for (i in x.indices step 8000) { while (t.waitingMs > 2000) Thread.sleep(5); t.feed(x.copyOfRange(i, minOf(i + 8000, x.size))) }
            t.finish(); t.join()
            val r = t.text.value
            check(r.error == null) { r.error!! }
            // spread the words of each paragraph over its time
            val count = HashMap<Pair<String, Int?>, Int>()
            for (p in r.paragraphs) { val w = p.raw.split(' '); w.indices.forEach { i ->
                val at = (p.startMs + (p.endMs - p.startMs) * (i + 0.5) / w.size) / 1000
                truth.filter { at >= it.first && at < it.second }.map { it.third }.distinct().singleOrNull()?.let { who -> count.merge(who to p.speaker, 1, Int::plus) }
            } }
            // best pairing of voices and people, greedily
            val left = count.entries.filter { it.key.second != null }.sortedByDescending { it.value }.toMutableList()
            var right = 0
            while (left.isNotEmpty()) { val b = left.removeAt(0); right += b.value; left.removeAll { it.key.first == b.key.first || it.key.second == b.key.second } }
            println("SPEAKERS ${f.name}: ${100 * right / count.values.sum().coerceAtLeast(1)} % of ${count.values.sum()} words, ${truth.map { it.third }.distinct().size} people, " +
                "${r.paragraphs.mapNotNull { it.speaker }.distinct().size} voices, ${r.paragraphs.count { it.also != null }} passages at once (heard during ${"%.1f".format((0 until x.size - 1600 step 1600).count { tracker.alsoAt(it.toLong(), it + 1600L) != null } / 10f)} s), voice models busy ${"%.1f".format(busy / 1e7 / (x.size / 16_000.0))} % of the time")
            if (System.getProperty("speakers.print") != null) println(r.plain())
        }
    }
}
