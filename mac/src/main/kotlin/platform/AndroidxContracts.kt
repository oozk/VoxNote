@file:Suppress("PackageDirectoryMismatch")
package androidx.activity.result.contract

import android.Manifest
import android.content.Intent
import android.net.Uri
import com.offlinetranscriber.util.MacNative
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/** A question to macOS or the user. */
interface ActivityResultContract<I, O> { suspend fun ask(input: I): O }

class ActivityResult(val resultCode: Int, val data: Intent?)

object ActivityResultContracts {
    class RequestPermission : ActivityResultContract<String, Boolean> {
        override suspend fun ask(input: String) = input != Manifest.permission.RECORD_AUDIO || withContext(Dispatchers.IO) { MacNative.requestMic() }
    }
    class OpenDocument : ActivityResultContract<Array<String>, Uri?> {
        override suspend fun ask(input: Array<String>) = dialog("Choose a file", FileDialog.LOAD, null)
    }
    class CreateDocument(@Suppress("unused") private val type: String) : ActivityResultContract<String, Uri?> {
        override suspend fun ask(input: String) = dialog("Save", FileDialog.SAVE, input)
    }
    class StartActivityForResult : ActivityResultContract<Intent, ActivityResult> { override suspend fun ask(input: Intent) = ActivityResult(0, null) }

    private fun dialog(title: String, mode: Int, name: String?): Uri? {
        val owner = Frame.getFrames().firstOrNull { it.isVisible }
        val d = FileDialog(owner, title, mode)
        if (name != null) d.file = name
        d.isVisible = true   // waits
        val f = d.file ?: return null
        return Uri(File(d.directory, f))
    }
}
