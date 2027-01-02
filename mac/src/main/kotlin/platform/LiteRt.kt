@file:Suppress("PackageDirectoryMismatch")
package org.tensorflow.lite

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.offlinetranscriber.live.createSession
import java.nio.ByteBuffer
import java.nio.FloatBuffer

/** The calls [com.offlinetranscriber.live.SoundLabels] makes, on ONNX Runtime: LiteRT has no Java library for the Mac. */
class Interpreter(model: ByteBuffer, options: Options) : AutoCloseable {
    class Options { internal var threads = 1; fun setNumThreads(n: Int) = apply { threads = n } }
    class Tensor(private val size: Int) { fun shape() = intArrayOf(1, size) }

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = OrtSession.SessionOptions().use { o -> o.setIntraOpNumThreads(options.threads); env.createSession(model, o) }
    private val input = session.inputNames.first()

    private fun scores(x: FloatArray): FloatArray = OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(x.size.toLong())).use { t ->
        session.run(mapOf(input to t)).use { r -> val b = (r[0] as OnnxTensor).floatBuffer; FloatArray(b.remaining()).also { b.get(it) } }
    }
    fun getOutputTensor(@Suppress("UNUSED_PARAMETER") i: Int) = Tensor(scores(FloatArray(com.offlinetranscriber.live.SoundLabels.WINDOW)).size)
    fun run(x: FloatArray, out: Array<FloatArray>) { scores(x).copyInto(out[0]) }
    override fun close() = session.close()
}
