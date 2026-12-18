package com.kiku.ml.desertant

import ai.desertant.who.Turn
import ai.desertant.who.Who
import android.content.Context
import com.kiku.core.SlotStatus
import com.kiku.ml.optional.OptionalEngine
import com.kiku.core.SpeakerLabel
import com.kiku.pipeline.diarize.DiarizationSlot
import com.kiku.pipeline.transcript.DiarizationTurn
import com.kiku.pipeline.transcript.TurnDiarizer
import com.kiku.pipeline.diarize.SpeakerSpan
import kotlin.math.roundToLong
import kotlinx.coroutines.launch

/**
 * Who (Desert Ant Labs) as the offline diarizer for the remote stream (ADR-0006, ADR-0031).
 *
 * Who returns turns, not per-span labels: it numbers speakers in order of first appearance and matches them
 * across its five-minute sections. Kiku maps turn 0 to [SpeakerLabel.Them] — the first remote voice — and
 * later turns to `Speaker n`, and labels each VAD span by the turn with the most overlap. A span with no
 * overlapping turn gets no span of its own, so the caller's fallback applies instead of an invented label.
 *
 * Compiled only with `-Pkiku.desertant=true`.
 */
class WhoDiarizationSlot(
    context: Context,
    private val directory: String? = null,
    override val displayName: String = "Who (Desert Ant)"
) : DiarizationSlot, OptionalEngine, TurnDiarizer {

    override val id: String get() = "who"

    private val appContext = context.applicationContext

    @Volatile
    private var state: SlotStatus = SlotStatus.Error("Who has not been prepared", "WHO_UNPREPARED")

    @Volatile
    private var model: Who? = null

    override fun status(): SlotStatus = state

    override fun isDownloaded(): Boolean = model?.isDownloaded() ?: runCatching {
        Who(appContext, directory).also { model = it }.isDownloaded()
    }.getOrDefault(false)

    override fun diarizationSlot(): DiarizationSlot = this

    override fun download(onProgress: (Double) -> Unit, onFinished: (Throwable?) -> Unit) {
        onProgress(0.0)
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            try {
                val who = model ?: Who(appContext, directory).also { model = it }
                who.download()
                onProgress(1.0)
                onFinished(null)
            } catch (failure: Throwable) {
                onFinished(failure)
            }
        }
    }

    override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) {
        onStatus("Checking the Who model")
        val who = model ?: Who(appContext, directory).also { model = it }
        if (who.isDownloaded()) {
            state = SlotStatus.Ready
            onProgress(1.0)
        } else {
            state = SlotStatus.NeedsDownload(
                deliverableId = "who",
                prompt = "Download the Who model (about 32 MB) in Settings - Models"
            )
            onProgress(0.0)
        }
    }

    override suspend fun labelSession(samples: FloatArray, segments: List<LongRange>): List<SpeakerSpan> {
        if (samples.isEmpty() || segments.isEmpty()) return emptyList()
        val turns = turns(samples)
        return segments.mapNotNull { range -> spanFor(range, turns) }
    }

    /** Raw turns, 16 kHz samples in, absolute milliseconds out; used by the chunked diarizer. */
    override suspend fun turns(samples: FloatArray): List<DiarizationTurn> {
        if (samples.isEmpty()) return emptyList()
        val who = model ?: Who(appContext, directory).also { model = it }
        if (!who.isDownloaded()) return emptyList()
        return who.diarize(samples, SAMPLE_RATE).turns.map { turn ->
            DiarizationTurn(
                speaker = turn.speaker,
                startMs = (turn.start * 1000.0).roundToLong(),
                endMs = (turn.end * 1000.0).roundToLong()
            )
        }
    }

    override fun close() {
        model?.close()
        model = null
        state = SlotStatus.Error("Who is closed", "WHO_CLOSED")
    }

    private fun spanFor(range: LongRange, turns: List<DiarizationTurn>): SpeakerSpan? {
        val startMs = range.first * 1000L / SAMPLE_RATE.toLong()
        val endMs = (range.last + 1) * 1000L / SAMPLE_RATE.toLong()
        if (endMs <= startMs) return null
        var best: DiarizationTurn? = null
        var bestOverlap = 0L
        for (turn in turns) {
            val overlap = minOf(endMs, turn.endMs) - maxOf(startMs, turn.startMs)
            if (overlap > bestOverlap) {
                best = turn
                bestOverlap = overlap
            }
        }
        val winner = best ?: return null
        return SpeakerSpan(startMs, endMs, labelFor(winner.speaker))
    }

    private fun labelFor(speaker: Int): SpeakerLabel =
        if (speaker <= 0) SpeakerLabel.Them else SpeakerLabel.Remote(speaker + 1)

    private companion object {
        const val SAMPLE_RATE = 16_000.0
    }
}
