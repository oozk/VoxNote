package com.offlinetranscriber.ui

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch

/** Explains and tests the three ways other apps can use VoxNote for dictation. */
@Composable
fun VoiceInputCard() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val app = LocalApp.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var open by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val tester = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        scope.launch { app.snackbar.showSnackbar(text?.let { "Heard: $it" } ?: "No text") }
    }
    SectionCard("Voice input in other apps", Modifier.clickable { open = !open }) {
        Text("Dictate into any app with VoxNote, on the device.", style = MaterialTheme.typography.bodyMedium)
        if (open) {
            Text("• Keyboards like SwiftKey and website voice search: tap their microphone and pick VoxNote (choose \"Always\").\n" +
                "• Apps using Android's speech service: Settings › Apps › Default apps › Voice input (or Assist & voice input) › VoxNote.\n" +
                "• HeliBoard, FlorisBoard, Fossify and similar: enable the VoxNote voice keyboard; their mic key switches to it.\n" +
                "• Gboard only uses Google's voice typing and cannot use VoxNote.",
                style = MaterialTheme.typography.bodySmall)
            BigButton("Try voice input", Icons.Filled.Mic, {
                tester.launch(android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).setPackage(ctx.packageName))
            }, secondary = true)
            BigButton("Enable the voice keyboard", Icons.Filled.Keyboard, {
                ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS))
            }, secondary = true)
            BigButton("Choose voice input service", Icons.Filled.Settings, {
                runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS)) }
                    .onFailure { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS)) }
            }, secondary = true)
        } else Text("Tap to see how", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
}
