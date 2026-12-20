package com.kiku.app.controller

import com.kiku.core.Stream
import com.kiku.ml.speech.SileroVad
import com.kiku.ml.speech.SpecialistModels
import com.kiku.pipeline.asr.AsrSlot
import com.kiku.pipeline.asr.RegionalFinals
import com.kiku.pipeline.model.KikuCatalogue
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime
import java.io.File

/** One large recognizer, independent stream contexts, one small VAD state per captured stream. */
internal class LiveRuntimes(
    val passes: Map<Stream, SegmentPass>,
    private val slots: List<AsrSlot>,
    private val vads: List<SileroVad>,
    private val leases: List<ModelPackLease>,
    private val reservation: ModelReservation,
    private val engines: List<AutoCloseable> = emptyList(),
    private val cleanupDirs: List<File> = emptyList(),
    internal val router: com.kiku.pipeline.asr.SpecialistAsr? = null,
    internal val screenVoices: Boolean = true
) : AutoCloseable {
    val routedPackId = leases.firstOrNull { it.pack.runtime == ModelRuntime.SHERPA_ROUTED_TRANSDUCER }?.pack?.id

    override fun close() {
        engines.asReversed().forEach { runCatching { it.close() } }
        cleanupDirs.forEach { dir -> runCatching { dir.deleteRecursively() } }
        // A failed decoder teardown must not leak the remaining files or poison later admissions.
        var failure: Throwable? = null
        fun release(close: () -> Unit) {
            runCatching(close).onFailure { if (failure == null) failure = it }
        }
        slots.asReversed().forEach { release(it::close) }
        vads.forEach { release(it::close) }
        leases.asReversed().forEach { release(it::close) }
        release(reservation::close)
        failure?.let { throw it }
    }
}

/** Model verification suspends. Admission cannot be left ownerless on cancellation or a missing file. */
internal suspend fun ModelReservation.verifiedLease(open: suspend () -> ModelPackLease?): ModelPackLease? {
    var obtained = false
    try {
        return open()?.also { obtained = true }
    } finally {
        if (!obtained) close()
    }
}

/** Pin the selected final models for the meeting; initialize each only on its first eligible retry. */
internal fun AppEnvironment.regionalFinals(
    reservation: ModelReservation, leases: MutableList<ModelPackLease>, slots: MutableList<AsrSlot>,
    warn: (String) -> Unit
): RegionalFinals? {
    val pack = reservation.packs.firstOrNull { it.id in KikuCatalogue.regionalFinalIds } ?: return null
    val lease = models.lease(pack.id) ?: run {
        warn("Scicom v6 is unavailable for regional corrections; keeping live speech")
        return null
    }
    leases += lease
    val model = SpeechRuntimes.native(lease)
    slots += model
    val verifier = if (pack.id == KikuCatalogue.VERIFIED_FINAL) {
        SpecialistModels.verifier(lease.files, warn, krokoAccepted = preferences.getBoolean(KROKO_PREFERENCE, false),
            amberNetEnabled = snapshot.value.amberNetEnabled)
    } else null
    var prepared = false
    return RegionalFinals({ pcm ->
        if (!prepared) {
            model.prepare({}, {})
            prepared = true
        }
        model.transcribe(pcm, null)
    }, warn, verifier)
}

internal data class FinalRuntime(
    val slot: AsrSlot,
    val lease: ModelPackLease?,
    val reservation: ModelReservation? = null
) : AutoCloseable {
    override fun close() {
        try { slot.close() } finally { try { lease?.close() } finally { reservation?.close() } }
    }
}
