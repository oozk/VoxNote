package com.offlinetranscriber.audio

import android.content.Context
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.Mixer
import javax.sound.sampled.TargetDataLine

/**
 * The Mac's microphone as 16 kHz mono pieces of about 100 ms. When the microphone goes away (a headset is unplugged,
 * the Mac slept), it says so and opens one again as soon as there is one.
 */
class MicCapture(
    @Suppress("UNUSED_PARAMETER") context: Context,
    /** See [Microphones]; empty or not connected = the one chosen in System Preferences. */
    private val microphone: String,
    private val onFrames: (FloatArray) -> Unit,
    private val onError: (String) -> Unit = {},
    private val onSilence: (Silence) -> Unit = {},
    private val open: (String) -> TargetDataLine? = Microphones::open,
) {
    enum class Silence { NONE, TAKEN, MUTED }

    @Volatile private var running = false
    private var thread: Thread? = null

    fun start(): Boolean {
        val first = open(microphone) ?: return false
        running = true
        thread = Thread({ work(first) }, "mic-capture").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }
        return true
    }

    private fun work(first: TargetDataLine) {
        var line: TargetDataLine? = first
        var state = Silence.NONE
        fun say(s: Silence) { if (s != state) { state = s; onSilence(s) } }
        try {
            while (running) {
                val l = line ?: open(microphone)
                if (l == null) { say(Silence.TAKEN); Thread.sleep(1000); continue }
                line = null
                // a microphone that vanished makes some calls fail: that is the same as no more sound
                try { listen(l, ::say) } catch (e: InterruptedException) { throw e } catch (e: RuntimeException) { if (running) Thread.sleep(500) } finally { runCatching { l.close() } }
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            onError(t.message ?: "Microphone error")
        } finally { runCatching { line?.close() } }
    }

    /** Returns when the microphone gives no more sound. */
    private fun listen(l: TargetDataLine, say: (Silence) -> Unit) {
        val rate = l.format.sampleRate.toInt()
        val resampler = StreamingResampler(rate)
        val quiet = SilenceWatch(rate)
        val bytes = ByteArray(rate / 10 * 2)
        val buf = ShortArray(bytes.size / 2)
        l.start()
        var heard = System.nanoTime()
        while (running) {
            if (l.available() < bytes.size) {
                if (System.nanoTime() - heard > STALLED_NS) { say(Silence.TAKEN); return }
                Thread.sleep(10)
                continue
            }
            val n = l.read(bytes, 0, bytes.size) / 2
            if (n <= 0) continue
            heard = System.nanoTime()
            for (i in 0 until n) buf[i] = ((bytes[2 * i].toInt() and 0xff) or (bytes[2 * i + 1].toInt() shl 8)).toShort()
            quiet.heard(buf, n, false)?.let(say)
            // after a pause without a microphone the watch is new and has nothing to report
            if ((0 until n).any { buf[it].toInt() != 0 }) say(Silence.NONE)
            val f = FloatArray(n) { buf[it] / 32768f }
            onFrames(if (resampler.isPassthrough) f else resampler.process(f))
        }
    }
    /** Closes the microphone. When this returns true it is closed for certain. */
    fun stop(): Boolean {
        running = false
        val t = thread ?: return true
        t.join(2000)
        if (t.isAlive) { t.interrupt(); t.join(1000) }
        if (t.isAlive) return false
        thread = null
        return true
    }

    private companion object { const val STALLED_NS = 2_000_000_000L }
}

/** The microphones that are connected now. */
object Microphones {
    private val FORMATS = listOf(48_000f, 44_100f, 16_000f).map { AudioFormat(it, 16, 1, true, false) }

    private fun connected(): List<Mixer.Info> = AudioSystem.getMixerInfo().filter { m ->
        // "Default Audio Device" is what an empty choice means
        !m.name.startsWith("Default") && !m.name.startsWith("Port ") && runCatching { AudioSystem.getMixer(m).let { x -> FORMATS.any { f -> x.isLineSupported(DataLine.Info(TargetDataLine::class.java, f)) } } }.getOrDefault(false)
    }.distinctBy { it.name }

    /** Setting value and name of each microphone. */
    fun list(@Suppress("UNUSED_PARAMETER") context: Context): List<Pair<String, String>> = connected().map { it.name to it.name }

    fun open(microphone: String): TargetDataLine? {
        val chosen = if (microphone.isEmpty()) null else connected().firstOrNull { it.name == microphone }
        for (mixer in listOfNotNull(chosen) + null) for (f in FORMATS) {
            var l: TargetDataLine? = null
            try {
                val info = DataLine.Info(TargetDataLine::class.java, f)
                l = (if (mixer == null) AudioSystem.getLine(info) else AudioSystem.getMixer(mixer).getLine(info)) as TargetDataLine
                l.open(f, f.sampleRate.toInt() * 2)   // one second
                return l
            } catch (_: Exception) { runCatching { l?.close() } }
        }
        return null
    }
}
