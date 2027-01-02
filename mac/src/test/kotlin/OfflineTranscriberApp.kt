package com.offlinetranscriber

import android.content.Context
import com.offlinetranscriber.util.MacNative
import java.io.File
import java.nio.file.Files

class OfflineTranscriberApp private constructor(dir: File) : Context(File(dir, "files").apply { mkdirs() }, File(dir, "cache").apply { mkdirs() }, MacNative.resources) {
    constructor() : this(Files.createTempDirectory("voxnote-test").toFile())
    val container by lazy { AppContainer(this) }
}
