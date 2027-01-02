@file:Suppress("PackageDirectoryMismatch")
package com.offlinetranscriber.live

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer

/** The Android app's newer ONNX Runtime has this call; 1.19, the last one for Monterey, only takes an array. */
fun OrtEnvironment.createSession(model: ByteBuffer, options: OrtSession.SessionOptions): OrtSession {
    val b = model.duplicate()
    return createSession(ByteArray(b.remaining()).also { b.get(it) }, options)
}
