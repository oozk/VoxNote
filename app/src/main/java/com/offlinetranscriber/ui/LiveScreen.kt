package com.offlinetranscriber.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Spellcheck
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.offlinetranscriber.audio.DeviceAudioCaptureService
import com.offlinetranscriber.live.LiveSource
import com.offlinetranscriber.live.LiveText
import com.offlinetranscriber.live.LiveTranscriptionService
import com.offlinetranscriber.live.TinyLang
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** The home screen: what people say appears as large text while they speak. */
@Composable
fun LiveScreen() {
    val app = LocalApp.current
    val c = app.appVm.container
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val source by c.live.source.collectAsStateWithLifecycle()
    val text by c.live.text.collectAsStateWithLifecycle()
    val problem by c.live.problem.collectAsStateWithLifecycle()
    val settings by c.settings.settings.collectAsStateWithLifecycle(null)
    val autoStart by app.appVm.startListening.collectAsStateWithLifecycle()
    val listening = source != null
    var menu by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var addingWord by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    var showing by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf<Int?>(null) }
    val held by app.appVm.held.collectAsStateWithLifecycle()
    LaunchedEffect(listening) { if (!listening) { stopping = false; app.appVm.held.value = null } }

    var byOpening by remember { mutableStateOf(false) }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { LiveTranscriptionService.start(ctx, byOpening) }
    fun listen() {
        // Android only shows the "Listening" notification with its Stop button when this is allowed
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        else LiveTranscriptionService.start(ctx, byOpening)
    }
    val projection = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (Build.VERSION.SDK_INT >= 29 && r.resultCode == Activity.RESULT_OK && data != null) DeviceAudioCaptureService.start(ctx, r.resultCode, data)
    }
    fun capturePhone() = projection.launch(ctx.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    var forPhoneAudio by remember { mutableStateOf(false) }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) c.live.problem.value = "VoxNote needs the microphone to hear speech. Allow it in Android Settings › Apps › VoxNote › Permissions."
        else if (forPhoneAudio) capturePhone() else listen()
    }
    fun start(phoneAudio: Boolean = false, opened: Boolean = false) {
        byOpening = opened
        forPhoneAudio = phoneAudio
        when {
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED -> mic.launch(Manifest.permission.RECORD_AUDIO)
            phoneAudio -> capturePhone()
            else -> listen()
        }
    }
    LaunchedEffect(autoStart) {
        if (autoStart) { app.appVm.startListening.value = false; if (c.live.source.value == null) start(opened = true) }
    }

    // people look at the screen without touching it
    val view = LocalView.current
    DisposableEffect(listening) { view.keepScreenOn = listening; onDispose { view.keepScreenOn = false } }

    // held sideways there is little height: everything goes in one row
    val low = LocalConfiguration.current.screenHeightDp < 480
    @Composable fun MainButton(m: Modifier) {
        Button(
            onClick = {
                if (!listening) start()
                else {
                    stopping = true
                    if (source == LiveSource.MICROPHONE) LiveTranscriptionService.stop(ctx)
                    else if (Build.VERSION.SDK_INT >= 29) DeviceAudioCaptureService.stop(ctx)
                }
            },
            enabled = !stopping,
            modifier = m,
            colors = if (listening) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError)
                else ButtonDefaults.buttonColors(),
        ) {
            Icon(if (listening) Icons.Filled.Stop else Icons.Filled.Mic, null, Modifier.size(28.dp))
            Spacer(Modifier.width(12.dp))
            Text(when { stopping -> "Finishing…"; listening -> "Stop"; low -> "Listen"; text.isEmpty -> "Start listening"; else -> "Continue listening" },
                fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
    }

    Column(Modifier.fillMaxSize()) {
        AppTopBar("VoxNote") {
            LanguageButton(text)
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Filled.MoreVert, "More")
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Share as message") }, enabled = !text.isEmpty, onClick = {
                        menu = false
                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text.plain()), null))
                    })
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("Larger text") }, onClick = { scope.launch { c.settings.update { it.copy(liveTextSize = (it.liveTextSize + 4).coerceAtMost(72)) } } })
                    DropdownMenuItem(text = { Text("Smaller text") }, onClick = { scope.launch { c.settings.update { it.copy(liveTextSize = (it.liveTextSize - 4).coerceAtLeast(16)) } } })
                    if (Build.VERSION.SDK_INT >= 29) {
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("Transcribe sound from this phone") }, enabled = !listening, onClick = { menu = false; start(phoneAudio = true) })
                    }
                }
            }
        }
        val silenced by c.live.silenced.collectAsStateWithLifecycle()
        (text.error ?: silenced ?: problem)?.let { InfoBanner(it, Modifier.padding(horizontal = 16.dp), warning = true) }
        val size = settings?.liveTextSize ?: 28
        LiveTextView(held ?: text, size, listening, Modifier.weight(1f), onShow = { showing = it }, onSpeaker = { naming = it },
            onSize = { v -> scope.launch { c.settings.update { it.copy(liveTextSize = v) } } })
        held?.let { h ->
            val more = (text.plain().length - h.plain().length).coerceAtLeast(0)
            InfoBanner(if (more == 0) "On hold. VoxNote is still listening." else "On hold. VoxNote is still listening and has new text. Tap Resume to see it.",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp), icon = Icons.Filled.Pause)
        }
        val sound by c.live.sound.collectAsStateWithLifecycle()
        Status(text, source, sound)
        val level by c.live.level.collectAsStateWithLifecycle()
        val shownLevel by animateFloatAsState(level, label = "level")
        if (listening) LinearProgressIndicator(progress = { shownLevel }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        // the keyboard needs the room of the buttons
        if (typing) TypeRow(onClose = { typing = false }) { s -> typing = false; app.appVm.held.value = null; scope.launch { c.live.addTyped(s); app.snackbar.showSnackbar("Tap your reply to show it large or have it read aloud.") } }
        if (typing) return@Column
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = if (low) 8.dp else 0.dp)) {
            ActionButton("Type", Icons.Filled.Keyboard, true) { typing = !typing }
            ActionButton(if (held == null) "Hold" else "Resume", if (held == null) Icons.Filled.Pause else Icons.Filled.PlayArrow, held != null || listening && !text.isEmpty) {
                app.appVm.held.value = if (held == null) text else null
            }
            ActionButton("Clear", Icons.Filled.ClearAll, !text.isEmpty) {
                if (settings?.saveLiveText == false) confirmClear = true
                else {
                    app.appVm.held.value = null
                    scope.launch { c.live.clear(); app.snackbar.showSnackbar("Screen cleared. The text is in History.") }
                }
            }
            ActionButton("Add word", Icons.Filled.Spellcheck, true) { addingWord = true }
            ActionButton("Copy", Icons.Filled.ContentCopy, !text.isEmpty) {
                copyToClipboard(ctx, text.plain())
                scope.launch { app.snackbar.showSnackbar("Text copied") }
            }
            ActionButton("Share", Icons.Filled.IosShare, text.paragraphs.isNotEmpty()) { sharing = true }
            if (low) MainButton(Modifier.padding(horizontal = 8.dp).height(56.dp))
        }
        if (!low) MainButton(Modifier.fillMaxWidth().padding(16.dp).heightIn(min = 64.dp))
    }
    if (confirmClear) ConfirmDialog("Clear the screen?", "Keeping text in History is turned off, so this text will be gone.", "Clear",
        onConfirm = { app.appVm.held.value = null; scope.launch { c.live.clear() } }, onDismiss = { confirmClear = false }, destructive = true)
    showing?.let { ShowLargeDialog(it, text.language, onDismiss = { showing = null }) }
    naming?.let { SpeakerNameDialog(it, held ?: text, onDismiss = { naming = null }) }
    if (addingWord) KeywordEditor(null, onDismiss = { addingWord = false })
    if (sharing) ExportDialog({ listOf(c.live.exportDocument()) }, onDismiss = { sharing = false })
}

