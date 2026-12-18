package com.kiku.ml.text

import com.kiku.pipeline.model.ModelPackLease
import java.io.File

/**
 * The two llama.cpp runtimes select a model by the lease's logical artifact key and report the pack identity.
 *
 * The physical file in the content-addressed store is named `payload` and has no extension (ADR-0024), so a
 * provider id derived from that file would read `llama.cpp/payload` and lose which deliverable produced the
 * notes. The logical `.gguf` key is the contract; the physical name is not.
 */
internal object LlamaModelIdentity {

    fun ggufArtifact(lease: ModelPackLease): Map.Entry<String, File>? =
        lease.files.entries.firstOrNull { it.key.endsWith(".gguf", ignoreCase = true) }

    fun providerId(lease: ModelPackLease): String = "llama.cpp/${lease.pack.id}"
}
