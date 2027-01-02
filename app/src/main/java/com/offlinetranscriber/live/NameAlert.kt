package com.offlinetranscriber.live

/** Notices when one of [names] is said, also while the sentence is still going on. */
class NameAlert(names: List<String>) {
    private val patterns = names.map { it.trim() }.filter { it.isNotEmpty() }
        .map { Regex("(?<![\\p{L}\\p{N}])${Regex.escape(it)}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE) }
    private val counted = ArrayList<Pair<LiveParagraph, Int>>()   // finished paragraphs are counted once
    private var before = -1
    private var quietUntil = 0L

    private fun count(s: String) = patterns.sumOf { it.findAll(s).count() }

    /**
     * True when a name was heard since the last call, at most once every [QUIET_MS] because words being
     * recognised still change. The first call only notes what is already there.
     */
    fun heard(text: LiveText, now: Long): Boolean {
        while (counted.size > text.paragraphs.size) counted.removeAt(counted.lastIndex)
        text.paragraphs.forEachIndexed { i, p ->
            if (counted.getOrNull(i)?.first !== p) {
                val entry = p to if (p.typed) 0 else count(p.text)
                if (i < counted.size) counted[i] = entry else counted.add(entry)
            }
        }
        val n = counted.sumOf { it.second } + count(text.partial)
        val more = before in 0 until n
        before = n
        if (!more || now < quietUntil) return false
        quietUntil = now + QUIET_MS
        return true
    }

    private companion object { const val QUIET_MS = 4_000L }
}
