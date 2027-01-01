package com.offlinetranscriber.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinetranscriber.export.ExportDocument
import com.offlinetranscriber.export.ExportFormat
import com.offlinetranscriber.export.Exporters
import com.offlinetranscriber.util.AppStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Hands texts as files to another app (Google Drive, OneDrive, mail…) or saves one on the phone. */
@Composable
fun ExportDialog(documents: suspend () -> List<ExportDocument>, onDismiss: () -> Unit, count: Int = 1) {
    val app = LocalApp.current
    val c = app.appVm.container
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by c.settings.settings.collectAsStateWithLifecycle(null)
    var chosen by remember { mutableStateOf<ExportFormat?>(null) }
    val format = chosen ?: settings?.exportFormat ?: ExportFormat.TXT
    var toSave by remember { mutableStateOf<ExportDocument?>(null) }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(format.mimeType)) { uri: Uri? ->
        val doc = toSave
        if (uri != null && doc != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(Exporters.exportToBytes(doc, format)) } } }
                .onSuccess { app.snackbar.showSnackbar("Saved") }.onFailure { app.snackbar.showSnackbar("Saving failed: ${it.message}") }
            onDismiss()
        }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (count == 1) "Share or save" else "Share $count texts") },
        text = {
            Column {
                ExportFormat.entries.forEach { f ->
                    Row(Modifier.fillMaxWidth().selectable(f == format) { chosen = f }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(f == format, { chosen = f }); Text(f.label)
                    }
                }
                Text("Share sends the file to an app you choose, such as Google Drive or OneDrive. That app uploads it; VoxNote stays offline.",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button(onClick = {
                scope.launch {
                    runCatching {
                        val files = withContext(Dispatchers.IO) { ShareFiles.write(c.storage.exportDir, documents(), format) }
                        ctx.startActivity(Intent.createChooser(ShareFiles.intent(ctx, files, format.mimeType), null))
                    }.onFailure { app.snackbar.showSnackbar("Sharing failed: ${it.message}") }
                    onDismiss()
                }
            }) { Text("Share…") }
        },
        dismissButton = {
            if (count == 1) TextButton(onClick = {
                scope.launch {
                    runCatching { documents().single() }
                        .onSuccess { toSave = it; saver.launch(AppStorage.sanitize("${it.title}.${format.extension}")) }
                        .onFailure { app.snackbar.showSnackbar("Saving failed: ${it.message}") }
                }
            }) { Text("Save to phone") }
        })
}

object ShareFiles {
    /** One file per document; texts with the same title get different names. */
    fun write(dir: File, documents: List<ExportDocument>, format: ExportFormat): List<File> {
        val used = HashSet<String>()
        return documents.map { d ->
            var name = AppStorage.sanitize("${d.title}.${format.extension}")
            var n = 2
            while (!used.add(name.lowercase())) name = AppStorage.sanitize("${d.title} (${n++}).${format.extension}")
            File(dir, name).also { f -> f.outputStream().use { Exporters.export(d, format, it) } }
        }
    }

    fun intent(ctx: Context, files: List<File>, mimeType: String): Intent {
        val uris = files.map { FileProvider.getUriForFile(ctx, ctx.packageName + ".files", it) }
        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]).putExtra(Intent.EXTRA_SUBJECT, files[0].nameWithoutExtension)
            else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        // the clip data carries the read permission to whichever app is chosen
        i.clipData = ClipData.newUri(ctx.contentResolver, files[0].name, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
        return i.setType(mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
