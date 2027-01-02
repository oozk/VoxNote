package com.offlinetranscriber.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.offlinetranscriber.BuildConfig
import com.offlinetranscriber.audio.Microphones
import com.offlinetranscriber.data.AppSettings
import com.offlinetranscriber.data.BoostLevel
import com.offlinetranscriber.export.ExportFormat
import kotlinx.coroutines.launch

/** The settings of the phone that mean something on a Mac. */
@Composable
fun SettingsScreen() {
    val app = LocalApp.current
    val c = app.appVm.container
    val scope = rememberCoroutineScope()
    val s by c.settings.settings.collectAsStateWithLifecycle(null)
    var confirmWipe by remember { mutableStateOf(false) }
    val st = s ?: return
    fun set(f: (AppSettings) -> AppSettings) { scope.launch { c.settings.update(f) } }

    Column(Modifier.fillMaxSize()) {
        AppTopBar("Settings")
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SectionCard("Live transcription") {
                LabeledSwitch("Start listening when the app opens", null, st.listenOnOpen, { v -> set { it.copy(listenOnOpen = v) } })
                Chooser("Stop when nobody speaks for", listOf(5, 10, 30, 60, 0), st.stopAfterMinutes, { if (it == 0) "Never stop by itself" else "$it minutes" },
                    { v -> set { it.copy(stopAfterMinutes = v) } })
                val ctx = LocalContext.current
                val mics = remember { listOf("" to "As in System Preferences") + Microphones.list(ctx) }
                Chooser("Microphone", mics, mics.firstOrNull { it.first == st.microphone } ?: (st.microphone to "${st.microphone} (not connected, the Mac's choice is used)"),
                    { it.second }, { m -> set { it.copy(microphone = m.first) } })
                Text("A new choice counts from the next start.", style = MaterialTheme.typography.bodySmall)
                LabeledSwitch("Show sounds", "Names sounds such as music, a doorbell, an alarm or laughter. Counts from the next start.", st.soundLabels, { v -> set { it.copy(soundLabels = v) } })
                LabeledSwitch("Show who is speaking", "Tells voices apart as Speaker 1, Speaker 2. Click a label in the live text to give it a name. Counts from the next start.", st.liveSpeakers, { v -> set { it.copy(liveSpeakers = v) } })
                SavedVoices()
                NameAlerts(st.alertNames) { n -> set { it.copy(alertNames = n) } }
                LabeledSwitch("Keep the text in History", "Only text is kept. Live audio is never saved.", st.saveLiveText, { v -> set { it.copy(saveLiveText = v) } })
                if (st.saveLiveText) Chooser("Delete live texts automatically", listOf(0, 1, 3, 7, 30, 90), st.keepLiveDays,
                    { if (it == 0) "Never" else if (it == 1) "After 1 day" else "After $it days" }, { d -> set { it.copy(keepLiveDays = d) } })
                Text("Text size: ${st.liveTextSize}", style = MaterialTheme.typography.bodyLarge)
                Slider(st.liveTextSize.toFloat(), { v -> set { it.copy(liveTextSize = v.toInt()) } }, valueRange = 16f..72f)
            }
            SectionCard("Text") {
                LabeledSwitch("Timestamps", "Show and export the time of each part.", st.timestamps, { v -> set { it.copy(timestamps = v) } })
                LabeledSwitch("Remove filler words", "Removes \"uh\", \"um\" and stutters like \"I I I\". The original text is kept.", st.removeFillers, { v -> set { it.copy(removeFillers = v) } })
                Chooser("Preferred export format", ExportFormat.entries, st.exportFormat, { it.label }, { f -> set { it.copy(exportFormat = f) } })
            }
            SectionCard("My Vocabulary") {
                Chooser("Keyword boost", BoostLevel.entries, st.vocabularyBoost, { it.label }, { b -> set { it.copy(vocabularyBoost = b) } })
                Text("Makes the recogniser more likely to write your keywords. Medium found more of them in tests without adding words; High sometimes wrote a keyword that was not said.",
                    style = MaterialTheme.typography.bodySmall)
                LabeledSwitch("Suggest corrections", "Compares the text of audio files with your vocabulary and suggests fixes.", st.suggestCorrections, { v -> set { it.copy(suggestCorrections = v) } })
                LabeledSwitch("Automatic corrections", "Applies the spellings you listed, the capitals of your keywords and clear misspellings of them. A word that also exists in the spoken language is left alone.",
                    st.autoApplyCorrections, { v -> set { it.copy(autoApplyCorrections = v) } }, enabled = st.suggestCorrections)
                LabeledSwitch("Keep the original text", "So that edits and corrections can be undone.", st.preserveOriginal, { v -> set { it.copy(preserveOriginal = v) } })
            }
            SectionCard("Privacy") {
                InfoBanner("VoxNote never connects to the internet: recognition, vocabulary and history work with Wi-Fi off. No analytics, no ads, no accounts. " +
                    "Your texts are in Library › Application Support › VoxNote in your home folder; Time Machine copies them like other files.", icon = Icons.Outlined.Lock)
                BigButton("Delete all app data", Icons.Filled.DeleteForever, { confirmWipe = true }, secondary = true)
            }
            Text("VoxNote ${BuildConfig.VERSION_NAME} for Mac · ${c.tiny.version()}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (confirmWipe) ConfirmDialog("Delete all app data?",
        "Listening stops. All texts, imported audio, added languages, keywords, named voices and settings will be permanently deleted from this Mac.", "Delete everything",
        onConfirm = { app.appVm.deleteAll() }, onDismiss = { confirmWipe = false }, destructive = true)
}
