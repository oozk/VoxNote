package com.offlinetranscriber.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build

/**
 * Microphone capture delivering 16 kHz mono float frames (~100 ms) on a background thread.
 * Opens 16 kHz directly when the device supports it, otherwise 48/44.1 kHz with resampling.
 */
class MicCapture(
    private val context: Context,
    /** See [Microphones]; empty or not connected = Android decides. */
    private val microphone: String,
    private val onFrames: (FloatArray) -> Unit,
    private val onError: (String) -> Unit = {},
    /** The microphone is open but gives no sound: another app has it, or it is muted. */
    private val onSilence: (Silence) -> Unit = {},
) {
    enum class Silence { NONE, TAKEN, MUTED }

    @Volatile private var running = false
    private var thread: Thread? = null
    private var record: AudioRecord? = null
    @Volatile private var taken = false

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val (rec, rate) = open() ?: return false
        val release = Microphones.use(context, microphone, rec)
        running = true
        record = rec
        val watcher = if (Build.VERSION.SDK_INT >= 29) object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<android.media.AudioRecordingConfiguration>) { taken = configs.any { it.isClientSilenced } }
        }.also { w -> runCatching { rec.registerAudioRecordingCallback({ it.run() }, w) } } else null
        thread = Thread({
            val resampler = StreamingResampler(rate)
            val buf = ShortArray(rate / 10)
            val quiet = SilenceWatch(rate)
            try {
                rec.startRecording()
                while (running) {
                    val n = rec.read(buf, 0, buf.size)
                    if (n < 0) throw IllegalStateException("The microphone stopped (error $n)")
                    if (n == 0) continue
                    quiet.heard(buf, n, taken)?.let(onSilence)
                    val f = FloatArray(n) { buf[it] / 32768f }
                    onFrames(if (resampler.isPassthrough) f else resampler.process(f))
                }
            } catch (t: Throwable) {
                onError(t.message ?: "Microphone error")
            } finally {
                if (Build.VERSION.SDK_INT >= 29 && watcher != null) runCatching { rec.unregisterAudioRecordingCallback(watcher) }
                runCatching { rec.stop() }
                rec.release()
                release()
            }
        }, "mic-capture").apply { start() }
        return true
    }

    /** Closes the microphone. When this returns true it is closed for certain. */
    fun stop(): Boolean {
        running = false
        val t = thread ?: return true
        t.join(1000)
        if (t.isAlive) {
            // stuck in a read: ending the recording wakes it up
            runCatching { record?.stop() }
            t.join(1000)
        }
        if (t.isAlive) return false
        thread = null
        record = null
        return true
    }

    companion object {
        @SuppressLint("MissingPermission")
        fun open(): Pair<AudioRecord, Int>? {
            for (rate in intArrayOf(WHISPER_SAMPLE_RATE, 48_000, 44_100)) {
                for (source in intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
                    val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                    if (min <= 0) continue
                    val r = try {
                        AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 4, rate))
                    } catch (e: Exception) { null } ?: continue
                    if (r.state == AudioRecord.STATE_INITIALIZED) return r to rate
                    r.release()
                }
            }
            return null
        }
    }
}

/** Notices a microphone that gives nothing at all: a real one always has a little noise. */
class SilenceWatch(private val rate: Int) {
    private var zeros = 0L
    private var before = false
    private var state = MicCapture.Silence.NONE

    /** The new state when it changed, else null. [taken]: Android says another app has the microphone. */
    fun heard(buf: ShortArray, n: Int, taken: Boolean): MicCapture.Silence? {
        var i = 0
        while (i < n && buf[i].toInt() == 0) i++
        if (taken != before) zeros = 0   // what came before says nothing about now
        before = taken
        zeros = if (i == n) zeros + n else 0
        val now = when {
            zeros >= 3L * rate && !taken -> MicCapture.Silence.MUTED
            taken && zeros > 0 -> MicCapture.Silence.TAKEN
            zeros == 0L -> MicCapture.Silence.NONE
            else -> state
        }
        if (now == state) return null
        state = now
        return now
    }
}

/** The microphones that are connected now: built in, wired, USB and Bluetooth. */
object Microphones {
    private val TYPES = mapOf(
        AudioDeviceInfo.TYPE_BUILTIN_MIC to "Phone microphone",
        AudioDeviceInfo.TYPE_WIRED_HEADSET to "Wired headset",
        AudioDeviceInfo.TYPE_USB_DEVICE to "USB microphone",
        AudioDeviceInfo.TYPE_USB_HEADSET to "USB headset",
        AudioDeviceInfo.TYPE_LINE_ANALOG to "Line in",
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO to "Bluetooth",
        AudioDeviceInfo.TYPE_BLE_HEADSET to "Bluetooth",
    )
    private val BLUETOOTH = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)

    private fun key(d: AudioDeviceInfo) = if (d.type == AudioDeviceInfo.TYPE_BUILTIN_MIC) "${d.type}" else "${d.type}:${d.productName}"

    private fun connected(context: Context): List<AudioDeviceInfo> {
        val am = context.getSystemService(AudioManager::class.java)
        // before Android 12 a Bluetooth microphone needs a call-like connection that apps handle badly
        return am.getDevices(AudioManager.GET_DEVICES_INPUTS).filter { it.type in TYPES && (it.type !in BLUETOOTH || Build.VERSION.SDK_INT >= 31) }.distinctBy(::key)
    }

    /** Setting value and name of each microphone. */
    fun list(context: Context): List<Pair<String, String>> = connected(context).map { d ->
        key(d) to (TYPES.getValue(d.type) + if (d.type == AudioDeviceInfo.TYPE_BUILTIN_MIC || d.productName.isBlank()) "" else " (${d.productName})")
    }

    /** Lets [record] listen to [microphone]. The result gives the microphone back. */
    fun use(context: Context, microphone: String, record: AudioRecord): () -> Unit {
        val d = connected(context).firstOrNull { key(it) == microphone } ?: return {}
        record.preferredDevice = d
        if (d.type !in BLUETOOTH || Build.VERSION.SDK_INT < 31) return {}
        val am = context.getSystemService(AudioManager::class.java)
        val talk = am.availableCommunicationDevices.firstOrNull { it.type == d.type && it.productName == d.productName } ?: return {}
        return if (runCatching { am.setCommunicationDevice(talk) }.getOrDefault(false)) ({ am.clearCommunicationDevice() }) else ({})
    }
}

/** Pauses other apps' audio (music, videos) while recording, using transient audio focus. */
class AudioFocusPauser(context: android.content.Context) {
    private val am = context.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
    private var request: android.media.AudioFocusRequest? = null

    fun pause() {
        if (request != null) return
        val r = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener { }
            .build()
        am.requestAudioFocus(r)
        request = r
    }

    fun resume() {
        request?.let { am.abandonAudioFocusRequest(it) }
        request = null
    }
}
