package com.offlinetranscriber.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinetranscriber.BuildConfig
import com.offlinetranscriber.audio.Microphones
import com.offlinetranscriber.data.AppSettings
import com.offlinetranscriber.data.BoostLevel
import com.offlinetranscriber.data.PerformanceMode
import com.offlinetranscriber.data.Quality
import com.offlinetranscriber.export.ExportFormat
import com.offlinetranscriber.live.KnownVoice
import com.offlinetranscriber.util.DeviceInfo
import com.offlinetranscriber.util.Languages
import kotlinx.coroutines.launch

/** Names that make the phone vibrate. */
@Composable
private fun NameAlerts(names: List<String>, onChange: (List<String>) -> Unit) {
    var name by remember { mutableStateOf("") }
    fun add() { val n = name.trim(); if (n.isNotEmpty() && names.none { it.equals(n, true) }) onChange(names + n); name = "" }
    Column {
        Text("Vibrate when a name is said", style = MaterialTheme.typography.bodyLarge)
        names.forEach { n ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(n, Modifier.weight(1f))
                TextButton(onClick = { onChange(names - n) }) { Text("Remove") }
            }
        }
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Your name, for example") },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { add() }),
            trailingIcon = { TextButton(onClick = { add() }, enabled = name.isNotBlank()) { Text("Add") } })
    }
}

/** People whose voice is recognised by name. */
@Composable
private fun SavedVoices() {
    val c = LocalApp.current.appVm.container
    val scope = rememberCoroutineScope()
    val voices by c.voices.all.collectAsStateWithLifecycle(emptyList())
    var renaming by remember { mutableStateOf<KnownVoice?>(null) }
    var forgetting by remember { mutableStateOf<KnownVoice?>(null) }
    if (voices.isEmpty()) return
    Column {
        Text("Voices you named", style = MaterialTheme.typography.bodyLarge)
        voices.forEach { v ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(v.name, Modifier.weight(1f))
                TextButton(onClick = { renaming = v }) { Text("Rename") }
                TextButton(onClick = { forgetting = v }) { Text("Forget") }
            }
        }
    }
    renaming?.let { v ->
        var name by remember { mutableStateOf(v.name) }
        AlertDialog(onDismissRequest = { renaming = null }, title = { Text("Rename ${v.name}") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words)) },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { scope.launch { c.voices.rename(v.id, name) }; renaming = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } })
    }
    forgetting?.let { v ->
        ConfirmDialog("Forget ${v.name}'s voice?", "VoxNote will no longer recognise it. Names in saved texts stay.", "Forget",
            onConfirm = { scope.launch { c.voices.forget(v.id) } }, onDismiss = { forgetting = null }, destructive = true)
    }
}

