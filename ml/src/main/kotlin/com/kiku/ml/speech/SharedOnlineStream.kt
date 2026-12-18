package com.kiku.ml.speech

import com.k2fsa.sherpa.onnx.OnlineStream
import com.kiku.pipeline.asr.RecognitionPieces

/**
 * One fork's native decoder context on a shared [SharedOnlineModel].
 *
 * The [OnlineStream] and its `inputFinished` lifecycle are per fork. Recogniser calls are serialised by the
 * shared model, but streams are never shared between forks, so ME and THEM cannot consume each other's audio.
 */
internal class SharedOnlineStream(private val shared: SharedOnlineModel) {

    private var stream: OnlineStream? = null
    var pieces: RecognitionPieces? = null
        private set

    fun start() {
        pieces = null
        release()
        stream = shared.withRecognizer { it.createStream() }
    }

    fun accept(samples: FloatArray): String {
        if (samples.isEmpty()) return currentText()
        return shared.withRecognizer { recognizer ->
            val active = stream ?: recognizer.createStream().also { stream = it }
            active.acceptWaveform(samples, SherpaStreamingAsr.SAMPLE_RATE)
            while (recognizer.isReady(active)) recognizer.decode(active)
            recognizer.getResult(active).text
        }
    }

    fun currentText(): String = shared.withRecognizer { recognizer ->
        stream?.let { recognizer.getResult(it).text } ?: ""
    }

    fun isEndpoint(): Boolean = shared.withRecognizer { recognizer ->
        stream?.let { recognizer.isEndpoint(it) } ?: false
    }

    fun finishSegment(): String {
        pieces = null
        val text = shared.withRecognizer { recognizer ->
            val active = stream ?: return@withRecognizer ""
            // Flush the segment's last frames; the next accept creates a fresh stream on the same model.
            active.inputFinished()
            while (recognizer.isReady(active)) recognizer.decode(active)
            val result = recognizer.getResult(active)
            pieces = RecognitionPieces(result.tokens.asList(), result.timestamps.asList())
            result.text
        }
        release()
        return text
    }

    fun reset() {
        pieces = null
        release()
    }

    fun transcribe(samples: FloatArray): String = shared.withRecognizer { recognizer ->
        val oneShot = recognizer.createStream()
        try {
            oneShot.acceptWaveform(samples, SherpaStreamingAsr.SAMPLE_RATE)
            oneShot.inputFinished()
            while (recognizer.isReady(oneShot)) recognizer.decode(oneShot)
            recognizer.getResult(oneShot).text
        } finally {
            oneShot.release()
        }
    }

    fun release() {
        stream?.release()
        stream = null
    }
}
