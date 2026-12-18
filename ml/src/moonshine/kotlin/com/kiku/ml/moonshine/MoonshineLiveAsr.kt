package com.kiku.ml.moonshine

import ai.moonshine.voice.SpeakerSpan
import ai.moonshine.voice.TranscriptEvent
import ai.moonshine.voice.TranscriptEventListener
import ai.moonshine.voice.TranscriptLine
import ai.moonshine.voice.Transcriber
import ai.moonshine.voice.TranscriberOption
import com.kiku.core.SlotStatus
import com.kiku.pipeline.asr.DiarizedLiveSegment
import com.kiku.pipeline.asr.DiarizingLiveEngine
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Moonshine Medium streaming ASR with its built-in streaming VBx diarizer.
 *
 * One `TranscriptLine` can contain several speakers. The adapter splits the line at Moonshine's character
 * spans instead of assigning the longest span to the whole sentence; that is the same word/span-level join
 * WhisperX and the Sortformer integrations use, just with the spans the engine already returns.
 */
class MoonshineLiveAsr @JvmOverloads constructor(
    private val modelDirectory: File,
    private val diarizationDirectory: File? = null,
    private val displayName: String = "Moonshine Medium streaming",
    private val modelArch: Int = MEDIUM_STREAMING
) : DiarizingLiveEngine {

    private data class Pending(
        val lineId: Long,
        val segments: List<DiarizedLiveSegment>,
        val speakerReady: Boolean
    )

    private val completed = CopyOnWriteArrayList<Pending>()
    private val listener = object : TranscriptEventListener() {
        override fun onLineTextChanged(event: TranscriptEvent.LineTextChanged) {
            partial = event.line.text.orEmpty()
        }

        override fun onLineCompleted(event: TranscriptEvent.LineCompleted) {
            val line = event.line
            val segments = splitLine(line)
            val ready = diarizationDirectory == null || line.speakerSpans.orEmpty().isNotEmpty()
            completed += Pending(line.id, segments, ready)
            partial = ""
        }

        override fun onLineSpeakersChanged(event: TranscriptEvent.LineSpeakersChanged) {
            if (event.line.speakerSpans.orEmpty().isEmpty()) return
            val time = (event.line.startTime * SAMPLE_RATE).toLong()
            val index = completed.indexOfLast { pending ->
                pending.lineId == event.line.id ||
                    kotlin.math.abs(pending.segments.firstOrNull()?.startSample?.minus(time) ?: Long.MAX_VALUE) <=
                    SAMPLE_RATE / 2
            }
            if (index >= 0) {
                completed[index] = Pending(event.line.id, splitLine(event.line), speakerReady = true)
            }
        }

        override fun onError(event: TranscriptEvent.Error) {
            error = event.cause
        }
    }
    private val transcriber: Transcriber

    @Volatile private var partial: String = ""
    @Volatile private var error: Throwable? = null
    @Volatile private var closed = false

    init {
        require(modelDirectory.isDirectory) { "Moonshine model directory is missing: $modelDirectory" }
        val options = buildList {
            add(TranscriberOption("word_timestamps", "true"))
            if (diarizationDirectory != null) {
                add(TranscriberOption("identify_speakers", "true"))
                add(TranscriberOption("diarization_model_dir", diarizationDirectory.absolutePath))
                add(TranscriberOption("diarization_cluster_cadence", "2.0"))
                add(TranscriberOption("diarization_cluster_window_sec", "120"))
            }
        }
        transcriber = Transcriber(options)
    }

    fun status(): SlotStatus = when {
        closed -> SlotStatus.Error("the Moonshine session is closed", "closed")
        error != null -> SlotStatus.Error(error?.message ?: "the Moonshine runtime failed", "runtime")
        else -> SlotStatus.Ready
    }

    override fun prepare(onStatus: (String) -> Unit) {
        check(!closed) { "the Moonshine session is closed" }
        onStatus("Loading Moonshine Medium and its diarizer")
        transcriber.loadFromFiles(modelDirectory.absolutePath, modelArch)
        transcriber.addListener { event -> event.accept(listener) }
        if (diarizationDirectory != null) {
            onStatus("Moonshine ready · streaming diarization on")
        }
    }

    override fun start() {
        error = null
        completed.clear()
        partial = ""
        transcriber.start()
    }

    override fun accept(samples: FloatArray): List<DiarizedLiveSegment> {
        error?.let { throw IllegalStateException("the Moonshine runtime failed", it) }
        transcriber.addAudio(samples, SAMPLE_RATE.toInt())
        return drain(readyOnly = diarizationDirectory != null)
    }

    override fun partialText(): String = partial

    override fun finish(): List<DiarizedLiveSegment> {
        transcriber.stop()
        if (diarizationDirectory != null) {
            val deadline = System.currentTimeMillis() + FINAL_SPEAKER_WAIT_MS
            while (System.currentTimeMillis() < deadline && completed.any { !it.speakerReady }) {
                Thread.sleep(50)
            }
        }
        return drain(readyOnly = false)
    }

    private fun drain(readyOnly: Boolean): List<DiarizedLiveSegment> {
        if (completed.isEmpty()) return emptyList()
        val ready = if (readyOnly) completed.filter { it.speakerReady } else completed.toList()
        if (ready.isEmpty()) return emptyList()
        completed.removeAll(ready.toSet())
        return ready.flatMap { it.segments }
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { transcriber.stop() }
        runCatching { transcriber.removeAllListeners() }
        runCatching { transcriber.close() }
    }

    private fun splitLine(line: TranscriptLine): List<DiarizedLiveSegment> =
        MoonshineLineSplitter.split(
            text = line.text.orEmpty(),
            spans = line.speakerSpans.orEmpty().map { span ->
                MoonshineSpan(
                    startByte = span.startChar.toInt(),
                    endByte = span.endChar.toInt(),
                    startTime = span.startTime,
                    duration = span.duration,
                    speakerId = span.speakerId
                )
            },
            lineStartSeconds = line.startTime,
            lineDurationSeconds = line.duration
        )

    companion object {
        const val SAMPLE_RATE = 16_000L
        const val MEDIUM_STREAMING = 5
        const val FINAL_SPEAKER_WAIT_MS = 3_000L
    }
}
