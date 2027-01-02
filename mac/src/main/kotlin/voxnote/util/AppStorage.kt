package com.offlinetranscriber.util

import android.content.Context
import android.net.Uri
import java.io.File

/** All files of the app are in ~/Library/Application Support/VoxNote; other places only when the user saves a file there. */
class AppStorage(private val context: Context) {
    val audioDir: File get() = File(context.filesDir, "audio").apply { mkdirs() }
    /** Decoded sound of jobs that are not finished, so that they can go on. */
    val workDir: File get() = File(context.filesDir, "work").apply { mkdirs() }
    val exportDir: File get() = File(context.cacheDir, "exports").apply { mkdirs() }

    fun freeBytes(): Long = context.filesDir.usableSpace
    fun displayName(uri: Uri): String? = uri.file.name
    fun sizeOf(uri: Uri): Long = uri.file.length()

    /** Copies through a temporary file, so an interrupted copy never has the final name. */
    fun copyUriTo(uri: Uri, dest: File, isCancelled: () -> Boolean = { false }, onProgress: (Long) -> Unit = {}) {
        val tmp = File(dest.parentFile, dest.name + ".part")
        try {
            uri.file.inputStream().use { i ->
                tmp.outputStream().use { o ->
                    val buf = ByteArray(1 shl 20)
                    var total = 0L
                    while (true) {
                        if (isCancelled()) throw java.util.concurrent.CancellationException("Copy cancelled")
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        total += n
                        onProgress(total)
                    }
                }
            }
            if (dest.exists()) dest.delete()
            check(tmp.renameTo(dest)) { "Could not save file" }
        } finally { tmp.delete() }
    }

    /** Removes what interrupted work left behind. [keepWork]: files of jobs that can go on. */
    fun cleanupTemp(keepWork: Set<String>, olderThanMs: Long) {
        val dayAgo = System.currentTimeMillis() - 24 * 3600_000L
        exportDir.listFiles()?.filter { it.lastModified() < dayAgo }?.forEach { it.delete() }
        audioDir.listFiles()?.filter { it.name.endsWith(".part") && it.lastModified() < olderThanMs }?.forEach { it.delete() }
        workDir.listFiles()?.filter { it.absolutePath !in keepWork && it.lastModified() < olderThanMs }?.forEach { it.delete() }
    }

    fun uniqueFile(dir: File, wanted: String): File {
        val safe = sanitize(wanted)
        val base = safe.substringBeforeLast('.', safe)
        val ext = safe.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        return generateSequence(1) { it + 1 }.map { File(dir, if (it == 1) safe else "$base ($it)$ext") }.first { !it.exists() }
    }

    companion object {
        fun sanitize(name: String): String = name.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim().ifEmpty { "file" }.take(120)
    }
}
