package com.offlinetranscriber.engine

import com.offlinetranscriber.data.ModelEntity
import com.offlinetranscriber.live.TinyAsrEngine
import com.offlinetranscriber.live.TinyAsrRuntime

const val ENGINE_TINYASR = "TinyASR"

/** Gives the transcription of audio files its engine. whisper.cpp and transcribe.cpp are only in the Android app. */
@Suppress("UNUSED_PARAMETER")
class EngineManager(private val tiny: TinyAsrRuntime, private val candidates: suspend () -> List<String>) {
    suspend fun acquire(model: ModelEntity, flashAttention: Boolean, allowLowMemory: Boolean, threads: Int = 4): SpeechEngine = TinyAsrEngine(tiny, candidates())
    fun acquireDiarizer(model: ModelEntity, threads: Int): SpeakerDiarizer = throw EngineException("There is no speaker model for audio files on the Mac.")
    fun markBusy(b: Boolean) = Unit
}

interface SpeakerDiarizer {
    data class Turn(val startMs: Long, val endMs: Long, val speaker: Int, val confidence: Float = 1f)
    fun run(samples: FloatArray): List<Turn>
}

object VadModel { fun path(@Suppress("UNUSED_PARAMETER") c: android.content.Context): String? = null }
