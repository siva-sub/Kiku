package com.kiku.ml.text

import com.kiku.core.Deliverable
import com.kiku.core.Licence
import com.kiku.core.SlotName
import com.kiku.pipeline.model.ModelArtifact
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime
import java.io.File

/**
 * A lease over a provisioned GGUF for instrumented runs. The catalogue does not exist in this module, so
 * the pack is built here with the real file's length and a pinned-looking identity; the production path uses
 * the same [ModelPackLease] from the store.
 */
object TestModelPacks {
    fun textModelLease(file: File): ModelPackLease =
        lease(
            id = "test-qwen3.5-0.8b-q4-k-m",
            displayName = "Qwen3.5 0.8B Q4_K_M (test fixture)",
            slot = SlotName.NOTES,
            runtime = ModelRuntime.LLAMA_GGUF,
            file = file,
        )

    fun embeddingModelLease(file: File): ModelPackLease =
        lease(
            id = "test-embeddinggemma-2-q8-0",
            displayName = "EmbeddingGemma 2 Q8_0 (test fixture)",
            slot = SlotName.EMBEDDING,
            runtime = ModelRuntime.LLAMA_GGUF,
            file = file,
        )

    private fun lease(
        id: String,
        displayName: String,
        slot: SlotName,
        runtime: ModelRuntime,
        file: File,
    ): ModelPackLease {
        val size = file.length()
        val deliverable =
            Deliverable(
                id = id,
                displayName = displayName,
                slot = slot,
                pinnedUrl = "https://example.invalid/resolve/${"a".repeat(40)}/${file.name}",
                sha256 = "0".repeat(64),
                downloadBytes = size,
                residentBytes = size,
                licence = Licence.APACHE_2,
                licenceCheckedOn = "2026-10-25",
                evidence = "instrumented fixture; length read from the provisioned file",
            )
        val artifact = ModelArtifact(name = file.name, deliverable = deliverable)
        val pack =
            ModelPack(
                id = id,
                displayName = displayName,
                slot = slot,
                runtime = runtime,
                artifacts = listOf(artifact),
            )
        return ModelPackLease(pack = pack, files = mapOf(file.name to file), release = {})
    }
}
