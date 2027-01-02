package com.offlinetranscriber.live

import android.content.Context
import com.offlinetranscriber.AppContainer
import com.offlinetranscriber.audio.MicCapture
import com.offlinetranscriber.util.MacNative
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Sends the microphone to [LiveController]. It is a service on Android, hence the name that the shared screens use. */
object LiveTranscriptionService {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    /** Replaced in tests. */
    internal var microphone: (Context, String, (FloatArray) -> Unit, (String) -> Unit, (MicCapture.Silence) -> Unit) -> MicCapture = { c, m, f, e, s -> MicCapture(c, m, f, e, s) }

    /** [opened]: because the app was opened, not because the user clicked the button. */
    fun start(context: Context, opened: Boolean = false) {
        val c = AppContainer.current
        val live = c.live
        scope.launch {
            mutex.withLock {
                if (live.source.value != null) return@launch
                val ok = runCatching { live.begin(LiveSource.MICROPHONE, opened) }.onFailure { live.problem.value = it.message }.getOrDefault(false)
                if (!ok) return@launch
                val m = microphone(context, c.settings.current().microphone, live::feed,
                    { e -> live.problem.value = e; scope.launch { live.end() } },
                    { s -> live.silenced(when (s) { MicCapture.Silence.NONE -> null; MicCapture.Silence.TAKEN -> LiveController.MIC_TAKEN; MicCapture.Silence.MUTED -> LiveController.MIC_MUTED }) })
                if (!m.start()) {
                    live.problem.value = "No microphone could be opened. Connect one, or choose one in ${MacNative.settingsApp} › Sound › Input."
                    live.end()
                    return@launch
                }
                // every way of ending closes this microphone; when it has ended already, that happens now
                if (!live.attach { m.stop() }) m.stop()
            }
            // the recogniser gave up (for example: not enough memory)
            if (combine(live.text, live.source) { t, s -> s == null || t.error != null }.first { it } && live.source.value != null) live.end()
            // nobody asked for this stop, and the window may be behind others
            if (live.problem.value != null || live.text.value.error != null) MacNative.attention()
        }
    }

    fun stop(@Suppress("UNUSED_PARAMETER") context: Context) { scope.launch { AppContainer.current.live.end() } }
}
