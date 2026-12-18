package com.kiku.app.models.runtime

import com.kiku.core.SlotName
import com.kiku.pipeline.model.ModelRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Identity carries the pack, every deliverable digest/size, and the caller's build/install tokens. */
class ModelRuntimeIdentityTest {

    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `identity records pack deliverables and supplied tokens`() {
        val bytes = "gguf".toByteArray()
        val file = temporary.newFile("model.gguf").apply { writeBytes(bytes) }
        val sha = RuntimeCheckFixtures.sha256(bytes)
        val pack = RuntimeCheckFixtures.pack(
            id = "notes-qwen3.5-0.8b-q4",
            displayName = "Notes — Qwen",
            slot = SlotName.NOTES,
            artifactName = "model.gguf",
            downloadBytes = file.length(),
            artifactSha256 = sha
        )
        val lease = RuntimeCheckFixtures.lease(pack, mapOf("model.gguf" to file))

        val identity = ModelRuntimeIdentity.of(lease, ModelRuntimeFamily.LLAMA_NOTES, "build-42", "install-7")

        assertEquals("notes-qwen3.5-0.8b-q4", identity.packId)
        assertEquals("Notes — Qwen", identity.displayName)
        assertEquals(SlotName.NOTES, identity.slot)
        assertEquals(ModelRuntime.LLAMA_GGUF, identity.runtime)
        assertEquals(ModelRuntimeFamily.LLAMA_NOTES, identity.family)
        assertEquals("build-42", identity.runtimeVersionToken)
        assertEquals("install-7", identity.installationToken)
        assertEquals(
            listOf(
                ModelRuntimeArtifactIdentity(
                    name = "model.gguf",
                    deliverableId = "notes-qwen3.5-0.8b-q4-artifact",
                    sha256 = sha,
                    downloadBytes = file.length()
                )
            ),
            identity.artifacts
        )
    }

    @Test
    fun `a blank installation token is omitted rather than persisted as an identity`() {
        val bytes = "gguf".toByteArray()
        val file = temporary.newFile("model.gguf").apply { writeBytes(bytes) }
        val pack = RuntimeCheckFixtures.pack(
            artifactName = "model.gguf",
            downloadBytes = file.length(),
            artifactSha256 = RuntimeCheckFixtures.sha256(bytes)
        )
        val lease = RuntimeCheckFixtures.lease(pack, mapOf("model.gguf" to file))

        val identity = ModelRuntimeIdentity.of(lease, ModelRuntimeFamily.LLAMA_NOTES, "build-42", "   ")

        assertNull(identity.installationToken)
    }
}
