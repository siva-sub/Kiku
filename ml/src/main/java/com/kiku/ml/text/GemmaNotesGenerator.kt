package com.kiku.ml.text

import com.kiku.pipeline.text.GeneratedText
import com.kiku.pipeline.text.GenerationRequest
import com.kiku.pipeline.text.TextGenerator
import java.io.File

/** Attune E4B v2 for local notes and library chat. Never overrides a selected remote provider. */
class GemmaNotesGenerator internal constructor(model: File, runtime: SpecialistRuntime) : TextGenerator {
    override val providerId = ID
    override val suggestedChunkChars = 3500
    private val session = SpecialistSession(model, null, runtime, providerId, contextTokens = 8192)

    /** A plain system/user request goes through the text-only, no-thinking Gemma 4 template once. */
    override suspend fun generate(request: GenerationRequest): GeneratedText = session.generate {
        require(request.prompt.isNotBlank() && request.prompt.isPromptContent() && request.system.isPromptContent())
        require(request.maxTokens in 1..2048 && request.deadlineMs in 1..600_000)
        require('\u0000' !in request.grammar)
        val prompt = buildString {
            // Tokenization adds no special tokens, including BOS. Supply it exactly once here.
            append("<bos>")
            if (request.system.isNotBlank()) append("<|turn>system\n${request.system.trim()}<turn|>\n")
            append("<|turn>user\n${request.prompt.trim()}<turn|>\n<|turn>model\n")
        }
        request.copy(system = "", prompt = prompt, greedy = true)
    }

    override fun close() = session.close()

    companion object {
        const val ID = "attune-gemma4-e4b-v2"

        /** Caller owns the verified file lease and closes this generator at the end of the local text pass. */
        fun open(model: File): TextGenerator = GemmaNotesGenerator(model, NativeSpecialistRuntime())
    }
}
