// Runtime boundaries throw platform/native exceptions; each becomes a named, content-free failure.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.models.runtime

import com.kiku.pipeline.model.ModelPackLease
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * A production model-runtime health check. It opens the existing per-family constructor, uses real inference
 * where the family permits it, and reports only what it actually observed.
 *
 * Preconditions for the caller, not enforced here: hold the single `TextRuntimes` diagnostic exclusive, take a
 * `RuntimeBudget` admission for the pack, and stop capture before calling. This checker deliberately contains
 * no budget, capture or second-resident-model policy; it opens one pack and closes it before returning. It
 * borrows the caller's [ModelPackLease] and never closes it.
 *
 * Persistence, if added by the caller, must key health on a per-install token (PackageInfo.lastUpdateTime plus
 * the APK digest); `versionCode` alone is not a runtime or install identity.
 */
class ModelRuntimeChecker internal constructor(
    private val probes: ModelRuntimeProbes,
    private val expectedEmbeddingDimensions: Int = EMBEDDING_GEMMA_DIMENSIONS
) {
    constructor() : this(RealModelRuntimeProbes())

    init {
        require(expectedEmbeddingDimensions > 0) { "expectedEmbeddingDimensions must be positive" }
    }

    /**
     * Check [lease] with the production constructor for its family.
     *
     * [runtimeVersionToken] identifies the app/native build. [installationToken] is optional and only used by
     * a caller that persists health. [speechFixture] is an optional real 16 kHz mono PCM WAV; without it,
     * ASR/VAD/diarizer/speaker checks stop at [ModelRuntimeHealth.LOADED_ONLY] and never claim inference.
     */
    suspend fun check(
        lease: ModelPackLease,
        runtimeVersionToken: String,
        installationToken: String? = null,
        speechFixture: File? = null
    ): ModelRuntimeCheckResult {
        val plan = ModelRuntimePlan.of(lease.pack)
        val identity = ModelRuntimeIdentity.of(lease, plan.family, runtimeVersionToken, installationToken)
        val preflight = preflight(lease, plan, identity, runtimeVersionToken, speechFixture)
        if (preflight is Preflight.Failed) return preflight.result
        val fileEvidence = (preflight as Preflight.Ready).fileEvidence

        val borrowed = borrow(lease)
        var probe: ModelRuntimeProbe? = null
        try {
            probe = probes.open(borrowed, speechFixture)
            val result = probe.run()
            if (!plan.accepts(result)) {
                return ModelRuntimeCheckMapper.failed(
                    identity, plan, ModelRuntimeCheckPhase.INFERENCE, "PROBE_RESULT_FAMILY_MISMATCH",
                    plan.family.name, listOf(fileEvidence)
                )
            }
            return ModelRuntimeCheckMapper.map(identity, plan, fileEvidence, result, expectedEmbeddingDimensions)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ModelRuntimeProbeException) {
            return ModelRuntimeCheckMapper.failed(
                identity, plan, failure.phase, failure.code, failure.safeCause, listOf(fileEvidence)
            )
        } catch (error: Exception) {
            return ModelRuntimeCheckMapper.failed(
                identity, plan, ModelRuntimeCheckPhase.LOAD, "UNEXPECTED_EXCEPTION",
                error::class.simpleName, listOf(fileEvidence)
            )
        } finally {
            runCatching { probe?.close() }
            runCatching { borrowed.close() }
        }
    }

    private suspend fun preflight(
        lease: ModelPackLease,
        plan: ModelRuntimePlan,
        identity: ModelRuntimeIdentity,
        runtimeVersionToken: String,
        speechFixture: File?
    ): Preflight {
        if (runtimeVersionToken.isBlank()) {
            return Preflight.Failed(
                ModelRuntimeCheckMapper.failed(
                    identity, plan, ModelRuntimeCheckPhase.CONFIG, "RUNTIME_VERSION_TOKEN_MISSING"
                )
            )
        }
        val artifactFailure = ArtifactDigestVerifier.verify(lease)
        if (artifactFailure != null) {
            return Preflight.Failed(
                ModelRuntimeCheckResult(
                    identity = identity,
                    health = ModelRuntimeHealth.FAILED,
                    support = supportOf(plan),
                    evidence = emptyList(),
                    failure = artifactFailure
                )
            )
        }
        val fileEvidence = ModelRuntimeCheckMapper.filesEvidence(lease)
        if (!plan.loadSupported) {
            return Preflight.Failed(ModelRuntimeCheckMapper.unsupported(identity, plan, fileEvidence))
        }
        if (plan.inference == ModelRuntimeInference.SPEECH_FIXTURE && speechFixture != null && !speechFixture.isFile) {
            return Preflight.Failed(
                ModelRuntimeCheckMapper.failed(
                    identity, plan, ModelRuntimeCheckPhase.CONFIG, "SPEECH_FIXTURE_MISSING", null, listOf(fileEvidence)
                )
            )
        }
        return Preflight.Ready(fileEvidence)
    }

    private sealed interface Preflight {
        data class Ready(val fileEvidence: ModelRuntimeEvidence) : Preflight
        data class Failed(val result: ModelRuntimeCheckResult) : Preflight
    }

    private fun supportOf(plan: ModelRuntimePlan): ModelRuntimeSupport =
        if (plan.loadSupported) ModelRuntimeSupport.SUPPORTED else ModelRuntimeSupport.UNSUPPORTED

    private fun borrow(lease: ModelPackLease): ModelPackLease =
        ModelPackLease(pack = lease.pack, files = lease.files, release = {})
}

/** EmbeddingGemma-2 Q8_0 declares 768 output dimensions, the catalogue's only embedding pack. */
private const val EMBEDDING_GEMMA_DIMENSIONS = 768
