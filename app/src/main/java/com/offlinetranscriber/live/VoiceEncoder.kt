package com.offlinetranscriber.live

import android.content.res.AssetManager
import java.io.FileInputStream
import java.nio.channels.FileChannel
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Turns a short stretch of speech into a voice print: numbers that are alike for the same person. */
interface VoiceEncoder : AutoCloseable {
    /** [pcm]: 16 kHz mono, -1..1. The result has length 1. */
    fun print(pcm: FloatArray): FloatArray
    override fun close() {}
}

/** CAM++ (3D-Speaker, Apache 2.0) on ONNX Runtime. [model] must be a direct buffer. */
class CamPlusEncoder(model: ByteBuffer) : VoiceEncoder {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = OrtSession.SessionOptions().use { o ->
        o.setIntraOpNumThreads(1)
        o.setInterOpNumThreads(1)
        env.createSession(model, o)
    }
    private val fbank = Fbank()

    override fun print(pcm: FloatArray): FloatArray {
        val (data, frames) = fbank.compute(pcm)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), longArrayOf(1, frames.toLong(), Fbank.BINS.toLong())).use { x ->
            session.run(mapOf("x" to x)).use { r ->
                val b = (r[0] as OnnxTensor).floatBuffer
                return FloatArray(b.remaining()).also { b.get(it) }.unit()
            }
        }
    }

    override fun close() = session.close()
}

internal fun FloatArray.unit(): FloatArray {
    var n = 0.0
    for (v in this) n += v * v
    val f = (1 / max(sqrt(n), 1e-9)).toFloat()
    return FloatArray(size) { this[it] * f }
}

internal fun dot(a: FloatArray, b: FloatArray): Float {
    var s = 0f
    for (i in a.indices) s += a[i] * b[i]
    return s
}

/** The log-mel features the model was trained on (Kaldi's fbank: 80 bins, 25 ms every 10 ms), minus their average. */
class Fbank {
    private val window = FloatArray(FRAME) { (0.5 - 0.5 * cos(2 * PI * it / (FRAME - 1))).pow(0.85).toFloat() }
    private val cos = FloatArray(FFT / 2) { cos(2 * PI * it / FFT).toFloat() }
    private val sin = FloatArray(FFT / 2) { -sin(2 * PI * it / FFT).toFloat() }
    private val first = IntArray(BINS)
    private val weights: Array<FloatArray>

    init {
        fun mel(f: Double) = 1127.0 * ln(1 + f / 700)
        val low = mel(20.0)
        val step = (mel(8000.0) - low) / (BINS + 1)
        weights = Array(BINS) { b ->
            val l = low + b * step
            val w = (0 until FFT / 2).map { k ->
                val m = mel(k * 16000.0 / FFT)
                if (m <= l || m >= l + 2 * step) 0f else (if (m <= l + step) (m - l) / step else (l + 2 * step - m) / step).toFloat()
            }
            first[b] = w.indexOfFirst { it > 0 }.coerceAtLeast(0)
            w.subList(first[b], w.indexOfLast { it > 0 } + 1).toFloatArray()
        }
    }

    /** Row by row (frames x [BINS]), and the number of frames. */
    fun compute(pcm: FloatArray): Pair<FloatArray, Int> {
        val n = if (pcm.size < FRAME) 0 else 1 + (pcm.size - FRAME) / HOP
        require(n > 0) { "too short" }
        val out = FloatArray(n * BINS)
        val re = FloatArray(FFT)
        val im = FloatArray(FFT)
        for (t in 0 until n) {
            re.fill(0f)
            im.fill(0f)
            var mean = 0f
            for (i in 0 until FRAME) mean += pcm[t * HOP + i]
            mean /= FRAME
            for (i in FRAME - 1 downTo 0) {
                val before = pcm[t * HOP + max(i - 1, 0)] - mean
                re[i] = (pcm[t * HOP + i] - mean - 0.97f * before) * window[i]
            }
            fft(re, im)
            for (b in 0 until BINS) {
                var e = 0f
                val w = weights[b]
                for (i in w.indices) { val k = first[b] + i; e += w[i] * (re[k] * re[k] + im[k] * im[k]) }
                out[t * BINS + b] = ln(max(e, 1.1920929e-7f))
            }
        }
        for (b in 0 until BINS) {
            var m = 0f
            for (t in 0 until n) m += out[t * BINS + b]
            m /= n
            for (t in 0 until n) out[t * BINS + b] -= m
        }
        return out to n
    }

    private fun fft(re: FloatArray, im: FloatArray) {
        var j = 0
        for (i in 1 until FFT) {
            var bit = FFT shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { val a = re[i]; re[i] = re[j]; re[j] = a; val b = im[i]; im[i] = im[j]; im[j] = b }
        }
        var len = 2
        while (len <= FFT) {
            val half = len / 2
            val stride = FFT / len
            for (s in 0 until FFT step len) for (k in 0 until half) {
                val c = cos[k * stride]
                val d = sin[k * stride]
                val a = s + k
                val b = a + half
                val x = re[b] * c - im[b] * d
                val y = re[b] * d + im[b] * c
                re[b] = re[a] - x; im[b] = im[a] - y
                re[a] += x; im[a] += y
            }
            len *= 2
        }
    }

    companion object {
        const val BINS = 80
        private const val FRAME = 400
        private const val HOP = 160
        private const val FFT = 512
    }
}

/** A model that comes with the app, read where it is stored. */
internal fun AssetManager.model(name: String): ByteBuffer = runCatching {
    openFd(name).use { f -> FileInputStream(f.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, f.startOffset, f.declaredLength) as ByteBuffer }
}.getOrElse {
    val b = open(name).use { it.readBytes() }
    ByteBuffer.allocateDirect(b.size).apply { put(b); rewind() }
}
