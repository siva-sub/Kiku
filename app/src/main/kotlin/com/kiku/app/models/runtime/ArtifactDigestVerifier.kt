// File hashing is an IO boundary; each platform exception becomes a named, content-free failure.

package com.kiku.app.models.runtime

import com.kiku.pipeline.model.ModelPackLease
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import kotlin.coroutines.CoroutineContext

/**
 * Re-hashes every leased artifact before a runtime opens it.
 *
 * The deliverable store verifies bytes at install; this check verifies the bytes that are leased now, so bit
 * rot or an out-of-band replacement cannot be reported as [ModelRuntimeHealth.FILES_VERIFIED]. The buffer is
 * bounded, IO runs on [Dispatchers.IO], and cancellation is checked between chunks.
 */
internal object ArtifactDigestVerifier {

    suspend fun verify(lease: ModelPackLease): ModelRuntimeFailure? = withContext(Dispatchers.IO) {
        val context = currentCoroutineContext()
        for (artifact in lease.pack.artifacts) {
            context.ensureActive()
            val file = lease.files[artifact.name] ?: return@withContext failure(
                "LEASE_ARTIFACT_KEY_MISSING", "artifact=${artifact.name}"
            )
            try {
                if (!file.isFile || !file.canRead()) {
                    return@withContext failure("ARTIFACT_UNREADABLE", "artifact=${artifact.name}")
                }
                if (file.length() != artifact.deliverable.downloadBytes) {
                    return@withContext failure("ARTIFACT_SIZE_MISMATCH", "artifact=${artifact.name}")
                }
                val actual = sha256(file, context)
                if (actual != artifact.deliverable.sha256) {
                    return@withContext failure("ARTIFACT_DIGEST_MISMATCH", "artifact=${artifact.name}")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: IOException) {
                return@withContext readFailure(artifact.name, error)
            } catch (error: SecurityException) {
                return@withContext readFailure(artifact.name, error)
            } catch (error: NoSuchAlgorithmException) {
                return@withContext failure("ARTIFACT_DIGEST_UNAVAILABLE", error.javaClass.simpleName)
            }
        }
        null
    }

    private fun sha256(file: File, context: CoroutineContext): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_BYTES)
            while (true) {
                context.ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun readFailure(artifact: String, error: Exception): ModelRuntimeFailure =
        failure("ARTIFACT_READ_FAILED", "artifact=$artifact,cause=${error.javaClass.simpleName}")

    private fun failure(code: String, detail: String): ModelRuntimeFailure =
        ModelRuntimeFailure(ModelRuntimeCheckPhase.LEASE, code, detail)

    private const val BUFFER_BYTES = 64 * 1024
}
