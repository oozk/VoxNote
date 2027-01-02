@file:Suppress("unused", "UNUSED_PARAMETER", "PackageDirectoryMismatch")
package android.os

import com.offlinetranscriber.util.MacNative

object Build {
    /** Below 29 the shared screens leave out what only a phone has (sound of other apps, notification permission, wallpaper colours). */
    object VERSION { var SDK_INT = 28 }
}
object Process {
    const val THREAD_PRIORITY_BACKGROUND = 10
    fun setThreadPriority(p: Int) { Thread.currentThread().priority = Thread.MIN_PRIORITY }
}
class VibrationAttributes { companion object { const val USAGE_ALARM = 1; fun createForUsage(u: Int) = VibrationAttributes() } }
class VibrationEffect { companion object { fun createWaveform(t: LongArray, repeat: Int) = VibrationEffect() } }
class VibratorManager { val defaultVibrator = Vibrator() }
/** A Mac does not vibrate: it makes a sound and its Dock icon jumps. */
class Vibrator {
    fun vibrate(e: VibrationEffect, a: VibrationAttributes) = MacNative.attention()
    fun vibrate(e: VibrationEffect, a: android.media.AudioAttributes) = MacNative.attention()
}
