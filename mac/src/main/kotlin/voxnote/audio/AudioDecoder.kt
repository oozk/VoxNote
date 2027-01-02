package com.offlinetranscriber.audio

import com.offlinetranscriber.util.MacNative
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit

class UnsupportedAudioException(message: String) : Exception(message)

/** Makes the 16 kHz mono WAV that the recogniser needs with afconvert, which is part of macOS. */
object AudioDecoder {
    data class Result(val wav: File, val durationMs: Long, val decoded: Boolean)

    /** The result is [input] itself when that is such a WAV already. */
    fun toWhisperWav(input: File, output: File, isCancelled: () -> Boolean, onProgress: (Float) -> Unit): Result {
        Wav.readInfo(input)?.takeIf { it.isWhisperReady }?.let { return Result(input, it.durationMs, decoded = false) }
        if (!MacNative.isMac) throw UnsupportedAudioException("This kind of audio needs a Mac.")
        val expected = probeDurationMs(input) * 32
        val p = ProcessBuilder("/usr/bin/afconvert", "-f", "WAVE", "-d", "LEI16@16000", "-c", "1", input.absolutePath, output.absolutePath).redirectErrorStream(true).start()
        while (!p.waitFor(200, TimeUnit.MILLISECONDS)) {
            if (isCancelled()) { p.destroyForcibly().waitFor(); output.delete(); throw CancellationException() }
            if (expected > 0) onProgress((output.length().toFloat() / expected).coerceAtMost(1f))
        }
        val info = if (p.exitValue() == 0) Wav.readInfo(output) else null
        if (info == null || info.dataBytes == 0L) {
            output.delete()
            throw UnsupportedAudioException("macOS cannot read the sound in this file. WAV, AIFF, MP3, M4A/AAC, FLAC, MP4 and MOV work.")
        }
        onProgress(1f)
        return Result(output, info.durationMs, decoded = true)
    }

    /** Duration without decoding; 0 when unknown. */
    fun probeDurationMs(file: File): Long {
        Wav.readInfo(file)?.let { return it.durationMs }
        if (!MacNative.isMac) return 0
        return runCatching {
            val p = ProcessBuilder("/usr/bin/afinfo", file.absolutePath).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            (Regex("""estimated duration: ([\d.]+) sec""").find(out)!!.groupValues[1].toDouble() * 1000).toLong()
        }.getOrDefault(0)
    }
}
