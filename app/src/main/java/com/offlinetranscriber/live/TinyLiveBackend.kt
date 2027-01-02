package com.offlinetranscriber.live

import com.offlinetranscriber.engine.tiny.TinyAsrNative

/** [LiveBackend] on TinyASR's streaming sessions. [phrases] are My Vocabulary terms, most important first. */
class TinyLiveBackend(
    private val runtime: TinyAsrRuntime,
    phrases: List<String>,
    private val boost: Float,
    private val lowCpu: Boolean,
) : LiveBackend {
    @Volatile private var biasing = TinyBoost.phrases(phrases, boost)

    /** Listens for these terms from the next audio on, also in a session that is already running. */
    fun setPhrases(phrases: List<String>) { biasing = TinyBoost.phrases(phrases, boost) }

    override fun prepareThread() {
        TinyAsrNative.ensureLoaded()
        TinyAsrNative.nativePinToBigCores()
    }

    override fun detect(pcm: FloatArray, candidates: List<String>) = runtime.detect(pcm, candidates)

    override fun open(language: String): LiveBackend.Session {
        val lease = runtime.acquire(language)
        var applied = biasing
        val h = try {
            TinyAsrNative.nativeSessionNew(lease.handle, language, lowCpu, applied, boost)
        } catch (t: Throwable) { lease.close(); throw t }
        return object : LiveBackend.Session {
            private var open = true
            override fun push(pcm: FloatArray): List<LiveEvent> {
                val now = biasing
                if (now != applied) { TinyAsrNative.nativeSessionSetPhrases(h, now, boost); applied = now }
                return LiveEvents.parse(TinyAsrNative.nativeSessionPush(h, pcm))
            }
            override fun finish() = LiveEvents.parse(TinyAsrNative.nativeSessionFinish(h))
            override fun close() { if (open) { open = false; TinyAsrNative.nativeSessionFree(h); lease.close() } }
        }
    }
}

object TinyBoost {
    /** TinyASR listens for at most this many phrases (MAX_EXPLICIT in context.rs). Speed and accuracy were the same as with 64, see docs/TESTING.md. */
    const val MAX_PHRASES = 500

    /** The app's boost levels (1.5 / 3 / 5, made for Whisper) on TinyASR's scale, where about 1.3 is the default. */
    fun score(strength: Float): Float = when {
        strength <= 0f -> 0f
        strength < 2f -> 1.3f
        strength < 4f -> 2f
        else -> 3f
    }

    fun tidy(phrase: String) = phrase.replace('\n', ' ').trim()

    fun phrases(terms: List<String>, score: Float): String? =
        if (score <= 0f) null else terms.take(MAX_PHRASES).map(::tidy).filter { it.isNotEmpty() }.joinToString("\n").ifEmpty { null }
}
