package com.offlinetranscriber

import com.offlinetranscriber.audio.AudioDecoder
import com.offlinetranscriber.audio.MicCapture
import com.offlinetranscriber.audio.Microphones
import com.offlinetranscriber.audio.Wav
import com.offlinetranscriber.audio.WavPcmSource
import com.offlinetranscriber.live.LiveSource
import com.offlinetranscriber.util.MacNative
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import java.lang.reflect.Proxy
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.TargetDataLine

/**
 * `VoxNote --self-test speech.wav`: plays a file into live transcription at the speed of speech, without a microphone, and prints
 * what comes out. Shows that the packaged app finds its models and libraries on this Mac. Uses a temporary folder.
 */
fun selfTest(file: File) = runBlocking {
    val home = File(System.getProperty("java.io.tmpdir"), "voxnote-self-test").apply { deleteRecursively(); mkdirs() }
    System.setProperty("voxnote.home", home.path)
    val c = AppContainer(appContext())
    c.startup()
    println("VoxNote ${BuildConfig.VERSION_NAME} for ${BuildConfig.FOR_MAC}")
    println("System: ${System.getProperty("os.name")} ${System.getProperty("os.version")} ${System.getProperty("os.arch")}")
    println("Languages: ${c.tinyPacks.languages()}")
    println("Microphones: ${Microphones.list(c.context).map { it.second }}, allowed: ${MacNative.micAllowed()}")
    if (MacNative.micAllowed()) {
        var n = 0
        val m = MicCapture(c.context, "", { n += it.size })
        val open = m.start()
        delay(2000)
        println("Microphone opened: $open, closed: ${m.stop()}, samples in 2 s: $n")
    }
    val wav = AudioDecoder.toWhisperWav(file, File(home, "speech.wav"), { false }, {}).wav
    val samples = WavPcmSource(wav).use { it.read(0, it.sampleCount.toInt()) }
    check(c.live.begin(LiveSource.MICROPHONE)) { "Could not start" }
    c.live.text.first { it.ready || it.error != null }
    val begin = System.nanoTime()
    var first = 0L
    for (i in samples.indices step 1600) {
        c.live.feed(samples.copyOfRange(i, minOf(samples.size, i + 1600)))
        val due = begin + (i + 1600) * 62_500L
        while (System.nanoTime() < due) { if (first == 0L && !c.live.text.value.isEmpty) first = System.nanoTime(); delay(10) }
    }
    val spoken = System.nanoTime()
    c.live.end()
    val t = c.live.text.value
    println("First words after ${(first - begin) / 1_000_000} ms; finished ${(System.nanoTime() - spoken) / 1_000_000} ms after the end; skipped ${t.skippedMs} ms")
    println("Text: ${t.plain()}")
    println("Saved: ${c.transcriptions.history.first().size}")
    check(t.error == null) { t.error!! }
    check(!t.isEmpty) { "No text" }
    println("SELF-TEST OK")
    home.deleteRecursively()
    System.exit(0)
}

/** `VoxNote --play speech.wav`: the app with this 16 kHz file, over and over, in place of the microphone. For screenshots. */
fun fileAsMicrophone(file: File): TargetDataLine {
    val pcm = file.readBytes().let { it.copyOfRange(Wav.readInfo(file)!!.dataOffset.toInt(), it.size) }
    val begin = System.nanoTime()
    var at = 0L
    return Proxy.newProxyInstance(MacNative::class.java.classLoader, arrayOf(TargetDataLine::class.java)) { _, m, a ->
        when (m.name) {
            "getFormat" -> AudioFormat(16_000f, 16, 1, true, false)
            "available" -> ((System.nanoTime() - begin) / 31_250 / 2 * 2 - at).toInt().coerceAtLeast(0)
            "read" -> { val n = a[2] as Int; for (i in 0 until n) (a[0] as ByteArray)[i] = pcm[((at + i) % pcm.size).toInt()]; at += n; n }
            else -> null
        }
    } as TargetDataLine
}
