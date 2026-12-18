package com.kiku.pipeline.gateway

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.util.UUID

/**
 * The only class that constructs the provider HTTP client (ADR-0022 rule 3).
 *
 * Redirects are disabled, so a provider cannot forward a request to another host; only fixed paths are
 * appended to the endpoint the reader configured. Local-server requests are direct (no proxy) and are
 * checked against [LocalDestinationGuard] immediately before the socket opens. A local cleartext opt-in is
 * enforced by the gateway and this client, never by trusting the profile alone.
 *
 * Nothing here logs a prompt, an audio buffer, a response body or a key. Failures carry a safe status code
 * and a fixed message, never response text.
 */
open class OpenAiCompatibleClient(
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 120_000,
    private val maxResponseBytes: Int = 16 * 1024 * 1024,
    private val localDestinations: LocalDestinationGuard = LocalDestinationGuard()
) {

    open fun chat(
        baseUrl: String,
        apiKey: String,
        model: String,
        payload: ChatPayload,
        providerClass: ProviderClass = ProviderClass.NETWORK,
        onConnect: OnChatConnect? = null
    ): ClientResult<ChatResult> {
        providerClass.requireTextEndpoint()
        val family = OpenCodeFamily.from(baseUrl, providerClass)
        val chat = if (family != null && baseUrl.trimEnd('/').endsWith("/responses")) {
            OpenCodeResponses(model, payload, go = baseUrl == OpenCodeFamily.GO.responses)
        } else {
            ChatCompletions(baseUrl, model, payload, providerClass)
        }
        val response = request(
            method = "POST",
            baseUrl = baseUrl,
            apiKey = apiKey,
            path = chat.path,
            contentType = "application/json",
            body = listOf(chat.encode()),
            providerClass = providerClass,
            onConnect = onConnect,
            goSession = family?.session(payload.goSession)
        )
        return chat.decode(response.body, response.bytesOut)
    }

    /** Public settings discovery shares the pinned, anonymous request used for connection checks. */
    internal fun openCodeCatalog(go: Boolean): String = catalog(OpenCodeFamily.forPlan(go)).body

    internal fun textModels(catalog: TextCatalog, key: String): String =
        request("GET", catalog.endpoint, key, "/models", null, null, ProviderClass.NETWORK, discovery = true).body

    internal fun speechModels(service: ProviderClass, key: String): String =
        request("GET", requireNotNull(service.speechEndpoint), key, "/v1/models", null, null, service,
            discovery = true).body

    private fun catalog(family: OpenCodeFamily): HttpResponse = request(
        method = "GET", baseUrl = family.catalog, apiKey = "", path = "", contentType = null, body = null,
        providerClass = ProviderClass.NETWORK, goSession = family.session()
    )

    open fun models(
        baseUrl: String,
        apiKey: String,
        providerClass: ProviderClass = ProviderClass.NETWORK
    ): ClientResult<List<String>> {
        if (providerClass.speechEndpoint != null) {
            val response = request("GET", baseUrl, apiKey, "/v1/models", null, null, providerClass)
            val models = SpeechResponse.models(response.body, providerClass, response.bytesOut)
            return ClientResult(models, response.bytesOut)
        }
        val response = OpenCodeFamily.from(baseUrl, providerClass)?.let(::catalog) ?: request(
            method = "GET", baseUrl = baseUrl, apiKey = apiKey, path = "/models",
            contentType = null, body = null, providerClass = providerClass
        )
        val root = parseObject(response.body, response.bytesOut)
        val data = root.get("data")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: throw ProviderProtocolException("model list has no data", response.bytesOut)
        val ids = data.mapNotNull { element ->
            element.takeIf { it.isJsonObject }?.asJsonObject
                ?.get("id")?.takeIf { it.isJsonPrimitive }?.asString
        }
        return ClientResult(ids, response.bytesOut)
    }

    open fun transcribe(
        baseUrl: String,
        apiKey: String,
        model: String,
        wav: ByteArray,
        language: String? = null,
        providerClass: ProviderClass = ProviderClass.NETWORK,
        diarize: Boolean = false,
        onConnect: OnChatConnect? = null
    ): ClientResult<AsrResult> {
        val upload = AudioUpload.create(providerClass, model, wav, language, diarize)
        val response = request(
            method = "POST",
            baseUrl = baseUrl,
            apiKey = apiKey,
            path = upload.path,
            contentType = upload.contentType,
            body = upload.parts,
            providerClass = providerClass,
            onConnect = onConnect
        )
        if (providerClass.speechEndpoint != null) {
            val result = SpeechResponse.decode(providerClass, model, diarize, response.body, response.bytesOut)
            return ClientResult(result, response.bytesOut)
        }
        val root = parseObject(response.body, response.bytesOut)
        val text = root.get("text")?.takeIf { it.isJsonPrimitive }?.asString
            ?: protocol("transcription response has no text", response.bytesOut)
        val responseModel = root.get("model")?.takeIf { it.isJsonPrimitive }?.asString ?: model
        return ClientResult(AsrResult(text, responseModel), response.bytesOut)
    }

    open fun embed(
        baseUrl: String,
        apiKey: String,
        model: String,
        texts: List<String>,
        providerClass: ProviderClass = ProviderClass.NETWORK
    ): ClientResult<List<List<Float>>> {
        providerClass.requireTextEndpoint()
        if (texts.isEmpty()) return ClientResult(emptyList(), 0)
        val body = JsonObject().apply {
            addProperty("model", model)
            add("input", JsonArray().apply { texts.forEach { add(it) } })
        }.toString().toByteArray()
        val response = request(
            method = "POST",
            baseUrl = baseUrl,
            apiKey = apiKey,
            path = "/embeddings",
            contentType = "application/json",
            body = listOf(body),
            providerClass = providerClass
        )
        val root = parseObject(response.body, response.bytesOut)
        val data = root.getAsJsonArray("data")
            ?: protocol("embedding response has no data", response.bytesOut)
        val vectors = data.map { element ->
            val item = element.asJsonObject
            val index = item.get("index")?.asInt ?: 0
            val vector = item.getAsJsonArray("embedding")
                ?: protocol("embedding item has no vector", response.bytesOut)
            index to vector.map { it.asFloat }
        }.sortedBy { it.first }.map { it.second }
        if (vectors.size != texts.size) protocol("embedding count does not match input", response.bytesOut)
        return ClientResult(vectors, response.bytesOut)
    }

    private fun ProviderClass.requireTextEndpoint() {
        if (speechEndpoint != null) {
            throw EgressNotPermittedException("Speech endpoints are ASR-only", ProviderFailureCode.ROLE_NOT_SUPPORTED)
        }
    }

    private fun request(
        method: String,
        baseUrl: String,
        apiKey: String,
        path: String,
        contentType: String?,
        body: List<ByteArray>?,
        providerClass: ProviderClass,
        onConnect: OnChatConnect? = null,
        goSession: UUID? = null,
        discovery: Boolean = false
    ): HttpResponse {
        var connection: HttpURLConnection? = null
        var transmitted = 0L
        try {
            connection = openProviderConnection(baseUrl, apiKey, path, providerClass, discovery)
            connection.requestMethod = method
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = if (discovery) connectTimeoutMs.coerceIn(1, 5_000) else connectTimeoutMs
            connection.readTimeout = if (discovery) readTimeoutMs.coerceIn(1, 10_000) else readTimeoutMs
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Connection", "close")
            connection.providerHeaders(providerClass, apiKey, goSession)
            contentType?.let { connection.setRequestProperty("Content-Type", it) }
            if (body != null) {
                connection.doOutput = true
                val length = body.sumOf { it.size.toLong() }
                connection.setFixedLengthStreamingMode(length)
                onConnect?.invoke(connection::disconnect)
                transmitted = length
                connection.outputStream.use { stream -> body.forEach(stream::write) }
            }

            val code = connection.responseCode
            if (code in 300..399) httpFailure(code, "provider redirect refused", transmitted)
            if (code !in 200..299) httpFailure(code, "provider request failed", transmitted)
            val limit = when {
                providerClass.speechEndpoint != null -> minOf(maxResponseBytes, 4 * 1024 * 1024)
                discovery -> minOf(maxResponseBytes, 512 * 1024)
                else -> maxResponseBytes
            }
            val text = connection.inputStream.use { readLimited(it, transmitted, limit) }
            return HttpResponse(text, transmitted)
        } catch (error: IOException) {
            // HTTP library exceptions may include a returned header or challenge. Never propagate it for speech.
            if (providerClass.speechEndpoint != null) {
                throw ProviderTransportException("speech transport failed", bytesOut = transmitted)
            }
            throw ProviderTransportException("provider transport failed", error, transmitted)
        } finally {
            connection?.disconnect()
        }
    }

    private fun openProviderConnection(
        baseUrl: String, apiKey: String, path: String, providerClass: ProviderClass, discovery: Boolean
    ): HttpURLConnection {
        if (providerClass.speechEndpoint != null) {
            val publicList = discovery && providerClass == ProviderClass.DEEPGRAM && path == "/v1/models"
            val validKey = if (publicList) apiKey.isEmpty() else apiKey.validSpeechKey()
            if (baseUrl.trimEnd('/') != providerClass.speechEndpoint || !validKey) {
                throw ProviderProtocolException("Invalid speech origin or key")
            }
        }
        if (providerClass == ProviderClass.LOCAL_SERVER) {
            when (val check = localDestinations.check(baseUrl)) {
                is LocalDestinationCheck.Blocked ->
                    throw ProviderProtocolException(check.reason, failureCode = check.code)
                LocalDestinationCheck.Allowed -> Unit
            }
        }
        val target = URI(baseUrl.trimEnd('/') + path).toURL()
        return if (providerClass == ProviderClass.LOCAL_SERVER) {
            target.openConnection(Proxy.NO_PROXY) as HttpURLConnection
        } else {
            networkConnection(target)
        }
    }

    internal open fun networkConnection(target: URL): HttpURLConnection = target.openConnection() as HttpURLConnection

    private fun HttpURLConnection.providerHeaders(providerClass: ProviderClass, apiKey: String, goSession: UUID?) {
        if (goSession != null) {
            setRequestProperty("x-opencode-session", goSession.toString())
            setRequestProperty("User-Agent", "Kiku/0.1")
        }
        if (apiKey.isNotBlank()) {
            when (providerClass) {
                ProviderClass.ELEVENLABS -> setRequestProperty("xi-api-key", apiKey)
                ProviderClass.DEEPGRAM -> setRequestProperty("Authorization", "Token $apiKey")
                else -> setRequestProperty("Authorization", "Bearer $apiKey")
            }
        }
    }

    private fun readLimited(input: InputStream, bytesOut: Long, limit: Int): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (out.size() + read > limit) {
                throw ProviderProtocolException(
                    "provider response is too large",
                    bytesOut,
                    ProviderFailureCode.RESPONSE_TOO_LARGE
                )
            }
            out.write(buffer, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun parseObject(body: String, bytesOut: Long): JsonObject =
        runCatching { JsonParser.parseString(body).asJsonObject }
            .getOrElse { protocol("provider response is not a JSON object", bytesOut) }

    private fun protocol(message: String, bytesOut: Long): Nothing =
        throw ProviderProtocolException(message, bytesOut)

    private fun httpFailure(code: Int, message: String, bytesOut: Long): Nothing =
        throw ProviderHttpException(code, message, bytesOut)

    private data class HttpResponse(val body: String, val bytesOut: Long)
}
