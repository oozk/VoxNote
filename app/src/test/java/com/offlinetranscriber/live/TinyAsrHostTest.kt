package com.offlinetranscriber.live

import com.offlinetranscriber.audio.WavPcmSource
import com.offlinetranscriber.engine.EngineOptions
import com.offlinetranscriber.engine.tiny.TinyAsrNative
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The real TinyASR library and models behind the real live transcriber.
 * Requires -Ptiny.lib.path and -Ptiny.models.path (see docs/TESTING.md), skipped otherwise.
 */
class TinyAsrHostTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var runtime: TinyAsrRuntime

    @Before fun setUp() {
        val lib = System.getProperty("tiny.lib.path")
        val models = System.getProperty("tiny.models.path")
        assumeTrue(lib != null && models != null)
        TinyAsrNative.loadFrom(lib!!)
        runtime = TinyAsrRuntime(TinyPackStore(tmp.newFolder(), { File(models!!).list()!!.toList() }, { File(models, it).inputStream() }))
    }

    private fun clip(name: String) = WavPcmSource(File(javaClass.classLoader!!.getResource(name)!!.toURI())).use { it.read(0, it.sampleCount.toInt()) }

    private fun transcriber(languages: List<String>, phrases: List<String> = emptyList()) =
        LiveTranscriber(TinyLiveBackend(runtime, phrases, 1.3f, false), languages.first(), languages).start()

    /** 100 ms pieces as from the microphone; returns the partial texts seen on the way. */
    private fun LiveTranscriber.play(audio: FloatArray): List<String> {
        val seen = LinkedHashSet<String>()
        while (!text.value.ready) Thread.sleep(5)
        for (i in audio.indices step 1600) {
            feed(audio.copyOfRange(i, minOf(i + 1600, audio.size)))
            Thread.sleep(15)
            seen.add(text.value.partial)
        }
        return seen.filter { it.isNotEmpty() }
    }
    private fun LiveTranscriber.end(): LiveText { finish(); join(60_000); return text.value.also { assertEquals(null, it.error) } }

    @Test fun englishAppearsWhileSpeaking() {
        val t = transcriber(listOf("en"))
        val partials = t.play(clip("jfk.wav"))
        val text = t.end().plain()
        println("LIVE en: $text (${partials.size} partial updates)")
        assertTrue("text should grow while speaking: $partials", partials.size >= 4)
        assertTrue(text, text.lowercase().contains("ask not what your country can do for you"))
    }

    @Test fun conversationInTwoLanguages() {
        val t = transcriber(listOf("en", "nl", "fr"))
        t.play(clip("jfk.wav") + FloatArray(32_000) + clip("fleurs_nl.wav") + FloatArray(32_000) + clip("jfk.wav") + FloatArray(16_000))
        val r = t.end()
        r.paragraphs.forEach { println("LIVE ${it.language} ${it.startMs}: ${it.text}") }
        assertEquals(listOf("en", "nl", "en"), r.paragraphs.map { it.language }.fold(emptyList<String>()) { a, l -> if (a.lastOrNull() == l) a else a + l })
        assertTrue(r.plain().lowercase().contains("kunstwerken"))
        assertEquals(2, Regex("your country can do for you").findAll(r.plain().lowercase()).count())
    }

    @Test fun wordsAddedWhileListeningAreUsed() {
        // an invented spelling: only the word list can make the recogniser write it
        val b = TinyLiveBackend(runtime, emptyList(), 3f, false)
        val t = LiveTranscriber(b, "en", listOf("en")).start()
        t.play(clip("jfk.wav") + FloatArray(32_000))
        while (t.waitingMs > 0) Thread.sleep(5)
        b.setPhrases(listOf("Amerikans"))
        t.play(clip("jfk.wav"))
        val text = t.end().plain()
        println("LIVE added word: $text")
        assertTrue(text, text.contains("fellow Americans") && text.contains("Amerikans"))
    }

    @Test fun audioFilesAndDictation() {
        val e = TinyAsrEngine(runtime, listOf("en", "nl"))
        val nl = e.transcribe(clip("fleurs_nl.wav"), EngineOptions(language = "auto"))
        println("FILE ${nl.detectedLanguage}: ${nl.segments.joinToString(" | ") { it.text }}")
        assertEquals("nl", nl.detectedLanguage)
        val en = e.transcribe(clip("jfk.wav"), EngineOptions(language = "en-US", boostTerms = listOf("Kennedy"), boostStrength = 1.5f))
        assertTrue(en.segments.joinToString(" ") { it.text }.lowercase().contains("fellow americans"))
        en.segments.zipWithNext().forEach { (a, b) -> assertTrue(a.endMs <= b.startMs + 50) }
        try { e.transcribe(clip("jfk.wav"), EngineOptions(language = "ja")); fail("Japanese is not bundled") } catch (x: Exception) { assertTrue(x.message!!.contains("Japanese")) }
    }

    @Test fun importsLanguagePacks() {
        val models = File(System.getProperty("tiny.models.path")!!)
        val store = TinyPackStore(tmp.newFolder(), { listOf("silero_vad.onnx.gzip", "tinylid.bin.gzip") }, { File(models, it).inputStream() })
        assertEquals(null, store.resolve("tr"))
        val p = store.import("tr-az.tzf (1).gz", File(models, "tr-az.tzf.gzip").inputStream())
        assertEquals(listOf("tr", "az"), p.languages)
        assertEquals("tr", store.resolve("tr-TR"))
        TinyAsrRuntime(store).acquire("tr").close()
        try { store.import("x.tzf.gz", "not a model".byteInputStream()); fail() } catch (_: IllegalArgumentException) {}
        assertEquals(1, store.installed().size)
        store.remove("tr-az")
        assertTrue(store.languages().isEmpty())
    }
}
