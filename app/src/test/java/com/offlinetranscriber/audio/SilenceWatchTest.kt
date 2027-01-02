package com.offlinetranscriber.audio

import com.offlinetranscriber.audio.MicCapture.Silence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SilenceWatchTest {
    private val rate = 16_000
    private val nothing = ShortArray(1600)
    private val room = ShortArray(1600) { if (it % 7 == 0) 1 else 0 }   // a quiet room still has a little noise

    @Test fun aCallTakesTheMicrophoneAndGivesItBack() {
        val w = SilenceWatch(rate)
        assertNull(w.heard(room, 1600, false))
        assertEquals(Silence.TAKEN, w.heard(nothing, 1600, true))
        repeat(100) { assertNull(w.heard(nothing, 1600, true)) }
        assertEquals(Silence.NONE, w.heard(room, 1600, false))
    }

    @Test fun aMutedMicrophone() {
        val w = SilenceWatch(rate)
        repeat(29) { assertNull(w.heard(nothing, 1600, false)) }
        assertEquals(Silence.MUTED, w.heard(nothing, 1600, false))
        assertEquals(Silence.NONE, w.heard(room, 1600, false))
        repeat(200) { assertNull("quiet is not muted", w.heard(room, 1600, false)) }
    }
}
