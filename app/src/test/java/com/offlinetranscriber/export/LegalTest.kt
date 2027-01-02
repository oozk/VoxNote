package com.offlinetranscriber.export

import com.offlinetranscriber.ui.Legal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LegalTest {
    @Test fun theNoticeIsTheSameEverywhere() {
        val notice = Legal.read("notice")
        assertTrue(Legal.COPYRIGHT in notice)
        assertEquals("LICENSE and resources/legal/notice.txt differ", notice, File("../LICENSE").readText().trim())
        assertTrue("mac/build.gradle.kts has another notice", "copyright = \"${Legal.COPYRIGHT}\"" in File("../mac/build.gradle.kts").readText())
    }

    @Test fun everyLicenceTextIsInTheApp() {
        (Legal.phone + Legal.mac).forEach { p -> p.text.forEach { assertTrue("${p.name}: $it", Legal.read(it).length > 900) } }
    }
}
