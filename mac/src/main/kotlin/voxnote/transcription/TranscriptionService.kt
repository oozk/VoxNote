package com.offlinetranscriber.transcription

import android.content.Context
import com.offlinetranscriber.AppContainer
import com.offlinetranscriber.util.MacNative
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** Works through the audio files that wait. */
@Suppress("UNUSED_PARAMETER")
object TranscriptionService {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val active = AtomicBoolean(false)
    private val runner get() = AppContainer.current.runner

    fun start(context: Context) {
        if (!active.compareAndSet(false, true)) return
        scope.launch { try { runner.runQueue() } finally { active.set(false) } }
    }
    fun cancel(context: Context) = runner.cancelCurrent()
}
