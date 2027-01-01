package com.offlinetranscriber.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.offlinetranscriber.export.ExportDocument
import com.offlinetranscriber.export.ExportFormat
import com.offlinetranscriber.export.ExportSegment
import com.offlinetranscriber.util.AppStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What Google Drive, OneDrive or a mail app receives from Share. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ShareFilesTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private fun doc(title: String, text: String) = ExportDocument(title, listOf(ExportSegment(0, 1000, text)))
    private fun read(u: Uri) = ctx.contentResolver.openInputStream(u)!!.use { it.readBytes().decodeToString() }

    // one test: FileProvider remembers its folders per process, and Robolectric changes them per test
    @Test fun sharesReadableFiles() {
        oneTextIsAReadableFile()
        severalTextsWithTheSameTitleStaySeparate()
    }

    @Test fun readsExcelEncodings() {
        assertEquals("Şişli", decodeText("Şişli".toByteArray(charset("windows-1254")), turkish = true))
        assertEquals("Curaçao", decodeText("Curaçao".toByteArray(charset("windows-1252")), turkish = false))
        assertEquals("Şişli", decodeText("\uFEFFŞişli".toByteArray(), turkish = false))
    }

    private fun oneTextIsAReadableFile() {
        val f = ShareFiles.write(AppStorage(ctx).exportDir, listOf(doc("Live 2027-01-01 10.00", "Merhaba, günaydın.")), ExportFormat.TXT)
        val i = ShareFiles.intent(ctx, f, ExportFormat.TXT.mimeType)
        assertEquals(Intent.ACTION_SEND, i.action)
        assertEquals("text/plain", i.type)
        @Suppress("DEPRECATION") val uri = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
        assertEquals("content", uri.scheme)
        assertTrue(uri.lastPathSegment!!.endsWith("Live 2027-01-01 10.00.txt"))
        assertTrue(read(uri).contains("Merhaba, günaydın."))
        assertTrue(i.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(uri, i.clipData!!.getItemAt(0).uri)
    }

    private fun severalTextsWithTheSameTitleStaySeparate() {
        val f = ShareFiles.write(AppStorage(ctx).exportDir, listOf(doc("Meeting", "one"), doc("Meeting", "two"), doc("meeting", "three")), ExportFormat.DOCX)
        assertEquals(listOf("Meeting.docx", "Meeting (2).docx", "meeting (3).docx"), f.map { it.name })
        val i = ShareFiles.intent(ctx, f, ExportFormat.DOCX.mimeType)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, i.action)
        @Suppress("DEPRECATION") assertEquals(3, i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)!!.size)
        assertEquals(3, i.clipData!!.itemCount)
    }
}
