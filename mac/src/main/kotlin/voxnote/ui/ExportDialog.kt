package com.offlinetranscriber.ui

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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinetranscriber.export.ExportDocument
import com.offlinetranscriber.export.ExportFormat
import com.offlinetranscriber.export.Exporters
import com.offlinetranscriber.util.AppStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Saves a text as a file, or hands texts as files to macOS's share menu. */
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
            runCatching { withContext(Dispatchers.IO) { uri.file.writeBytes(Exporters.exportToBytes(doc, format)) } }
                .onSuccess { app.appVm.messages.trySend("Saved as ${uri.file.name}") }.onFailure { app.appVm.messages.trySend("Saving failed: ${it.message}") }
            onDismiss()
        }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (count == 1) "Save or share" else "Share $count texts") },
        text = {
            Column {
                ExportFormat.entries.forEach { f ->
                    Row(Modifier.fillMaxWidth().selectable(f == format) { chosen = f }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(f == format, { chosen = f }); Text(f.label)
                    }
                }
                Text("Share opens the Mac's share menu, for example Mail, Messages or AirDrop. The app you choose there sends the file; VoxNote stays offline.",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            if (count == 1) Button(onClick = {
                scope.launch {
                    runCatching { documents().single() }
                        .onSuccess { toSave = it; saver.launch(AppStorage.sanitize("${it.title}.${format.extension}")) }
                        .onFailure { app.appVm.messages.trySend("Saving failed: ${it.message}") }
                }
            }) { Text("Save…") }
        },
        dismissButton = {
            TextButton(onClick = {
                scope.launch {
                    runCatching {
                        val files = withContext(Dispatchers.IO) { ShareFiles.write(c.storage.exportDir, documents(), format) }
                        onDismiss()
                        ctx.startActivity(ShareFiles.intent(ctx, files, format.mimeType))
                    }.onFailure { app.appVm.messages.trySend("Sharing failed: ${it.message}"); onDismiss() }
                }
            }) { Text("Share…") }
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

    @Suppress("UNUSED_PARAMETER")
    fun intent(ctx: Context, files: List<File>, mimeType: String) = Intent(Intent.ACTION_SEND).also { it.files = files }
}
