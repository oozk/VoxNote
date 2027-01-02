package com.offlinetranscriber.live

import com.offlinetranscriber.vocab.CommonWords
import com.offlinetranscriber.vocab.VocabTerm

/**
 * Chooses which vocabulary entries the recogniser listens for, because it takes at most
 * [TinyBoost.MAX_PHRASES]. All other entries still correct the text after it was written.
 */
class ActiveTerms(val phrases: List<String>, val ids: Set<Long>) {
    companion object {
        val NONE = ActiveTerms(emptyList(), emptySet())

        /**
         * First names to warn for and starred terms, then terms heard in this conversation, then the ones heard most
         * before, then the newest. A term that is an ordinary word in all [languages] comes last: the
         * recogniser writes it without help.
         */
        fun choose(terms: List<VocabTerm>, alertNames: List<String>, heard: Set<Long>, languages: List<String>): ActiveTerms {
            val ordinary = HashMap<Long, Boolean>()
            fun isOrdinary(t: VocabTerm) = ordinary.getOrPut(t.id) {
                languages.isNotEmpty() && languages.all { l -> CommonWords.knows(l) && t.phrase.split(' ', '-').all { CommonWords.isCommon(it, l) } }
            }
            val ranked = terms.sortedWith(compareByDescending<VocabTerm> { it.priority }.thenByDescending { it.id in heard }
                .thenBy { isOrdinary(it) }.thenByDescending { it.hitCount }.thenByDescending { it.id })
            val phrases = LinkedHashSet<String>()
            alertNames.forEach { n -> TinyBoost.tidy(n).takeIf { it.isNotEmpty() && phrases.size < TinyBoost.MAX_PHRASES }?.let(phrases::add) }
            val ids = HashSet<Long>()
            for (t in ranked) {
                val p = TinyBoost.tidy(t.phrase)
                if (p.isEmpty()) continue
                if (p !in phrases) { if (phrases.size >= TinyBoost.MAX_PHRASES) break; phrases.add(p) }
                ids.add(t.id)
            }
            return ActiveTerms(phrases.toList(), ids)
        }
    }
}
