package com.offlinetranscriber.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinetranscriber.data.JobStatus
import com.offlinetranscriber.data.TranscriptionEntity
import com.offlinetranscriber.util.Format
import com.offlinetranscriber.util.Languages
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HistoryScreen() {
    val app = LocalApp.current
    val c = app.appVm.container
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val history by c.transcriptions.history.collectAsStateWithLifecycle(emptyList())
    val previews by c.transcriptions.previews.collectAsStateWithLifecycle(emptyList())
    val previewMap = previews.associate { it.id to it.preview.orEmpty() }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<Long>()) }
    var sharing by remember { mutableStateOf<List<Long>>(emptyList()) }
    BackHandler(selected.isNotEmpty()) { selected = emptySet() }
    var deleting by remember { mutableStateOf<TranscriptionEntity?>(null) }
    var deletingMany by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var menu by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf(emptySet<Long>()) }
    LaunchedEffect(query, history) { found = if (query.isBlank()) emptySet() else c.transcriptions.search(query.trim()) }
    val shown = history.filter { query.isBlank() || it.title.contains(query.trim(), true) || it.id in found }

    Column(Modifier.fillMaxSize()) {
        AppTopBar(if (selected.isEmpty()) "History" else "${selected.size} selected") {
            if (selected.isNotEmpty()) IconButton(onClick = { sharing = history.map { it.id }.filter { it in selected } }) { Icon(Icons.Filled.IosShare, "Share selected") }
            if (selected.isNotEmpty()) IconButton(onClick = { deletingMany = selected }) { Icon(Icons.Filled.Delete, "Delete selected") }
            if (history.isNotEmpty()) IconButton(onClick = { menu = true }) {
                Icon(Icons.Filled.MoreVert, "More")
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Share all as files") }, onClick = { menu = false; sharing = history.map { it.id }.filter { previewMap[it].orEmpty().isNotBlank() } })
                    DropdownMenuItem(text = { Text("Delete all history", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; deletingMany = history.map { it.id }.toSet() })
                }
            }
        }
        LazyColumn(contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, leadingIcon = { Icon(Icons.Filled.Search, null) },
                    placeholder = { Text("Search titles and text") })
            }
            if (history.isEmpty()) item { InfoBanner("Nothing here yet. The text of live transcriptions and audio files is kept here.") }
            else item { Text("Hold a text to select several, then share or delete them together.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(shown, key = { it.id }) { t ->
                val hasText = previewMap[t.id].orEmpty().isNotBlank()
                fun toggle() { if (hasText) selected = if (t.id in selected) selected - t.id else selected + t.id }
                SectionCard(null, Modifier.combinedClickable(onLongClick = { toggle() }) {
                    if (selected.isNotEmpty()) toggle() else app.go(if (t.status == JobStatus.COMPLETED || previewMap[t.id].orEmpty().isNotBlank()) "transcript/${t.id}?find=${android.net.Uri.encode(query.trim())}" else "transcribe?job=${t.id}")
                }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (selected.isNotEmpty() && hasText) Checkbox(t.id in selected, { toggle() })
                        Column(Modifier.weight(1f)) {
                            Text(t.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(Format.date(t.createdAt), Format.duration(t.audioDurationMs), t.modelName,
                                (t.languageDetected ?: t.languageRequested.takeIf { it != "auto" })?.let { Languages.name(it) }).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (hasText) IconButton(onClick = {
                            scope.launch {
                                copyToClipboard(ctx, c.transcriptions.segmentsOf(t.id).joinToString("\n\n") { it.text })
                                app.snackbar.showSnackbar("Text copied")
                            }
                        }) { Icon(Icons.Filled.ContentCopy, "Copy text") }
                        if (hasText) IconButton(onClick = { sharing = listOf(t.id) }) { Icon(Icons.Filled.IosShare, "Share") }
                        IconButton(onClick = { deleting = t }) { Icon(Icons.Filled.Delete, "Delete") }
                    }
                    if (t.status != JobStatus.COMPLETED) StatusChip(statusLabel(t.status), MaterialTheme.colorScheme.tertiary)
                    previewMap[t.id]?.takeIf { it.isNotBlank() }?.let {
                        Text(it.trim(), maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
    if (sharing.isNotEmpty()) ExportDialog({ sharing.map { c.transcriptions.exportDocument(it) } }, onDismiss = { sharing = emptyList(); selected = emptySet() }, count = sharing.size)
    if (deletingMany.isNotEmpty()) {
        val ids = deletingMany
        val all = ids.size == history.size
        ConfirmDialog(if (all) "Delete all history?" else "Delete ${ids.size} texts?",
            "The texts and any audio files added to the app will be deleted from this device. This cannot be undone. Your vocabulary stays.", "Delete",
            onConfirm = {
                scope.launch {
                    if (history.any { it.id in ids && it.status in JobStatus.ACTIVE }) c.runner.cancelCurrent()
                    ids.forEach { c.transcriptions.delete(it) }
                    selected = emptySet()
                    app.snackbar.showSnackbar(if (all) "History deleted" else "${ids.size} deleted")
                }
            }, onDismiss = { deletingMany = emptySet() }, destructive = true)
    }
    deleting?.let { t ->
        ConfirmDialog("Delete \"${t.title}\"?", "This text (and its audio file, if it has one) will be deleted from this device.", "Delete",
            onConfirm = { scope.launch { c.transcriptions.delete(t.id) } }, onDismiss = { deleting = null }, destructive = true)
    }
}

fun statusLabel(status: String): String = when (status) {
    "COMPLETED" -> "Done"
    "RUNNING" -> "Transcribing"
    "PREPARING" -> "Preparing"
    "QUEUED" -> "Waiting"
    "INTERRUPTED" -> "Interrupted"
    "FAILED" -> "Failed"
    "CANCELLED" -> "Cancelled"
    "NOT_STARTED" -> "Not transcribed yet"
    else -> status
}