@Composable
fun SettingsScreen() {
    val app = LocalApp.current
    val c = app.appVm.container
    val scope = rememberCoroutineScope()
    val s by c.settings.settings.collectAsStateWithLifecycle(null)
    val models by c.models.models.collectAsStateWithLifecycle(emptyList())
    var confirmWipe by remember { mutableStateOf(false) }
    val st = s ?: return
    fun set(f: (AppSettings) -> AppSettings) { scope.launch { c.settings.update(f) } }
    val cpu = DeviceInfo.cpuCount()

    Column(Modifier.fillMaxSize()) {
        AppTopBar("Settings")
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionCard("Live transcription") {
                LabeledSwitch("Start listening when the app opens", null, st.listenOnOpen, { v -> set { it.copy(listenOnOpen = v) } })
                LabeledSwitch("Keep listening in the background", "Goes on when you open another app or the screen is off. A notification with a Stop button stays visible.",
                    st.listenInBackground, { v -> set { it.copy(listenInBackground = v) } })
                Chooser("Stop when nobody speaks for", listOf(5, 10, 30, 60, 0), st.stopAfterMinutes, { if (it == 0) "Never stop by itself" else "$it minutes" },
                    { v -> set { it.copy(stopAfterMinutes = v) } })
                val ctx = LocalContext.current
                val mics = remember { Microphones.list(ctx) }
                Chooser("Microphone", listOf("" to "Automatic") + mics, (listOf("" to "Automatic") + mics).firstOrNull { it.first == st.microphone } ?: (st.microphone to "Automatic (chosen one is not connected)"),
                    { it.second }, { m -> set { it.copy(microphone = m.first) } })
                Text("A new choice counts from the next start. Connect a headset or USB microphone first to see it here.", style = MaterialTheme.typography.bodySmall)
                LabeledSwitch("Show sounds", "Names sounds such as music, a doorbell, an alarm or laughter. Counts from the next start.", st.soundLabels, { v -> set { it.copy(soundLabels = v) } })
                LabeledSwitch("Show who is speaking", "Tells voices apart as Speaker 1, Speaker 2. Tap a label in the live text to give it a name. Counts from the next start.", st.liveSpeakers, { v -> set { it.copy(liveSpeakers = v) } })
                SavedVoices()
                NameAlerts(st.alertNames) { n -> set { it.copy(alertNames = n) } }
                LabeledSwitch("Keep the text in History", "Only text is kept. Live audio is never saved.", st.saveLiveText, { v -> set { it.copy(saveLiveText = v) } })
                if (st.saveLiveText) Chooser("Delete live texts automatically", listOf(0, 1, 3, 7, 30, 90), st.keepLiveDays,
                    { if (it == 0) "Never" else if (it == 1) "After 1 day" else "After $it days" }, { d -> set { it.copy(keepLiveDays = d) } })
                Text("Text size: ${st.liveTextSize}", style = MaterialTheme.typography.bodyLarge)
                Slider(st.liveTextSize.toFloat(), { v -> set { it.copy(liveTextSize = v.toInt()) } }, valueRange = 16f..72f)
                Text("Language, My Vocabulary and filler-word settings also apply to live text.", style = MaterialTheme.typography.bodySmall)
            }
            SectionCard("Transcription") {
                Chooser("Default model", models.filter { it.compatible && it.role == "asr" }, models.firstOrNull { it.id == st.defaultModelId }, { it.displayName },
                    { m -> set { it.copy(defaultModelId = m.id) } })
                val langs = listOf("auto" to "Automatic detection") + Languages.ALL
                Chooser("Default language", langs, langs.firstOrNull { it.first == st.language }, { it.second }, { l -> set { it.copy(language = l.first) } })
                Chooser("Processing quality", Quality.entries, st.quality, { "${it.label} — ${it.description}" }, { q -> set { it.copy(quality = q) } })
                LabeledSwitch("Timestamps", "Show and export the time of each part.", st.timestamps, { v -> set { it.copy(timestamps = v) } })
                LabeledSwitch("Skip silence (Silero VAD)", "Transcribe only speech. Faster, and stops the model inventing text during long pauses. whisper.cpp models.",
                    st.skipSilence, { v -> set { it.copy(skipSilence = v) } })
                LabeledSwitch("Remove filler words", "Removes \"uh\", \"um\" and stutters like \"I I I\". The original text is kept.",
                    st.removeFillers, { v -> set { it.copy(removeFillers = v) } })
                LabeledSwitch("Language punctuation hint", "Starts the prompt with a punctuated sentence in the recognised language for better punctuation.",
                    st.languageStarter, { v -> set { it.copy(languageStarter = v) } })
                LabeledSwitch("Shade uncertain parts", "Lighter text where the engine was less confident.", st.highlightUncertain,
                    { v -> set { it.copy(highlightUncertain = v) } })
                LabeledSwitch("Identify speakers by default", "Needs a speaker model (Models screen).", st.identifySpeakers,
                    { v -> set { it.copy(identifySpeakers = v) } })
                Text("Audio part length: ${st.chunkSeconds} s", style = MaterialTheme.typography.bodyLarge)
                Slider(st.chunkSeconds.toFloat(), { v -> set { it.copy(chunkSeconds = (v / 30).toInt() * 30) } }, valueRange = 30f..600f, steps = 18)
                Text("Long recordings are processed in parts of this length (cut at pauses). Shorter parts use less memory and save progress more often.",
                    style = MaterialTheme.typography.bodySmall)
            }
            SectionCard("Performance") {
                Chooser("CPU mode", PerformanceMode.entries, st.performanceMode, { "${it.label} — ${it.description}" }, { m -> set { it.copy(performanceMode = m, threads = 0) } })
                Text("CPU threads: " + if (st.threads == 0) "automatic (${st.effectiveThreads()})" else "${st.threads}", style = MaterialTheme.typography.bodyLarge)
                Slider(st.threads.toFloat(), { v -> set { it.copy(threads = v.toInt()) } }, valueRange = 0f..cpu.toFloat(), steps = (cpu - 1).coerceAtLeast(0))
                Text("0 = automatic. This device has $cpu CPU cores. More threads are not always faster on phones.", style = MaterialTheme.typography.bodySmall)
                LabeledSwitch("Flash attention", "Faster and uses less memory on most devices.", st.flashAttention, { v -> set { it.copy(flashAttention = v) } })
                LabeledSwitch("Allow loading with low memory", "Try to load a model even if free memory looks too low. Android may close the app.",
                    st.allowLowMemoryLoad, { v -> set { it.copy(allowLowMemoryLoad = v) } })
                Text("Inference runs on the CPU. GPU (Vulkan) and NNAPI acceleration are not used because they are not reliable for Whisper on Android phones.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SectionCard("Vocabulary assistance") {
                LabeledSwitch("Use vocabulary as context", "Shows your keywords to the decoder so it spells them correctly. This is a spelling hint, not acoustic biasing.",
                    st.vocabularyPrompt, { v -> set { it.copy(vocabularyPrompt = v) } })
                Chooser("Keyword boost while decoding", BoostLevel.entries, st.vocabularyBoost, { it.label }, { b -> set { it.copy(vocabularyBoost = b) } })
                Text("Makes the recogniser more likely to write your keywords. Medium found more of them in tests without adding words; High sometimes wrote a keyword that was not said.",
                    style = MaterialTheme.typography.bodySmall)
                LabeledSwitch("Suggest corrections", "After transcription, compare the text with your vocabulary and suggest fixes (local text post-processing).",
                    st.suggestCorrections, { v -> set { it.copy(suggestCorrections = v) } })
                LabeledSwitch("Automatic corrections", "Applies the spellings you listed, the capitals of your keywords and clear misspellings of them. A word that also exists in the spoken language is left alone. In saved texts, doubtful cases wait for your approval.",
                    st.autoApplyCorrections, { v -> set { it.copy(autoApplyCorrections = v) } }, enabled = st.suggestCorrections)
                LabeledSwitch("Preserve original transcription", "Keep the engine's original text so edits and corrections can be undone.",
                    st.preserveOriginal, { v -> set { it.copy(preserveOriginal = v) } })
            }
            SectionCard("Voice input in other apps") {
                Chooser("Stop listening after a pause of", listOf(800, 1200, 1500, 2000, 3000), st.voiceSilenceMs,
                    { "${it / 1000.0} seconds" }, { v -> set { it.copy(voiceSilenceMs = v) } })
            }
            VoiceInputCard()
            SectionCard("Dictation & export") {
                LabeledSwitch("Pause other audio during dictation", "Music and videos pause while you dictate into another app.", st.pauseOtherAudio,
                    { v -> set { it.copy(pauseOtherAudio = v) } })
                Chooser("Preferred export format", ExportFormat.entries, st.exportFormat, { it.label }, { f -> set { it.copy(exportFormat = f) } })
            }
            val modes by c.db.modes().observeAll().collectAsStateWithLifecycle(emptyList())
            if (modes.isNotEmpty()) SectionCard("Saved modes") {
                modes.forEach { m ->
                    androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(m.name, Modifier.weight(1f))
                        androidx.compose.material3.TextButton(onClick = { scope.launch { c.db.modes().delete(m.id) } }) { Text("Delete") }
                    }
                }
            }
            SectionCard("Privacy") {
                InfoBanner("This app has no internet permission. Live transcription, vocabulary, editing, export and history all work in airplane mode. " +
                    "No analytics, no ads, no accounts, no cloud backup.", icon = Icons.Outlined.Lock)
                BigButton("Delete all app data", Icons.Filled.DeleteForever, { confirmWipe = true }, secondary = true)
            }
            Text("VoxNote ${BuildConfig.VERSION_NAME} · ${c.tiny.version()} · ${c.engines.systemInfo()} · ${c.engines.secondEngineInfo()}", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (confirmWipe) ConfirmDialog("Delete all app data?",
        "Listening stops. All transcripts, imported audio, models, keywords, named voices and settings will be permanently deleted from this device.", "Delete everything",
        onConfirm = { scope.launch { c.deleteAllData(); app.snackbar.showSnackbar("All app data deleted") } }, onDismiss = { confirmWipe = false }, destructive = true)
}
