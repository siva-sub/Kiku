package com.kiku.pipeline.model

import com.kiku.core.Deliverable
import com.kiku.core.FitBudget
import com.kiku.core.Licence
import com.kiku.core.SlotName
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/**
 * A pack is the unit a runtime opens, so its checks are pack-wide: a fit refusal happens before any
 * artifact moves, a lease covers every file, and one corrupt constituent never reports ready.
 */
class PackInstallerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val first = "first file".toByteArray()
    private val second = "second file, longer".toByteArray()
    private val firstSha = sha(first)
    private val secondSha = sha(second)
    private val budget = FitBudget(totalMemBytes = 8L * 1024 * 1024 * 1024)

    private fun deliverable(id: String, bytes: ByteArray, resident: Long = bytes.size.toLong() * 2) = Deliverable(
        id = id,
        displayName = id,
        slot = SlotName.FINAL_ASR,
        pinnedUrl = "https://huggingface.co/example/model/resolve/$firstSha/$id.onnx",
        sha256 = sha(bytes),
        downloadBytes = bytes.size.toLong(),
        residentBytes = resident,
        licence = Licence.CC_BY_4,
        licenceCheckedOn = "2026-10-25",
        evidence = "unit test"
    )

    private fun pack(secondResident: Long = second.size.toLong() * 2): ModelPack = ModelPack(
        id = "pack",
        displayName = "Test pack",
        slot = SlotName.FINAL_ASR,
        runtime = ModelRuntime.SHERPA_OFFLINE_TRANSDUCER,
        artifacts = listOf(
            ModelArtifact("first.onnx", deliverable("first", first)),
            ModelArtifact("second.onnx", deliverable("second", second, secondResident))
        )
    )

    private fun installer(fetcher: Fetcher, models: File = folder.newFolder("models")): Pair<PackInstaller, File> =
        PackInstaller(FileSystemDeliverableStore(models, fetcher)) to models

    @Test
    fun `pack-wide fit is checked before any byte moves`() = runBlocking {
        val fetcher = UrlMapFetcher(mapOf(deliverable("first", first).pinnedUrl to first))
        val (packInstaller, models) = installer(fetcher)
        val result = packInstaller.install(pack(secondResident = 20L * 1024 * 1024 * 1024), budget)
        assertTrue(result is PackInstallResult.DoesNotFit)
        assertEquals("no transfer may start", 0, fetcher.calls)
        assertEquals("no part may be created", emptyList<String>(), File(models, "tmp").listFiles().orEmpty().map { it.name })
    }

    @Test
    fun `installs every artifact and leases all files until close`() = runBlocking {
        val urls = mapOf(deliverable("first", first).pinnedUrl to first, deliverable("second", second).pinnedUrl to second)
        val (packInstaller, _) = installer(UrlMapFetcher(urls))
        val result = packInstaller.install(pack(), budget)
        assertTrue("expected install, got $result", result is PackInstallResult.Installed)
        val installed = result as PackInstallResult.Installed
        assertEquals(mapOf("first.onnx" to firstSha, "second.onnx" to secondSha), installed.shaByArtifact)
        assertTrue(packInstaller.state(pack()) is PackState.Installed)

        val lease = packInstaller.lease(pack())
        assertNotNull(lease)
        assertEquals(setOf("first.onnx", "second.onnx"), lease?.files?.keys)
        assertTrue(lease?.files?.values?.all { it.isFile } == true)
        assertTrue("a leased pack cannot be deleted", !packInstaller.delete(pack()))

        lease?.close()
        lease?.close() // idempotent: a double close must not release another holder's lease
        assertTrue(packInstaller.delete(pack()))
        assertTrue(packInstaller.state(pack()) is PackState.Absent)
    }

    @Test
    fun `a lease fails as a whole when one constituent is missing`() = runBlocking {
        val urls = mapOf(deliverable("first", first).pinnedUrl to first, deliverable("second", second).pinnedUrl to second)
        val store = FileSystemDeliverableStore(folder.newFolder("models"), UrlMapFetcher(urls))
        store.install(deliverable("first", first), budget)
        val packInstaller = PackInstaller(store)
        assertNull(packInstaller.lease(pack()))
        assertFalse("the acquired first lease must be released", store.isLeased("first"))
    }

    @Test
    fun `one corrupt constituent leaves a partial pack, never ready`() = runBlocking {
        val firstUrl = deliverable("first", first).pinnedUrl
        val secondUrl = deliverable("second", second).pinnedUrl
        val fetcher = UrlMapFetcher(mapOf(firstUrl to first, secondUrl to second), wrong = setOf(secondUrl))
        val (packInstaller, _) = installer(fetcher)
        val result = packInstaller.install(pack(), budget)
        assertTrue("expected checksum failure, got $result", result is PackInstallResult.Failed)
        assertEquals(FailureCode.CHECKSUM_MISMATCH, (result as PackInstallResult.Failed).code)
        val state = packInstaller.state(pack())
        assertTrue("got $state", state is PackState.Corrupt)
        assertNull("no lease for a partial pack", packInstaller.lease(pack()))
        assertTrue("the good file is still installed", packInstaller.state(pack()) is PackState.Corrupt)
    }

    @Test
    fun `cancellation leaves a resumable part and reports cancelled`() = runBlocking {
        val big = ByteArray(128 * 1024) { it.toByte() }
        val bigUrl = deliverable("first", big).pinnedUrl
        val secondUrl = deliverable("second", second).pinnedUrl
        val fetcher = UrlMapFetcher(mapOf(bigUrl to big, secondUrl to second), cancelAfterChunks = 1)
        val models = folder.newFolder("models")
        val packInstaller = PackInstaller(FileSystemDeliverableStore(models, fetcher))
        val result = packInstaller.install(pack(), budget)
        assertEquals(PackInstallResult.Cancelled, result)
        assertTrue(File(models, "tmp/first.part").exists())
    }

    @Test
    fun `cancel before the transfer starts leaves no part and downloads nothing`() = runBlocking {
        val urls = mapOf(deliverable("first", first).pinnedUrl to first, deliverable("second", second).pinnedUrl to second)
        val fetcher = UrlMapFetcher(urls)
        val models = folder.newFolder("models")
        val packInstaller = PackInstaller(FileSystemDeliverableStore(models, fetcher))
        packInstaller.cancel(pack())
        assertEquals(PackInstallResult.Cancelled, packInstaller.install(pack(), budget))
        assertEquals(0, fetcher.calls)
        assertEquals(emptyList<String>(), File(models, "tmp").listFiles().orEmpty().map { it.name })
    }

    @Test
    fun `verify reports corruption after the bytes change`() = runBlocking {
        val urls = mapOf(deliverable("first", first).pinnedUrl to first, deliverable("second", second).pinnedUrl to second)
        val (packInstaller, _) = installer(UrlMapFetcher(urls))
        packInstaller.install(pack(), budget)
        val lease = packInstaller.lease(pack())
        val firstFile = lease?.files?.get("first.onnx")
        assertNotNull(firstFile)
        firstFile?.writeBytes("tampered".toByteArray())
        lease?.close()
        val verified = packInstaller.verify(pack())
        assertTrue("got $verified", verified is PackState.Corrupt)
    }

    private fun sha(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class UrlMapFetcher(
        private val payloads: Map<String, ByteArray>,
        private val wrong: Set<String> = emptySet(),
        private val cancelAfterChunks: Int = Int.MAX_VALUE
    ) : Fetcher {
        var calls = 0

        override suspend fun fetch(
            url: String,
            offset: Long,
            sink: ChunkSink,
            onProgress: (Long, Long) -> Unit,
            shouldContinue: () -> Boolean
        ): FetchOutcome {
            calls++
            val payload = payloads[url] ?: return FetchOutcome.HttpError(404, "missing fixture")
            val source = if (url in wrong) ByteArray(payload.size) { 0x5A } else payload
            var position = offset.toInt()
            var chunks = 0
            while (position < source.size) {
                if (!shouldContinue() || chunks >= cancelAfterChunks) return FetchOutcome.Cancelled
                val length = minOf(8 * 1024, source.size - position)
                if (!sink.write(source.copyOfRange(position, position + length), length)) {
                    return FetchOutcome.Partial(position.toLong(), "sink refused")
                }
                position += length
                chunks++
                onProgress(position.toLong(), source.size.toLong())
                delay(1)
            }
            return FetchOutcome.Completed(position.toLong(), source.size.toLong(), resumed = offset > 0)
        }
    }
}
