package com.offlinetranscriber.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.offlinetranscriber.AppContainer
import com.offlinetranscriber.live.LiveText
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlin.reflect.KClass

/** Creates a ViewModel that receives the [AppContainer]. */
inline fun <reified VM : ViewModel> vmFactory(crossinline create: (AppContainer) -> VM) = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: KClass<T>, extras: CreationExtras): T = create(AppContainer.current) as T
}

data class BusyState(val message: String, val fraction: Float? = null)

class AppViewModel(val container: AppContainer) : ViewModel() {
    private val _routes = Channel<String>(Channel.BUFFERED)
    val routes = _routes.receiveAsFlow()
    val busy = MutableStateFlow<BusyState?>(null)
    val messages = Channel<String>(Channel.BUFFERED)

    /** Set when the app is opened; the live screen starts listening and clears it. */
    val startListening = MutableStateFlow(false)

    /** The text as it was when the user clicked Hold, null = follow the speech. */
    val held = MutableStateFlow<LiveText?>(null)

    fun opened() {
        viewModelScope.launch { if (container.settings.current().listenOnOpen && container.live.source.value == null) startListening.value = true }
    }

    fun applyRetention() {
        viewModelScope.launch {
            val days = container.settings.current().keepLiveDays
            if (days > 0) container.transcriptions.deleteLiveBefore(System.currentTimeMillis() - days * 86_400_000L)
        }
    }

    fun deleteAll() { viewModelScope.launch { container.deleteAllData(); held.value = null; messages.trySend("All app data deleted") } }

    fun navigate(route: String) { _routes.trySend(route) }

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
