package com.offlinetranscriber.vocab

import com.offlinetranscriber.data.AppSettings
import com.offlinetranscriber.live.LiveController
import com.offlinetranscriber.ui.ordinaryWarning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The clean-up and My Vocabulary never change what people really said. */
class FaithfulTextTest {
    private fun polish(text: String, language: String, vararg terms: VocabTerm) = LiveController.polisher(AppSettings(), terms.toList(), null)(text, language)
    private fun terms(vararg p: String) = Array(p.size) { VocabTerm(it + 1L, p[it]) }
    private val sentences = javaClass.classLoader!!.getResource("sentences.tsv")!!.readText().lines().filter { '\t' in it }.map { it.split("\t") }

    @Test fun repeatedDigitsStay() {
        for ((l, s) in listOf("en" to "My number is 0470 22 22 22.", "nl" to "Mijn nummer is 0470 22 22 22.", "fr" to "Mon numéro est le 06 22 22 22 41.",
            "de" to "Die Nummer ist 030 11 11 11.", "tr" to "Numaram 0532 222 22 22.", "en" to "The code is 7 7 7 7.", "en" to "Dial five five five now.")) assertEquals(s.filterNot(Char::isWhitespace), polish(s, l).filterNot(Char::isWhitespace))
    }

    @Test fun meaningfulWordsAreNotFillers() {
        for ((l, s) in listOf("tr" to "Bir şey var mı?", "tr" to "Hiçbir şey almadım.", "es" to "Este libro es mío.", "en" to "She works in the ER.", "nl" to "Nee, nee, nee.", "en" to "No, no, no, do not take it."))
            assertEquals(s.filterNot(Char::isWhitespace), polish(s, l).filterNot(Char::isWhitespace))
    }

    @Test fun ordinarySentencesAreNotTouched() {
        assertTrue(sentences.size >= 400)
        for ((l, s) in sentences) assertEquals(s.filterNot(Char::isWhitespace), polish(s, l).filterNot(Char::isWhitespace))
    }

    @Test fun capitalsAndSpacesOfKeywordsAreCorrectedLive() {
        val v = terms("Shimadzu", "Thermo Fisher", "Onur Ozkan", "eCTD")
        assertEquals("we use Shimadzu today", polish("we use shimadzu today", "en", *v))
        assertEquals("Thermo Fisher sent it", polish("thermofisher sent it", "en", *v))
        assertEquals("Onur Ozkan is here", polish("onur ozkan is here", "en", *v))
        assertEquals("She takes semaglutide. Semaglutide works.", polish("She takes Semaglutide. Semaglutide works.", "en", *terms("semaglutide")))
        assertEquals("it is in Smartsheet now", polish("it is in smart sheet now", "en", *terms("Smartsheet")))
        assertEquals("maar ten eerste", polish("maar ten eerste", "nl", *terms("Maarten")))
        assertEquals("the eCTD is ready", polish("the ectd is ready", "en", *v))
    }

    /** 109 names against 500 ordinary sentences: what the app changes by itself. */
    @Test fun namesAreNotPutIntoOrdinarySentences() {
        val e = CorrectionEngine(NAMES.split(" ").mapIndexed { i, n -> VocabTerm(i + 1L, n) })
        val changed = sentences.flatMap { (l, s) -> CorrectionEngine.certain(e.analyze(0, s, l).first, AppSettings().autoApplyThreshold).filter { it.original != it.replacement }.map { "$l ${it.original} > ${it.replacement}" } }
        println("CHANGED BY MISTAKE: $changed")
        assertTrue("$changed", changed.size <= 1)
    }

    @Test fun aNameThatIsAlsoAWordStaysAWord() {
        assertEquals("open the windows", polish("open the windows", "en", *terms("Windows")))
        assertEquals("she gave a good impression", polish("she gave a good impression", "en", *terms("Impression")))
    }

    @Test fun warnsForAWrongSpellingThatIsAWord() {
        assertNotNull(ordinaryWarning("Zwicky", listOf("quickly")))
        assertNull(ordinaryWarning("Shimadzu", listOf("shimadsu", "Shimadzu")))
    }

    private companion object {
        const val NAMES = "Wegovy Lantus Roche Sanofi Merck Pfizer Basel Leuven Novartis Maarten Janssen Kaya Deniz Siemens Bayer Keytruda Ozempic Onur Elif Joris Anke Wouter Mertens Peeters Danaher Cytiva Lonza Biogen Moderna Illumina Waters Bruker Eppendorf Merkez Zaventem Mechelen Hasselt Kortrijk Databricks Snowflake Tableau Workday Salesforce Smartsheet Miro Figma Jira Confluence GxP eCTD CAPA LIMS " +
            "Agilent Healthineers Kubernetes Ozkan Qualtrics Sartorius Shimadzu Veeva Zwicky pembrolizumab semaglutide tirzepatide Genentech AstraZeneca GlaxoSmithKline Takeda Regeneron Amgen Gilead Accenture Deloitte Capgemini Cognizant Infosys ServiceNow Atlassian Terraform Postgres Grafana Ankara Istanbul Antwerpen Gent Brugge Namur Charleroi Lieve Katrien Pieter Hendrik Annelies Mehmet Ayşe Fatma Zeynep Emre Burak Selin Aylin Sophie Camille Mathieu Guillaume Jürgen Matthias Katharina Stefanie"
    }
}
