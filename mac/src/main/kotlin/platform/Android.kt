@file:Suppress("unused", "UNUSED_PARAMETER", "PackageDirectoryMismatch")

// The few Android calls in the shared files, done the Mac way. Only what those files use.
package android.content

import android.content.res.AssetManager
import android.net.Uri
import com.offlinetranscriber.util.MacNative
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** Where the app's files are. */
open class Context(val filesDir: File, val cacheDir: File, resources: File) {
    val assets = AssetManager(File(resources, "assets"))
    val contentResolver = ContentResolver()
    val applicationContext get() = this

    fun getSystemService(name: String): Any = when (name) { VIBRATOR_SERVICE -> android.os.Vibrator(); CLIPBOARD_SERVICE -> ClipboardManager(); else -> error(name) }
    @Suppress("UNCHECKED_CAST")
    fun <T> getSystemService(type: Class<T>): T = when (type) {
        android.media.projection.MediaProjectionManager::class.java -> android.media.projection.MediaProjectionManager() as T
        else -> error(type.name)
    }
    /** The share menu: the only thing the shared files start. */
    fun startActivity(i: Intent) = MacNative.shareItems(i.files, i.text)

    companion object { const val VIBRATOR_SERVICE = "vibrator"; const val CLIPBOARD_SERVICE = "clipboard" }
}

class ContentResolver {
    fun openInputStream(uri: Uri): InputStream? = uri.file.inputStream()
    fun openOutputStream(uri: Uri): OutputStream? = uri.file.outputStream()
}

class ClipData(val text: String) { companion object { fun newPlainText(label: String, text: String) = ClipData(text) } }
class ClipboardManager { fun setPrimaryClip(c: ClipData) = Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(c.text), null) }

class Intent(val action: String = "") {
    var files: List<File> = emptyList()
    var text: String? = null
    fun setType(type: String) = this
    fun putExtra(key: String, value: String) = apply { if (key == EXTRA_TEXT) text = value }
    companion object {
        const val ACTION_SEND = "send"
        const val EXTRA_TEXT = "text"
        fun createChooser(i: Intent, title: String?) = i
    }
}
