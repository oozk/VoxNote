package com.offlinetranscriber.ui

import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.offlinetranscriber.live.TinyLang
import java.util.Locale

/** A reply across the whole screen for the other person to read, which the phone can also say aloud. */
@Composable
fun ShowLargeDialog(text: String, language: String?, onDismiss: () -> Unit) {
    val live = LocalApp.current.appVm.container.live
    val ctx = LocalContext.current
    var problem by remember { mutableStateOf<String?>(null) }
    var speaking by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf<Boolean?>(null) }
    val voice = remember { TextToSpeech(ctx.applicationContext) { ready = it == TextToSpeech.SUCCESS } }
    DisposableEffect(Unit) { onDispose { voice.shutdown(); live.deaf = false } }

    fun stop() { voice.stop(); speaking = false; live.deaf = false }
    fun speak() {
        problem = null
        val locale = language?.let { Locale.forLanguageTag(TinyLang.base(it)) } ?: Locale.getDefault()
        if (ready != true || voice.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) {
            problem = "This phone has no voice for ${locale.displayLanguage}. Add one in Android Settings › Accessibility › Text-to-speech."
            return
        }
        // the voice app is not VoxNote: without this it could send the text to its own servers
        val offline = runCatching { voice.voices }.getOrNull().orEmpty().filter { it.locale.language == locale.language && !it.isNetworkConnectionRequired }
        if (voice.voice?.isNetworkConnectionRequired != false) {
            val v = offline.maxByOrNull { it.quality }
            if (v == null) { problem = "This phone only has an online voice for ${locale.displayLanguage}, so the text is not read aloud."; return }
            voice.voice = v
        }
        voice.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { speaking = false; live.deaf = false }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { onDone(id) }
        })
        live.deaf = true
        speaking = voice.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reply") == TextToSpeech.SUCCESS
        if (!speaking) live.deaf = false
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val size = when { text.length < 30 -> 64; text.length < 90 -> 48; text.length < 200 -> 36; else -> 28 }
                    Text(text, Modifier.verticalScroll(rememberScrollState()), fontSize = size.sp, lineHeight = (size * 1.25f).sp,
                        fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface)
                }
                problem?.let { InfoBanner(it, warning = true) }
                BigButton(if (speaking) "Stop reading" else "Read aloud", if (speaking) Icons.Filled.Stop else Icons.AutoMirrored.Filled.VolumeUp,
                    { if (speaking) stop() else speak() }, enabled = ready != null)
                BigButton("Close", Icons.Filled.Close, onDismiss, secondary = true)
            }
        }
    }
}
