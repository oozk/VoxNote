package com.offlinetranscriber.engine.tiny

/** Raw JNI bindings to engine-tinyasr/src/main/cpp/tiny_jni.cpp. Failures throw IllegalStateException. */
object TinyAsrNative {
    @Volatile private var loaded = false

    @Synchronized fun ensureLoaded() {
        if (!loaded) { System.loadLibrary("tinyasr_jni"); loaded = true }
    }

    /** Loads the host build (JVM tests). */
    @Synchronized fun loadFrom(absolutePath: String) {
        if (!loaded) { System.load(absolutePath); loaded = true }
    }

    @JvmStatic external fun nativeVersion(): Int
    @JvmStatic external fun nativePinToBigCores(): Int
    @JvmStatic external fun nativeLoad(asrPath: String, vadPath: String, threads: Int): Long
    @JvmStatic external fun nativeFree(models: Long)
    @JvmStatic external fun nativeLanguages(models: Long): String
    @JvmStatic external fun nativeSessionNew(models: Long, language: String, lowCpu: Boolean, phrases: String?, score: Float): Long
    /** Newline-separated phrases for the words that follow; null clears them. */
    @JvmStatic external fun nativeSessionSetPhrases(session: Long, phrases: String?, score: Float)
    @JvmStatic external fun nativeSessionPush(session: Long, pcm: FloatArray): String?
    @JvmStatic external fun nativeSessionFinish(session: Long): String?
    @JvmStatic external fun nativeSessionFree(session: Long)
    @JvmStatic external fun nativeFileNew(models: Long, language: String, beam: Int, phrases: String?, score: Float): Long
    @JvmStatic external fun nativeFilePush(file: Long, pcm: FloatArray)
    @JvmStatic external fun nativeFileFinish(file: Long)
    @JvmStatic external fun nativeFileNext(file: Long): String?
    @JvmStatic external fun nativeFileFree(file: Long)
    @JvmStatic external fun nativeLidLoad(modelPath: String, vadPath: String): Long
    @JvmStatic external fun nativeLidFree(lid: Long)
    @JvmStatic external fun nativeLidDetect(lid: Long, pcm: FloatArray, candidates: String): String
}
