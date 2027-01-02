package com.offlinetranscriber.transcription

import android.content.Context
import com.offlinetranscriber.AppContainer
import com.offlinetranscriber.util.MacNative
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Works through the audio files that wait. */
@Suppress("UNUSED_PARAMETER")
object TranscriptionService {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val one = Mutex()
    private val runner get() = AppContainer.current.runner

    /** A second call waits for the first and then finds what was added in the meantime. */
    fun start(context: Context) { scope.launch { one.withLock { runner.runQueue() } } }
    fun cancel(context: Context) = runner.cancelCurrent()
}
