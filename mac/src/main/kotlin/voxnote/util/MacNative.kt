package com.offlinetranscriber.util

import java.awt.Desktop
import java.awt.Taskbar
import java.io.File
import java.net.URI

/** macOS functions from mac/native/mac_helper.mm. On other systems (tests) nothing happens and the microphone counts as allowed. */
object MacNative {
    val isMac = System.getProperty("os.name").startsWith("Mac")
    /** Since macOS 13 the settings have another name and order. */
    private val before13 = System.getProperty("os.version").substringBefore('.').toIntOrNull()?.let { it < 13 } ?: false
    val settingsApp = if (before13) "System Preferences" else "System Settings"
    val microphoneSettings = if (before13) "System Preferences › Security & Privacy › Privacy › Microphone" else "System Settings › Privacy & Security › Microphone"
    private const val NOT_ASKED = 0
    private const val ALLOWED = 3

    /** The folder with the models and the native library: in the app, or as given for tests. */
    val resources: File = File(System.getProperty("voxnote.resources") ?: System.getProperty("compose.application.resources.dir") ?: error("The app's files are missing"))

    fun libraryPath(): String = System.getProperty("tiny.lib.path") ?: File(resources, if (isMac) "libvoxnote.dylib" else "libvoxnote.so").path
    fun load() = com.offlinetranscriber.engine.tiny.TinyAsrNative.loadFrom(libraryPath())
    private val native by lazy { isMac && runCatching { load() }.onFailure { System.err.println("VoxNote: $it") }.isSuccess }

    @JvmStatic private external fun micStatus(): Int
    @JvmStatic private external fun askForMic(): Boolean
    @JvmStatic private external fun setAwake(on: Boolean)
    @JvmStatic private external fun share(paths: Array<String>, text: String?)

    /** With --play a file takes the place of the microphone. */
    var noMicrophone = false

    fun micAllowed() = noMicrophone || !native || micStatus() == ALLOWED
    fun requestMic() = !native || (if (micStatus() == NOT_ASKED) askForMic() else micStatus() == ALLOWED)
    fun awake(on: Boolean) { if (native) setAwake(on) }
    fun shareItems(files: List<File>, text: String?) { if (native) share(files.map { it.path }.toTypedArray(), text) else error("Sharing needs a Mac") }

    /** A name was said. */
    fun attention() {
        if (!isMac) return
        runCatching { Taskbar.getTaskbar().requestUserAttention(true, true) }
        runCatching { ProcessBuilder("/usr/bin/afplay", "/System/Library/Sounds/Glass.aiff").start() }
    }

    fun openBrowser(url: String) = Desktop.getDesktop().browse(URI(url))

    /** The languages of System Preferences, in order. */
    fun languages(): List<String> {
        val list = if (!isMac) emptyList() else runCatching {
            val p = ProcessBuilder("/usr/bin/defaults", "read", "-g", "AppleLanguages").start()
            Regex("[A-Za-z]{2,3}(?:-[A-Za-z0-9]+)*").findAll(p.inputStream.bufferedReader().readText()).map { it.value }.toList()
        }.getOrDefault(emptyList())
        return list.ifEmpty { listOf(java.util.Locale.getDefault().toLanguageTag()) }
    }
}
