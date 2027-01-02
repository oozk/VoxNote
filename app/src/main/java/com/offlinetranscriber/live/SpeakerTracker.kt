package com.offlinetranscriber.live

import java.util.TreeMap

/**
 * Finds out who says which words, on its own thread, so that text never waits for it. It looks at 1.5 s of
 * sound every 0.75 s, and only where words were recognised: silence and noise cost nothing. Sound is held in
 * memory for at most [KEEP] samples. Positions are samples since the start of the [LiveTranscriber].
 */
class SpeakerTracker(
    val voices: Voices,
    private val encoder: () -> VoiceEncoder,
    /** Sets the priority of the worker thread (Android only). */
    private val prepareThread: () -> Unit = {},
) {
    /** Called from the worker when somebody's words may have changed hands. */
    @Volatile var onChange: () -> Unit = {}

    private class Window(var print: FloatArray?) { @Volatile var voice: Int? = null }

    private val lock = Object()
    private var sound = FloatArray(KEEP)   // ring
    private var end = 0L                   // position after the newest sample
    private var begin = 0L                 // oldest position that counts
    private val spoken = ArrayList<LongRange>()
    private var open: List<LongRange> = emptyList()
    private var finalTo = 0L
    private val windows = TreeMap<Long, Window>()
    private var cursor = 0L                // number of the next window
    private var ending = false
    private var round = 0                  // goes up with every [clear]

    private val worker = Thread(::work, "speakers").apply { isDaemon = true }

    fun start() = apply { worker.start() }

    fun sound(x: FloatArray) = synchronized(lock) {
        for (v in x) { sound[(end % KEEP).toInt()] = v; end++ }
        lock.notifyAll()
    }

    /** Words that are final, and the words after them that can still change. */
    fun words(final: List<LongRange>, open: List<LongRange>) = synchronized(lock) {
        spoken.addAll(final)
        final.lastOrNull()?.let { finalTo = maxOf(finalTo, it.last) }
        this.open = open
        lock.notifyAll()
    }

    /** A new conversation: what was heard before no longer counts. */
    fun clear() = synchronized(lock) {
        round++
        spoken.clear()
        open = emptyList()
        windows.clear()
        begin = end
        finalTo = end
        cursor = (end + HOP - 1) / HOP
        voices.clear()
    }

    fun finish() = synchronized(lock) { ending = true; lock.notifyAll() }
    fun join(timeoutMs: Long) = worker.join(timeoutMs)

    /** Who spoke at [position]; null when that is not known (yet). */
    fun voiceAt(position: Long): Int? = synchronized(lock) {
        // a window speaks for its middle
        val n = Math.floorDiv(position - (SIZE - HOP) / 2, HOP)
        for (d in intArrayOf(0, -1, 1, -2, 2)) windows[n + d]?.voice?.let { return voices.resolve(it) }
        null
    }

    private fun covered(from: Long): Float {
        var n = 0L
        for (list in listOf(open, spoken)) for (i in list.indices.reversed()) {
            val r = list[i]
            if (r.last <= from) break
            n += (minOf(r.last, from + SIZE) - maxOf(r.first, from)).coerceAtLeast(0)
        }
        return n.toFloat() / SIZE
    }

    private sealed interface Job { class Listen(val n: Long, val pcm: FloatArray, val round: Int) : Job; data object Skip : Job; data object End : Job }

    private fun next(): Job = synchronized(lock) {
        while (true) {
            val from = cursor * HOP
            if (from + SIZE <= end) {
                val talk = covered(from) >= TALK
                if (talk && from >= end - KEEP && from >= begin) return Job.Listen(cursor, FloatArray(SIZE) { sound[((from + it) % KEEP).toInt()] }, round)
                if (talk || finalTo >= from + SIZE || end - from - SIZE > PATIENCE || ending) return Job.Skip
            } else if (ending) return Job.End
            lock.wait()
        }
        @Suppress("UNREACHABLE_CODE") Job.End
    }

    private fun work() {
        var net: VoiceEncoder? = null
        try {
            prepareThread()
            while (true) when (val j = next()) {
                Job.End -> { synchronized(lock) { place(cursor - 1) }; onChange(); return }
                Job.Skip -> { synchronized(lock) { place(cursor - 1); cursor++ } }
                is Job.Listen -> {
                    val print = (net ?: encoder().also { net = it }).print(j.pcm)
                    synchronized(lock) {
                        if (j.round == round) {
                            val w = Window(print)
                            windows[j.n] = w
                            place(j.n - 1)
                            // the newest one waits for its neighbour; until then the likeliest voice, or the one before
                            w.voice = voices.guess(mixed(j.n)) ?: windows[j.n - 1]?.voice
                            cursor = j.n + 1
                            spoken.removeAll { it.last < cursor * HOP - KEEP }
                        }
                    }
                    onChange()
                }
            }
        } catch (_: InterruptedException) {
        } catch (_: Throwable) {
            // text goes on without names
        } finally {
            runCatching { net?.close() }
        }
    }

    /** Decides about window [n], now that the one after it is known. */
    private fun place(n: Long) {
        val w = windows[n] ?: return
        voices.add(n * HOP / 16_000.0, mixed(n), w.print!!) { w.voice = it }
        windows[n - 1]?.print = null   // only needed for its neighbours
    }

    /** A print together with its neighbours, as far as they sound alike: steadier than 1.5 s alone. */
    private fun mixed(n: Long): FloatArray {
        val p = windows.getValue(n).print!!
        val sum = p.copyOf()
        for (d in longArrayOf(-1, 1)) windows[n + d]?.print?.let { q -> if (dot(p, q) > 0.2f) for (i in sum.indices) sum[i] += 0.6f * q[i] }
        return sum.unit()
    }

    companion object {
        const val SIZE = 24_000
        const val HOP = 12_000L
        const val KEEP = 16_000 * 30
        private const val TALK = 0.3f
        /** Words appear sooner than this after they were said. */
        private const val PATIENCE = 16_000 * 3
    }
}
