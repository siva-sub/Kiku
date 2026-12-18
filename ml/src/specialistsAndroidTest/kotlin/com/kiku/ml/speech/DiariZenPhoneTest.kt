package com.kiku.ml.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** No ASR, embedding or speaker identity: isolate time for just the 16 s WavLM + EEND stage. */
@RunWith(AndroidJUnit4::class)
class DiariZenPhoneTest {
    private val root = InstrumentationRegistry.getInstrumentation().targetContext.filesDir
    private val model = root.resolve("segment.onnx")
    private val report = root.resolve("measurements.txt")

    @Test fun timeSegmentation() {
        assumeTrue(model.isFile && root.resolve("chunk-5.f32").isFile)
        report.writeText("segment bytes=${model.length()}\n")
        val start = SystemClock.elapsedRealtime()
        val env = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { opt ->
            opt.setIntraOpNumThreads(3)
            opt.setInterOpNumThreads(1)
            env.createSession(model.absolutePath, opt).use { session ->
                report.appendText("load_ms=${SystemClock.elapsedRealtime() - start}\n")
                repeat(6) { i ->
                    val raw = root.resolve("chunk-$i.f32").readBytes()
                    val pcm = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                    check(pcm.remaining() == 256000)
                    val begin = SystemClock.elapsedRealtimeNanos()
                    val ids = OnnxTensor.createTensor(env, pcm, longArrayOf(256000)).use { input ->
                        session.run(mapOf("pcm" to input)).use { result ->
                            val values = (result[0] as OnnxTensor).floatBuffer
                            check(values.remaining() == 799 * 16)
                            ByteArray(799) {
                                val frame = FloatArray(16).also { values.get(it) }
                                check(frame.all(Float::isFinite))
                                frame.indices.maxBy { frame[it] }.toByte()
                            }
                        }
                    }
                    val ms = (SystemClock.elapsedRealtimeNanos() - begin) / 1e6
                    val sha = MessageDigest.getInstance("SHA-256").digest(ids)
                    val tag = sha.take(6).joinToString("") { "%02x".format(it) }
                    report.appendText("chunk=$i ms=$ms pss=${Debug.getPss()} argmax=$tag\n")
                }
            }
        }
    }
}
