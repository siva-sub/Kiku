// Runtime and gateway boundaries throw platform/native/HTTP exceptions that must become a named rung reason.
@file:Suppress("TooGenericExceptionCaught")

package com.kiku.app.controller

import com.kiku.core.SlotName
import com.kiku.ml.text.LlamaTextGenerator
import com.kiku.ml.text.MlKitTextGenerator
import com.kiku.ml.optional.OptionalEngines
import com.kiku.ml.text.TextGeneratorAvailability
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.model.ModelRuntime
import com.kiku.pipeline.notes.NotesRung
import com.kiku.pipeline.retrieval.TextEmbedder
import com.kiku.pipeline.text.TextGenerator
import kotlinx.coroutines.CancellationException

/**
 * Lazily leases one text model across notes and live questions. A session, pack or route change retires
 * the previous generator after its last call. Cloud text always goes through [ProviderActions] (ADR-0022).
 */
internal class TextRuntimes(private val env: AppEnvironment, private val providers: ProviderActions) : AutoCloseable {

    /** The rungs a notes run may use, plus why an unavailable rung was skipped. Closing releases every lease. */
    class NotesPlan internal constructor(
        val rungs: List<NotesRung>,
        val unavailableReason: String?,
        private val closeAction: () -> Unit
    ) : AutoCloseable {
        override fun close() = closeAction()
    }

    /** An embedder plus the honest reason there is none. The receiving [KnowledgeIndex] owns the embedder. */
    data class EmbeddingPlan(val embedder: TextEmbedder?, val reason: String?)

    private data class SystemOpening(val generator: TextGenerator?, val reason: String?)

    private val lock = Any()
    private val openers = LocalTextOpeners(env)
    private val cache = TextRuntimeCache()
    private val activeNotes = mutableListOf<TextGenerator>()
    private var gatewayEmbedder: GatewayTextEmbedder? = null

    /** Stop reusing the previous meeting's generator. The next live trigger reopens it after draining. */
    fun beginSession(sessionId: String) {
        cache.closeQuery(null)
        synchronized(lock) { gatewayEmbedder?.useSession(sessionId) }
    }

    /** End-of-session close after the caller has cancelled and drained questions and the live worker. */
    suspend fun endSession() {
        cache.closeQuery(null)
        cache.drain()
        synchronized(lock) { gatewayEmbedder?.useSession(KNOWLEDGE_SESSION) }
    }

    /**
     * Build ADR-0010's chain. The system rung is free and checked first; the local rung is leased but not loaded,
     * so a device whose system model answers never pays the llama.cpp load.
     */
    suspend fun notesPlan(sessionId: String): NotesPlan {
        check(env.snapshot.value.aiEnabled) { "AI is disabled" }
        val descriptor = env.gateway.selected(Role.NOTES)
        val closers = mutableListOf<AutoCloseable>()
        val rungs = mutableListOf<NotesRung>()
        val reasons = mutableListOf<String>()
        if (descriptor.providerClass.mayEgress) {
            rungs += NotesRung(
                "gateway:${descriptor.id.value}",
                PromptTypedNotes(providers.text(Role.NOTES, sessionId)),
                external = true
            )
            openLocalNotes(closers, reasons)?.let { generator ->
                rungs += NotesRung(generator.providerId, generator)
            }
        } else if (descriptor.providerClass == ProviderClass.ON_DEVICE) {
            val system = openSystemNotes()
            if (system.generator != null) {
                rungs += NotesRung(system.generator.providerId, system.generator)
                closers += system.generator
            } else {
                reasons += system.reason ?: "the system model is unavailable"
            }
            openLocalNotes(closers, reasons)?.let { generator ->
                rungs += NotesRung(generator.providerId, generator)
            }
        } else {
            reasons += "${descriptor.providerClass.name} is not a notes provider"
        }
        synchronized(lock) { activeNotes += rungs.map { it.generator } }
        return NotesPlan(rungs, reasons.takeIf { it.isNotEmpty() }?.joinToString("; ")) {
            synchronized(lock) { activeNotes -= rungs.map { it.generator }.toSet() }
            closers.forEach { runCatching { it.close() } }
        }
    }

