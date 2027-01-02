package com.offlinetranscriber.live

import com.offlinetranscriber.audio.WavPcmSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import kotlin.random.Random

internal fun voiceEncoder(): VoiceEncoder {
    val b = File("src/main/assets/speakers/campplus.onnx").readBytes()
    return CamPlusEncoder(ByteBuffer.allocateDirect(b.size).apply { put(b); rewind() })
}

internal fun splitter(): SpeechSplitter {
    val b = File("src/main/assets/speakers/segmentation.onnx").readBytes()
    return PyannoteSplitter(ByteBuffer.allocateDirect(b.size).apply { put(b); rewind() })
}

internal fun wav(name: String): FloatArray =
    WavPcmSource(File(Voices::class.java.classLoader!!.getResource(name)!!.toURI())).use { it.read(0, it.sampleCount.toInt()) }

/** Telling voices apart: the voice model, grouping, dividing words, and the live text that comes out. */
class SpeakersTest {
    private val random = Random(1)
    private fun direction() = FloatArray(64) { random.nextDouble(-1.0, 1.0).toFloat() }.unit()
    private fun near(v: FloatArray, noise: Float = 0.5f): FloatArray { val d = direction(); return FloatArray(64) { v[it] + noise * d[it] }.unit() }
    private fun Voices.hear(at: Double, v: FloatArray, got: MutableList<Int?>) { val i = got.size; got.add(null); add(at, v, v) { got[i] = it } }

    @Test fun voiceModelMatchesTheReference() {
        // first numbers of the same second and a half in the original Python pipeline (kaldi-native-fbank, onnxruntime)
        val jfk = wav("jfk.wav")
        voiceEncoder().use { e ->
            val p = e.print(jfk.copyOfRange(8000, 32000))
            assertEquals(192, p.size)
            REFERENCE.forEachIndexed { i, v -> assertEquals("number $i", v, p[i], 0.002f) }
            val later = e.print(jfk.copyOfRange(56000, 80000))
            val other = e.print(wav("fleurs_nl.wav").let { it.copyOfRange(32000, 56000) })
            println("LIKENESS same person ${dot(p, later)}, other person ${dot(p, other)}")
            assertTrue(dot(p, later) > dot(p, other) + 0.2f)
        }
    }

    @Test fun numbersVoicesInTheOrderTheySpeak() {
        val v = Voices()
        val a = direction(); val b = direction()
        val got = ArrayList<Int?>()
        repeat(5) { v.hear(it * 0.75, near(a), got) }
        repeat(5) { v.hear(5 + it * 0.75, near(b), got) }
        repeat(3) { v.hear(10 + it * 0.75, near(a), got) }
        assertEquals(List(5) { 1 } + List(5) { 2 } + List(3) { 1 }, got)   // also the first ones, in hindsight
        v.clear()
        val again = ArrayList<Int?>()
        repeat(3) { v.hear(it * 0.75, near(b), again) }
        assertEquals(listOf(1, 1, 1), again)
    }

    @Test fun oneOddSoundIsNotAPerson() {
        val v = Voices()
        val a = direction()
        val got = ArrayList<Int?>()
        repeat(4) { v.hear(it * 0.75, near(a), got) }
        repeat(2) { v.hear(3 + it * 0.75, direction(), got) }
        assertEquals(listOf(1), v.ids())
        assertEquals(1, got.last())
    }

    @Test fun recognisesSavedVoicesAndLeavesTheUsersChoiceAlone() {
        val a = direction(); val b = direction()
        val anna = KnownVoice(7, "Anna", listOf(near(a, 0.3f)))
        val v = Voices(listOf(anna))
        val got = ArrayList<Int?>()
        repeat(4) { v.hear(it * 0.75, near(b), got) }
        repeat(4) { v.hear(3 + it * 0.75, near(a), got) }
        assertEquals(mapOf(2 to "Anna"), v.names())
        v.name(2, null)
        repeat(4) { v.hear(6 + it * 0.75, near(a), got) }
        assertTrue("a name that was taken away stays away", v.names().isEmpty())
        v.setKnown(emptyList())
        v.name(1, "Ben")
        v.same(2, 1)
        assertEquals(1, v.resolve(2))
        assertEquals(mapOf(1 to "Ben"), v.names())
        v.hear(10.0, near(a), got)
        assertEquals(1, got.last())
    }

