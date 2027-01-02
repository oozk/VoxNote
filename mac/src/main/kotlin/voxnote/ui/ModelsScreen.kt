package com.offlinetranscriber.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import com.offlinetranscriber.live.TinyLang
import com.offlinetranscriber.live.TinyPackCatalogue
import com.offlinetranscriber.util.MacNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The languages VoxNote understands, and how to add more without giving the app internet access. */
@Composable
fun ModelsScreen() {
    val app = LocalApp.current
    val c = app.appVm.container
    val scope = rememberCoroutineScope()
    var packs by remember { mutableStateOf(c.tinyPacks.installed()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    suspend fun changed() { packs = c.tinyPacks.installed(); c.languagesChanged() }
    fun add(uri: Uri) = scope.launch {
        busy = true
        runCatching { withContext(Dispatchers.IO) { c.tinyPacks.import(uri.file.name, uri.file.inputStream()) } }
            .onSuccess { p -> message = "Added: ${p.languages.joinToString { TinyLang.label(it) }}. Choose it with the language button on the Live screen." to false }
            .onFailure { message = (it.message ?: "Could not add this file") to true }
        changed()
        busy = false
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(::add) }

    Column(Modifier.fillMaxSize()) {
        AppTopBar("Languages")
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            message?.let { (m, bad) -> InfoBanner(m, warning = bad) }
            SectionCard("On this Mac") {
                packs.forEach { p ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.languages.joinToString { TinyLang.label(it) }, Modifier.weight(1f))
                        if (!p.bundled) TextButton(enabled = !busy, onClick = { scope.launch { withContext(Dispatchers.IO) { c.tinyPacks.remove(p.name) }; changed() } }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                    }
                }
                BigButton(if (busy) "Adding…" else "Add a downloaded language", Icons.Filled.FileOpen, { picker.launch(arrayOf("*/*")) }, enabled = !busy, secondary = true)
            }
            SectionCard("More languages") {
                Text("VoxNote does not use the internet. A button opens your browser to download a file; then click \"Add a downloaded language\" and choose it in Downloads.", style = MaterialTheme.typography.bodyMedium)
                TinyPackCatalogue.all.filter { p -> packs.none { it.name == p.name } }.forEach { p ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.languages.joinToString { TinyLang.label(it) }, Modifier.weight(1f))
                        TextButton(onClick = { runCatching { MacNative.openBrowser(p.downloadUrl) }.onFailure { message = "The browser could not be opened: ${it.message}" to true } }) { Text("Download, ${p.downloadMb} MB") }
                    }
                }
            }
        }
    }
}
