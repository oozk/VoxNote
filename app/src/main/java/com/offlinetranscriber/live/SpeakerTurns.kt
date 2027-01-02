package com.offlinetranscriber.live

/** Divides the words of a paragraph among the people who said them. */
object SpeakerTurns {
    /** Times in samples (16 kHz). [speaker]: who was heard at that moment; [also]: who spoke through it. */
    class Word(val from: Long, val to: Long, val endsSentence: Boolean, val speaker: Int?, val also: Int? = null)
    /** [also]: this was said while that person spoke too. */
    data class Turn(val from: Int, val to: Int, val speaker: Int?, val also: Int? = null)

    /**
     * Voices are located to about half a second, words much better. So a change of speaker moves to the nearest
     * end of a sentence or pause, and somebody who seems to say a word or two in the middle of a sentence is ignored.
     */
    fun split(words: List<Word>): List<Turn> {
        if (words.isEmpty()) return emptyList()
        val who = words.map { it.speaker }.toMutableList()
        // unknown words belong to whoever spoke before, or else after
        for (i in 1 until who.size) if (who[i] == null) who[i] = who[i - 1]
        for (i in who.size - 2 downTo 0) if (who[i] == null) who[i] = who[i + 1]

        fun isBreak(i: Int) = i == 0 || i == words.size || words[i - 1].endsSentence || words[i].from - words[i - 1].to >= PAUSE
        fun cuts() = (1 until who.size).filter { who[it] != who[it - 1] }
        // from left to right: move each change to a better place nearby
        var done = 0
        while (true) {
            val c = cuts().firstOrNull { it > done } ?: break
            val at = words[c].from
            val next = cuts().firstOrNull { it > c } ?: words.size
            val best = (done + 1 until next).filter { isBreak(it) && kotlin.math.abs(words[it].from - at) <= REACH }.minByOrNull { kotlin.math.abs(words[it].from - at) } ?: c
            if (best < c) for (i in best until c) who[i] = who[c] else for (i in c until best) who[i] = who[c - 1]
            done = best
        }
        // somebody's few words without a sentence of their own go to the neighbour
        while (true) {
            val b = listOf(0) + cuts() + words.size
            if (b.size <= 2) break
            fun length(k: Int) = words[b[k + 1] - 1].to - words[b[k]].from
            val k = (0 until b.size - 1).filter { length(it) < SHORT && !(isBreak(b[it]) && isBreak(b[it + 1])) }.minByOrNull(::length) ?: break
            val other = when { k == 0 -> who[b[1]]; k == b.size - 2 || !isBreak(b[k]) -> who[b[k] - 1]; else -> who[b[k + 1]] }
            for (i in b[k] until b[k + 1]) who[i] = other
        }
        val b = listOf(0) + cuts() + words.size
        return b.zipWithNext { x, y -> Turn(x, y, who[x]) }.flatMap { together(words, it) }
    }

    /** Sets a passage apart in which two people speak at once. A word or two is not worth a mark. */
    private fun together(words: List<Word>, t: Turn): List<Turn> {
        // the turn can belong to either of the two
        fun other(i: Int) = words[i].also?.let { a -> if (a != t.speaker) a else words[i].speaker?.takeIf { it != t.speaker } }
        fun both(i: Int) = other(i) != null
        val out = ArrayList<Turn>()
        var done = t.from
        var i = t.from
        while (i < t.to) {
            if (!both(i)) { i++; continue }
            var end = i + 1
            while (end < t.to && (both(end) || end + 1 < t.to && both(end + 1))) end++
            if ((words[end - 1].to - words[i].from).let { it >= AT_ONCE || end - i >= 3 && it >= AT_ONCE / 2 }) {
                // a single word left over on either side goes along
                val from = if (i - done <= 1) done else i
                val to = if (t.to - end <= 1) t.to else end
                if (from > done) out.add(t.copy(from = done, to = from))
                out.add(Turn(from, to, t.speaker, (i until end).mapNotNull(::other).groupingBy { it }.eachCount().maxByOrNull { it.value }!!.key))
                done = to
                i = to
            } else i = end
        }
        if (done < t.to) out.add(t.copy(from = done))
        return out
    }

    private const val PAUSE = 16_000 * 3L / 10
    private const val REACH = 16_000 * 11L / 10
    private const val AT_ONCE = 12_800L   // 0.8 s
    private const val SHORT = 16_000 * 12L / 10
}
