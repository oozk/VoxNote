@file:Suppress("PackageDirectoryMismatch")
package androidx.core.content

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import com.offlinetranscriber.util.MacNative

object ContextCompat {
    @Suppress("UNUSED_PARAMETER")
    fun checkSelfPermission(c: Context, permission: String) =
        if (permission != Manifest.permission.RECORD_AUDIO || MacNative.micAllowed()) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
}
