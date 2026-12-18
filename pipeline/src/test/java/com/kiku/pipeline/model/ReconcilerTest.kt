package com.kiku.pipeline.model

import com.kiku.core.Deliverable
import com.kiku.core.FitBudget
import com.kiku.core.Licence
import com.kiku.core.SlotName
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The repair half of ADR-0024: an orphan blob is quarantined (not adopted, not deleted), a manifest entry without
 * bytes is reported missing, and a stale `.part` is swept. Run at every start-up, so its cost is visible too.
 */
class ReconcilerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val payload = ByteArray(32 * 1024) { it.toByte() }
    private val sha = FakeFetcher.sha256(payload)
    private val budget = FitBudget(totalMemBytes = 8L * 1024 * 1024 * 1024)

    private fun deliverable() = Deliverable(
        id = "gguf-q4",
        displayName = "Test",
        slot = SlotName.FINAL_ASR,
        pinnedUrl = "https://huggingface.co/e/m/resolve/$sha/p.gguf",
        sha256 = sha,
        downloadBytes = payload.size.toLong(),
        residentBytes = payload.size.toLong(),
        licence = Licence.APACHE_2,
        licenceCheckedOn = "2026-10-25",
        evidence = "unit test"
    )

    @Test
    fun `an unreferenced blob is quarantined rather than adopted or deleted`() {
        val models = folder.newFolder("models")
        val orphan = File(models, "blobs/deadbeef").apply { mkdirs() }
        File(orphan, "payload").writeBytes(ByteArray(16) { 1 })

        // Reconciler directly: the store reconciles in its constructor, so asking it afterwards would observe an
        // already-clean tree and prove nothing.
        val report = reconciler(models).reconcile()

        assertEquals(listOf("deadbeef"), report.quarantined)
        assertFalse("the orphan must not survive as a blob", orphan.exists())
        assertTrue(File(models, "quarantine").listFiles().orEmpty().isNotEmpty())
    }

    @Test
    fun `a manifest entry without bytes is reported missing`() = runBlocking {
        val models = folder.newFolder("models")
        val installing = FileSystemDeliverableStore(models, FakeFetcher(payload))
        val installed = installing.install(deliverable(), budget) as InstallResult.Installed

        File(installed.path).parentFile?.deleteRecursively() // the card was removed, the manifest line survives

        val report = reconciler(models).reconcile()
        assertTrue(report.missing.contains("gguf-q4"))
        val reopened = FileSystemDeliverableStore(models, FakeFetcher(payload))
        assertTrue(reopened.state("gguf-q4") is DownloadState.Corrupt)
    }

    @Test
    fun `a stale part is swept and a fresh one is kept`() {
        val models = folder.newFolder("models")
        val tmp = File(models, "tmp").apply { mkdirs() }
        val stale = File(tmp, "old.part").apply { writeBytes(ByteArray(4)) }
        stale.setLastModified(System.currentTimeMillis() - 25L * 60 * 60 * 1000)
        val fresh = File(tmp, "new.part").apply { writeBytes(ByteArray(4)) }

        val report = reconciler(models).reconcile()

        assertTrue(report.staleTmpDeleted.contains("old.part"))
        assertFalse(stale.exists())
        assertTrue("a young part is an unfinished download, not litter", fresh.exists())
    }

    /** A bare Reconciler over the same layout the store uses, for observing a single pass. */
    private fun reconciler(models: File) = Reconciler(
        root = models,
        blobs = File(models, "blobs"),
        tmp = File(models, "tmp").apply { mkdirs() },
        quarantine = File(models, "quarantine").apply { mkdirs() },
        manifest = Manifest(File(models, "manifest.tsv")).load()
    )

    @Test
    fun `usage reports blobs, tmp, quarantine and free space`() = runBlocking {
        val models = folder.newFolder("models")
        val store = FileSystemDeliverableStore(models, FakeFetcher(payload))
        store.install(deliverable(), budget)
        File(models, "quarantine/junk").mkdirs()
        File(models, "quarantine/junk/payload").writeBytes(ByteArray(8))

        val usage = store.usage()
        assertTrue(usage.blobsBytes >= payload.size)
        assertTrue(usage.quarantinedBytes > 0)
        assertEquals(1, usage.installed)
        assertTrue(usage.freeBytes > 0)
    }
}
