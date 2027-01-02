package com.offlinetranscriber.live

import com.offlinetranscriber.data.AppSettings
import com.offlinetranscriber.vocab.ReplacementRule
import com.offlinetranscriber.vocab.VocabTerm
import com.offlinetranscriber.vocab.WordReplacer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/**
 * A scripted recogniser: each second of audio is one word named after its sample value, the sample value 9
 * is silence that ends the sentence. Everything spoken is "really" in [spoken].
 */
private class FakeBackend(private val spoken: () -> String, private val probability: Float = 0.95f) : LiveBackend {
    val opened: MutableList<String> = Collections.synchronizedList(ArrayList())
    @Volatile var gate = Object()
    @Volatile var blocked = false
    var failAfter = Int.MAX_VALUE

    override fun detect(pcm: FloatArray, candidates: List<String>): Detection {
        val speech = pcm.count { it != 9f && it != 0f } / 16_000f
        return Detection(speech, spoken().takeIf { speech >= 0.5f && it in candidates }, probability)
    }

    override fun open(language: String): LiveBackend.Session {
        opened.add(language)
        return object : LiveBackend.Session {
            private val buf = ArrayList<Float>()
            private var second = 0
            private val open = ArrayList<LiveWord>()
            override fun push(pcm: FloatArray): List<LiveEvent> {
                synchronized(gate) { while (blocked) (gate as Object).wait() }
                buf.addAll(pcm.toList())
                val ev = ArrayList<LiveEvent>()
                while (buf.size >= 16_000) {
                    val v = buf[8000].toInt()
                    repeat(16_000) { buf.removeAt(buf.lastIndex) }
                    if (second >= failAfter) throw IllegalStateException("out of memory")
                    when (v) {
                        0 -> Unit
                        9 -> if (open.isNotEmpty()) {
                            ev.add(LiveEvent.Pause(true))
                            ev.add(LiveEvent.Commit(open.dropLast(1) + open.last().copy(text = open.last().text + ".")))
                            open.clear()
                        }
                        else -> { open.add(LiveWord("$language$v", second + 0.1, second + 0.9)); ev.add(LiveEvent.Partial(open.toList())) }
                    }
                    second++
                }
                return ev
            }
            override fun finish(): List<LiveEvent> = if (open.isEmpty()) emptyList() else listOf(LiveEvent.Commit(open.toList()))
            override fun close() {}
        }
    }
}

