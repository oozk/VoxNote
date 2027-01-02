package com.offlinetranscriber.live

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import kotlin.math.exp

/** Hears in ten seconds of sound who of up to three people speaks when, also through each other. */
interface SpeechSplitter : AutoCloseable {
    /** [pcm]: [Chunk.SIZE] samples. One number per [Chunk.CELLS] cell: bits 0 to 2 are the people, [Chunk.BOTH] = surely more than one. */
    fun split(pcm: FloatArray): ByteArray
    override fun close() {}
}

/** pyannote segmentation 3.0 (MIT) on ONNX Runtime. [model] must be a direct buffer. */
class PyannoteSplitter(model: ByteBuffer) : SpeechSplitter {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = OrtSession.SessionOptions().use { o ->
        o.setIntraOpNumThreads(1)
        o.setInterOpNumThreads(1)
        env.createSession(model, o)
    }
    private val input = session.inputNames.first()

    override fun split(pcm: FloatArray): ByteArray = OnnxTensor.createTensor(env, FloatBuffer.wrap(pcm), longArrayOf(1, 1, pcm.size.toLong())).use { x ->
        session.run(mapOf(input to x)).use { r ->
            val b = (r[0] as OnnxTensor).floatBuffer   // log probabilities, 589 x 7
            val frames = b.remaining() / CLASSES.size
            ByteArray(Chunk.CELLS) { c ->
                val from = c * frames / Chunk.CELLS
                val to = maxOf((c + 1) * frames / Chunk.CELLS, from + 1)
                val p = FloatArray(CLASSES.size) { k -> (from until to).sumOf { exp(b.get(it * CLASSES.size + k).toDouble()) }.toFloat() / (to - from) }
                val best = p.indices.maxByOrNull { p[it] }!!
                (CLASSES[best] or if (p[4] + p[5] + p[6] >= SURELY_BOTH) Chunk.BOTH else 0).toByte()
            }
        }
    }

    override fun close() = session.close()

    private companion object {
        val CLASSES = intArrayOf(0, 1, 2, 4, 3, 5, 6)
        const val SURELY_BOTH = 0.65f
    }
}

/** Ten seconds of a conversation, in cells of 50 ms; every five seconds a new one starts. [at]: its first sample. */
class Chunk(val at: Long, val cells: ByteArray, val parts: List<Part>) {
    /** One person's share of a chunk. [print] is made of the sound in which only this person speaks. */
    class Part(val bit: Int, val seconds: Float, val print: FloatArray?) { var group = -1 }

    companion object {
        const val SIZE = 160_000
        const val STEP = 80_000L
        const val CELL = 800
        const val CELLS = SIZE / CELL
        const val BOTH = 8
        private const val LONGEST = 80_000
        private const val SHORTEST = 6_400

        /** Listens to [pcm], which starts at sample [at]. Null when nobody speaks. */
        fun of(at: Long, pcm: FloatArray, splitter: SpeechSplitter, encoder: VoiceEncoder): Chunk? {
            val cells = splitter.split(pcm)
            val parts = (0..2).mapNotNull { k ->
                val bit = 1 shl k
                if (cells.count { it.toInt() and bit != 0 } < 5) return@mapNotNull null
                val alone = cells.indices.filter { cells[it].toInt() and 7 == bit }
                val own = alone.take(LONGEST / CELL)
                val print = if (own.size * CELL < SHORTEST) null else encoder.print(FloatArray(own.size * CELL) { pcm[own[it / CELL] * CELL + it % CELL] })
                Part(bit, alone.size * CELL / 16_000f, print)
            }
            return if (parts.isEmpty()) null else Chunk(at, cells, parts)
        }
    }
}

/**
 * Looks at a whole conversation again and groups everything that was said by voice. With more to compare than at
 * the moment itself, it corrects earlier mistakes. Measured in docs/TESTING.md. Not thread-safe.
 */
class SecondLook {
    /** Parts that surely belong together, to keep long conversations cheap. [mean] is the average of their prints. */
    private class Item(val mean: FloatArray, val size: Int, val weight: Float) { var group = -1 }

    /** One voice. [seconds]: of its speech. */
    class Group(val centre: FloatArray, val seconds: Float)

    val chunks = ArrayList<Chunk>()
    private val items = ArrayList<Item>()

    fun add(c: Chunk) {
        chunks.add(c)
        for (p in c.parts) if (p.print != null && p.seconds >= CLEAR) items.add(Item(p.print, 1, minOf(p.seconds, 5f)))
    }

    fun clear() { chunks.clear(); items.clear() }

    /** The voices of the conversation so far. Every [Chunk.Part] then knows its group, or -1. */
    fun look(): List<Group> {
        if (items.size < 2) return emptyList()
        val n = tree(items)
        var groups = pick((0 until n).map { g -> sum(items.filter { it.group == g }) })
        repeat(3) {
            // joins voices that are one person, then gives everything to the voice it is most like
            val l = groups.toMutableList()
            while (l.size > 1) {
                var a = 0; var b = 1; var best = -1f
                for (i in l.indices) for (j in i + 1 until l.size) { val d = dot(l[i].centre, l[j].centre); if (d > best) { best = d; a = i; b = j } }
                if (best < Voices.JOIN) break
                l[a] = Sum(FloatArray(l[a].vector.size) { l[a].vector[it] + l[b].vector[it] }, l[a].weight + l[b].weight)
                l.removeAt(b)
            }
            for (x in items) x.group = l.indices.maxByOrNull { dot(l[it].centre, x.mean) }!!
            groups = pick(l.indices.map { g -> items.filter { it.group == g } }.filter { it.isNotEmpty() }.map(::sum))
        }
        for (x in items) x.group = groups.indices.maxByOrNull { dot(groups[it].centre, x.mean) }!!
        for (c in chunks) assign(c, groups)
        if (items.size > MOST) compact()
        // chunks overlap by half, so everything was heard twice
        return groups.map { Group(it.centre, it.weight / 2) }
    }

