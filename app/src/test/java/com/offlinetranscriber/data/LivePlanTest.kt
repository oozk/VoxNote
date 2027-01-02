package com.offlinetranscriber.data

import com.offlinetranscriber.live.LiveParagraph
import org.junit.Assert.assertEquals
import org.junit.Test

class LivePlanTest {
    private fun p(raw: String, at: Long = 0, language: String = "en") = LiveParagraph(at, at + 1000, language, raw, raw)
    private fun s(id: Long, raw: String, text: String = raw, at: Long = 0) = SegmentEntity(id = id, transcriptionId = 1, position = id.toInt(), startMs = at, endMs = at + 1000, originalText = raw, text = text, edited = raw != text)
    private fun plan(stored: List<SegmentEntity>, vararg p: LiveParagraph) = LivePlan.make(stored, p.toList()).map { when (it) { is LivePlan.Keep -> "=" + it.segment.text; is LivePlan.Fresh -> it.rest ?: p[it.paragraph].raw } }

    @Test fun nothingEdited() = assertEquals(listOf("=a b", "c d e"), plan(listOf(s(1, "a b"), s(2, "c d")), p("a b"), p("c d e")))

    @Test fun whatIsSaidAfterAnEditedPartFollowsIt() {
        assertEquals(listOf("=a b", "=EDIT", "e f"), plan(listOf(s(1, "a b"), s(2, "c d", "EDIT")), p("a b"), p("c d e f")))
        // and the time after that, with more words still
        assertEquals(listOf("=a b", "=EDIT", "e f g", "new"), plan(listOf(s(1, "a b"), s(2, "c d", "EDIT"), s(3, "e f")), p("a b"), p("c d e f g"), p("new")))
        // nothing new: the row stays
        assertEquals(listOf("=a b", "=EDIT", "=e f"), plan(listOf(s(1, "a b"), s(2, "c d", "EDIT"), s(3, "e f")), p("a b"), p("c d e f")))
    }

    @Test fun theEditedPartWasSplitBecauseSomeoneElseSpoke() =
        assertEquals(listOf("=EDIT", "e f"), plan(listOf(s(1, "a b c d", "EDIT")), p("a b"), p("c d"), p("e f")))

    @Test fun twoEdits() =
        assertEquals(listOf("=ONE", "c", "=TWO", "f"), plan(listOf(s(1, "a b", "ONE"), s(2, "d e", "TWO")), p("a b c"), p("d e f")))

    @Test fun heardAgainInAnotherLanguage() =
        assertEquals(listOf("=EDIT", "later"), plan(listOf(s(1, "what is this", "EDIT", at = 0)), p("wat is dit", 0, "nl"), p("later", 5000)))
}