    @Test fun aLikelyNameHasAQuestionMarkUntilTheUserConfirmsIt() {
        val a = direction()
        // about 0.64 alike: likely, not sure
        val other = direction().let { o -> val along = dot(o, a); FloatArray(a.size) { o[it] - along * a[it] }.unit() }
        val anna = KnownVoice(7, "Anna", listOf(FloatArray(a.size) { 0.64f * a[it] + 0.768f * other[it] }.unit()))
        val v = Voices(listOf(anna))
        repeat(8) { v.add(it.toDouble(), a, a) { } }
        assertEquals(mapOf(1 to "Anna"), v.names())
        assertEquals(setOf(1), v.doubtful())
        assertEquals("Anna?", LiveText(names = v.names(), doubtful = v.doubtful()).nameOf(1))
        v.name(1, "Anna", 7)
        assertTrue(v.doubtful().isEmpty())
    }

    @Test fun aSavedVoiceLearnsFromNewOccasions() {
        val a = direction(); val b = direction()
        val k = KnownVoice(1, "Anna", listOf(a)).learn(b)
        assertEquals(2, k.prints.size)
        assertTrue(k.likeness(b) > 0.99f && k.likeness(a) > 0.99f)
        assertEquals(2, k.learn(near(a, 0.2f)).prints.size)
        assertEquals(KnownVoice.MAX_PRINTS, (1..10).fold(k) { x, _ -> x.learn(direction()) }.prints.size)
    }

    private fun words(vararg s: Pair<String, Int?>) = s.mapIndexed { i, (t, who) -> SpeakerTurns.Word(i * 6400L, i * 6400L + 5600, t.endsWith("."), who) }

    @Test fun changesOfSpeakerMoveToTheEndOfASentence() {
        val t = SpeakerTurns.split(words("How" to null, "are" to 1, "you" to 1, "today." to 2, "I" to 2, "am" to 2, "very" to 2, "fine." to 2))
        assertEquals(listOf(SpeakerTurns.Turn(0, 4, 1), SpeakerTurns.Turn(4, 8, 2)), t)
        val late = SpeakerTurns.split(words("How" to 1, "are" to 1, "you" to 1, "today." to 1, "I" to 1, "am" to 2, "very" to 2, "fine." to 2))
        assertEquals(t, late)
    }

    @Test fun aWordOrTwoWithinASentenceIsIgnoredButAShortAnswerIsKept() {
        assertEquals(1, SpeakerTurns.split(words("I" to 1, "really" to 1, "do" to 1, "not" to 2, "think" to 1, "so" to 1, "at" to 1, "all." to 1)).size)
        val answer = SpeakerTurns.split(words("Shall" to 1, "we" to 1, "go." to 1, "Yes." to 2, "Then" to 1, "come" to 1, "along" to 1, "now." to 1))
        assertEquals(listOf(1, 2, 1), answer.map { it.speaker })
        assertEquals(1, SpeakerTurns.split(words("Nobody" to null, "knows." to null)).size)
        assertNull(SpeakerTurns.split(words("Nobody" to null)).single().speaker)
    }

    // ---- with the live text ----