    private class Sum(val vector: FloatArray, val weight: Float) { val centre = vector.unit() }
    private fun sum(l: List<Item>): Sum {
        val v = FloatArray(l[0].mean.size)
        for (x in l) for (i in v.indices) v[i] += x.mean[i] * x.weight
        return Sum(v, l.sumOf { it.weight.toDouble() }.toFloat())
    }

    /** Leaves out what is no voice of its own: a little speech that is like somebody who spoke more. */
    private fun pick(all: List<Sum>): List<Sum> {
        val out = ArrayList<Sum>()
        for (s in all.sortedByDescending { it.weight }) if (out.isEmpty() || s.weight >= ENOUGH || s.weight >= LITTLE && out.all { dot(it.centre, s.centre) < UNLIKE + MORE * (s.weight - LITTLE) / (ENOUGH - LITTLE) }) out.add(s)
        return out
    }

    /** Two people in one chunk are two people, also when their voices are alike. */
    private fun assign(c: Chunk, groups: List<Sum>) {
        val p = c.parts.filter { it.print != null }
        c.parts.forEach { it.group = -1 }
        if (p.isEmpty()) return
        val like = p.map { x -> FloatArray(groups.size) { dot(groups[it].centre, x.print!!) } }
        var best = -Float.MAX_VALUE
        val now = IntArray(p.size)
        fun go(i: Int, used: Long, score: Float) {
            if (i == p.size) { if (score > best) { best = score; for (k in p.indices) p[k].group = now[k] }; return }
            for (g in groups.indices) if (used shr (g and 63) and 1L == 0L) { now[i] = g; go(i + 1, used or (1L shl (g and 63)), score + like[i][g]) }
            if (p.size - i > groups.size - java.lang.Long.bitCount(used)) { now[i] = groups.indices.maxByOrNull { like[i][it] }!!; go(i + 1, used, score + like[i][now[i]] - 2) }
        }
        go(0, 0, 0f)
    }

    /** Average-linkage clustering down to [TREE] likeness, by following nearest neighbours. Sets [Item.group]; returns the number of groups. */
    private fun tree(x: List<Item>): Int {
        val n = x.size
        val like = Array(n) { i -> FloatArray(n) { j -> if (j < i) dot(x[i].mean, x[j].mean) else 0f } }
        for (i in 0 until n) for (j in i + 1 until n) like[i][j] = like[j][i]
        val size = IntArray(n) { x[it].size }
        val into = IntArray(n) { it }
        val alive = BooleanArray(n) { true }
        val chain = ArrayList<Int>()
        var left = n
        while (left > 1) {
            if (chain.isEmpty()) chain.add(alive.indexOf(true))
            val a = chain.last()
            val before = chain.getOrNull(chain.size - 2) ?: -1
            var b = before
            var best = if (before >= 0) like[a][before] else -2f
            for (j in 0 until n) if (alive[j] && j != a && like[a][j] > best) { best = like[a][j]; b = j }
            if (b != before) { chain.add(b); continue }
            chain.removeAt(chain.lastIndex)
            chain.removeAt(chain.lastIndex)
            // nothing is nearer to these two than they are to each other, and that is too far: both are finished
            if (best < TREE) { alive[a] = false; alive[b] = false; left -= 2; continue }
            for (j in 0 until n) if (alive[j] && j != a && j != b) { val v = (like[a][j] * size[a] + like[b][j] * size[b]) / (size[a] + size[b]); like[a][j] = v; like[j][a] = v }
            size[a] += size[b]
            into[b] = a
            alive[b] = false
            left--
        }
        val ids = HashMap<Int, Int>()
        for (i in 0 until n) { var r = i; while (into[r] != r) r = into[r]; x[i].group = ids.getOrPut(r) { ids.size } }
        return ids.size
    }

    /** Puts pairs of old parts that were found to be the same voice together. */
    private fun compact() {
        val old = items.size * 3 / 4
        val out = ArrayList<Item>()
        val waiting = HashMap<Int, Item>()
        items.forEachIndexed { i, x ->
            val w = if (i < old) waiting.remove(x.group) else null
            if (w == null) { if (i < old) waiting[x.group] = x else out.add(x) }
            else { val s = w.size + x.size; out.add(Item(FloatArray(x.mean.size) { (w.mean[it] * w.size + x.mean[it] * x.size) / s }, s, w.weight + x.weight).also { it.group = x.group }) }
        }
        items.clear()
        items.addAll(waiting.values)
        items.addAll(out)
    }

    private companion object {
        const val CLEAR = 1.5f
        const val TREE = 0.5f
        const val ENOUGH = 20f
        const val LITTLE = 5f
        const val UNLIKE = 0.45f
        /** The more somebody said, the more they may sound like another. */
        const val MORE = 0.15f
        const val MOST = 1200
    }
}
