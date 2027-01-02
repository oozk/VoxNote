package com.offlinetranscriber.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.offlinetranscriber.data.VoiceFile
import com.offlinetranscriber.data.VoiceRepository
import com.offlinetranscriber.live.KnownVoice
import com.offlinetranscriber.util.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** The voice register: everybody VoxNote recognises by their voice. */
@Composable
fun PeopleScreen() {
    val app = LocalApp.current
    val c = app.appVm.container
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val all by c.voices.all.collectAsStateWithLifecycle(null)
    val settings by c.settings.settings.collectAsStateWithLifecycle(null)
    var menu by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf<KnownVoice?>(null) }
    var merging by remember { mutableStateOf<KnownVoice?>(null) }
    var forgetting by remember { mutableStateOf<KnownVoice?>(null) }
    var forgettingUnnamed by remember { mutableStateOf(false) }
    val voices = all ?: return
    val (named, unnamed) = voices.partition { it.named }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) scope.launch {
            runCatching {
                val list = c.voices.list()
                withContext(Dispatchers.IO) { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(VoiceFile.write(list).toByteArray()) } }
                list.size
            }.onSuccess { app.snackbar.showSnackbar("Saved ${people(it)}. The file holds voiceprints and names, no sound.") }
                .onFailure { app.snackbar.showSnackbar("The register could not be saved: ${it.message}") }
        }
    }
    val opener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            runCatching {
                val text = withContext(Dispatchers.IO) {
                    val b = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                    String(b)
                }
                c.voices.restore(VoiceFile.read(text))
            }.onSuccess {
                app.snackbar.showSnackbar(if (it.added + it.completed == 0) "Nothing new: everybody in this file is here already." else
                    listOfNotNull(if (it.added > 0) "${people(it.added)} added" else null, if (it.completed > 0) "${people(it.completed)} completed with new voiceprints" else null).joinToString(", ") + ".")
            }.onFailure { app.snackbar.showSnackbar("This file could not be read: ${it.message}") }
        }
    }

    Column(Modifier.fillMaxSize()) {
        AppTopBar("People") {
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Filled.MoreVert, "More")
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Save register to a file…") }, enabled = voices.isNotEmpty(), onClick = { menu = false; saver.launch("VoxNote voices ${LocalDate.now()}.json") })
                    DropdownMenuItem(text = { Text("Add from a register file…") }, onClick = { menu = false; opener.launch(arrayOf("application/json", "text/*", "application/octet-stream")) })
                    DropdownMenuItem(text = { Text("Forget everybody without a name") }, enabled = unnamed.isNotEmpty(), onClick = { menu = false; forgettingUnnamed = true })
                }
            }
        }
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item {
                Text("VoxNote recognises these people when they speak again. It keeps voiceprints, which are numbers that describe a voice, and never the sound.",
                    Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
            }
            if (voices.isEmpty()) item {
                Text("Nobody yet. Start listening: voices are added when a conversation ends, and tapping a label such as Speaker 1 in the live text gives a voice its name.",
                    Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(named, key = { it.id }) { v -> Entry(v, { naming = v }, { merging = v }, { forgetting = v }, voices.size > 1) }
            if (unnamed.isNotEmpty()) {
                item { Text("Heard, without a name", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium) }
                items(unnamed, key = { it.id }) { v -> Entry(v, { naming = v }, { merging = v }, { forgetting = v }, voices.size > 1) }
            }
            settings?.let { st ->
                item {
                    LabeledSwitch("Remember voices without a name", "So that somebody you name later is recognised too. Forgotten when not heard for ${VoiceRepository.KEEP_DAYS} days. " +
                        "Without this, only people you name are kept.", st.keepVoices, { v -> scope.launch { c.settings.update { it.copy(keepVoices = v) } } })
                }
            }
        }
    }

    naming?.let { v ->
        var name by remember { mutableStateOf(if (v.named) v.name else "") }
        val same = named.firstOrNull { it.id != v.id && it.name.equals(name.trim(), true) }
        AlertDialog(onDismissRequest = { naming = null }, title = { Text(if (v.named) "Rename ${v.name}" else "Who is ${v.name}?") },
            text = {
                Column {
                    if (!v.named) Text(heard(v), Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
                    if (same != null) Text("${same.name} is in the register already. Both become one person.", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { app.appVm.viewModelScope.launch { c.live.renameKnown(v.id, name) }; naming = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { naming = null }) { Text("Cancel") } })
    }
    merging?.let { v ->
        AlertDialog(onDismissRequest = { merging = null }, title = { Text("${v.name} is the same person as") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    (named + unnamed).filter { it.id != v.id }.forEach { o ->
                        TextButton(onClick = {
                            merging = null
                            // a real name stays, whichever way round it was asked
                            val (gone, stays) = if (v.named && !o.named) o to v else v to o
                            app.appVm.viewModelScope.launch { c.live.sameKnown(gone.id, stays.id) }
                        }) { Text(o.name) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { merging = null }) { Text("Cancel") } })
    }
    forgetting?.let { v ->
        ConfirmDialog("Forget ${v.name}'s voice?", "VoxNote will no longer recognise it. Names in saved texts stay.", "Forget",
            onConfirm = { app.appVm.viewModelScope.launch { c.voices.forget(v.id) } }, onDismiss = { forgetting = null }, destructive = true)
    }
    if (forgettingUnnamed) ConfirmDialog("Forget ${people(unnamed.size)} without a name?", "People you named stay.", "Forget",
        onConfirm = { app.appVm.viewModelScope.launch { c.voices.forgetUnnamed() } }, onDismiss = { forgettingUnnamed = false }, destructive = true)
}

private fun people(n: Int) = if (n == 1) "1 person" else "$n people"

/** When and where somebody was heard last. */
internal fun heard(v: KnownVoice): String = (if (v.about.heardIn != null) "Last heard ${Format.date(v.about.heardAt)}, in \"${v.about.heardIn}\"" else "Last heard ${Format.date(v.about.heardAt)}")

@Composable
private fun Entry(v: KnownVoice, onName: () -> Unit, onMerge: () -> Unit, onForget: () -> Unit, others: Boolean) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(v.name, style = MaterialTheme.typography.bodyLarge)
            val n = v.prints.size
            val a = v.about
            Text(listOfNotNull(if (n == 1) "1 voiceprint" else "$n voiceprints", a.conversations.takeIf { it > 1 }?.let { "heard in $it conversations" }).joinToString(", ") + "\n" + heard(v),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onName) { Text(if (v.named) "Rename" else "Name") }
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.MoreVert, "More about ${v.name}")
            DropdownMenu(open, onDismissRequest = { open = false }) {
                DropdownMenuItem(text = { Text("Same person as…") }, enabled = others, onClick = { open = false; onMerge() })
                DropdownMenuItem(text = { Text("Forget") }, onClick = { open = false; onForget() })
            }
        }
    }
}
