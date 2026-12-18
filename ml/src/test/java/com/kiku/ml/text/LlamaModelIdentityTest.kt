package com.kiku.ml.text

import com.kiku.core.Deliverable
import com.kiku.core.Licence
import com.kiku.core.SlotName
import com.kiku.pipeline.model.ModelArtifact
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The logical `.gguf` key is the contract; the physical content-addressed payload has no extension. */
class LlamaModelIdentityTest {

    @Test
    fun `a logical gguf key selects the physical payload file`() {
        val directory = Files.createTempDirectory("kiku-model-").toFile()
        val payload = File(directory, "payload").apply { writeText("gguf") }
        try {
            val lease = lease(
                packId = "notes-qwen3.5-0.8b-q4",
                artifactName = "Qwen3.5-0.8B-Q4_K_M.gguf",
                file = payload
            )

            val entry = LlamaModelIdentity.ggufArtifact(lease)

            assertEquals("Qwen3.5-0.8B-Q4_K_M.gguf", entry?.key)
            assertEquals("payload", entry?.value?.name)
            assertEquals("llama.cpp/notes-qwen3.5-0.8b-q4", LlamaModelIdentity.providerId(lease))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `a lease without a logical gguf key is rejected`() {
        val directory = Files.createTempDirectory("kiku-model-").toFile()
        val payload = File(directory, "payload").apply { writeText("gguf") }
        try {
            val lease = lease(packId = "notes-pack", artifactName = "tokens.txt", file = payload)
            assertNull(LlamaModelIdentity.ggufArtifact(lease))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `a missing loader message still names the loader class`() {
        val described = LlamaNative.describeLoadFailure(UnsatisfiedLinkError())
        assertEquals("UnsatisfiedLinkError", described)
    }

    @Test
    fun `a loader failure keeps a bounded single-line actionable reason`() {
        val described = LlamaNative.describeLoadFailure(
            UnsatisfiedLinkError("dlopen failed:\nlibrary \"libkiku_llm.so\" not found\ttry again")
        )
        assertTrue(described.orEmpty().startsWith("UnsatisfiedLinkError: dlopen failed: library"))
        assertTrue(described.orEmpty().contains("libkiku_llm.so"))
        assertTrue("loader reason must stay one line", !described.orEmpty().contains("\n"))
        assertTrue("loader reason must stay bounded", described.orEmpty().length <= 230)
    }

    private fun lease(packId: String, artifactName: String, file: File): ModelPackLease {
        val deliverable = Deliverable(
            id = "$packId-artifact",
            displayName = "test artifact",
            slot = SlotName.NOTES,
            pinnedUrl = "https://example.invalid/resolve/${"a".repeat(40)}/$artifactName",
            sha256 = "0".repeat(64),
            downloadBytes = file.length(),
            residentBytes = file.length(),
            licence = Licence.APACHE_2,
            licenceCheckedOn = "2026-10-26",
            evidence = "test fixture"
        )
        val pack = ModelPack(
            id = packId,
            displayName = "Test pack",
            slot = SlotName.NOTES,
            runtime = ModelRuntime.LLAMA_GGUF,
            artifacts = listOf(ModelArtifact(artifactName, deliverable))
        )
        return ModelPackLease(pack = pack, files = mapOf(artifactName to file), release = {})
    }
}
