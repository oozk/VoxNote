package com.offlinetranscriber.live

import com.offlinetranscriber.engine.tiny.TinyAsrNative
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** What tinylid heard: [language] is null when there was too little speech. */
data class Detection(val speechSeconds: Float, val language: String?, val probability: Float)

/**
 * Keeps TinyASR models in memory (about 120 MB each) and shares them between live
 * transcription, dictation and file transcription. Up to [MAX_IDLE] unused packs stay loaded so that
 * switching between two languages in a conversation is instant.
 */
class TinyAsrRuntime(val packs: TinyPackStore) {
    private class Loaded(val path: String, val handle: Long) { var users = 0; var lastUse = 0L }

    inner class Lease internal constructor(private val m: Any, val handle: Long, val language: String) : AutoCloseable {
        private var open = true
        override fun close() = lock.withLock { if (open) { open = false; release(m as Loaded) } }
    }

    private val lock = ReentrantLock()
    private val loaded = ArrayList<Loaded>()
    private var clock = 0L
    private val lidLock = ReentrantLock()
    private var lid = 0L

    /** Number of fast cores; helper threads beyond those slow TinyASR down. */
    private val threads: Int by lazy {
        // pinning only affects this short-lived thread
        var n = 0
        Thread { n = TinyAsrNative.nativePinToBigCores() }.apply { start(); join() }
        if (n > 0) n.coerceAtMost(4) else (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
    }

    fun version(): String = runCatching { TinyAsrNative.ensureLoaded(); "TinyASR ${TinyAsrNative.nativeVersion()}" }.getOrDefault("TinyASR unavailable")

    fun acquire(language: String): Lease {
        TinyAsrNative.ensureLoaded()
        val file = packs.fileFor(language)
        val vad = packs.vad
        return lock.withLock {
            val m = loaded.firstOrNull { it.path == file.path }
                ?: Loaded(file.path, TinyAsrNative.nativeLoad(file.path, vad.path, threads)).also { loaded.add(it) }
            m.users++
            m.lastUse = ++clock
            Lease(m, m.handle, language)
        }
    }

    private fun release(m: Loaded) {
        m.users--
        freeIdle(MAX_IDLE)
    }

    private fun freeIdle(keep: Int) {
        loaded.filter { it.users == 0 }.sortedByDescending { it.lastUse }.drop(keep).forEach {
            TinyAsrNative.nativeFree(it.handle)
            loaded.remove(it)
        }
    }

    /** Frees everything that is not in use (Android is short of memory). */
    fun trim() {
        lock.withLock { freeIdle(0) }
        if (lidLock.tryLock()) try { if (lid != 0L) { TinyAsrNative.nativeLidFree(lid); lid = 0L } } finally { lidLock.unlock() }
    }

    /** Which of [candidates] is spoken in 16 kHz audio (its first 30 s of speech). */
    fun detect(pcm: FloatArray, candidates: List<String>): Detection = lidLock.withLock {
        TinyAsrNative.ensureLoaded()
        if (lid == 0L) lid = TinyAsrNative.nativeLidLoad(packs.lid.path, packs.vad.path)
        val (speech, lang, p) = TinyAsrNative.nativeLidDetect(lid, pcm, candidates.joinToString(",")).split('\t')
        Detection(speech.toFloat(), lang.ifEmpty { null }, p.toFloat())
    }

    private companion object { const val MAX_IDLE = 2 }
}
