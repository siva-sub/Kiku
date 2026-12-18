package com.kiku.app.models.runtime

import com.kiku.core.Deliverable
import com.kiku.core.Licence
import com.kiku.core.SlotName
import com.kiku.pipeline.model.ModelArtifact
import com.kiku.pipeline.model.ModelPack
import com.kiku.pipeline.model.ModelPackLease
import com.kiku.pipeline.model.ModelRuntime
import java.io.File
import java.security.MessageDigest

/** Small typed packs and leases for the checker tests; never a production fake. */
internal object RuntimeCheckFixtures {

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun pack(
        id: String = "test-pack",
        displayName: String = "Test pack",
        slot: SlotName = SlotName.NOTES,
        runtime: ModelRuntime = ModelRuntime.LLAMA_GGUF,
        artifactName: String = "model.gguf",
        downloadBytes: Long = 1,
        artifactSha256: String = sha256(ByteArray(1))
    ): ModelPack {
        val deliverable = Deliverable(
            id = "$id-artifact",
            displayName = "Test artifact",
            slot = slot,
            pinnedUrl = "https://example.invalid/resolve/${"a".repeat(40)}/$artifactName",
            sha256 = artifactSha256,
            downloadBytes = downloadBytes.coerceAtLeast(1),
            residentBytes = downloadBytes.coerceAtLeast(1),
            licence = Licence.APACHE_2,
            licenceCheckedOn = "2026-10-26",
            evidence = "unit test fixture"
        )
        return ModelPack(
            id = id,
            displayName = displayName,
            slot = slot,
            runtime = runtime,
            artifacts = listOf(ModelArtifact(artifactName, deliverable))
        )
    }

    fun lease(
        pack: ModelPack,
        files: Map<String, File>,
        release: () -> Unit = {}
    ): ModelPackLease = ModelPackLease(pack = pack, files = files, release = release)
}
