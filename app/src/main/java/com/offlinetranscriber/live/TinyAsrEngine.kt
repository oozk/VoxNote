package com.offlinetranscriber.live

import com.offlinetranscriber.engine.EngineCapabilities
import com.offlinetranscriber.engine.EngineException
import com.offlinetranscriber.engine.EngineOptions
import com.offlinetranscriber.engine.EngineResult
import com.offlinetranscriber.engine.EngineSegment
import com.offlinetranscriber.engine.SpeechEngine
import com.offlinetranscriber.engine.TranscriptionCancelledException
import com.offlinetranscriber.engine.tiny.TinyAsrNative

/** TinyASR's full-context pass as a [SpeechEngine], for audio files and dictation in other apps. */
class TinyAsrEngine(private val runtime: TinyAsrRuntime, private val autoCandidates: List<String>) : SpeechEngine {
    override val modelPath = "built-in"
    override val modelType = "TinyASR"
    override val isMultilingual = true
    override val capabilities = EngineCapabilities(
        engineName = "TinyASR", prompt = false, decoderBoost = true, vocabularyList = false,
        vad = false, speakers = false, progress = true,
    )
    @Volatile private var cancelled = false
    @Volatile private var percent = 100

    override fun transcribe(samples: FloatArray, options: EngineOptions, onSegment: ((EngineSegment) -> Unit)?): EngineResult {
        cancelled = false
        percent = 0
        var result: Result<EngineResult>? = null
        // its own thread, because it is pinned to the fast cores
        val t = Thread({
            TinyAsrNative.ensureLoaded()
            TinyAsrNative.nativePinToBigCores()
            result = runCatching { run(samples, options, onSegment) }
        }, "tinyasr-file").apply { start() }
        try { t.join() } catch (e: InterruptedException) { cancelled = true; t.join(); throw TranscriptionCancelledException() }
        percent = 100
        return result!!.getOrThrow()
    }

    private fun run(samples: FloatArray, options: EngineOptions, onSegment: ((EngineSegment) -> Unit)?): EngineResult {
        val lang = if (options.language != "auto") runtime.packs.resolve(options.language)
            ?: throw EngineException("No language pack for ${TinyLang.label(options.language)} is installed. Add it on the Models screen.")
        else {
            val fallback = autoCandidates.firstOrNull() ?: throw EngineException("No TinyASR language pack is installed.")
            if (autoCandidates.size == 1) fallback
            else runtime.detect(samples.copyOf(minOf(samples.size, 60 * 16_000)), autoCandidates).let { if (it.probability >= 0.4f) it.language else null } ?: fallback
        }
        runtime.acquire(lang).use { lease ->
            val score = TinyBoost.score(options.boostStrength)
            val f = TinyAsrNative.nativeFileNew(lease.handle, lang, if (options.beamSize > 1) 6 else 4, TinyBoost.phrases(options.boostTerms, score), score)
            try {
                val out = ArrayList<EngineSegment>()
                fun drain() {
                    while (true) {
                        if (cancelled) throw TranscriptionCancelledException()
                        val words = LiveEvents.words(TinyAsrNative.nativeFileNext(f) ?: break)
                        for (s in segments(words)) { out.add(s); onSegment?.invoke(s) }
                    }
                }
                var i = 0
                while (i < samples.size) {
                    val n = minOf(30 * 16_000, samples.size - i)
                    TinyAsrNative.nativeFilePush(f, samples.copyOfRange(i, i + n))
                    i += n
                    drain()
                    percent = (i * 99L / samples.size).toInt()
                }
                TinyAsrNative.nativeFileFinish(f)
                drain()
                return EngineResult(out, lang)
            } finally { TinyAsrNative.nativeFileFree(f) }
        }
    }

    override fun cancel() { cancelled = true }
    override fun progress() = percent
    override fun countTokens(text: String) = maxOf(text.split(' ').count { it.isNotEmpty() }, (text.length + 3) / 4)
    override fun release() = runtime.trim()

    companion object {
        /** One segment per sentence, or per pause when the speaker does not finish sentences. */
        fun segments(words: List<LiveWord>): List<EngineSegment> {
            val out = ArrayList<EngineSegment>()
            val cur = ArrayList<LiveWord>()
            fun flush() {
                val text = LiveEvents.join(cur)
                if (text.isNotEmpty()) out.add(EngineSegment((cur.first().start * 1000).toLong(), (cur.last().end * 1000).toLong(), text))
                cur.clear()
            }
            for (w in words) {
                if (cur.isNotEmpty() && w.start - cur.last().end > 1.5) flush()
                cur.add(w)
                if (LiveTranscriber.endsSentence(w.text)) flush()
            }
            flush()
            return out
        }
    }
}
