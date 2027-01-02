@file:Suppress("PackageDirectoryMismatch")
package androidx.compose.ui.platform

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import com.offlinetranscriber.util.MacNative

val LocalContext = staticCompositionLocalOf<Context> { error("no context") }

class Configuration(val screenHeightDp: Int)
val LocalConfiguration = staticCompositionLocalOf { Configuration(800) }

class MacView { var keepScreenOn = false; set(v) { field = v; MacNative.awake(v) } }
val LocalView = staticCompositionLocalOf { MacView() }
