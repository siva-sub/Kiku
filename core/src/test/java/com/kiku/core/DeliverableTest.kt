package com.kiku.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The invariants that make a catalogue entry trustworthy (ADR-0005, ADR-0024): two distinct sizes, a real digest,
 * a pinned revision, and a fit budget that reads the resident number rather than the download number.
 */
class DeliverableTest {

    private val sha = "f0f8716982d27cb4ce695e3934018b1342d9d3d6fdb6ef1f1658fe8bad50b4fc"

    private fun deliverable(
        downloadBytes: Long = 453_000_000,
        residentBytes: Long = 650_000_000,
        pinnedUrl: String = "https://huggingface.co/e/m/resolve/$sha/model.tar.bz2",
        sha256: String = sha
    ) = Deliverable(
        id = "nemotron-3.5-int8",
        displayName = "Nemotron 3.5 ASR Streaming 0.6B int8",
        slot = SlotName.LIVE_ASR,
        pinnedUrl = pinnedUrl,
        sha256 = sha256,
        downloadBytes = downloadBytes,
        residentBytes = residentBytes,
        licence = Licence.OPENMDW_1_1,
        licenceCheckedOn = "2026-10-25",
        evidence = "docs/research/on-device-models.md"
    )

    @Test
    fun `the fit budget reads resident bytes, not the archive size`() {
        // 8 GB phone: 60% of RAM is 4.8 GB, minus 800 MB overhead ≈ 4.0 GB available.
        val budget = FitBudget(totalMemBytes = 8L * 1024 * 1024 * 1024)
        val entry = deliverable()

        assertTrue("650 MB resident fits", budget.fits(entry))
        assertTrue("the reason must be null when it fits", budget.reasonIfNotFits(entry) == null)
        assertTrue("resident is larger than the archive, which is the whole point", entry.residentBytes > entry.downloadBytes)
    }

    @Test
    fun `a deliverable whose resident size does not fit is refused with a reason`() {
        val tinyPhone = FitBudget(totalMemBytes = 4L * 1024 * 1024 * 1024) // 4 GB: 2.4 GB − 800 MB
        val big = deliverable(downloadBytes = 1_800_000_000, residentBytes = 2_000_000_000)

        assertFalse(tinyPhone.fits(big))
        assertTrue(tinyPhone.reasonIfNotFits(big)!!.contains("needs about"))
    }

    @Test
    fun `an unpinned URL is rejected outright`() {
        val exception = assertThrows(IllegalArgumentException::class.java) {
            deliverable(pinnedUrl = "https://huggingface.co/e/m/resolve/main/model.bin")
        }
        assertTrue(exception.message!!.contains("/resolve/main/"))
    }

    @Test
    fun `a malformed digest is rejected outright`() {
        assertThrows(IllegalArgumentException::class.java) { deliverable(sha256 = "deadbeef") }
        assertThrows(IllegalArgumentException::class.java) { deliverable(sha256 = sha.uppercase()) }
    }

    @Test
    fun `a placeholder size is rejected outright`() {
        assertThrows(IllegalArgumentException::class.java) { deliverable(downloadBytes = 0) }
        assertThrows(IllegalArgumentException::class.java) { deliverable(residentBytes = 0) }
    }

    @Test
    fun `speed label follows the resident size`() {
        assertEquals(SpeedLabel.FAST, deliverable(residentBytes = 900_000_000).speedLabel)
        assertEquals(SpeedLabel.MEDIUM, deliverable(residentBytes = 2_500_000_000).speedLabel)
        assertEquals(SpeedLabel.SLOW, deliverable(residentBytes = 4_000_000_000).speedLabel)
    }

    @Test
    fun `a dated Moonshine CDN directory is an immutable pin`() {
        val cdn = deliverable(
            pinnedUrl = "https://download.moonshine.ai/model/x/quantized_26_08_21/model.ort"
        )
        assertEquals("model.ort", cdn.pinnedUrl.substringAfterLast('/'))
    }
}
