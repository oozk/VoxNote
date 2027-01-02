package com.offlinetranscriber.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.offlinetranscriber.live.TinyLang
import com.offlinetranscriber.util.MacNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** Reads a text aloud with a voice that is on this Mac (the `say` command of macOS). */
class Speech {
    private var process: Process? = null

    /** Waits until the text was read. Returns what went wrong, or null. */
    fun read(text: String, language: String): String? {
        val name = Locale.forLanguageTag(language).getDisplayLanguage(Locale.ENGLISH)
        if (!MacNative.isMac) return "Reading aloud needs a Mac."
        val listing = ProcessBuilder("/usr/bin/say", "-v", "?").start().inputStream.bufferedReader().readText()
        val voice = voiceFor(listing, language, Locale.getDefault()) ?: return "This Mac has no voice for $name. Add one in ${MacNative.settingsApp} › Accessibility › Spoken Content."
        val p = ProcessBuilder("/usr/bin/say", "-v", voice).redirectErrorStream(true).start()
        synchronized(this) { process = p }
        p.outputStream.use { it.write(text.toByteArray()) }
        p.waitFor()
        return null
    }
    fun stop() = synchronized(this) { process?.destroy(); process = null }

    companion object {
        /** Picks from the list of `say -v ?`, where a line is "Name   en_US    # Hello". */
        fun voiceFor(listing: String, language: String, here: Locale): String? {
            val voices = Regex("""^(.+?)\s+([a-z]{2,3})[_-](\w+)\s+#""", RegexOption.MULTILINE).findAll(listing).map { it.groupValues.drop(1) }.toList()
            val fit = voices.filter { it[1] == language }
            return (fit.firstOrNull { here.language == language && it[2] == here.country } ?: fit.firstOrNull())?.get(0)
        }
    }
}

/** A reply across the whole window for the other person to read, which the Mac can also say aloud. */
@Composable
fun ShowLargeDialog(text: String, language: String?, onDismiss: () -> Unit) {
    val live = LocalApp.current.appVm.container.live
    val scope = rememberCoroutineScope()
    var problem by remember { mutableStateOf<String?>(null) }
    var speaking by remember { mutableStateOf(false) }
    val speech = remember { Speech() }
    fun stop() { speech.stop(); speaking = false; live.deaf = false }
    DisposableEffect(Unit) { onDispose { stop() } }

    fun speak() {
        problem = null
        speaking = true
        live.deaf = true   // so that the reply is not written down again
        scope.launch {
            val p = withContext(Dispatchers.IO) { runCatching { speech.read(text, language?.let(TinyLang::base) ?: Locale.getDefault().language) }.getOrElse { it.message ?: "Reading aloud failed." } }
            problem = p
            speaking = false
            live.deaf = false
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val size = when { text.length < 30 -> 80; text.length < 90 -> 60; text.length < 200 -> 44; else -> 32 }
                    Text(text, Modifier.verticalScroll(rememberScrollState()), fontSize = size.sp, lineHeight = (size * 1.25f).sp,
                        fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurface)
                }
                problem?.let { InfoBanner(it, warning = true) }
                BigButton(if (speaking) "Stop reading" else "Read aloud", if (speaking) Icons.Filled.Stop else Icons.AutoMirrored.Filled.VolumeUp, { if (speaking) stop() else speak() })
                BigButton("Close", Icons.Filled.Close, onDismiss, secondary = true)
            }
        }
    }
}
