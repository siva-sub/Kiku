package com.kiku.app.controller.chat

import com.kiku.pipeline.chat.PreparedChatRequest
import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextGenerator

/**
 * The on-device Qwen adapter that adds the chat GBNF from the frozen request to every decode.
 *
 * The grammar is derived from [request]'s exact excerpt ids. The wrapper deliberately owns nothing: the cached
 * [inner] generator is closed by [com.kiku.app.controller.TextRuntimes], never by a per-turn wrapper.
 */
internal class GrammarChatGenerator(
    private val inner: TextGenerator,
    private val request: PreparedChatRequest
) : TextGenerator {
    override val providerId: String get() = inner.providerId

    override suspend fun generate(request: GenerationRequest): GeneratedText =
        inner.generate(request.copy(grammar = LibraryChatGrammar.build(this.request)))

    override fun close() = Unit
}

/**
 * The engine sees the runtime chosen for the current turn without the controller having to build a second
 * engine or keep an unconstrained generator. Only [generate] touches the lease owner; [close] is a no-op by
 * contract because the generator belongs to the runtime cache.
 */
internal class ChatGeneratorSlot : TextGenerator {
    private var current: TextGenerator? = null

    fun use(generator: TextGenerator) {
        current = generator
    }

    fun clear() {
        current = null
    }

    override val providerId: String get() = current?.providerId ?: "library-chat"

    override suspend fun generate(request: GenerationRequest): GeneratedText =
        checkNotNull(current) { "no chat runtime was selected for this turn" }.generate(request)

    override fun close() = Unit
}