    /** The resident suggestions model, reused by this session's gate, answer and utterance calls. */
    suspend fun queryGenerator(sessionId: String, forceOnDevice: Boolean = false): TextGenerator {
        check(env.snapshot.value.aiEnabled) { "AI is disabled" }
        val descriptor = env.gateway.selected(Role.SUGGESTIONS)
        val onDevice = forceOnDevice || descriptor.providerClass == ProviderClass.ON_DEVICE
        val key = runtimeKey(Role.SUGGESTIONS, descriptor, onDevice).value()
        return cache.query(sessionId, key, local = onDevice) {
            when {
                onDevice -> openers.openLocalQuery()
                descriptor.providerClass in setOf(ProviderClass.LOCAL_SERVER, ProviderClass.NETWORK) ->
                    OpenedTextRuntime(providers.text(Role.SUGGESTIONS, sessionId))
                else -> error("${descriptor.providerClass.name} is not a suggestions provider")
            }
        }
    }

    /** Manual library chat uses this shared lease only when it is on-device. */
    suspend fun chatGenerator(sessionId: String): TextGenerator {
        check(env.snapshot.value.aiEnabled) { "AI is disabled" }
        val descriptor = env.gateway.selected(Role.CHAT)
        check(descriptor.providerClass == ProviderClass.ON_DEVICE) {
            "${descriptor.providerClass.name} chat is routed through the gateway, not the local runtime"
        }
        val key = runtimeKey(Role.CHAT, descriptor, onDevice = true).value()
        return cache.query(sessionId, key, local = true) { openers.openLocalChat() }
    }

    /** Diagnostics take the same exclusive model lease as generation, including on cancellation. */
    suspend fun <T> withDiagnosticSlot(block: suspend () -> T): T {
        cache.beginNotes()?.let { busy -> error(busy) }
        return try {
            block()
        } finally {
            cache.endNotes()
        }
    }

    /** Close and drain the conversation's cached chat generator before a scope/open/delete change. */
    suspend fun endChat(sessionId: String) {
        cache.closeQuery(sessionId)
        cache.drain()
    }

    /**
     * The optional dense half of retrieval. `Network` is refused rather than attempted (ADR-0022: embeddings are
     * on-device or an explicitly configured local server, never a remote API).
     */
    suspend fun embeddingPlan(sessionId: String, live: Boolean): EmbeddingPlan =
        when (val descriptor = env.gateway.selected(Role.EMBEDDINGS)) {
            else -> when (descriptor.providerClass) {
                ProviderClass.NETWORK -> EmbeddingPlan(
                    null, "Network embeddings are forbidden; retrieval stays BM25-only"
                )
                ProviderClass.LOCAL_SERVER -> EmbeddingPlan(gatewayEmbedder(sessionId), null)
                ProviderClass.ON_DEVICE -> openers.openLocalEmbedder(live)
                else -> EmbeddingPlan(null, "${descriptor.providerClass.name} is not an embedding provider")
            }
        }

    /** Retire the resident suggestions model after a post-meeting question; scoped so a newer session is safe. */
    fun releaseQuery(sessionId: String) = cache.closeQuery(sessionId)

    /** Preflight for a user action: null when notes or a question may take the single text model. */
    fun textBusyReason(owner: TextOwner): String? = cache.busyReason(owner)

    fun cancelNotes() {
        val generators = synchronized(lock) { activeNotes.toList() }
        generators.forEach { generator ->
            if (generator is LlamaTextGenerator) generator.cancel()
        }
    }

    override fun close() {
        cache.closeQuery(null)
        cache.endNotes()
        val generators = synchronized(lock) { activeNotes.toList().also { activeNotes.clear() } }
        generators.forEach { runCatching { it.close() } }
        synchronized(lock) {
            gatewayEmbedder?.close()
            gatewayEmbedder = null
        }
    }

    private suspend fun openSystemNotes(): SystemOpening {
        val probe = runCatching { MlKitTextGenerator.probe(env.context) }.getOrElse { error ->
            return SystemOpening(null, "system model probe failed: ${error.message ?: error::class.simpleName}")
        }
        if (probe !is TextGeneratorAvailability.Available) {
            return SystemOpening(null, (probe as TextGeneratorAvailability.Unavailable).reason)
        }
        val summarizer = runCatching { MlKitTextGenerator.openSummarizer(env.context) }.getOrNull()
            ?: return SystemOpening(null, "the system model disappeared after its capability check")
        if (!summarizer.capabilities.typedSummary) {
            summarizer.close()
            return SystemOpening(null, "the system model does not expose a typed summary")
        }
        return SystemOpening(SystemTypedNotes(summarizer), null)
    }

