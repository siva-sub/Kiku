package com.kiku.pipeline.model

import com.kiku.core.SlotName
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** Exercise the real redirect loop with inert connections, never a Hub request or a real credential. */
class GatedHttpFetcherTest {
    private val token = "hf_fixture"
    private val hub = "https://huggingface.co"
    private val revision = "a".repeat(40)
    private val english = "$hub/voxnexusai/VoxNexus-ASR-en-24M-v1/resolve/$revision/int8/encoder.onnx"
    private val chinese = "$hub:443/voxnexusai/VoxNexus-ASR-zh-28M-v1/resolve/$revision/int8/tokens.txt"
    private val lid = "$hub/doanhlt/public/resolve/$revision/lid.onnx"
    private val requests = mutableListOf<Request>()

    @Test
    fun `all eight specialist pins and no public dependencies receive credentials`() = runBlocking {
        val pack = requireNotNull(KikuCatalogue.pack("live-voxnexus-en-zh-int8"))
        val fetcher = HttpFetcher(openConnection = { Request(it).also(requests::add) })
        VoxNexusDownload.withReadToken(pack, token) {
            pack.artifacts.forEach { fetcher.get(it.deliverable.pinnedUrl) }
        }
        val approved = pack.artifacts.filter { it.name.startsWith("en-") || it.name.startsWith("zh-") }
        assertEquals(8, approved.size)
        assertEquals(
            approved.map { it.deliverable.pinnedUrl },
            requests.filter { it.authorization != null }.map { it.url.toString() }
        )
    }

    @Test
    fun `cancelling a gated install stops before the next chunk`() = runBlocking {
        var writes = 0
        val transfer = launch {
            VoxNexusDownload.withReadToken(pack(english), token) {
                val active = currentCoroutineContext().job
                val fetcher = HttpFetcher(openConnection = { Request(it, status = 200) })
                fetcher.fetch(english, 0, ChunkSink { _, _ -> writes++; true }, { _, _ -> active.cancel() }, { true })
            }
        }
        transfer.join()
        assertTrue(transfer.isCancelled)
        assertEquals(1, writes)
    }

    @Test
    fun `only named specialist files get a bearer header and only for this install`() = runBlocking {
        val fetcher = HttpFetcher(openConnection = { Request(it).also(requests::add) })
        val pack = pack(english, chinese, lid)
        fetcher.get(english)
        VoxNexusDownload.withReadToken(pack, token) {
            assertFalse(kotlin.coroutines.coroutineContext.toString().contains(token))
            fetcher.get(english)
            fetcher.get(chinese)
            fetcher.get(lid)
            fetcher.get(english.replace("encoder", "decoder"))
        }
        fetcher.get(english)
        assertEquals(
            listOf(null, "Bearer $token", "Bearer $token", null, null, null),
            requests.map { it.authorization }
        )
        assertTrue(requests.none { it.instanceFollowRedirects })
        assertTrue(requests.filter { it.authorization != null }.none { it.useCaches })
    }

    @Test
    fun `a completed install revokes access even if a coroutine context was retained`() = runBlocking {
        val fetcher = HttpFetcher(openConnection = { Request(it).also(requests::add) })
        val retained = VoxNexusDownload.withReadToken(pack(english), token) {
            fetcher.get(english)
            currentCoroutineContext().minusKey(Job)
        }
        withContext(retained) { fetcher.get(english) }
        assertEquals(listOf("Bearer $token", null), requests.map { it.authorization })
    }

    @Test
    fun `a mismatched connection endpoint never receives the token`() = runBlocking {
        val fetcher = HttpFetcher(openConnection = { Request(URI(lid).toURL()).also(requests::add) })
        VoxNexusDownload.withReadToken(pack(english), token) { fetcher.get(english) }
        assertEquals(null, requests.single().authorization)
    }