    /** Each second of sound is a word; its value is the word and the person: 11 is person 1. 9 ends the sentence. */
    private class Words : LiveBackend {
        override fun detect(pcm: FloatArray, candidates: List<String>) = Detection(0f, null, 0f)
        override fun open(language: String) = object : LiveBackend.Session {
            private val buf = ArrayList<Float>()
            private val open = ArrayList<LiveWord>()
            private var second = 0
            override fun push(pcm: FloatArray): List<LiveEvent> = buildList {
                buf.addAll(pcm.toList())
                while (buf.size >= 16_000) {
                    val v = buf[8000].toInt()
                    repeat(16_000) { buf.removeAt(buf.lastIndex) }
                    if (v == 9) { if (open.isNotEmpty()) add(LiveEvent.Commit(open.toList())); open.clear() }
                    else if (v > 0) { open.add(LiveWord("w$v${if (v % 10 == 9) "." else ""}", second + 0.02, second + 0.98)); add(LiveEvent.Partial(open.toList())) }
                    second++
                }
            }
            override fun finish() = if (open.isEmpty()) emptyList() else listOf(LiveEvent.Commit(open.toList()))
            override fun close() {}
        }
    }
    /** Somebody who speaks through person 1 has 100 added: 211 is person 1 with person 2. */
    private val people = List(5) { direction() }
    /** Hears who speaks as the splitter model does: up to three people, numbered in every chunk anew. */
    private class Splits : SpeechSplitter {
        override fun split(pcm: FloatArray): ByteArray {
            val seen = ArrayList<Int>()
            fun bit(p: Int) = if (p == 0) 0 else { if (p !in seen) seen.add(p); 1 shl seen.indexOf(p) }
            return ByteArray(Chunk.CELLS) { c -> val v = pcm[c * Chunk.CELL + Chunk.CELL / 2].toInt(); (bit(v / 10 % 10) or bit(v / 100) or if (v >= 100) Chunk.BOTH else 0).toByte() }
        }
    }
    private fun tracker(voices: Voices, splits: Boolean = false) = SpeakerTracker(voices, { object : VoiceEncoder {
        override fun print(pcm: FloatArray): FloatArray {
            val sum = FloatArray(64)
            for (x in pcm) { val p = x.toInt() / 10 % 10; if (p > 0) for (i in sum.indices) sum[i] += people[p][i] }
            return sum.unit()
        }
    } }, if (splits) ({ Splits() }) else null)
    private fun LiveTranscriber.say(vararg v: Int) = apply { v.forEach { feed(FloatArray(16_000) { _ -> it.toFloat() }); Thread.sleep(30) } }
    private fun LiveTranscriber.end(): LiveText { finish(); join(10_000); return text.value }

    @Test fun liveTextIsSplitWhenSomeoneElseTalks() {
        val voices = Voices()
        val t = LiveTranscriber(Words(), "en", listOf("en"), speakers = tracker(voices)).start()
            .say(11, 12, 13, 14, 19, 21, 22, 23, 24, 29, 9, 11, 12, 13, 19, 9)
        val r = t.end()
        assertEquals(listOf("w11 w12 w13 w14 w19.", "w21 w22 w23 w24 w29.", "w11 w12 w13 w19."), r.paragraphs.map { it.text })
        assertEquals(listOf(1, 2, 1), r.paragraphs.map { it.speaker })
        assertEquals(listOf(20L, 5020L, 11020L), r.paragraphs.map { it.startMs })
        assertTrue(r.plain(), r.plain().startsWith("Speaker 1: w11") && r.plain().contains("\n\nSpeaker 2: w21"))

        // naming and joining also work after stopping, and when listening goes on
        voices.name(2, "Ben")
        t.speakersChanged()
        assertTrue(t.text.value.plain().contains("\n\nBen: w21"))
        val more = LiveTranscriber(Words(), "en", listOf("en"), initial = t.text.value.paragraphs, speakers = tracker(voices)).start().say(21, 22, 23, 29, 9, 31, 32, 33, 34, 9).end()
        assertEquals(listOf(1, 2, 1, 2, 3), more.paragraphs.map { it.speaker })
        assertEquals("Ben", more.names[2])
    }

