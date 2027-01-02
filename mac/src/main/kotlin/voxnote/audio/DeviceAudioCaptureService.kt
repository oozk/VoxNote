package com.offlinetranscriber.audio

import android.content.Context
import android.content.Intent

/** Sound of other apps is for Android; the shared live screen does not offer it here. */
@Suppress("UNUSED_PARAMETER")
object DeviceAudioCaptureService {
    fun start(c: Context, code: Int, data: Intent) = Unit
    fun stop(c: Context) = Unit
}
