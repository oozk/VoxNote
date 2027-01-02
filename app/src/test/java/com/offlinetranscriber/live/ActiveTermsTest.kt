package com.offlinetranscriber.live

import com.offlinetranscriber.vocab.VocabTerm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveTermsTest {
    private val many = (1L..800L).map { VocabTerm(it, "Keyword$it", hitCount = if (it == 50L) 9 else 0) }

    @Test fun starsThenHeardThenUsedThenNewest() {
        val list = many.map { if (it.id == 3L) it.copy(priority = true) else it } + VocabTerm(900, "water")
        val a = ActiveTerms.choose(list, listOf("Onur"), setOf(7L), listOf("en"))
        assertEquals(TinyBoost.MAX_PHRASES, a.phrases.size)
        assertEquals(listOf("Onur", "Keyword3", "Keyword7", "Keyword50", "Keyword800"), a.phrases.take(5))
        assertTrue(3L in a.ids && 7L in a.ids && 50L in a.ids)
        assertFalse("an ordinary word needs no help", 900L in a.ids)
        assertEquals(TinyBoost.MAX_PHRASES - 1, a.ids.size)
    }

    @Test fun allOfAShortList() {
        val a = ActiveTerms.choose(many.take(5), listOf("Keyword2"), emptySet(), listOf("en"))
        assertEquals(5, a.phrases.size)
        assertEquals((1L..5L).toSet(), a.ids)
    }
}
