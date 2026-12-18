package com.kiku.ml.moonshine

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.moonshine.voice.SpeakerSpan
import ai.moonshine.voice.TranscriptEvent
import ai.moonshine.voice.TranscriptEventListener
import ai.moonshine.voice.TranscriptLine
import ai.moonshine.voice.Transcriber
import ai.moonshine.voice.TranscriberOption
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Loads Moonshine Medium + its streaming diarizer through the public Android AAR on the phone. */
@RunWith(AndroidJUnit4::class)
class MoonshinePhoneTest {

    @Test
    fun mediumStreamingWithSpeakerSpans() {
        val medium = File("/data/local/tmp/moonshine/medium")
        val diar = File("/data/local/tmp/moonshine/diar")
        val audioFile = File("/data/local/tmp/futo-stream/jfk.wav")
        assumeTrue("models/audio missing", medium.isDirectory && diar.isDirectory && audioFile.isFile)
        val transcriber = Transcriber(
            listOf(
                TranscriberOption("identify_speakers", "true"),
                TranscriberOption("diarization_model_dir", diar.absolutePath),
                TranscriberOption("word_timestamps", "true")
            )
        )
        val completed = AtomicReference<List<TranscriptLine>>(emptyList())
        val finished = CountDownLatch(1)
        val listener = object : TranscriptEventListener() {
            override fun onLineSpeakersChanged(event: TranscriptEvent.LineSpeakersChanged) {
                Log.i(TAG, "SPEAKERS ${event.line.startTime} ${spans(event.line.speakerSpans)}")
            }
            override fun onLineCompleted(event: TranscriptEvent.LineCompleted) {
                val lines = completed.get() + event.line
                completed.set(lines)
                Log.i(TAG, "LINE ${event.line.startTime} ${event.line.text} ${spans(event.line.speakerSpans)}")
                finished.countDown()
            }
            override fun onError(event: TranscriptEvent.Error) {
                Log.e(TAG, "ERROR", event.cause)
                finished.countDown()
            }
        }
        transcriber.addListener { event -> event.accept(listener) }
        val started = SystemClock.elapsedRealtime()
        transcriber.loadFromFiles(medium.absolutePath, 5)
        val loaded = SystemClock.elapsedRealtime()
        transcriber.start()
        val samples = readWav(audioFile)
        var offset = 0
        while (offset < samples.size) {
            val until = minOf(samples.size, offset + 1_600)
            transcriber.addAudio(samples.copyOfRange(offset, until), 16_000)
            offset = until
        }
        transcriber.stop()
        finished.await(30, TimeUnit.SECONDS)
        val elapsed = SystemClock.elapsedRealtime() - started
        Log.i(TAG, "RESULT loadMs=${loaded - started} totalMs=$elapsed lines=${completed.get().size} " +
            "text=${completed.get().joinToString(" ") { it.text }.take(400)}")
        transcriber.close()
    }

    @Test
    fun adapterProducesDiarizedSegments() {
        val medium = File("/data/local/tmp/moonshine/medium")
        val diar = File("/data/local/tmp/moonshine/diar")
        val audioFile = File("/data/local/tmp/futo-stream/jfk.wav")
        assumeTrue("models/audio missing", medium.isDirectory && diar.isDirectory && audioFile.isFile)
        val engine = MoonshineLiveAsr(medium, diar)
        try {
            engine.prepare {}
            engine.start()
            val samples = readWav(audioFile)
            var offset = 0
            val lines = mutableListOf<com.kiku.pipeline.asr.DiarizedLiveSegment>()
            while (offset < samples.size) {
                val until = minOf(samples.size, offset + 1_600)
                lines += engine.accept(samples.copyOfRange(offset, until))
                offset = until
            }
            lines += engine.finish()
            Log.i(TAG, "ADAPTER lines=${lines.size} clusters=${lines.map { it.cluster }} " +
                "text=${lines.joinToString(" ") { it.text }.take(300)}")
            org.junit.Assert.assertTrue("adapter produced no lines", lines.isNotEmpty())
            org.junit.Assert.assertTrue("no speaker clusters", lines.all { it.cluster != null })
        } finally {
            engine.close()
        }
    }

    @Test
    fun adapterSplitsLinesAtSpeakerSpans() {
        val medium = File("/data/local/tmp/moonshine/medium")
        val diar = File("/data/local/tmp/moonshine/diar")
        val audioFile = File("/data/local/tmp/audio/mixture.wav")
        assumeTrue("models/audio missing", medium.isDirectory && diar.isDirectory && audioFile.isFile)
        val engine = MoonshineLiveAsr(medium, diar)
        try {
            engine.prepare {}
            engine.start()
            val samples = readWav(audioFile)
            var offset = 0
            val lines = mutableListOf<com.kiku.pipeline.asr.DiarizedLiveSegment>()
            while (offset < samples.size) {
                val until = minOf(samples.size, offset + 3_200)
                lines += engine.accept(samples.copyOfRange(offset, until))
                offset = until
            }
            lines += engine.finish()
            val clusters = lines.mapNotNull { it.cluster }.distinct()
            Log.i(TAG, "SPLIT lines=${lines.size} clusters=$clusters " +
                "text=${lines.take(8).joinToString(" | ") { "${it.cluster}:${it.text.take(28)}" }}")
            org.junit.Assert.assertTrue("expected multiple speakers, got $clusters", clusters.size >= 2)
        } finally {
            engine.close()
        }
    }

    private fun spans(spans: List<SpeakerSpan>?): String =
        spans.orEmpty().joinToString(",") { "${it.speakerIndex}@${it.startTime}+${it.duration}" }

    private fun readWav(file: File): FloatArray {
        val bytes = file.readBytes()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var cursor = 12
        while (cursor + 8 <= bytes.size) {
            val id = String(bytes, cursor, 4, Charsets.US_ASCII)
            val size = buffer.getInt(cursor + 4)
            if (id == "data") {
                val offset = cursor + 8
                return FloatArray(size / 2) { index -> buffer.getShort(offset + index * 2) / 32_768f }
            }
            cursor += 8 + size + (size and 1)
        }
        error("no data chunk")
    }

    private companion object { const val TAG = "KIKU_MOONSHINE" }
}