    @Test
    fun `malformed origins paths and mutable revisions are never authorized even when listed`() = runBlocking {
        val invalid = listOf(
            english.replace("https:", "http:"),
            english.replace(hub, "$hub:8443"),
            english.replace(hub, "$hub.example.org"),
            english.replace(hub, "$hub@example.org"),
            english.replace(hub, "https://user@huggingface.co"),
            english.replace("voxnexusai", "other"),
            english.replace("en-24M-v1", "en-24M-v1-copy"),
            english.replace(revision, "develop"),
            english.replace("int8", "int8/../other"),
            english.replace("int8", "int8/%2e%2e/other"),
            "$english?download=true",
            "$english#fragment"
        )
        val fetcher = HttpFetcher(allowedSchemes = setOf("https", "http"), openConnection = {
            Request(it).also(requests::add)
        })
        VoxNexusDownload.withReadToken(pack(english, *invalid.toTypedArray()), token) {
            invalid.forEach { fetcher.get(it) }
            fetcher.get(english.replace(revision, "main"))
        }
        assertTrue(requests.none { it.authorization != null })
    }

    @Test
    fun `even redirects to another approved pin and same origin lose authorization not Range`() = runBlocking {
        val locations = listOf(english, chinese, "https://cdn.example.org/signed")
        val fetcher = HttpFetcher(openConnection = {
            Request(it, redirect = locations.getOrNull(requests.size)).also(requests::add)
        })
        VoxNexusDownload.withReadToken(pack(english, chinese), token) { fetcher.get(english, 10) }
        assertEquals(listOf("Bearer $token", null, null, null), requests.map { it.authorization })
        assertTrue(requests.all { it.getRequestProperty("Range") == "bytes=10-" })
    }

    @Test
    fun `other packs and malformed tokens fail before network access and never echo input`() = runBlocking {
        val pack = pack(english)
        val invalid = listOf("", "hf_", "bad", "hf_test token", "hf_test\r\nX-Header: injected")
        for (value in invalid + token) {
            val target = if (value == token) pack.copy(id = "public") else pack
            var called = false
            val error = runCatching {
                VoxNexusDownload.withReadToken(target, value) { called = true }
            }.exceptionOrNull()
            assertFalse(called)
            assertTrue(error is IllegalArgumentException)
            if (value.isNotEmpty()) assertFalse(error.toString().contains(value))
        }
    }

    @Test
    fun `credential failures preserve resumable files and never echo HTTP or IO messages`() = runBlocking {
        for (code in listOf(401, 403, 500, -1)) {
            val fetcher = HttpFetcher(openConnection = { Request(it, status = code) })
            val outcome = VoxNexusDownload.withReadToken(pack(english), token) { fetcher.get(english, 10) }
            if (code < 0) assertTrue(outcome is FetchOutcome.NetworkError)
            else assertEquals(code, (outcome as FetchOutcome.HttpError).code)
            assertFalse(outcome.toString().contains(token))
        }
    }

    private suspend fun HttpFetcher.get(url: String, offset: Long = 0) =
        fetch(url, offset, ChunkSink { _, _ -> true }, { _, _ -> }, { true })

    private fun pack(vararg pins: String): ModelPack {
        val base = requireNotNull(KikuCatalogue.defaultFor(SlotName.LIVE_ASR))
        val file = base.artifacts.first().deliverable
        return base.copy(
            id = "live-voxnexus-en-zh-int8",
            artifacts = pins.mapIndexed { index, url -> ModelArtifact("test$index", file.copy(pinnedUrl = url)) }
        )
    }

    private inner class Request(
        url: URL,
        val status: Int = 403,
        val redirect: String? = null
    ) : HttpURLConnection(url) {
        val authorization: String? get() = getRequestProperty("Authorization")
        override fun getInputStream() = ByteArray(200_000).inputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getHeaderField(name: String?) = if (name == "Location") redirect else null
        override fun getResponseMessage() = "Rejected $token"
        override fun getResponseCode(): Int {
            if (status < 0) throw IOException("network failure $token")
            return if (redirect == null) status else 302
        }
    }
}
