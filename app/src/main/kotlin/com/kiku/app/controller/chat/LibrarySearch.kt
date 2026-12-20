package com.kiku.app.controller.chat

import com.kiku.app.controller.AppEnvironment
import com.kiku.app.controller.ModelStage
import com.kiku.app.controller.LibraryHit
import com.kiku.app.controller.LibraryHits
import com.kiku.app.controller.LibraryQuery
import com.kiku.app.controller.LocalTextOpeners
import com.kiku.app.controller.SearchArea
import com.kiku.core.chat.ChatCitation
import com.kiku.core.chat.ChatCitationStatus
import com.kiku.core.chat.ChatScope
import com.kiku.pipeline.chat.ChatBudget
import com.kiku.pipeline.chat.ChatCitationResolver
import com.kiku.pipeline.chat.ChatCorpusBuilder
import com.kiku.pipeline.chat.ChatScopeResolver
import com.kiku.pipeline.chat.ChatStore
import com.kiku.pipeline.chat.ChatTurnResult
import com.kiku.pipeline.chat.GroundedChatEngine
import com.kiku.pipeline.chat.HybridChatSearch
import com.kiku.pipeline.gateway.ProviderClass
import com.kiku.pipeline.gateway.Role
import com.kiku.pipeline.retrieval.TextEmbedder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Browse locally. Only the separately prepared, scoped evidence request can reach a generator. */
internal class LibrarySearch(private val env: AppEnvironment, store: ChatStore) {
    private val hybrid = HybridChatSearch()
    private val resolver = ChatCitationResolver(env.store, env.notes)
    private val saved = SavedChatSearch(store, env.store, env.notes, hybrid)
    private val openers = LocalTextOpeners(env)

    fun clear() = hybrid.clear()

    suspend fun prepare(engine: GroundedChatEngine, id: String, text: String, retry: Boolean = false): ChatTurnResult =
        local { model ->
            val scan = hybrid.pin()
            if (retry) engine.prepareRetryWithSearch(id, text, scan, model)
            else engine.prepareWithSearch(id, text, scan, model)
        }

    suspend fun find(request: LibraryQuery): LibraryHits = withContext(Dispatchers.IO) {
        if (request.text.isBlank()) return@withContext LibraryHits()
        if (!env.snapshot.value.aiEnabled) return@withContext LibraryHits(unavailable = true)
        val query = request.text.trim().take(500)
        val matches = local { model ->
            when (request.area) {
                SearchArea.MEETINGS -> meetings(request.scope, query, model)
                SearchArea.THREAD -> saved.find(query, checkNotNull(request.conversationId), model, LIMIT)
                SearchArea.CHATS -> saved.find(query, null, model, LIMIT)
            }
        }
        if (env.snapshot.value.aiEnabled) matches else LibraryHits(unavailable = true)
    }

    // Never route meeting passages, history or even a search string to a LAN or cloud endpoint.
    // Release the model reservation before the answer generator is opened, including on cancellation.
    private suspend fun <T> local(block: suspend (TextEmbedder?) -> T): T {
        val ready = env.snapshot.value.aiEnabled &&
            env.gateway.selected(Role.EMBEDDINGS).providerClass == ProviderClass.ON_DEVICE
        if (!ready) return block(null)
        return env.modelLane.run(ModelStage.SEARCH) {
            val model = if (env.snapshot.value.aiEnabled) openers.openLocalEmbedder(live = false).embedder else null
            model.use { block(it) }
        }
    }

    private suspend fun meetings(scope: ChatScope, query: String, model: TextEmbedder?): LibraryHits {
        val scan = hybrid.pin()
        val snapshot = ChatScopeResolver(env.store).resolve(scope)
        val corpus = ChatCorpusBuilder(env.store, env.notes).build(snapshot)
        val result = scan.search(corpus, query, LIMIT, ChatBudget().bm25Floor, model)
        val verified = current(result.hits.map { it.citation })
        return LibraryHits(
            verified.map { LibraryHit.Source(it) }, result.usedSemantic,
            result.partialSemantic || !corpus.coverage.complete || verified.size != result.hits.size,
            canSearchMore = result.partialSemantic
        )
    }

    private fun current(citations: List<ChatCitation>): List<ChatCitation> = resolver.resolve(citations)
        .filter { it.status == ChatCitationStatus.AVAILABLE }.map { it.citation }

    private companion object {
        const val LIMIT = 12
    }
}
