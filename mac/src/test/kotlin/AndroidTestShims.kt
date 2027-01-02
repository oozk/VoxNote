@file:Suppress("PackageDirectoryMismatch", "UNUSED_PARAMETER", "unused")
package androidx.test.core.app

import com.offlinetranscriber.OfflineTranscriberApp

/** Lets the Android app's tests run against the Mac version. */
object ApplicationProvider {
    internal var app: OfflineTranscriberApp? = null
    @Suppress("UNCHECKED_CAST")
    fun <T> getApplicationContext(): T = (app ?: OfflineTranscriberApp().also { app = it }) as T
}
