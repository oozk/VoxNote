package com.offlinetranscriber

import android.content.Context
import androidx.activity.compose.BackKey
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.offlinetranscriber.audio.MicCapture
import com.offlinetranscriber.live.LiveTranscriptionService
import com.offlinetranscriber.ui.AppRoot
import com.offlinetranscriber.ui.AppViewModel
import com.offlinetranscriber.ui.theme.OfflineTranscriberTheme
import com.offlinetranscriber.util.MacNative
import kotlinx.coroutines.launch
import java.awt.Desktop
import java.awt.Dimension
import java.awt.datatransfer.StringSelection
import java.io.File

/** Where the texts and settings are. The property is for tests. */
fun appContext(): Context {
    val home = System.getProperty("user.home")
    val own = System.getProperty("voxnote.home")
    val files = if (own != null) File(own, "files") else File(home, "Library/Application Support/VoxNote")
    val cache = if (own != null) File(own, "cache") else File(home, "Library/Caches/VoxNote")
    files.mkdirs(); cache.mkdirs()
    return Context(files, cache, MacNative.resources)
}

fun main(args: Array<String>) {
    if (args.firstOrNull() == "--self-test") { selfTest(File(args[1])); return }
    if (args.firstOrNull() == "--play") {
        MacNative.noMicrophone = true
        LiveTranscriptionService.microphone = { c, m, f, e, s -> MicCapture(c, m, f, e, s) { fileAsMicrophone(File(args[1])) } }
    }
    System.setProperty("apple.laf.useScreenMenuBar", "true")
    val context = appContext()
    val container = AppContainer(context)
    application {
        val vm = remember { AppViewModel(container) }
        val scope = rememberCoroutineScope()
        var closing by remember { mutableStateOf(false) }
        val window = rememberWindowState(width = 980.dp, height = 760.dp)
        var onTop by remember { mutableStateOf(false) }
        /** Closes only after the last words are written and saved. */
        fun quit(exit: () -> Unit) { if (!closing) { closing = true; scope.launch { runCatching { container.live.end() }; exit() } } }

        LaunchedEffect(Unit) {
            // macOS waits for the answer, also when it shuts down
            runCatching { Desktop.getDesktop().setQuitHandler { _, answer -> quit(answer::performQuit) } }
            container.startup()
            if (container.transcriptions.resumePaused() > 0) com.offlinetranscriber.transcription.TranscriptionService.start(context)
            vm.applyRetention()
            vm.opened()
        }
        Window(onCloseRequest = { quit(::exitApplication) }, state = window, title = if (closing) "VoxNote, saving the last words…" else "VoxNote", alwaysOnTop = onTop,
            onKeyEvent = { e -> e.key == Key.Escape && e.type == KeyEventType.KeyDown && BackKey.press() }) {
            LaunchedEffect(Unit) { this@Window.window.minimumSize = Dimension(560, 420) }
            val source by container.live.source.collectAsState()
            val text by container.live.text.collectAsState()
            val held by vm.held.collectAsState()
            fun size(by: Int) { scope.launch { container.settings.update { it.copy(liveTextSize = (it.liveTextSize + by).coerceIn(16, 72)) } } }
            MenuBar {
                Menu("Live") {
                    Item(if (source == null) "Start Listening" else "Stop Listening", shortcut = KeyShortcut(Key.L, meta = true)) {
                        if (source != null) LiveTranscriptionService.stop(context) else { vm.navigate("live"); vm.startListening.value = true }
                    }
                    Item(if (held == null) "Hold the Text" else "Resume", enabled = held != null || source != null && !text.isEmpty, shortcut = KeyShortcut(Key.H, meta = true, shift = true)) {
                        vm.held.value = if (held == null) text else null
                    }
                    Item("New Conversation", enabled = !text.isEmpty, shortcut = KeyShortcut(Key.N, meta = true)) {
                        scope.launch {
                            // without History the text would be gone; the Clear button asks first
                            if (container.settings.current().saveLiveText) { vm.held.value = null; container.live.clear(); vm.messages.trySend("Screen cleared. The text is in History.") }
                            else { vm.navigate("live"); vm.messages.trySend("History is off, so this text would be gone. Use the Clear button if that is fine.") }
                        }
                    }
                    Separator()
                    Item("Copy All Text", enabled = !text.isEmpty, shortcut = KeyShortcut(Key.C, meta = true, shift = true)) {
                        this@Window.window.toolkit.systemClipboard.setContents(StringSelection(text.plain()), null)
                        vm.messages.trySend("Text copied")
                    }
                }
                Menu("View") {
                    Item("Larger Text", shortcut = KeyShortcut(Key.Equals, meta = true)) { size(4) }
                    Item("Smaller Text", shortcut = KeyShortcut(Key.Minus, meta = true)) { size(-4) }
                    CheckboxItem("Keep on Top of Other Windows", onTop, onCheckedChange = { onTop = it })
                    Separator()
                    com.offlinetranscriber.ui.MainDestinations.forEachIndexed { i, d ->
                        Item(if (d.route == "vocabulary") "My Vocabulary" else d.label, shortcut = KeyShortcut(Key(java.awt.event.KeyEvent.VK_1 + i), meta = true)) { vm.navigate(d.route) }
                    }
                }
            }
            CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides Configuration(window.size.height.value.toInt())) {
                OfflineTranscriberTheme { AppRoot(vm) }
            }
        }
    }
}
