package com.kiku.pipeline.transcript

import com.kiku.pipeline.text.TextGenerator

/**
 * The model stage of the cleanup pipeline (ADR-0031), driven through the existing text-runtime port.
 *
 * The transcript is cut at sentence boundaries (see [DictationCleanup.chunks]) because the model was trained on
 * a passage, not a meeting, and because a phone cannot hold an hour of text in a 4k context. Each chunk is one
 * request with the verbatim system prompt and greedy decoding; the rewrites are stitched back in order. A
 * failure from the generator propagates: [TranscriptCleanupPipeline] catches it and keeps the rules text.
 */
class ModelTranscriptCleanup(
    private val generator: TextGenerator,
    private val maxWords: Int = 200,
    private val onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
) : TranscriptCleanup {

    override suspend fun clean(text: String): String {
        val chunks = DictationCleanup.chunks(text, maxWords)
        if (chunks.isEmpty()) return text
        val rewritten = ArrayList<String>(chunks.size)
        for ((index, chunk) in chunks.withIndex()) {
            val generated = generator.generate(DictationCleanup.request(chunk))
            rewritten += generated.text.trim()
            onProgress(index + 1, chunks.size)
        }
        return rewritten.filter { it.isNotEmpty() }.joinToString(" ")
    }
}