class LiveTranscriberTest {
    private fun sec(v: Int) = FloatArray(16_000) { v.toFloat() }
    private fun LiveTranscriber.say(vararg v: Int) = apply { v.forEach { feed(sec(it)) } }
    private fun LiveTranscriber.end(): LiveText { finish(); join(10_000); return text.value }
    private fun waitFor(what: String, f: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!f()) { assertTrue("timed out: $what", System.currentTimeMillis() < end); Thread.sleep(5) }
    }

    @Test fun wordsAppearWhileSpeakingAndBecomeFinal() {
        val t = LiveTranscriber(FakeBackend({ "en" }), "en", listOf("en")).start().say(1, 2)
        waitFor("partial text") { t.text.value.partial == "en1 en2" }
        assertTrue(t.text.value.paragraphs.isEmpty())
        t.say(9)
        waitFor("final text") { t.text.value.paragraphs.singleOrNull()?.text == "en1 en2." }
        assertEquals("", t.text.value.partial)
        val r = t.say(3).end()   // cut off mid-sentence: still kept
        assertEquals("en1 en2. en3", r.paragraphs.single().text)
        assertEquals(100L, r.paragraphs.single().startMs)
        assertEquals(3900L, r.paragraphs.single().endMs)
    }

    @Test fun openWordsContinueTheParagraph() {
        val t = LiveTranscriber(FakeBackend({ "en" }), "en", listOf("en")).start().say(1, 9, 2)
        waitFor("continued text") { t.text.value.partial == "en2" }
        assertTrue(t.text.value.partialContinues)
        assertEquals("en1. en2", t.text.value.plain())
        t.say(9, 0, 0, 0, 3)
        waitFor("new paragraph") { t.text.value.partial == "en3" }
        assertEquals("en1. en2.\n\nen3", t.text.value.plain())
        t.end()
    }

    @Test fun longPauseStartsParagraph() {
        val r = LiveTranscriber(FakeBackend({ "en" }), "en", listOf("en")).start().say(1, 9, 2, 9, 0, 0, 0, 3, 9).end()
        assertEquals(listOf("en1. en2.", "en3."), r.paragraphs.map { it.text })
    }

    @Test fun wrongLanguageIsTakenBackAndTranscribedAgain() {
        val b = FakeBackend({ "nl" })
        val r = LiveTranscriber(b, "en", listOf("en", "nl")).start().say(1, 2, 3, 9).end()
        assertEquals(listOf("nl1 nl2 nl3."), r.paragraphs.map { it.text })
        assertEquals("nl", r.language)
        assertEquals(listOf("en", "nl"), b.opened)
    }

    @Test fun conversationSwitchesLanguageBetweenSentencesWithoutLosingText() {
        var spoken = "en"
        val b = FakeBackend({ spoken })
        val t = LiveTranscriber(b, "en", listOf("en", "nl")).start().say(1, 2, 3, 9)
        waitFor("English sentence") { t.text.value.paragraphs.size == 1 }
        Thread.sleep(200)   // the language of that sentence is still being checked
        spoken = "nl"
        val r = t.say(4, 5, 6, 9, 7, 8, 9).end()
        assertEquals(listOf("en1 en2 en3.", "nl4 nl5 nl6. nl7 nl8."), r.paragraphs.map { it.text })
        assertEquals(listOf("en", "nl"), r.paragraphs.map { it.language })
        assertTrue("${r.paragraphs[1].startMs}", r.paragraphs[1].startMs in 3_900L..4_200L)   // times continue across the switch
    }

    @Test fun unsureDetectionKeepsTheLanguage() {
        val b = FakeBackend({ "nl" }, probability = 0.5f)
        val r = LiveTranscriber(b, "en", listOf("en", "nl")).start().say(1, 2, 3, 9).end()
        assertEquals("en1 en2 en3.", r.paragraphs.single().text)
        assertEquals(listOf("en"), b.opened)
    }

    @Test fun manualChangeRedoesTheCurrentSentenceOnly() {
        val t = LiveTranscriber(FakeBackend({ "en" }), "en", listOf("en")).start().say(1, 9, 2, 3)
        waitFor("open sentence") { t.text.value.partial == "en2 en3" }
        t.setLanguage("tr", listOf("tr"))
        waitFor("redone") { t.text.value.partial == "tr2 tr3" }
        assertEquals(listOf("en1.", "tr2 tr3."), t.say(9).end().paragraphs.map { it.text })
    }

    @Test fun silenceIsNotKept() {
        // ten minutes of silence, then speech in the other language: found at once, with the right time
        val t = LiveTranscriber(FakeBackend({ "nl" }), "en", listOf("en", "nl")).start()
        repeat(600) { t.say(0); if (it % 20 == 19) waitFor("keeping up") { t.waitingMs < 2000 } }
        val r = t.say(1, 2, 9).end()
        assertEquals("nl1 nl2.", r.paragraphs.single().text)
        assertEquals(600_100L, r.paragraphs.single().startMs)
    }

    @Test fun slowPhoneSkipsAudioInsteadOfFallingBehindForever() {
        val b = FakeBackend({ "en" })
        b.blocked = true
        val t = LiveTranscriber(b, "en", listOf("en")).start()
        repeat(50) { t.say(1) }
        synchronized(b.gate) { b.blocked = false; (b.gate as Object).notifyAll() }
        val r = t.end()
        assertTrue("skipped ${r.skippedMs}", r.skippedMs in 18_000..23_000)
        assertEquals("one mark where the sound is missing", 1, r.paragraphs.count { it.gap && it.text.contains("seconds missing") })
        assertEquals(0L, r.behindMs)
    }

    @Test fun continuesAConversation() {
        val first = LiveTranscriber(FakeBackend({ "en" }), "en", listOf("en")).start().say(1, 9).end()
        val r = LiveTranscriber(FakeBackend({ "en" }), "en", listOf("en"), initial = first.paragraphs).start().say(2, 9).end()
        assertEquals(listOf("en1.", "en2."), r.paragraphs.map { it.text })
        assertTrue(r.paragraphs[1].startMs >= r.paragraphs[0].endMs)
    }

    @Test fun engineFailureIsReportedAndKeepsTheText() {
        val b = FakeBackend({ "en" }).apply { failAfter = 3 }
        val t = LiveTranscriber(b, "en", listOf("en")).start().say(1, 9, 2, 3, 4)
        waitFor("error") { t.text.value.error != null }
        assertEquals("out of memory", t.text.value.error)
        assertEquals("en1.", t.text.value.paragraphs.single().text)
        t.say(5)   // ignored, no crash
        t.join(1000)
    }

    @Test fun vocabularyAppliesToLiveText() {
        val terms = listOf(VocabTerm(1, "Thermo Fisher", listOf("thermal fisher")))
        val polish = LiveController.polisher(AppSettings(), terms, WordReplacer(listOf(ReplacementRule("new line", "\\n"))))
        assertEquals("We bought it from Thermo Fisher.", polish("We, uh, bought it from thermal fisher.", "en"))
        val off = LiveController.polisher(AppSettings(autoApplyCorrections = false, removeFillers = false), terms, null)
        assertEquals("From thermal fisher.", off("From thermal fisher.", "en"))
    }

    @Test fun vocabularyCanChangeWhileListening() {
        val t = LiveTranscriber(FakeBackend({ "en" }), "en", listOf("en")).start().say(1, 9)
        waitFor("first sentence") { t.text.value.paragraphs.isNotEmpty() }
        t.polish = { s, _ -> s.replace("en2", "Thermo Fisher") }
        assertEquals("en1. Thermo Fisher.", t.say(2, 9).end().plain())
    }

    @Test fun clearStartsOverWhileListening() {
        val t = LiveTranscriber(FakeBackend({ "en" }), "en", listOf("en")).start().say(1, 9, 2)
        waitFor("half a sentence") { t.text.value.partial == "en2" }
        t.clear()
        assertTrue(t.text.value.isEmpty)   // at once
        waitFor("ready again") { t.text.value.ready }
        val r = t.say(3, 9).end()
        assertEquals(listOf("en3."), r.paragraphs.map { it.text })   // "en2" does not come back
        assertEquals(100L, r.paragraphs.single().startMs)            // and the time starts again
    }

    @Test fun clearWhileBehindDropsWhatWasSaidBefore() {
        val b = FakeBackend({ "en" }).apply { blocked = true }
        val t = LiveTranscriber(b, "en", listOf("en")).start().say(1, 2, 9)
        waitFor("busy") { t.waitingMs < 3000 }
        t.clear()
        t.say(4, 9)
        synchronized(b.gate) { b.blocked = false; (b.gate as Object).notifyAll() }
        assertEquals("en4.", t.end().plain())
    }

    @Test fun typedRepliesStayInPlaceAlsoWhenTheLanguageChanges() {
        var spoken = "en"
        val t = LiveTranscriber(FakeBackend({ spoken }), "en", listOf("en", "nl")).start().say(1, 2, 3, 9)
        waitFor("English sentence") { t.text.value.paragraphs.size == 1 }
        t.addTyped("Hello, 5 minutes please")
        waitFor("typed") { t.text.value.paragraphs.size == 2 }
        waitFor("all heard") { t.waitingMs == 0L }
        Thread.sleep(50)   // and looked at
        spoken = "nl"
        val r = t.say(4, 5, 6, 9).end()
        assertEquals(listOf("en1 en2 en3.", "Hello, 5 minutes please", "nl4 nl5 nl6."), r.paragraphs.map { it.text })
        assertEquals(listOf(false, true, false), r.paragraphs.map { it.typed })
    }

    @Test fun typedReplyShowsAtOnceOnABusyPhone() {
        val b = FakeBackend({ "en" }).apply { blocked = true }
        val t = LiveTranscriber(b, "en", listOf("en")).start().say(1, 2, 9)
        waitFor("busy") { t.waitingMs < 3000 }
        t.addTyped("Wait")
        assertEquals("Wait", t.text.value.plain())
        synchronized(b.gate) { b.blocked = false; (b.gate as Object).notifyAll() }
        val r = t.end()
        assertEquals(1, r.paragraphs.count { it.typed })
        assertTrue(r.plain(), r.plain().contains("en1") && r.plain().contains("en2"))
    }

    @Test fun nameAlert() {
        val a = NameAlert(listOf("Onur", "Jan de Wit"))
        fun p(s: String, typed: Boolean = false) = LiveParagraph(0, 1, "en", s, s, typed)
        val old = p("Onur was here.")
        assertFalse(a.heard(LiveText(listOf(old)), 0))                                  // said before
        assertFalse(a.heard(LiveText(listOf(old), "Honur and Onurs"), 10_000))          // whole words only
        assertTrue(a.heard(LiveText(listOf(old), "Hey onur"), 20_000))
        assertFalse(a.heard(LiveText(listOf(old, p("Hey Onur, come."))), 30_000))       // the same words, now final
        assertFalse(a.heard(LiveText(listOf(old, p("Hey Onur, come."), p("I am Onur", typed = true))), 40_000))
        assertTrue(a.heard(LiveText(listOf(old, p("Hey Onur, come.")), "ask Jan de Wit"), 50_000))
        assertFalse(a.heard(LiveText(listOf(old, p("Hey Onur, come.")), "ask Jan de Wit and Onur"), 51_000))   // just vibrated
    }

    @Test fun soundChoice() {
        val labels = java.io.File("src/main/assets/sounds/yamnet_labels.txt").readLines()
        val choice = SoundChoice(labels)   // all names exist in the model
        fun scores(vararg s: Pair<String, Float>) = FloatArray(521).also { a -> s.forEach { (l, v) -> a[labels.indexOf(l)] = v } }
        assertEquals("Doorbell", choice.pick(scores("Doorbell" to 0.7f, "Speech" to 0.9f)))
        assertEquals(null, choice.pick(scores("Speech" to 0.99f, "Music" to 0.3f)))
    }

    @Test fun parsesEvents() {
        val ev = LiveEvents.parse("""[{"type":"commit","words":[{"text":"Hi,","start":0.5,"end":0.9},{"text":"你","start":1,"end":1.2},{"text":"好","start":1.2,"end":1.4,"join":true}]},
            {"type":"partial","open":[{"text":"a","start":2,"end":2.1}],"tail":[{"text":"b","start":2.1,"end":2.2}]},{"type":"eou","at":3.1,"p":0.93},{"type":"new-thing"}]""")
        assertEquals(3, ev.size)
        assertEquals("Hi, 你好", LiveEvents.join((ev[0] as LiveEvent.Commit).words))
        assertEquals(listOf("a", "b"), (ev[1] as LiveEvent.Partial).words.map { it.text })
        assertTrue((ev[2] as LiveEvent.Pause).finished)
        assertTrue(LiveEvents.parse(null).isEmpty() && LiveEvents.parse("[]").isEmpty())
    }

    @Test fun boostIsLimited() {
        assertEquals(null, TinyBoost.phrases(listOf("HPLC"), TinyBoost.score(0f)))
        assertEquals(TinyBoost.MAX_PHRASES, TinyBoost.phrases(List(600) { "term $it" }, 1.3f)!!.lines().size)
        assertNotNull(TinyPackCatalogue.byName("tr-az"))
        assertEquals("Norwegian (Bokmål)", TinyLang.label("no-Bokmål"))
        assertFalse(LiveTranscriber.endsSentence("and then"))
    }
}
