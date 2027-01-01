package com.offlinetranscriber.live

import com.offlinetranscriber.engine.tiny.TinyAsrNative

/** [LiveBackend] on TinyASR's streaming sessions. [phrases] are My Vocabulary terms, most important first. */
class TinyLiveBackend(
    private val runtime: TinyAsrRuntime,
    private val phrases: List<String>,
    private val boost: Float,
    private val lowCpu: Boolean,
) : LiveBackend {
    override fun prepareThread() {
        TinyAsrNative.ensureLoaded()
        TinyAsrNative.nativePinToBigCores()
    }

    override fun detect(pcm: FloatArray, candidates: List<String>) = runtime.detect(pcm, candidates)

    override fun open(language: String): LiveBackend.Session {
        val lease = runtime.acquire(language)
        val h = try {
            TinyAsrNative.nativeSessionNew(lease.handle, language, lowCpu, TinyBoost.phrases(phrases, boost), boost)
        } catch (t: Throwable) { lease.close(); throw t }
        return object : LiveBackend.Session {
            private var open = true
            override fun push(pcm: FloatArray) = LiveEvents.parse(TinyAsrNative.nativeSessionPush(h, pcm))
            override fun finish() = LiveEvents.parse(TinyAsrNative.nativeSessionFinish(h))
            override fun close() { if (open) { open = false; TinyAsrNative.nativeSessionFree(h); lease.close() } }
        }
    }
}

object TinyBoost {
    /** TinyASR biases its search towards at most this many phrases. */
    const val MAX_PHRASES = 64

    /** The app's boost levels (1.5 / 3 / 5, made for Whisper) on TinyASR's scale, where about 1.3 is the default. */
    fun score(strength: Float): Float = when {
        strength <= 0f -> 0f
        strength < 2f -> 1.3f
        strength < 4f -> 2f
        else -> 3f
    }

    fun phrases(terms: List<String>, score: Float): String? =
        if (score <= 0f) null else terms.take(MAX_PHRASES).map { it.replace('\n', ' ').trim() }.filter { it.isNotEmpty() }.joinToString("\n").ifEmpty { null }
}
