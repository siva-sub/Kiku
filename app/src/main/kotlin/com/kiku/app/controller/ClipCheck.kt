package com.kiku.app.controller

import com.kiku.app.audio.readClip16k
import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeechCue
import com.kiku.core.Utterance
import com.kiku.core.UtteranceSource
import com.kiku.ml.acoustic.AcousticAnalyzer
import com.kiku.pipeline.model.KikuCatalogue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Playback-only observations: never joined to transcript evidence, profile data or a cloud request. */
data class ClipCheck(
    val events: List<SpeechCue> = emptyList(), val expression: String? = null, val problem: String? = null
)

internal val AppSnapshot.canInspectClips: Boolean
    get() = models.any { row ->
        row.installed && row.pack.id == KikuCatalogue.VERIFIED_FINAL && row.pack.artifacts.any { it.playbackOnly }
    }

internal fun canCheckExpression(rows: List<Utterance>, id: String?, start: Long, end: Long): Boolean {
    if (start < 0 || end - start !in 1000L..6000L) return false
    val line = rows.singleOrNull {
        it.droppedReason == null && it.startMs < end && it.endMs > start
    } ?: return false
    val clear = when (line.speaker) {
        is SpeakerLabel.Named, is SpeakerLabel.Remote, is SpeakerLabel.Local,
        SpeakerLabel.You, SpeakerLabel.MicrophoneOther, is SpeakerLabel.LocalParticipant -> true
        else -> false
    }
    return clear && !line.hiddenByUser && line.id == id && line.source != UtteranceSource.MANUAL &&
        line.startMs <= start && line.endMs >= end
}


private fun AppEnvironment.checkReason(
    doc: SessionDocument, id: String?, start: Long, end: Long, expression: Boolean
): String? = when {
    !snapshot.value.canInspectClips -> "Audio models aren’t available."
    start < 0 || end - start !in 975L..30000L -> "Choose between 1 and 30 seconds."
    expression && !canCheckExpression(doc.transcript, id, start, end) ->
        "Choose 1–6 seconds within one clear speaker’s turn."
    RuntimeBudget.anyCaptureActive(this) || snapshot.value.importingAudio ||
        snapshot.value.reprocessing -> "Wait for transcription to finish."
    else -> null
}

@Suppress("TooGenericExceptionCaught") // A local codec or native classifier can fail. Never log a path or speech.
internal suspend fun AppEnvironment.checkClip(
    sessionId: String, id: String?, start: Long, end: Long, expression: Boolean
): ClipCheck = withContext(Dispatchers.IO) {
    withModelStage(ModelStage.CLIP) withLock@{
        val doc = snapshot.value.document?.takeIf { it.id == sessionId }
        val audio = doc?.audioFile ?: return@withLock ClipCheck(problem = "No saved recording.")
        val reason = checkReason(doc, id, start, end, expression)
        if (reason != null) return@withLock ClipCheck(problem = reason)
        try {
            val pcm = readClip16k(audio, start, end)
                ?: return@withLock ClipCheck(problem = "Can’t read this part of the recording.")
            val admission = RuntimeBudget.playback(this@checkClip, expression)
            if (admission is RuntimeAdmission.Refused) return@withLock ClipCheck(problem = admission.reason)
            (admission as RuntimeAdmission.Granted).reservation.use {
                val lease = models.lease(KikuCatalogue.VERIFIED_FINAL)
                    ?: return@withLock ClipCheck(problem = "Audio models aren’t available.")
                lease.use {
                    check(snapshot.value.document?.id == sessionId)
                    classifyClip(it.files, pcm, start, end, expression) { ensureActive() }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ClipCheck(problem = "Couldn’t check this selection. Your transcript is unchanged.")
        }
    }
}

internal fun classifyClip(
    files: Map<String, java.io.File>, samples: FloatArray, start: Long, end: Long,
    expression: Boolean, cancelled: () -> Unit
): ClipCheck {
    if (samples.size < if (expression) 16000 else 15600) return ClipCheck(problem = "Select more recorded audio.")
    var warning: String? = null
    return AcousticAnalyzer(files["yamnet.tflite"], files["emotion2vec-dynamic.onnx"],
        files["emotion2vec_head.json"]) { warning = it }.use { analyzer ->
        val result = analyzer.analyze(samples, aed = !expression, ser = expression, checkCancelled = cancelled)
        val events = result.events.filter { it.kind in SpeechCue.labels && start + it.startMs < end }.map {
            SpeechCue(it.kind, start + it.startMs, minOf(start + it.endMs, end), "YAMNet")
        }
        ClipCheck(events, result.expression?.label, warning)
    }
}
