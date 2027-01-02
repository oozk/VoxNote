@file:Suppress("PackageDirectoryMismatch")
package android.net

import java.io.File

/** A file the user chose. */
class Uri(val file: File) {
    override fun toString() = file.path
    companion object { fun encode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20") }
}