    @Suppress("ReturnCount") // One named reason per unavailable rung is clearer than a nested when-tree.
    private suspend fun openLocalNotes(
        closers: MutableList<AutoCloseable>,
        reasons: MutableList<String>
    ): TextGenerator? {
        val pack = env.selectedPack(SlotName.NOTES)
        if (pack == null) {
            reasons += "no notes model is catalogued"
            return null
        }
        cache.beginNotes()?.let { busy ->
            reasons += busy
            return null
        }
        var reservation: ModelReservation? = null
        try {
            when (val admission = RuntimeBudget.admit(env, ModelOwner.NOTES, listOf(pack))) {
                is RuntimeAdmission.Refused -> {
                    reasons += admission.reason
                    cache.endNotes()
                    return null
                }
                is RuntimeAdmission.Granted -> reservation = admission.reservation
            }
            val lease = env.models.lease(pack.id)
            if (lease == null) {
                reasons += "${pack.displayName} is not installed"
                reservation.close()
                cache.endNotes()
                return null
            }
            val generator = try {
                openLocalGenerator(lease)
            } catch (error: Exception) {
                lease.close()
                reservation.close()
                cache.endNotes()
                throw error
            }
            closers += generator
            reservation.let { closers += it }
            closers += AutoCloseable { cache.endNotes() }
            return generator
        } catch (cancelled: CancellationException) {
            reservation?.close()
            cache.endNotes()
            throw cancelled
        } catch (error: Exception) {
            reservation?.close()
            cache.endNotes()
            reasons += "local notes model unavailable: ${error.message ?: error::class.simpleName}"
            return null
        }
    }

    /** Opens the selected notes pack, including the opt-in LiteRT-LM runtime, through the reflection boundary. */
    private suspend fun openLocalGenerator(lease: com.kiku.pipeline.model.ModelPackLease): TextGenerator =
        when (lease.pack.runtime) {
            ModelRuntime.LLAMA_GGUF -> LlamaTextGenerator.open(lease)
            ModelRuntime.LITERT_LM_TEXT -> {
                val model = lease.files.entries.firstOrNull { it.key.endsWith(".litertlm") }?.value
                    ?: lease.files.values.firstOrNull()
                    ?: error("the ${lease.pack.displayName} pack has no model file")
                val engine = OptionalEngines.create(env.context, "lfm3-litertlm", model.absolutePath)
                    ?.textGenerator()
                engine ?: error("this build does not include the LiteRT-LM runtime (-Pkiku.litertlm=true)")
            }
            else -> error("${lease.pack.runtime} is not a notes runtime")
        }

    private fun runtimeKey(
        role: Role,
        descriptor: com.kiku.pipeline.gateway.ProviderDescriptor,
        onDevice: Boolean
    ): TextRuntimeKey {
        val localPackId = if (onDevice) env.selectedPack(SlotName.NOTES)?.id else null
        return TextRuntimeKey(
            providerClass = if (onDevice) ProviderClass.ON_DEVICE else descriptor.providerClass,
            providerId = if (onDevice) ON_DEVICE_PROVIDER else descriptor.id.value,
            endpoint = if (onDevice) "" else env.providerConfig.endpoint(role).orEmpty(),
            model = if (onDevice) "" else env.providerConfig.model(role).orEmpty(),
            localPackId = localPackId
        )
    }

    private fun gatewayEmbedder(sessionId: String): TextEmbedder = synchronized(lock) {
        gatewayEmbedder?.let { it.useSession(sessionId); return it }
        GatewayTextEmbedder(
            sessionId = sessionId,
            providers = providers,
            call = { session, texts ->
                check(env.snapshot.value.aiEnabled) { "AI is disabled" }
                env.gateway.embed(Role.EMBEDDINGS, session, texts)
            },
            providerId = env.gateway.selected(Role.EMBEDDINGS).id.value
        ).also { gatewayEmbedder = it }
    }

    private companion object {
        const val KNOWLEDGE_SESSION = "knowledge-index"
        const val ON_DEVICE_PROVIDER = "on-device"
    }
}
