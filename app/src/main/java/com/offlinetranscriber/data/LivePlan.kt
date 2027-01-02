package com.offlinetranscriber.data

import com.offlinetranscriber.live.LiveParagraph

/**
 * How the saved parts of a live text follow from the text on screen. Parts that the user edited stay as they
 * are. What was said after such a part, also when it went on in the same paragraph, becomes a part of its own.
 */
internal object LivePlan {
    sealed interface Slot
    /** A saved part that stays. [paragraph]: the paragraph that it is equal to, or -1. */
    class Keep(val segment: SegmentEntity, val paragraph: Int) : Slot
    /** Text that is not saved yet: all of [paragraph] or, with [rest], only its last words. */
    class Fresh(val paragraph: Int, val rest: String? = null) : Slot

    fun make(stored: List<SegmentEntity>, paragraphs: List<LiveParagraph>): List<Slot> {
        val out = ArrayList<Slot>()
        val same = stored.zip(paragraphs).takeWhile { (s, p) -> s.originalText == p.raw }.size
        for (i in 0 until same) out.add(Keep(stored[i], i))
        val left = stored.drop(same)
        if (left.none { it.edited }) {
            for (i in same until paragraphs.size) out.add(Fresh(i))
            return out
        }

        val words = paragraphs.map { it.raw.split(SPACES).filter(String::isNotEmpty) }
        var p = same      // the next paragraph ...
        var w = 0         // ... and how many of its words have a place already
        val reusable = left.filter { !it.edited }.groupByTo(HashMap()) { it.originalText }
        fun fresh(until: Int, untilWord: Int = 0) {
            while (p < until || p == until && w < untilWord) {
                val end = if (p == until) untilWord else words[p].size
                val whole = w == 0 && end == words[p].size
                val raw = if (whole) paragraphs[p].raw else words[p].subList(w, end).joinToString(" ")
                if (raw.isNotEmpty() || whole) out.add(reusable[raw]?.removeFirstOrNull()?.let { Keep(it, if (whole) p else -1) } ?: Fresh(p, raw.takeIf { !whole }))
                if (p == until) { w = end; return }
                p++
                w = 0
            }
        }
        for (e in left.filter { it.edited }) {
            val its = e.originalText.orEmpty().split(SPACES).filter(String::isNotEmpty)
            val at = find(words, paragraphs, p, w, its)
            if (at != null) {
                fresh(at.first, at.second)
                out.add(Keep(e, -1))
                p = at.third.first
                w = at.third.second
            } else {
                // heard differently since (another language): go by the time
                fun middle(i: Int) = (paragraphs[i].startMs + paragraphs[i].endMs) / 2
                var to = p
                while (to < paragraphs.size && middle(to) < e.startMs) to++
                if (to > p) fresh(to)
                out.add(Keep(e, -1))
                while (p < paragraphs.size && middle(p) <= e.endMs) { p++; w = 0 }
            }
            if (p < paragraphs.size && w >= words[p].size && w > 0) { p++; w = 0 }
        }
        fresh(paragraphs.size)
        return out
    }

    /** The place from ([p], [w]) on where [its] words are said: start paragraph, start word and the end. */
    private fun find(words: List<List<String>>, paragraphs: List<LiveParagraph>, p: Int, w: Int, its: List<String>): Triple<Int, Int, Pair<Int, Int>>? {
        if (its.isEmpty()) return null
        for (sp in p until words.size) for (sw in (if (sp == p) w else 0)..(words[sp].size - 1)) {
            if (words[sp][sw] != its[0]) continue
            var a = sp
            var b = sw
            var n = 0
            while (n < its.size && a < words.size) {
                if (b == words[a].size) { a++; b = 0; continue }
                if (words[a][b] != its[n]) break
                n++
                b++
            }
            if (n == its.size) return Triple(sp, sw, a to b)
        }
        return null
    }

    private val SPACES = Regex("""\s+""")
}
