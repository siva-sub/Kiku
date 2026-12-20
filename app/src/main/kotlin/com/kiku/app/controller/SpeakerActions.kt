// Capture and LiteRT boundaries throw OEM/platform exceptions that become a named enrolment failure.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.controller

import com.kiku.app.capture.CapturePhase
import com.kiku.core.NameSource
import com.kiku.core.SlotName
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerProfile
import com.kiku.core.Voiceprint
import com.kiku.ml.speech.SileroVad
import com.kiku.pipeline.asr.VadSegmenter
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.speaker.EnrolmentPolicy
import com.kiku.pipeline.speaker.SpeakerIdentifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Only explicit, named enrolments (ADR-0021/0026). One kiku-enrolment worker owns the microphone,
 * a bounded 30 s buffer, VAD and the selected speaker model. No transcript or language is a matching key.
 */
internal class SpeakerActions(
    private val env: AppEnvironment,
    private val sessions: SessionActions,
    private val identityChanged: () -> Unit
) {
    private val lock = Any()
    private var job: Job? = null

    fun chooseOwner(id: String?) = env.work("select-owner") {
        check(!env.enrolmentActive.get()) { "Finish enrolment before switching the owner" }
        env.voices.selectOwner(id?.let(::SpeakerId))
        identityChanged()
        sessions.refresh()
        env.update { it.copy(status = if (id == null) "No owner selected; voices remain unverified" else
            "Owner changed for new speech; correct earlier turns in the transcript") }
    }

    fun edit(id: String, name: String, tags: Set<String>) = env.work("edit-speaker-profile") {
        check(!env.enrolmentActive.get()) { "Finish enrolment before editing a profile" }
        env.voices.updateProfile(SpeakerId(id), name, tags)
        identityChanged()
        sessions.refresh()
        env.update { it.copy(status = "Profile updated; voiceprint and past transcript names were not changed") }
    }

    fun enrol(name: String, isOwner: Boolean) {
        val clean = name.trim()
        if (clean.isEmpty() || clean.length > 120 || clean.any { it in "*:[]\r\n" }) {
            env.update { it.copy(error = "Use a non-empty name without transcript delimiters") }
            return
        }
        start(SpeakerProfile(SpeakerId(UUID.randomUUID().toString()), clean, NameSource.TYPED,
            createdAtMs = System.currentTimeMillis(), isOwner = isOwner), replace = false)
    }

    fun reEnrol(id: String) {
        val profile = env.snapshot.value.profiles.singleOrNull { it.id.value == id }
        if (profile == null) env.update { it.copy(error = "This speaker profile no longer exists") }
        else start(profile, replace = true)
    }

    private fun start(profile: SpeakerProfile, replace: Boolean) {
        val state = env.snapshot.value
        val refusal = when {
            !state.consentAccepted -> "Read and accept recording consent first"
            state.liveSessionId != null || env.dictationActive.get() || env.capture.state.value.phase in setOf(
                CapturePhase.PREPARED, CapturePhase.RECORDING, CapturePhase.PAUSED, CapturePhase.STOPPING
            ) -> "Stop the active recording before enrolling a voice"
            state.notesProgress != null || state.modelChecks.runningPackId != null ->
                "Finish notes or model checks before enrolling a voice"
            !env.enrolmentActive.compareAndSet(false, true) -> "Another enrolment is already running"
            else -> null
        }
        if (refusal != null) {
            env.update { it.copy(error = refusal) }
            return
        }
        val launched = env.scope.launch(Dispatchers.IO + CoroutineName("kiku-enrolment"), start = CoroutineStart.LAZY) {
            env.withModelStage(ModelStage.ENROLMENT) { runEnrolment(profile, replace) }
        }
        synchronized(lock) { job = launched }
        launched.invokeOnCompletion { cause ->
            synchronized(lock) { job = null }
            env.update { it.copy(enrolment = null,
                status = if (cause is CancellationException) "Enrolment cancelled" else it.status) }
            env.enrolmentActive.set(false)
        }
        launched.start()
    }

    private suspend fun runEnrolment(profile: SpeakerProfile, replace: Boolean) {
        try {
            env.update { it.copy(enrolment = EnrolmentProgress("Checking the voice models…"), error = null) }
            if (!replace && profile.isOwner && env.voices.all().any { it.profile.isOwner }) {
                error("An owner already exists. Re-enrol that person or change the owner in Speaker profiles.")
            }
            val print = buildVoiceprint(profile.id)
            val context = currentCoroutineContext()
            // Cancellation wins until commit starts. Never block the UI lock on a Keystore or disk write.
            synchronized(lock) {
                context.ensureActive()
                job = null
            }
            env.update { it.copy(enrolment = null, status = "Saving the voiceprint…") }
            if (replace) env.voices.replaceVoiceprint(print)
            else env.voices.upsert(profile.copy(enrolledSegments = print.segmentCount), print)
            identityChanged()
            sessions.refresh()
            val action = if (replace) "Re-enrolled" else "Enrolled"
            env.update { it.copy(status = "$action ${profile.displayName} (${print.segmentCount} voice segments)",
                error = null) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            env.update { it.copy(status = "Enrolment failed", error = error.describeForUser()) }
        }
    }

    /** Capture cleanup is owned by the worker, including when cancelled during native inference. */
    fun cancelEnrolment(): Boolean = synchronized(lock) {
        val active = env.enrolmentActive.get()
        job?.cancel()
        active
    }

    fun delete(id: String) = env.work("delete-speaker") {
        check(!env.enrolmentActive.get()) { "Finish enrolment before deleting a profile" }
        val person = runCatching { SpeakerId(id) }.getOrNull()
        if (person == null) {
            env.update { it.copy(error = "That speaker id is not valid") }
            return@work
        }
        val counts = env.voices.delete(person)
        if (counts.profilesDeleted == 0) {
            env.update { it.copy(error = "No enrolment exists for that person") }
            return@work
        }
        identityChanged()
        sessions.refresh()
        env.update {
            it.copy(
                status = "Deleted ${counts.profilesDeleted} profile and " +
                    "${counts.segmentsDeleted} voice segments",
                error = null
            )
        }
    }

    private suspend fun buildVoiceprint(person: SpeakerId): Voiceprint {
        val vadPack = env.selectedPack(SlotName.VAD) ?: error("No VAD model is catalogued")
        val speaker = env.selectedPack(SlotName.SPEAKER_EMBEDDING) ?: error("No speaker model is catalogued")
        val packs = listOf(vadPack, speaker)
        val admission = RuntimeBudget.admit(env, ModelOwner.ENROLMENT, packs, includeLive = false)
        val reservation = when (admission) {
            is RuntimeAdmission.Granted -> admission.reservation
            is RuntimeAdmission.Refused -> error(admission.reason)
        }
        return reservation.use {
            lease(vadPack).use { vadLease ->
                lease(speaker).use { speakerLease ->
                    prepareVoiceprint(person, vadLease, speakerLease)
                }
            }
        }
    }

    private fun lease(pack: ModelPack): ModelPackLease = env.models.lease(pack.id)
        ?: error("Install ${pack.displayName} before enrolling a voice")

    /** Load both packs before asking for speech, and release both on every exit, including cancellation. */
    private suspend fun prepareVoiceprint(
        person: SpeakerId,
        vadLease: ModelPackLease,
        speakerLease: ModelPackLease
    ): Voiceprint {
        val vad = SileroVad(vadLease.files.values.single())
        try {
            vad.prepare({}, {})
            return captureVoiceprint(person, vad, speakerLease)
        } finally {
            vad.close()
        }
    }

    private suspend fun captureVoiceprint(person: SpeakerId, vad: SileroVad, lease: ModelPackLease): Voiceprint {
        val identifier = SpeakerMatchers.open(env, lease.pack, lease)
        try {
            currentCoroutineContext().ensureActive()
            env.update { it.copy(enrolment = EnrolmentProgress("Starting the microphone…")) }
            val samples = EnrolmentRecorder(env).record { prompt -> env.update { it.copy(enrolment = prompt) } }
            env.update { it.copy(enrolment = EnrolmentProgress("Checking the voice across prompts…")) }
            val windows = voiceWindows(samples, vad)
            val policy = enrol(windows, identifier)
            check(env.selectedPack(SlotName.SPEAKER_EMBEDDING)?.id == lease.pack.id) {
                "The speaker model changed during enrolment. Please record again."
            }
            return policy.voiceprint(person, identifier.modelId, System.currentTimeMillis())
        } finally {
            identifier.close()
        }
    }

    private suspend fun voiceWindows(samples: FloatArray, vad: SileroVad): List<Window> {
        val size = VadSegmenter.CHUNK_SAMPLES
        val decisions = (samples.indices step size).map { offset ->
            currentCoroutineContext().ensureActive()
            val chunk = FloatArray(size)
            samples.copyInto(chunk, 0, offset, minOf(offset + size, samples.size))
            vad.isSpeech(chunk)
        }
        val spans = EnrolmentQuality.spans(decisions, size, samples.size)
        val windows = EnrolmentQuality.usable(spans).map { Window(it, EnrolmentQuality.slice(samples, it)) }
        val clean = windows.filter { EnrolmentQuality.clean(it.audio) }
        EnrolmentQuality.rejection(clean.map { it.span })?.let { reason ->
            if (clean.size < windows.size) error("Voice clipped. Move farther from the microphone and try again.")
            error(reason)
        }
        return clean
    }

    private suspend fun enrol(windows: List<Window>, identifier: SpeakerIdentifier): EnrolmentPolicy.Outcome {
        val takes = windows.mapIndexed { index, window ->
            currentCoroutineContext().ensureActive()
            EnrolmentPolicy.Sample(index, window.span.durationMs, identifier.embed(window.audio), window.span.prompt)
        }
        return EnrolmentPolicy.build(takes)
    }

    private data class Window(val span: EnrolmentQuality.Span, val audio: FloatArray)
}

private fun Throwable.describeForUser(): String =
    message?.takeIf { it.isNotBlank() } ?: javaClass.simpleName
