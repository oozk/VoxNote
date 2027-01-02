package com.offlinetranscriber.live

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.offlinetranscriber.OfflineTranscriberApp
import com.offlinetranscriber.data.VoiceFile
import com.offlinetranscriber.data.VoiceRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import kotlin.random.Random

/** The voice register: learning, correcting, joining, and the file that goes from one device to another. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
class RegisterTest {
    private val random = Random(5)
    private fun direction() = FloatArray(192) { random.nextDouble(-1.0, 1.0).toFloat() }.unit()
    private fun near(v: FloatArray, noise: Float): FloatArray { val d = direction(); return FloatArray(v.size) { v[it] + noise * d[it] }.unit() }
    private val register: VoiceRepository get() = ApplicationProvider.getApplicationContext<OfflineTranscriberApp>().container.voices
    private fun Voices.talk(print: FloatArray, seconds: Int) = repeat(seconds * 4 / 3) { add(it * 0.75, print, print) { } }

    @Test fun teachesOnlyWhatIsSure() {
        val a = direction(); val b = direction()
        val v = Voices(listOf(KnownVoice(3, "Anna", listOf(near(a, 0.5f)))))
        v.talk(a, 12)
        v.talk(b, 12)
        assertEquals("too little of the new voice", listOf(3L), v.lessons(true).map { it.known })
        v.learned(v.lessons(true).single(), 3)
        assertTrue("nothing twice", v.lessons(true).isEmpty())
        v.talk(b, 12)
        val l = v.lessons(true).single()
        assertEquals(null to true, l.known to l.newConversation)
        assertTrue(v.lessons(false).isEmpty())
        v.learned(l, 9)
        v.setKnown(listOf(KnownVoice(3, "Anna", listOf(a)), KnownVoice(9, "Voice 9", listOf(b), named = false)))
        assertEquals("its own conversation shows the number", mapOf(1 to "Anna"), v.names())
        v.talk(b, 15)
        assertEquals(9L to false, v.lessons(true).single().let { it.known to it.newConversation })
        // the user wants nothing kept of this voice
        v.name(2, "Ben", null, keep = false)
        assertTrue(v.lessons(true).isEmpty())
    }

    @Test fun aDoubtfulVoiceTeachesNothing() {
        val a = direction(); val x = direction()
        val along = dot(x, a)
        val away = FloatArray(a.size) { x[it] - along * a[it] }.unit()
        val v = Voices(listOf(KnownVoice(3, "Anna", listOf(FloatArray(a.size) { 0.64f * a[it] + 0.768f * away[it] }.unit()))))
        v.talk(a, 60)
        assertEquals(setOf(1), v.doubtful())
        assertTrue(v.lessons(true).isEmpty())
    }

    @Test fun aMistakeIsNotMadeTwice() {
        val anna = direction()
        val sister = near(anna, 0.9f)
        val k = KnownVoice(1, "Anna", listOf(anna))
        assertTrue(k.likeness(sister) > Voices.KNOWN)
        val wiser = k.unlearn(sister)
        assertEquals(-1f, wiser.likeness(near(sister, 0.2f)), 0f)
        assertTrue("Anna is still Anna", wiser.likeness(near(anna, 0.3f)) > 0.9f)
        // it was Anna after all
        assertTrue(wiser.learn(sister).likeness(sister) > 0.9f)
    }

    @Test fun joinsNamesAndForgets() = runBlocking {
        val r = register
        val a = direction(); val b = direction()
        val one = r.keep(a, 25, "Live 1")
        assertEquals("the same voice again is the same entry", one, r.keep(near(a, 0.2f), 30, "Live 2"))
        assertEquals("Voice $one", r.list().single().name)
        assertEquals(KnownVoice.About(55, 2, 0, 0, "Live 2"), r.list().single().about.copy(firstAt = 0, heardAt = 0))
        val anna = r.remember("Anna", b, 10)
        assertEquals("a name that is there: one person", anna, r.rename(one, "anna"))
        val v = r.list().single()
        assertEquals(listOf("Anna", 2, 65), listOf(v.name, v.prints.size, v.about.seconds))
        val two = r.keep(direction(), 25, null)
        r.tidy()
        assertEquals(2, r.list().size)
        r.tidy(System.currentTimeMillis() + 91 * 86_400_000L)
        assertEquals("only people with a name stay for good", listOf(anna), r.list().map { it.id })
        assertFalse(r.list().any { it.id == two })
    }

    @Test fun goesToAnotherDeviceInAFile() = runBlocking {
        val r = register
        val a = direction(); val b = direction(); val c = direction(); val not = direction()
        r.remember("Ayşe", a, 40, "Meeting")
        r.unlearn(r.list().single().id, not)
        r.keep(b, 30, null)
        val text = VoiceFile.write(r.list())
        assertTrue(VoiceFile.isVoiceFile(text))
        println("REGISTER FILE of ${r.list().size} people: ${text.length} bytes")

        // the same device again: nothing changes
        r.restore(VoiceFile.read(text)).let { assertEquals(0 to 0, it.added to it.completed) }
        assertEquals(2, r.list().size)
        // another device, which knows Ayşe from another microphone and has given the second voice a name
        r.list().forEach { r.forget(it.id) }
        val ayse = r.remember("ayşe", near(a, 0.9f))
        r.remember("Ben", near(b, 0.3f))
        r.remember("Cem", c)
        r.restore(VoiceFile.read(text)).let { assertEquals(0 to 2, it.added to it.completed) }
        assertEquals(listOf("ayşe", "Ben", "Cem"), r.list().map { it.name })
        assertTrue(r.list().first { it.id == ayse }.likeness(a) > 0.99f)
        // an empty one
        r.list().forEach { r.forget(it.id) }
        r.restore(VoiceFile.read(text)).let { assertEquals(2 to 0, it.added to it.completed) }
        val back = r.list().first { it.named }
        assertArrayEquals(a, back.prints.single(), 0f)
        assertEquals(listOf("Ayşe", 40, "Meeting", 1), listOf(back.name, back.about.seconds, back.about.heardIn, back.not.size))
        // another Ayşe, with another voice
        r.restore(listOf(KnownVoice(0, "Ayşe", listOf(c))))
        assertEquals(setOf("Ayşe", "Ayşe (2)"), r.list().filter { it.named }.map { it.name }.toSet())
    }

    @Test fun refusesFilesThatCannotBeRight() {
        fun refused(s: String) = try { VoiceFile.read(s); fail("accepted $s") } catch (e: IllegalArgumentException) { assertTrue(e.message!!.startsWith("this")) }
        val good = VoiceFile.write(listOf(KnownVoice(1, "Anna", listOf(direction()))))
        refused("hello")
        refused("{}")
        refused(good.take(good.length / 2))
        refused(good.replace("campplus", "another"))
        assertEquals(1, VoiceFile.read(good).size)
        // one broken entry does not stop the others
        assertEquals(1, VoiceFile.read(VoiceFile.write(listOf(KnownVoice(1, "Anna", listOf(FloatArray(192) { Float.NaN })), KnownVoice(2, "", listOf(direction())), KnownVoice(3, "Ben", listOf(direction()))))).size)
    }
}
