package com.kiku.app.models.runtime

import com.kiku.pipeline.model.ModelArtifact
import com.kiku.pipeline.model.ModelPackLease
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The verifier hashes the bytes leased now, including every artifact in a multi-file pack. */
class ArtifactDigestVerifierTest {

    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun `matching bytes pass`() = runTest {
        val bytes = "verified".toByteArray()

        assertNull(ArtifactDigestVerifier.verify(lease(listOf("model.gguf" to bytes))))
    }

    @Test
    fun `same-length corruption is a digest mismatch`() = runTest {
        val expected = "verified".toByteArray()
        val corrupted = expected.copyOf().also { it[1] = (it[1] + 1).toByte() }

        val failure = ArtifactDigestVerifier.verify(
            lease(listOf("model.gguf" to expected), listOf("model.gguf" to corrupted))
        )

        assertEquals(ModelRuntimeCheckPhase.LEASE, failure?.phase)
        assertEquals("ARTIFACT_DIGEST_MISMATCH", failure?.code)
        assertEquals("artifact=model.gguf", failure?.safeCause)
    }

    @Test
    fun `every artifact is hashed`() = runTest {
        val first = "first".toByteArray()
        val second = "second".toByteArray()
        val corruptedSecond = second.copyOf().also { it[0] = (it[0] + 1).toByte() }

        val failure = ArtifactDigestVerifier.verify(
            lease(
                listOf("first.bin" to first, "second.bin" to second),
                listOf("first.bin" to first, "second.bin" to corruptedSecond)
            )
        )

        assertEquals("ARTIFACT_DIGEST_MISMATCH", failure?.code)
        assertTrue(failure?.safeCause?.contains("second.bin") == true)
    }

    private fun lease(
        expected: List<Pair<String, ByteArray>>,
        stored: List<Pair<String, ByteArray>> = expected
    ): ModelPackLease {
        val first = expected.first()
        val base = RuntimeCheckFixtures.pack(
            artifactName = first.first,
            downloadBytes = first.second.size.toLong(),
            artifactSha256 = RuntimeCheckFixtures.sha256(first.second)
        )
        val template = base.artifacts.single()
        val artifacts = expected.mapIndexed { index, (name, bytes) ->
            val deliverable = if (index == 0) {
                template.deliverable
            } else {
                template.deliverable.copy(
                    id = "test-pack-$index-artifact",
                    sha256 = RuntimeCheckFixtures.sha256(bytes),
                    downloadBytes = bytes.size.toLong()
                )
            }
            ModelArtifact(name, deliverable)
        }
        val files = stored.associate { (name, bytes) ->
            name to temporary.newFile(name).apply { writeBytes(bytes) }
        }
        return RuntimeCheckFixtures.lease(base.copy(artifacts = artifacts), files)
    }
}
