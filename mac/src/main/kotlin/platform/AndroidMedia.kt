@file:Suppress("unused", "UNUSED_PARAMETER", "PackageDirectoryMismatch")
package android.media

import com.offlinetranscriber.audio.AudioDecoder
import com.offlinetranscriber.audio.Wav
import java.io.File
import java.io.RandomAccessFile
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

class AudioAttributes {
    class Builder { fun setUsage(u: Int) = this; fun build() = AudioAttributes() }
    companion object { const val USAGE_ALARM = 4 }
}

/** Plays an audio file next to its text. Other formats than WAV are first turned into a temporary one. */
class MediaPlayer {
    private var file: File? = null
    private var temporary: File? = null
    private var data: RandomAccessFile? = null
    private var start = 0L
    private var length = 0L
    private var bytesPerMs = 32
    private var format = AudioFormat(16_000f, 16, 1, true, false)
    @Volatile private var at = 0L
    @Volatile var isPlaying = false
        private set
    private var thread: Thread? = null
    private var line: SourceDataLine? = null
    private var onEnd: () -> Unit = {}

    fun setDataSource(path: String) { file = File(path) }
    fun prepare() {
        val f = file!!
        val wav = if (Wav.readInfo(f)?.isWhisperReady == true) f else File.createTempFile("voxnote", ".wav").also { temporary = it; it.deleteOnExit(); AudioDecoder.toWhisperWav(f, it, { false }) {} }
        val info = Wav.readInfo(wav) ?: error("no sound in $f")
        start = info.dataOffset
        length = info.dataBytes
        format = AudioFormat(info.sampleRate.toFloat(), 16, info.channels, true, false)
        bytesPerMs = info.sampleRate * info.channels * 2 / 1000
        data = RandomAccessFile(wav, "r")
    }
    val duration: Int get() = (length / bytesPerMs).toInt()
    val currentPosition: Int get() = (at / bytesPerMs).toInt()
    @Synchronized fun seekTo(ms: Int) { at = (ms.toLong() * bytesPerMs / 2 * 2).coerceIn(0, length); line?.flush() }
    fun setOnCompletionListener(f: (MediaPlayer) -> Unit) { onEnd = { f(this) } }

    fun start() {
        if (isPlaying) return
        if (at >= length) at = 0
        isPlaying = true
        thread = Thread({
            runCatching {
                AudioSystem.getSourceDataLine(format).use { l ->
                    l.open(format, bytesPerMs * 200)
                    line = l
                    l.start()
                    val buf = ByteArray(bytesPerMs * 50)
                    while (isPlaying) {
                        val n = synchronized(this) { val d = data ?: return@use; d.seek(start + at); d.read(buf, 0, minOf(buf.size.toLong(), length - at).toInt()).also { if (it > 0) at += it } }
                        if (n <= 0) { l.drain(); break }
                        l.write(buf, 0, n)
                    }
                    if (!isPlaying) l.flush()
                }
            }
            line = null
            if (isPlaying) { isPlaying = false; onEnd() }
        }, "player").apply { isDaemon = true; start() }
    }
    fun pause() { isPlaying = false; thread?.join(500) }
    fun release() { pause(); synchronized(this) { data?.close(); data = null }; temporary?.delete() }
}
