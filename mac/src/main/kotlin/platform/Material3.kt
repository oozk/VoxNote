@file:Suppress("PackageDirectoryMismatch", "UNUSED_PARAMETER")
package androidx.compose.material3

import android.content.Context

// Colours from the wallpaper are for Android 12 and newer; never called here
fun dynamicDarkColorScheme(c: Context) = darkColorScheme()
fun dynamicLightColorScheme(c: Context) = lightColorScheme()
