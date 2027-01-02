package com.offlinetranscriber.live

import java.util.TreeMap

/**
 * Finds out who says which words, on its own thread, so that text never waits for it. At once: it looks at 1.5 s of sound
 * every 0.75 s, and only where words were recognised, so silence and noise cost nothing. A little later: with a [splitter] it
 * hears who speaks when in ten seconds of sound, also through each other, and takes a second look at the whole conversation
 * ([SecondLook]) that corrects what was shown before. The second look is left out while the device is [busy].
 *
 * Sound is held in memory for at most [KEEP] samples. Positions are samples since the start of the [LiveTranscriber].
 */
class SpeakerTracker(
    val voices: Voices,
    private val encoder: () -> VoiceEncoder,
    private val splitter: (() -> SpeechSplitter)? = null,
    /** The device is hot or behind with the text. */
    private val busy: () -> Boolean = { false },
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

    // the second look; [cells] are 50 ms each, counted from [begin]
    private var nextChunk = 0L             // where the next ten seconds start
    private var who = IntArray(0)          // voice per cell, 0 = nobody or not known
    private var also = IntArray(0)         // the other voice when two speak at once
    private var cells = 0
    private val second = SecondLook()      // worker only
    private var unseen = 0                 // chunks since the last look
    private var lookAt = 0L                // not before this position
    @Volatile private var splitterFailed = false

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
        nextChunk = end
        cells = 0
        voices.clear()
    }

    fun finish() = synchronized(lock) { ending = true; lock.notifyAll() }
    fun join(timeoutMs: Long) = worker.join(timeoutMs)

    private fun cell(position: Long) = Math.floorDiv(position - begin, Chunk.CELL.toLong()).toInt()

    /** Who spoke at [position]; null when that is not known (yet). */
    fun voiceAt(position: Long): Int? = synchronized(lock) {
        val c = cell(position)
        for (d in 0..NEAR) { for (i in intArrayOf(c - d, c + d)) if (i in 0 until cells && who[i] != 0) return voices.resolve(who[i]) }
        // a window speaks for its middle
        val n = Math.floorDiv(position - (SIZE - HOP) / 2, HOP)
        for (d in intArrayOf(0, -1, 1, -2, 2)) windows[n + d]?.voice?.let { return voices.resolve(it) }
        null
    }

    /** Who spoke through the one of [voiceAt] during most of [from]..[to]. */
    fun alsoAt(from: Long, to: Long): Int? = synchronized(lock) {
        val r = maxOf(cell(from), 0)..minOf(cell(to), cells - 1)
        if (r.isEmpty()) return null
        val two = r.filter { also[it] != 0 }
        if (two.size * 2 < r.last - r.first + 1) return null
        voices.resolve(two.groupingBy { also[it] }.eachCount().maxByOrNull { it.value }!!.key)
    }

    private fun covered(from: Long, size: Int = SIZE): Float {
        var n = 0L
        for (list in listOf(open, spoken)) for (i in list.indices.reversed()) {
            val r = list[i]
            if (r.last <= from) break
            n += (minOf(r.last, from + size) - maxOf(r.first, from)).coerceAtLeast(0)
        }
        return n.toFloat() / size
    }

    private sealed interface Job {
        class Listen(val n: Long, val pcm: FloatArray, val round: Int) : Job
        class Split(val at: Long, val pcm: FloatArray, val round: Int) : Job
        data object Skip : Job
        data object Look : Job
        data object End : Job
    }

    private fun piece(from: Long, size: Int) = FloatArray(size) { if (from + it < end) sound[((from + it) % KEEP).toInt()] else 0f }

    private fun next(): Job = synchronized(lock) {
        while (true) {
            val from = cursor * HOP
            if (from + SIZE <= end) {
                val talk = covered(from) >= TALK
                if (talk && from >= end - KEEP && from >= begin) return Job.Listen(cursor, piece(from, SIZE), round)
                if (talk || finalTo >= from + SIZE || end - from - SIZE > PATIENCE || ending) return Job.Skip
            }
            if (splitter != null && !splitterFailed) {
                // the words of a chunk are known by the time the windows in it are done
                while (nextChunk + Chunk.SIZE <= end && (nextChunk < end - KEEP || cursor * HOP >= nextChunk + Chunk.SIZE - SIZE && covered(nextChunk, Chunk.SIZE) < SOME)) nextChunk += Chunk.STEP
                val whole = nextChunk + Chunk.SIZE <= end && cursor * HOP >= nextChunk + Chunk.SIZE - SIZE
                // at the end also what is left of the last ten seconds
                val rest = ending && from + SIZE > end && nextChunk + Chunk.STEP / 2 < end && covered(nextChunk, Chunk.SIZE) >= SOME / 2
                if (whole || rest) return Job.Split(nextChunk, piece(nextChunk, Chunk.SIZE), round).also { nextChunk += Chunk.STEP }
            }
            // also when it has fallen silent
            if (unseen > 0 && end - Chunk.SIZE >= lookAt) return Job.Look
            if (ending && from + SIZE > end) return Job.End
            lock.wait()
        }
        @Suppress("UNREACHABLE_CODE") Job.End
    }

    private fun work() {
        var net: VoiceEncoder? = null
        var split: SpeechSplitter? = null
        var seen = 0
        try {
            prepareThread()
            while (true) when (val j = next()) {
                Job.End -> { synchronized(lock) { place(cursor - 1) }; if (unseen > 0) look(seen); onChange(); return }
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
                            spoken.removeAll { it.last < (if (splitter == null || splitterFailed) cursor * HOP else minOf(cursor * HOP, nextChunk)) - KEEP }
                        }
                    }
                    onChange()
                }
                is Job.Split -> if (!busy()) {
                    if (j.round != seen) { second.clear(); unseen = 0; lookAt = 0; seen = j.round }
                    val c = try {
                        Chunk.of(j.at, j.pcm, split ?: splitter!!().also { split = it }, net ?: encoder().also { net = it })
                    } catch (e: InterruptedException) { throw e } catch (_: Throwable) { splitterFailed = true; null }   // goes on without
                    if (c != null) { second.add(c); unseen++ }
                }
                Job.Look -> {
                    val at = synchronized(lock) { end - Chunk.SIZE }
                    val t = System.nanoTime()
                    look(seen)
                    // at most a fiftieth of the time, and less often when there is much to compare
                    lookAt = at + maxOf(16_000L * 10, (System.nanoTime() - t) / 1_000_000 * 16 * 50)
                    onChange()
                }
            }
        } catch (_: InterruptedException) {
        } catch (_: Throwable) {
            // text goes on without names
        } finally {
            runCatching { net?.close() }
            runCatching { split?.close() }
        }
    }

    /** Groups all that was said by voice and puts the result in the place of what was shown. */
    private fun look(round: Int) {
        unseen = 0
        val found = second.look()
        if (found.isEmpty()) return
        synchronized(lock) {
            if (round != this.round) return
            val chunks = second.chunks
            val n = ((chunks.last().at - begin) / Chunk.CELL).toInt() + Chunk.CELLS
            // overlapping chunks vote; the middle of a chunk knows best
            val votes = Array(found.size) { FloatArray(n) }
            val both = FloatArray(n)
            val all = FloatArray(n)
            for (c in chunks) {
                val o = ((c.at - begin) / Chunk.CELL).toInt()
                for (i in 0 until Chunk.CELLS) {
                    val w = 1 - kotlin.math.abs(i - Chunk.CELLS / 2) / (Chunk.CELLS * 0.6f)
                    val v = c.cells[i].toInt()
                    all[o + i] += w
                    if (v and Chunk.BOTH != 0) both[o + i] += w
                    for (p in c.parts) if (v and p.bit != 0 && p.group >= 0) votes[p.group][o + i] += w
                }
            }
            val first = IntArray(n) { i -> found.indices.maxByOrNull { votes[it][i] }!!.let { if (votes[it][i] > 0) it else -1 } }
            val heardAs = List(found.size) { HashMap<Int, Float>() }
            val since = HashMap<Int, Long>()
            for (i in 0 until n) {
                val at = begin + i * Chunk.CELL.toLong() + Chunk.CELL / 2
                val v = voiceAt(at) ?: continue
                if (first[i] >= 0) heardAs[first[i]].merge(v, Chunk.CELL / 16_000f, Float::plus)
            }
            for ((k, w) in windows) w.voice?.let { since.putIfAbsent(voices.resolve(it), k * HOP) }
            // somebody who has only just begun to speak is not in it yet
            val fresh = since.filterValues { it > chunks.last().at }.keys
            val seconds = IntArray(found.size).also { s -> first.forEach { if (it >= 0) s[it]++ } }
            val ids = voices.regroup(found.mapIndexed { g, f -> SecondLook.Group(f.centre, seconds[g] * Chunk.CELL / 16_000f) }, heardAs, fresh)
            val who = IntArray(n)
            val also = IntArray(n)
            for (i in 0 until n) {
                if (first[i] < 0) continue
                who[i] = ids[first[i]]
                if (both[i] * 2 > all[i]) found.indices.filter { it != first[i] && votes[it][i] > 0 }.maxByOrNull { votes[it][i] }?.let { also[i] = ids[it] }
            }
            // of two who speak at once, the text is that of the louder one, whom the first look heard
            for (i in 0 until n) if (also[i] != 0) {
                val loud = windows[Math.floorDiv(begin + i * Chunk.CELL.toLong() + Chunk.CELL / 2 - (SIZE - HOP) / 2, HOP)]?.voice?.let(voices::resolve)
                if (loud == also[i]) { also[i] = who[i]; who[i] = loud }
            }
            // voices that the user named or that are new keep what they had
            val stay = voices.ids().toSet() - ids.toSet()
            if (stay.isNotEmpty()) for (i in 0 until n) {
                val at = begin + i * Chunk.CELL.toLong() + Chunk.CELL / 2
                windows[Math.floorDiv(at - (SIZE - HOP) / 2, HOP)]?.voice?.let(voices::resolve)?.takeIf { it in stay }?.let { who[i] = it; also[i] = 0 }
            }
            this.who = who
            this.also = also
            cells = n
        }
    }

    /** Decides about window [n], now that the one after it is known. */
    private fun place(n: Long) {
        val w = windows[n] ?: return
        if (w.print == null) return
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
        /** A chunk with fewer words than this is not worth a second look. */
        private const val SOME = 0.08f
        /** Words appear sooner than this after they were said. */
        private const val PATIENCE = 16_000 * 3
        /** Cells to look for somebody around a word. */
        private const val NEAR = 4
    }
}