    @Test fun joiningVoicesAndClearing() {
        val voices = Voices()
        val t = LiveTranscriber(Words(), "en", listOf("en"), speakers = tracker(voices)).start().say(11, 12, 13, 19, 9, 21, 22, 23, 29, 9)
        val end = System.currentTimeMillis() + 5000
        while (t.text.value.paragraphs.lastOrNull()?.speaker != 2) { assertTrue(t.text.value.toString(), System.currentTimeMillis() < end); Thread.sleep(10) }
        voices.same(2, 1)
        t.speakersChanged()
        t.say(0, 0)
        assertEquals(listOf(1), t.text.value.paragraphs.mapNotNull { it.speaker }.distinct())
        t.clear()
        val r = t.say(31, 32, 33, 34, 9).end()
        assertEquals("numbers start again", listOf(1), r.paragraphs.map { it.speaker })
        assertTrue("one voice without a name needs no label in a copy", r.plain().startsWith("w31"))
    }

    // ---- the second look ----

    @Test fun splitterMatchesTheReference() {
        // two people one after the other, the second starting at 5 s; then both at once
        val a = wav("jfk.wav"); val b = wav("fleurs_nl.wav")
        splitter().use { s ->
            val turns = s.split(FloatArray(Chunk.SIZE) { if (it < 80_000) a[it] else b[it - 48_000] })
            fun most(r: IntRange) = r.map { turns[it].toInt() and 7 }.filter { it != 0 }.groupingBy { it }.eachCount().maxByOrNull { it.value }!!.key
            assertTrue(most(10..95) != most(105..190))
            assertTrue("one at a time", turns.count { it.toInt() and Chunk.BOTH != 0 } < 10)
            // the second recording is much softer
            val both = s.split(FloatArray(Chunk.SIZE) { a[it] + 45 * b[it + 16_000] })
            println("BOTH AT ONCE in ${both.count { it.toInt() and Chunk.BOTH != 0 }} of 200 cells")
            assertTrue(both.count { it.toInt() and Chunk.BOTH != 0 } > 30)
            assertEquals("silence", 0, s.split(FloatArray(Chunk.SIZE)).count { it.toInt() != 0 })
        }
    }

    @Test fun theSecondLookPutsOneVoiceInOneGroup() {
        val look = SecondLook()
        val a = direction(); val b = direction()
        fun part(bit: Int, v: FloatArray, s: Float = 3f) = Chunk.Part(bit, s, near(v, 0.6f))
        // the numbers within a chunk say nothing: the second person is number one in every other chunk
        repeat(12) { i -> look.add(Chunk(i * Chunk.STEP, ByteArray(Chunk.CELLS), if (i % 2 == 0) listOf(part(1, a), part(2, b)) else listOf(part(1, b), part(2, a)))) }
        look.add(Chunk(12 * Chunk.STEP, ByteArray(Chunk.CELLS), listOf(part(1, direction(), 0.5f))))
        val g = look.look()
        assertEquals(2, g.size)
        val first = look.chunks[0].parts.map { it.group }
        look.chunks.take(12).forEachIndexed { i, c -> assertEquals(if (i % 2 == 0) first else first.reversed(), c.parts.map { it.group }) }
        assertEquals(18f, g[0].seconds, 0.1f)
        assertTrue(dot(g[first[0]].centre, a) > 0.9f)
        // hours of talk stay cheap and keep their groups
        repeat(900) { i -> look.add(Chunk((13 + i) * Chunk.STEP, ByteArray(Chunk.CELLS), listOf(part(1, a), part(2, b)))) }
        val t = System.nanoTime()
        assertEquals(2, look.look().size)
        assertEquals(2, look.look().size)
        println("SECOND LOOK at 75 minutes: ${(System.nanoTime() - t) / 2_000_000} ms")
    }

