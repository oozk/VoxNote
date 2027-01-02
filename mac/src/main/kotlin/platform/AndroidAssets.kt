@file:Suppress("PackageDirectoryMismatch")
package android.content.res

import java.io.Closeable
import java.io.File
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.InputStream

/** The files that come with the app. */
class AssetManager(private val dir: File) {
    // the sound model in the format of the library that runs it here
    private fun file(name: String) = File(dir, name.replace("yamnet.tflite", "yamnet.onnx"))
    fun open(name: String): InputStream = file(name).inputStream()
    fun list(path: String): Array<String>? = file(path).list()
    fun openFd(name: String) = AssetFileDescriptor(file(name))
}

class AssetFileDescriptor(f: File) : Closeable {
    private val stream = FileInputStream(f)
    val fileDescriptor: FileDescriptor = stream.fd
    val startOffset = 0L
    val declaredLength = f.length()
    override fun close() = stream.close()
}
