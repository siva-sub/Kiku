package com.kiku.pipeline.model

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** The credential travels with one install, never with the shared store, client, or a worker thread. */
private class HubAccess(
    private val pins: Set<String>,
    @Volatile private var token: String?
) : AbstractCoroutineContextElement(Key), AutoCloseable {
    fun authorize(url: String, connection: HttpURLConnection) {
        val credential = token ?: return
        if (url !in pins || connection.url.toExternalForm() != url) return
        connection.useCaches = false
        connection.setRequestProperty("Authorization", "Bearer $credential")
    }

    override fun close() { token = null }

    companion object Key : CoroutineContext.Key<HubAccess>
}

/** Explicit opt-in for the two gated repositories. Other files in this pack are public. */
object VoxNexusDownload {
    const val PACK_ID = "live-voxnexus-en-zh-int8"
    private val tokenFormat = Regex("hf_[A-Za-z0-9_-]{1,128}")
    private val specialistPin = Regex(
        "https://huggingface[.]co(?::443)?/voxnexusai/VoxNexus-ASR-(?:en-24M|zh-28M)-v1/" +
            "resolve/[0-9a-f]{40}/int8/(?:(?:encoder|decoder|joiner)[.]onnx|tokens[.]txt)"
    )

    /** Reject invalid header values locally. Only Hugging Face can check the permission scope. */
    fun validToken(value: CharSequence): Boolean = tokenFormat.matches(value)

    /** Authorize only exact catalogue pins in [pack] during [install], including a fresh Range request. */
    suspend fun <T> withReadToken(pack: ModelPack, token: String, install: suspend () -> T): T {
        require(pack.id == PACK_ID && validToken(token)) { "VoxNexus requires a Hugging Face read token" }
        val pins = pack.artifacts.map { it.deliverable.pinnedUrl }.filterTo(mutableSetOf(), specialistPin::matches)
        return HubAccess(pins, token).use { access -> withContext(access) { install() } }
    }
}

/**
 * The real download transport behind [DeliverableStore] (ADR-0024 rule 5).
 *
 * Range is sent only for a resumed part, `Accept-Encoding: identity` keeps byte offsets truthful, and
 * a server that answers `200` to a Range request is reported as [FetchOutcome.RestartRequired]
 * **before** any byte reaches the sink. Redirects are followed manually so the Range header survives;
 * the digest is still checked by the store, so a changed origin cannot install wrong bytes.
 *
 * This is the downloads exception to ADR-0022 rule 3: provider inference goes through the gateway's
 * audited client, model bytes go through here, and nothing else opens a socket.
 */
class HttpFetcher(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 30_000,
    private val maxRedirects: Int = 5,
    private val allowedSchemes: Set<String> = setOf("https"),
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }
) : Fetcher {

    // The loop is a transport state machine: redirect, restart, stream. Splitting it hides the invariants.
    @Suppress("CyclomaticComplexMethod")
    override suspend fun fetch(
        url: String,
        offset: Long,
        sink: ChunkSink,
        onProgress: (bytesWritten: Long, totalBytes: Long) -> Unit,
        shouldContinue: () -> Boolean
    ): FetchOutcome = withContext(Dispatchers.IO) {
        val access = coroutineContext[HubAccess]
        var current = url
        var redirects = 0
        while (true) {
            if (access != null && !isActive) return@withContext FetchOutcome.Cancelled
            val parsed = parse(current) ?: return@withContext FetchOutcome.NetworkError("invalid URL")
            if (parsed.protocol !in allowedSchemes) {
                return@withContext FetchOutcome.NetworkError("refused scheme ${parsed.protocol}")
            }
            val connection = try {
                openConnection(parsed)
            } catch (error: IOException) {
                return@withContext networkError(error, access)
            }
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = connectTimeoutMs
                connection.readTimeout = readTimeoutMs
                if (redirects == 0) access?.authorize(current, connection)
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("User-Agent", "Kiku/0.1 model-download")
                if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")

                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                    if (location.isNullOrBlank() || redirects >= maxRedirects) {
                        return@withContext FetchOutcome.HttpError(code, "redirect without a usable Location")
                    }
                    current = runCatching { parsed.toURI().resolve(location).toURL().toString() }.getOrNull()
                        ?: return@withContext FetchOutcome.HttpError(code, "invalid redirect")
                    redirects++
                    continue
                }
                // Do not discard a resumable part on access denial or echo a server-provided reason.
                if (access != null && code >= 400 && code != 416) {
                    return@withContext FetchOutcome.HttpError(code, "HTTP $code")
                }

                val range = if (code == HttpURLConnection.HTTP_PARTIAL) {
                    contentRange(connection.getHeaderField("Content-Range"))
                } else {
                    null
                }
                if (offset > 0 && code != HttpURLConnection.HTTP_PARTIAL) {
                    // A 200 (or any unexpected code) means the server ignored Range. Do not append one
                    // origin's prefix to another origin's suffix.
                    return@withContext FetchOutcome.RestartRequired
                }
                if (code == HttpURLConnection.HTTP_PARTIAL && (range == null || range.first != offset)) {
                    return@withContext FetchOutcome.RestartRequired
                }
                if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                    val message = if (access == null) connection.responseMessage.orEmpty() else "HTTP $code"
                    return@withContext FetchOutcome.HttpError(code, message)
                }

                val total = range?.second ?: contentLength(connection, offset)
                return@withContext stream(connection, offset, total, sink, onProgress) {
                    (access == null || isActive) && shouldContinue()
                }
            } catch (error: IOException) {
                return@withContext networkError(error, access)
            } finally {
                connection.disconnect()
            }
        }
        @Suppress("UNREACHABLE_CODE")
        FetchOutcome.NetworkError("redirect loop")
    }

    private fun networkError(error: IOException, access: HubAccess?) =
        FetchOutcome.NetworkError(if (access == null) error.message ?: "I/O error" else "Download failed")

    private fun stream(
        connection: HttpURLConnection,
        offset: Long,
        total: Long,
        sink: ChunkSink,
        onProgress: (Long, Long) -> Unit,
        shouldContinue: () -> Boolean
    ): FetchOutcome {
        var position = offset
        val buffer = ByteArray(BUFFER_BYTES)
        connection.inputStream.use { input ->
            while (true) {
                if (!shouldContinue()) return FetchOutcome.Cancelled
                val read = input.read(buffer)
                if (read < 0) return FetchOutcome.Completed(position, total, resumed = offset > 0)
                if (read == 0) continue
                if (!sink.write(buffer, read)) return FetchOutcome.Partial(position, "sink refused bytes")
                position += read
                onProgress(position, total)
            }
        }
    }

    private fun contentLength(connection: HttpURLConnection, offset: Long): Long {
        val declared = connection.contentLengthLong
        return if (declared >= 0) offset + declared else 0L
    }

    /** `Content-Range: bytes 123-456/789`; the total is what the UI needs for a progress bar. */
    private fun contentRange(value: String?): Pair<Long, Long>? {
        val match = RANGE.find(value ?: return null) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val total = match.groupValues[3].toLongOrNull() ?: return null
        return start to total
    }

    private fun parse(value: String): URL? = runCatching { URI(value).toURL() }.getOrNull()

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
        val RANGE = Regex("""bytes\s+(\d+)-(\d+)/(\d+)""")
    }
}