    @Test fun regroupingKeepsNumbersAndNames() {
        val v = Voices(listOf(KnownVoice(7, "Anna", listOf(direction()))))
        val a = direction(); val b = direction()
        val got = ArrayList<Int?>()
        repeat(4) { v.hear(it * 0.75, near(a), got) }
        repeat(4) { v.hear(3 + it * 0.75, near(b), got) }
        v.name(2, "Ben")
        // the same two, the other way round, and a third who was taken for 1
        val c = direction()
        val ids = v.regroup(listOf(SecondLook.Group(b, 30f), SecondLook.Group(a, 20f), SecondLook.Group(c, 10f)), listOf(mapOf(2 to 20f, 1 to 2f), mapOf(1 to 18f), mapOf(1 to 9f)), emptySet())
        assertEquals(listOf(2, 1, 3), ids.toList())
        assertEquals(mapOf(2 to "Ben"), v.names())
        // one and three turn out to be one person: the number that is gone leads to the other
        v.regroup(listOf(SecondLook.Group(b, 30f), SecondLook.Group(a, 30f)), listOf(mapOf(2 to 20f), mapOf(1 to 20f, 3 to 9f)), emptySet())
        assertEquals(1, v.resolve(3))
        assertEquals(listOf(1, 2), v.ids())
        // the user said that two voices are one person, so they stay one
        v.same(2, 1)
        assertEquals(listOf(1, 1), v.regroup(listOf(SecondLook.Group(b, 30f), SecondLook.Group(a, 30f)), listOf(mapOf(1 to 20f), mapOf(1 to 20f)), emptySet()).toList())
        assertEquals(mapOf(1 to "Ben"), v.names())
    }

    @Test fun peopleTalkingAtOnceAreMarked() {
        val voices = Voices()
        val t = LiveTranscriber(Words(), "en", listOf("en"), speakers = tracker(voices, splits = true)).start()
            .say(11, 12, 13, 14, 19, 9, 21, 22, 23, 24, 29, 9, 11, 12, 13, 14, 19, 9, 21, 22, 23, 24, 29, 9, 211, 212, 213, 214, 219, 9, 11, 12, 13, 14, 19, 9)
        val r = t.end()
        assertEquals(r.toString(), listOf(1, 2, 1, 2, 1, 1), r.paragraphs.map { it.speaker })
        assertEquals(listOf(null, null, null, null, 2, null), r.paragraphs.map { it.also })
        voices.name(1, "Anna")
        t.speakersChanged()
        assertTrue(t.text.value.plain(), t.text.value.plain().contains("\n\nAnna and Speaker 2 at once: w"))
        assertTrue(t.text.value.plain().contains("\n\nAnna: w11"))
    }

    @Test fun overlapOfAWordOrTwoIsNotMarked() {
        fun w(vararg also: Int?) = also.mapIndexed { i, a -> SpeakerTurns.Word(i * 6400L, i * 6400L + 5600, i == also.lastIndex, 1, a) }
        assertEquals(listOf(SpeakerTurns.Turn(0, 6, 1)), SpeakerTurns.split(w(null, null, 2, 2, null, null)))
        assertEquals(listOf(SpeakerTurns.Turn(0, 2, 1), SpeakerTurns.Turn(2, 6, 1, 2), SpeakerTurns.Turn(6, 8, 1)), SpeakerTurns.split(w(null, null, 2, 2, null, 2, null, null)))
    }

    @Test fun aFailingSplitterLeavesNamesAlone() {
        val t = SpeakerTracker(Voices(), { object : VoiceEncoder { override fun print(pcm: FloatArray) = people[1] } }, { error("no memory") })
        val r = LiveTranscriber(Words(), "en", listOf("en"), speakers = t).start().say(11, 12, 13, 14, 15, 16, 17, 18, 19, 9, 11, 12, 19, 9).end()
        assertEquals(listOf(1), r.paragraphs.mapNotNull { it.speaker }.distinct())
    }

    @Test fun aFailingVoiceModelLeavesTheTextAlone() {
        val r = LiveTranscriber(Words(), "en", listOf("en"), speakers = SpeakerTracker(Voices(), { error("no memory") })).start().say(11, 12, 19, 9).end()
        assertEquals("w11 w12 w19.", r.plain())
        assertNull(r.error)
    }

    private companion object { val REFERENCE = floatArrayOf(-0.03296f, 0.01761f, -0.01887f, 0.06262f, -0.10231f, -0.10501f, -0.06075f, 0.04815f) }
}
