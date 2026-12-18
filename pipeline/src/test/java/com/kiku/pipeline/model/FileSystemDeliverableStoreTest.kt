package com.kiku.pipeline.model

import com.kiku.core.Deliverable
import com.kiku.core.FitBudget
import com.kiku.core.Licence
import com.kiku.core.SlotName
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

/**
 * The install invariants of ADR-0024, tested on a plain JVM with a fake transport: atomic install, honest resume,
 * quarantine on a bad digest, cancellation that leaves a resumable part, and leases that stop deletion.
 */
class FileSystemDeliverableStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val payload = ByteArray(64 * 1024) { (it % 251).toByte() }
    private val sha = FakeFetcher.sha256(payload)
    private val budget = FitBudget(totalMemBytes = 8L * 1024 * 1024 * 1024)

    private fun deliverable(id: String = "gguf-q4") = Deliverable(
        id = id,
        displayName = "Test deliverable",
        slot = SlotName.FINAL_ASR,
        pinnedUrl = "https://huggingface.co/example/model/resolve/$sha/payload.gguf",
        sha256 = sha,
        downloadBytes = payload.size.toLong(),
        residentBytes = payload.size.toLong() * 2,
        licence = Licence.APACHE_2,
        licenceCheckedOn = "2026-10-25",
        evidence = "unit test"
    )

    private fun store(fetcher: Fetcher) =
        FileSystemDeliverableStore(root = folder.newFolder("models"), fetcher = fetcher)

    @Test
    fun `installs atomically and leaves no part behind`() = runBlocking {
        val store = store(FakeFetcher(payload))
        val result = store.install(deliverable(), budget)

        assertTrue("expected success, got $result", result is InstallResult.Installed)
        val installed = store.state("gguf-q4") as DownloadState.Installed
        assertEquals(sha, installed.sha256)
        assertTrue(File(installed.path).exists())
        assertFalse(File(folder.root, "models/tmp/gguf-q4.part").exists())
        assertTrue(File(folder.root, "models/manifest.tsv").readText().contains(sha))
    }

    @Test
    fun `resumes from an existing part instead of restarting`() = runBlocking {
        val models = folder.newFolder("models")
        val tmp = File(models, "tmp").apply { mkdirs() }
        File(tmp, "gguf-q4.part").writeBytes(payload.copyOfRange(0, payload.size / 2))

        val fetcher = FakeFetcher(payload)
        val store = FileSystemDeliverableStore(models, fetcher)
        val result = store.install(deliverable(), budget)

        assertTrue("expected success, got $result", result is InstallResult.Installed)
        assertEquals("should have asked for the remainder", (payload.size / 2).toLong(), fetcher.lastOffset)
        assertEquals(payload.size.toLong(), File((store.state("gguf-q4") as DownloadState.Installed).path).length())
    }

    @Test
    fun `restarts when the server ignores Range`() = runBlocking {
        val models = folder.newFolder("models")
        val tmp = File(models, "tmp").apply { mkdirs() }
        File(tmp, "gguf-q4.part").writeBytes(ByteArray(1024) { 0x11 })

        val store = FileSystemDeliverableStore(models, FakeFetcher(payload, supportsRange = false))
        val result = store.install(deliverable(), budget)

        assertTrue("expected success, got $result", result is InstallResult.Installed)
        assertEquals(payload.size.toLong(), File((store.state("gguf-q4") as DownloadState.Installed).path).length())
    }

    @Test
    fun `a transfer shorter than the pinned size is a short read, not a bad digest`() = runBlocking {
        val models = folder.newFolder("models")
        val short = deliverable().copy(downloadBytes = payload.size.toLong() + 1)
        val store = FileSystemDeliverableStore(models, FakeFetcher(payload))
        val result = store.install(short, budget)

        assertTrue("expected short read, got $result", result is InstallResult.Failed)
        assertEquals(FailureCode.SHORT_READ, (result as InstallResult.Failed).code)
        assertTrue("a short part stays resumable", File(models, "tmp/gguf-q4.part").exists())
        assertTrue(store.state("gguf-q4") is DownloadState.Failed)
    }

    @Test
    fun `a bad digest quarantines the bytes and reports corrupt`() = runBlocking {
        val models = folder.newFolder("models")
        val store = FileSystemDeliverableStore(models, FakeFetcher(payload, mode = FakeFetcher.Mode.WRONG_BYTES))
        val result = store.install(deliverable(), budget)

        assertTrue("expected checksum failure, got $result", result is InstallResult.Failed)
        assertEquals(FailureCode.CHECKSUM_MISMATCH, (result as InstallResult.Failed).code)
        assertTrue(store.state("gguf-q4") is DownloadState.Corrupt)
        assertEquals("no manifest entry for a bad install", 0, Manifest(File(models, "manifest.tsv")).load().all().size)

        val quarantined = File(models, "quarantine").listFiles().orEmpty()
        assertTrue("expected a quarantine entry", quarantined.isNotEmpty())
        assertTrue(File(quarantined.first(), "reason.txt").readText().contains("actual="))
        assertFalse(File(models, "tmp/gguf-q4.part").exists())
    }

    @Test
    fun `cancel keeps a resumable part and reports cancelled`() = runBlocking {
        val models = folder.newFolder("models")
        val store = FileSystemDeliverableStore(models, FakeFetcher(payload, cancelAfterChunks = 2))
        val result = store.install(deliverable(), budget)

        assertTrue("expected cancellation, got $result", result is InstallResult.Cancelled)
        val part = File(models, "tmp/gguf-q4.part")
        assertTrue("a cancelled transfer must leave something resumable", part.exists() && part.length() > 0)
        assertTrue(store.state("gguf-q4") is DownloadState.Failed)
    }

    @Test
    fun `a lease also refuses a reinstall over the held bytes`() = runBlocking {
        val store = store(FakeFetcher(payload))
        store.install(deliverable(), budget)
        val lease = store.lease("gguf-q4")
        val result = store.install(deliverable(), budget)
        assertTrue(result is InstallResult.Failed)
        assertEquals(FailureCode.STORAGE_UNAVAILABLE, (result as InstallResult.Failed).code)
        lease?.close()
        Unit
    }

    @Test
    fun `a lease blocks delete and gc, and releasing it allows both`() = runBlocking {
        val models = folder.newFolder("models")
        val store = FileSystemDeliverableStore(models, FakeFetcher(payload))
        store.install(deliverable(), budget)

        val lease = store.lease("gguf-q4")
        assertNotNull(lease)
        assertFalse(store.delete("gguf-q4"))
        assertNotNull(store.deleteRefusalReason("gguf-q4"))
        assertEquals(listOf("gguf-q4"), store.gc(keepIds = emptySet()).keptLeased)

        lease?.close()
        assertNull(store.deleteRefusalReason("gguf-q4"))
        assertTrue(store.delete("gguf-q4"))
        assertTrue(store.state("gguf-q4") is DownloadState.Absent)
    }

    @Test
    fun `delete removes the blob and the manifest line`() = runBlocking {
        val models = folder.newFolder("models")
        val store = FileSystemDeliverableStore(models, FakeFetcher(payload))
        val installed = store.install(deliverable(), budget) as InstallResult.Installed
        val blobDir = File(installed.path).parentFile

        assertTrue(store.delete("gguf-q4"))
        assertFalse("blob directory must go with it", blobDir.exists())
        assertFalse(Manifest(File(models, "manifest.tsv")).load().all().any { it.deliverableId == "gguf-q4" })
    }
}
