package com.offlinetranscriber.live

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.res.AssetManager
import android.os.Process
import java.nio.FloatBuffer
import java.util.concurrent.ArrayBlockingQueue

/**
 * Names sounds other than speech (music, a doorbell, laughter) with Google's YAMNet, on this device.
 * Runs on its own thread, twice a second; sound that it has no time for is dropped.
 */
class SoundLabels(assets: AssetManager, private val onSound: (String?) -> Unit) : AutoCloseable {
    private val choice = SoundChoice(assets.open("sounds/yamnet_labels.txt").bufferedReader().readLines())
    private val model = assets.model("sounds/yamnet.onnx")
    private val queue = ArrayBlockingQueue<FloatArray>(20)
    @Volatile private var open = true
    private val worker = Thread(::work, "sound-labels").apply { isDaemon = true; start() }

    fun feed(samples: FloatArray) { queue.offer(samples) }

    override fun close() { open = false; worker.interrupt() }

    private fun work() {
        // never in the way of speech recognition
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
        try {
            val env = OrtEnvironment.getEnvironment()
            OrtSession.SessionOptions().use { o -> o.setIntraOpNumThreads(1); env.createSession(model, o) }.use { net ->
                val input = net.inputNames.first()
                val window = FloatArray(WINDOW)
                var fill = 0
                var shown: String? = null
                var until = 0L
                while (open) {
                    val x = queue.take()
                    var i = 0
                    while (i < x.size) {
                        val n = minOf(WINDOW - fill, x.size - i)
                        x.copyInto(window, fill, i, i + n)
                        fill += n
                        i += n
                        if (fill < WINDOW) continue
                        val scores = OnnxTensor.createTensor(env, FloatBuffer.wrap(window), longArrayOf(WINDOW.toLong())).use { t ->
                            net.run(mapOf(input to t)).use { r -> (r[0] as OnnxTensor).floatBuffer.let { b -> FloatArray(b.remaining()).also { b.get(it) } } }
                        }
                        window.copyInto(window, 0, WINDOW / 2, WINDOW)
                        fill = WINDOW / 2
                        val now = System.nanoTime() / 1_000_000
                        val found = choice.pick(scores)
                        if (found != null) until = now + SHOW_MS
                        val show = found ?: shown.takeIf { now < until }
                        if (show != shown && open) { shown = show; onSound(show) }
                    }
                }
            }
        } catch (_: InterruptedException) {
        } catch (_: Throwable) {
            onSound(null)   // text goes on without sound labels
        }
    }

    companion object {
        const val WINDOW = 15_600   // 0.975 s at 16 kHz
        private const val SHOW_MS = 3_000L
    }
}

/** Chooses what to show from YAMNet's 521 scores. Limits were set on ESC-50 sounds and FLEURS speech (docs/TESTING.md). */
class SoundChoice(labels: List<String>) {
    private class Sound(val index: Int, val name: String, val limit: Float)
    private val sounds = NAMES.flatMap { (name, limit, from) -> from.map { l -> Sound(labels.indexOf(l).also { require(it >= 0) { l } }, name, limit) } }

    fun pick(scores: FloatArray): String? = sounds.filter { scores[it.index] >= it.limit }.maxByOrNull { scores[it.index] - it.limit }?.name

    private companion object {
        val NAMES = listOf(
            Triple("Alarm", 0.5f, listOf("Smoke detector, smoke alarm", "Fire alarm", "Alarm", "Alarm clock")),
            Triple("Siren", 0.5f, listOf("Siren", "Police car (siren)", "Ambulance (siren)", "Fire engine, fire truck (siren)", "Civil defense siren")),
            Triple("Doorbell", 0.5f, listOf("Doorbell", "Ding-dong")),
            Triple("Knocking", 0.6f, listOf("Knock")),
            Triple("Phone ringing", 0.55f, listOf("Telephone bell ringing", "Ringtone")),
            Triple("Car horn", 0.6f, listOf("Vehicle horn, car horn, honking", "Air horn, truck horn")),
            Triple("Glass breaking", 0.7f, listOf("Shatter")),
            Triple("Baby crying", 0.6f, listOf("Baby cry, infant cry")),
            Triple("Crying", 0.75f, listOf("Crying, sobbing")),
            Triple("Laughter", 0.3f, listOf("Laughter", "Baby laughter", "Giggle", "Belly laugh", "Chuckle, chortle")),
            Triple("Applause", 0.6f, listOf("Applause", "Clapping", "Cheering")),
            Triple("Music", 0.6f, listOf("Music", "Singing")),
            Triple("Coughing", 0.5f, listOf("Cough")),
            Triple("Sneezing", 0.7f, listOf("Sneeze")),
            Triple("Snoring", 0.8f, listOf("Snoring")),
            Triple("Whistling", 0.6f, listOf("Whistling", "Whistle")),
            Triple("Dog", 0.7f, listOf("Dog", "Bark")),
            Triple("Cat", 0.7f, listOf("Cat", "Meow")),
            Triple("Birds", 0.75f, listOf("Bird")),
            Triple("Water running", 0.65f, listOf("Water tap, faucet", "Toilet flush", "Sink (filling or washing)")),
            Triple("Rain", 0.7f, listOf("Rain")),
            Triple("Thunder", 0.75f, listOf("Thunder")),
            Triple("Bell", 0.8f, listOf("Church bell")),
            Triple("Vacuum cleaner", 0.6f, listOf("Vacuum cleaner")),
        )
    }
}
