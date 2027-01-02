package com.offlinetranscriber.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.offlinetranscriber.AppContainer
import com.offlinetranscriber.OfflineTranscriberApp
import com.offlinetranscriber.live.LiveSource
import com.offlinetranscriber.live.LiveText
import com.offlinetranscriber.live.LiveTranscriptionService
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/** Creates a ViewModel that receives the [AppContainer]. */
inline fun <reified VM : ViewModel> vmFactory(crossinline create: (AppContainer) -> VM) = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
        val app = checkNotNull(extras[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY]) as OfflineTranscriberApp
        return create(app.container) as T
    }
}

data class BusyState(val message: String, val fraction: Float? = null)

class AppViewModel(val container: AppContainer) : ViewModel() {
    private val _routes = Channel<String>(Channel.BUFFERED)
    val routes = _routes.receiveAsFlow()
    val busy = MutableStateFlow<BusyState?>(null)
    val messages = Channel<String>(Channel.BUFFERED)

    /** Set when the app is opened; the live screen starts listening and clears it. */
    val startListening = MutableStateFlow(false)

    /** The text as it was when the user tapped Hold, null = follow the speech. */
    val held = MutableStateFlow<LiveText?>(null)

    /** The activity is being recreated (the phone was turned), so the app is not being opened. */
    var recreating = false

    fun opened() {
        viewModelScope.launch { if (container.settings.current().listenOnOpen && container.live.source.value == null) startListening.value = true }
    }

    /** Another app is on screen or the phone is locked. */
    fun left() {
        startListening.value = false
        viewModelScope.launch {
            if (container.live.source.value == LiveSource.MICROPHONE && !container.settings.current().listenInBackground) LiveTranscriptionService.stop(container.context)
        }
    }

    /** Goes on with a long audio file that Android interrupted after hours in the background. */
    fun resumePaused() {
        viewModelScope.launch { if (container.transcriptions.resumePaused() > 0) com.offlinetranscriber.transcription.TranscriptionService.start(container.context) }
    }

    fun applyRetention() {
        viewModelScope.launch {
            val days = container.settings.current().keepLiveDays
            if (days > 0) container.transcriptions.deleteLiveBefore(System.currentTimeMillis() - days * 86_400_000L)
        }
    }

    fun navigate(route: String) { _routes.trySend(route) }

    fun importSharedAudio(uri: Uri) = importAudio(uri)

    fun importAudio(uri: Uri) {
        viewModelScope.launch {
            busy.value = BusyState("Importing audio…")
            runCatching {
                container.transcriptions.importAudio(uri) { done, total ->
                    busy.value = BusyState("Importing audio…", if (total > 0) done.toFloat() / total else null)
                }
            }.onSuccess { id -> navigate("transcribe?job=$id") }
                .onFailure { messages.trySend("Could not import audio: ${it.message}") }
            busy.value = null
        }
    }
}