@Composable
private fun RowScope.ActionButton(label: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) =
    TextButton(onClick, Modifier.weight(1f).heightIn(min = 56.dp), enabled = enabled, contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, Modifier.size(24.dp))
            Text(label, maxLines = 1, style = MaterialTheme.typography.labelMedium)
        }
    }

/** Typing an answer for the other person, as in a chat. */
@Composable
private fun TypeRow(onClose: () -> Unit, onSend: (String) -> Unit) {
    var s by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BackHandler(onBack = onClose)
    OutlinedTextField(s, { s = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).focusRequester(focus), maxLines = 4,
        placeholder = { Text("Type a reply") },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        leadingIcon = { IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Cancel") } },
        trailingIcon = { IconButton(onClick = { onSend(s.trim()) }, enabled = s.isNotBlank()) { Icon(Icons.AutoMirrored.Filled.Send, "Show") } })
}

@Composable
private fun Status(text: LiveText, source: LiveSource?, sound: String?) {
    val s = when {
        source == null -> null
        !text.ready -> "Getting ready…"
        text.behindMs > 3000 -> "Catching up, ${text.behindMs / 1000} s behind"
        source == LiveSource.DEVICE_AUDIO -> "Listening to this phone's sound"
        else -> "Listening"
    }
    val skipped = if (text.skippedMs > 0) "${text.skippedMs / 1000} s was skipped because this phone could not keep up. The text shows where." else null
    if (sound != null && source != null) AssistChip(onClick = {}, label = { Text(sound) }, leadingIcon = { Icon(Icons.Filled.Hearing, null, Modifier.size(18.dp)) }, modifier = Modifier.padding(horizontal = 16.dp))
    listOfNotNull(s, skipped).joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
        Text(it, Modifier.padding(horizontal = 20.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun LiveTextView(text: LiveText, savedSize: Int, listening: Boolean, modifier: Modifier, onShow: (String) -> Unit, onSpeaker: (Int) -> Unit, onSize: (Int) -> Unit) {
    // two fingers change the text size; it is saved when they are lifted
    var pinched by remember(savedSize) { mutableStateOf<Float?>(null) }
    val size = (pinched ?: savedSize.toFloat()).roundToInt()
    val save by rememberUpdatedState(onSize)
    val startSize by rememberUpdatedState(savedSize)
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // follow the newest words until the reader scrolls up
    var follow by remember { mutableStateOf(true) }
    val atEnd by remember { derivedStateOf { !list.canScrollForward } }
    LaunchedEffect(list.isScrollInProgress) { if (!list.isScrollInProgress) follow = atEnd }
    val joined = text.partial.isNotEmpty() && text.partialContinues && text.paragraphs.isNotEmpty()
    val rows = text.paragraphs.size + if (text.partial.isNotEmpty() && !joined) 1 else 0
    val soft = SpanStyle(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))   // words that can still change
    LaunchedEffect(rows, text.partial, text.paragraphs.lastOrNull()?.text, size) {
        if (follow && rows > 0) { list.scrollToItem(rows); follow = true }
    }
    val style = MaterialTheme.typography.bodyLarge.copy(fontSize = size.sp, lineHeight = (size * 1.35f).sp)
    Box(modifier.fillMaxWidth().pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var zooming = false
            do {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (e.changes.count { it.pressed } > 1) {
                    zooming = true
                    pinched = ((pinched ?: startSize.toFloat()) * e.calculateZoom()).coerceIn(16f, 72f)
                    e.changes.forEach { it.consume() }
                }
            } while (e.changes.any { it.pressed })
            if (zooming) pinched?.let { save(it.roundToInt()) }
        }
    }) {
        if (text.isEmpty) {
            Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (listening) "Speak, and the words appear here." else "Turns speech into text while people talk.", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(8.dp))
                Text("Works offline. Audio is not recorded and nothing leaves this phone.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else SelectionContainer {
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy((size * 0.6f).dp)) {
                itemsIndexed(text.paragraphs) { i, p ->
                    if (p.typed) Surface(onClick = { onShow(p.text) }, color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.medium) {
                        Text(p.text, Modifier.padding(horizontal = 14.dp, vertical = 8.dp), style = style)
                    } else if (p.gap) {
                        Text(p.text, style = MaterialTheme.typography.bodyLarge.copy(fontSize = (size * 0.7f).coerceAtLeast(16f).sp, fontStyle = FontStyle.Italic), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else Column {
                        text.labelAt(i)?.let { s -> LiveSpeakerLabel(text.labelOf(p)!!, s, size) { onSpeaker(s) } }
                        if (i > 0 && text.paragraphs[i - 1].language != p.language)
                            Text(TinyLang.label(p.language), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        if (joined && i == text.paragraphs.lastIndex) Text(buildAnnotatedString { append(p.text); append(' '); withStyle(soft) { append(text.partial) } }, style = style)
                        else Text(p.text, style = style)
                    }
                }
                if (text.partial.isNotEmpty() && !joined) item {
                    Column {
                        text.partialSpeaker?.takeIf { it != text.paragraphs.lastOrNull()?.speaker }?.let { s -> LiveSpeakerLabel(text.nameOf(s), s, size) { onSpeaker(s) } }
                        Text(buildAnnotatedString { withStyle(soft) { append(text.partial) } }, style = style)
                    }
                }
                item { Spacer(Modifier.height(1.dp)) }
            }
        }
        if (!follow && !atEnd) SmallFloatingActionButton(
            onClick = { follow = true; scope.launch { list.animateScrollToItem(rows) } },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        ) { Icon(Icons.Filled.KeyboardArrowDown, "Go to the newest text") }
    }
}

/** Who says the text below it; a tap names the voice. */
@Composable
private fun LiveSpeakerLabel(name: String, speaker: Int, textSize: Int, onClick: () -> Unit) = DisableSelection {
    Text(name, Modifier.clickable(onClickLabel = "Name this voice", onClick = onClick).padding(vertical = 4.dp), color = speakerColor(speaker),
        style = MaterialTheme.typography.titleMedium.copy(fontSize = (textSize * 0.7f).coerceAtLeast(16f).sp), fontWeight = FontWeight.Bold)
}

/** Gives a voice a name, or says that it is somebody who already has one. */
@Composable
private fun SpeakerNameDialog(speaker: Int, text: LiveText, onDismiss: () -> Unit) {
    val app = LocalApp.current
    val c = app.appVm.container
    val saved by c.voices.all.collectAsStateWithLifecycle(emptyList())
    // the entry of an earlier conversation; one without a name has nothing to fill in yet
    val known = c.live.knownAs(speaker)?.let { id -> saved.firstOrNull { it.id == id } }?.takeIf { it.about.conversations > 1 || !c.live.keptNow(speaker) }
    val label = known != null && !known.named
    var name by remember { mutableStateOf(text.names[speaker].orEmpty().takeIf { speaker !in text.doubtful && !c.live.hasLabelOnly(speaker) }.orEmpty()) }
    var remembering by remember { mutableStateOf(true) }
    val others = remember { c.live.othersThan(speaker) }
    fun save(n: String) {
        onDismiss()
        app.appVm.viewModelScope.launch { c.live.nameSpeaker(speaker, n, remembering) }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Who is ${text.nameOf(speaker)}?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (speaker in text.doubtful && !label) text.names[speaker]?.let { n ->
                    Text("This voice sounds like $n, but VoxNote is not sure.")
                    Button(onClick = { save(n) }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) { Text("Yes, this is $n") }
                    TextButton(onClick = { onDismiss(); app.appVm.viewModelScope.launch { c.live.nameSpeaker(speaker, "", true) } }) { Text("No, somebody else") }
                }
                known?.let { Text(heard(it), Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodySmall) }
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Name") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
                val suggestions = saved.filter { it.named }.sortedByDescending { it.about.heardAt }.map { it.name } - text.names.values.toSet()
                if (suggestions.isNotEmpty()) {
                    Text("Someone you named before", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelLarge)
                    suggestions.forEach { n -> TextButton(onClick = { save(n) }) { Text(n) } }
                }
                if (others.isNotEmpty()) {
                    Text("Same person as", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelLarge)
                    others.forEach { o -> TextButton(onClick = { onDismiss(); app.appVm.viewModelScope.launch { c.live.sameSpeaker(speaker, o) } }) { Text(text.nameOf(o), color = speakerColor(o)) } }
                }
                LabeledSwitch("Recognise this voice next time", "Saves a voiceprint on this phone: numbers, not the sound. Ask the person first.", remembering, { remembering = it })
            }
        },
        confirmButton = { TextButton(onClick = { save(name) }, enabled = name.isNotBlank() || speaker in text.names) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

/** Shows the language in use; one tap changes it. */
@Composable
private fun LanguageButton(text: LiveText) {
    val c = LocalApp.current.appVm.container
    val scope = rememberCoroutineScope()
    val settings by c.settings.settings.collectAsStateWithLifecycle(null)
    var open by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var mine by remember { mutableStateOf<List<String>>(emptyList()) }
    val s = settings ?: return
    LaunchedEffect(s.myLanguages, open) { mine = c.myLanguages() }
    val auto = s.liveLanguage == "auto"
    fun pick(code: String) { open = false; scope.launch { c.settings.update { it.copy(liveLanguage = code) }; c.live.languageChanged() } }

    AssistChip(onClick = { open = true }, label = {
        Text(when {
            !auto -> TinyLang.label(c.tinyPacks.resolve(s.liveLanguage) ?: s.liveLanguage)
            mine.size > 1 -> text.language?.takeIf { text.ready }?.let { "Auto: ${TinyLang.label(it)}" } ?: "Auto"
            else -> mine.firstOrNull()?.let { TinyLang.label(it) } ?: "Language"
        }, maxLines = 1)
    }, trailingIcon = {
        Icon(Icons.Filled.ArrowDropDown, null)
        DropdownMenu(open, onDismissRequest = { open = false }) {
            if (mine.size > 1) DropdownMenuItem(text = { Text("Detect automatically") }, onClick = { pick("auto") }, trailingIcon = { if (auto) Icon(Icons.Filled.Check, "Selected") })
            mine.forEach { l ->
                DropdownMenuItem(text = { Text(TinyLang.label(l)) }, onClick = { pick(l) },
                    trailingIcon = { if (!auto && c.tinyPacks.resolve(s.liveLanguage) == l) Icon(Icons.Filled.Check, "Selected") })
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text("My languages…") }, onClick = { open = false; choosing = true })
        }
    })
    if (choosing) MyLanguagesDialog(mine, onDismiss = { choosing = false }) { chosen ->
        choosing = false
        scope.launch {
            c.settings.update { it.copy(myLanguages = chosen, liveLanguage = "auto") }
            c.live.languageChanged()
        }
    }
}

@Composable
private fun MyLanguagesDialog(current: List<String>, onDismiss: () -> Unit, onSave: (List<String>) -> Unit) {
    val app = LocalApp.current
    val all = remember { app.appVm.container.tinyPacks.languages() }
    var chosen by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Languages you hear") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("VoxNote switches between these by itself. Choose only the ones you need: a short list makes fewer mistakes.", style = MaterialTheme.typography.bodyMedium)
                all.sortedBy { TinyLang.label(it) }.forEach { l ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(l in chosen, { on -> chosen = if (on) chosen + l else chosen - l })
                        Text(TinyLang.label(l))
                    }
                }
                TextButton(onClick = { onDismiss(); app.go("models") }) { Text("Add more languages…") }
            }
        },
        confirmButton = { TextButton(enabled = chosen.isNotEmpty(), onClick = { onSave(chosen) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
