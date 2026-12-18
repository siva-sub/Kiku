package com.kiku.app.models

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.core.SlotName
import com.kiku.pipeline.model.KikuCatalogue
import com.kiku.pipeline.model.PackInstallResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The app-facing catalogue projection: rows, defaults and lease refusal without downloading a model. */
@RunWith(AndroidJUnit4::class)
class AndroidModelRepositoryTest {

    private val repository = AndroidModelRepository(
        InstrumentationRegistry.getInstrumentation().targetContext
    )

    @After
    fun close() = repository.close()

    @Test
    fun rowsExposeTheCatalogueAndItsDefaults() {
        val rows = repository.rows.value
        assertEquals(KikuCatalogue.packs.map { it.pack.id }, rows.map { it.pack.id })
        val gated = rows.single { it.pack.id == "live-voxnexus-en-zh-int8" }
        assertTrue(!gated.defaultForSlot && gated.pack.experimental)
        assertEquals(1, rows.count { it.defaultForSlot && it.pack.slot == SlotName.LIVE_ASR })
        assertEquals(
            "live-fastconformer-ctc-en-80ms-int8",
            repository.defaultPack(SlotName.LIVE_ASR)?.id
        )
        assertEquals(
            "final-parakeet-tdt-0.6b-v3-int8",
            repository.defaultPack(SlotName.FINAL_ASR)?.id
        )
        assertEquals(
            "dictation-speakoflow-mini-0.8b-q4",
            repository.defaultPack(SlotName.DICTATION)?.id
        )
        val notes = rows.single { it.pack.slot == SlotName.NOTES && it.defaultForSlot }
        assertEquals("notes-qwen3.5-0.8b-q4", notes.pack.id)
        assertTrue(notes.residentBasis.contains("measured"))
        assertEquals(1_109_000_000L, notes.pack.residentBytes)
    }

    @Test
    fun aRegularInstallCannotFetchTheGatedPack() = runBlocking {
        assertTrue(repository.installNow("live-voxnexus-en-zh-int8") is PackInstallResult.Failed)
    }

    @Test(expected = IllegalArgumentException::class)
    fun anOrdinaryPackCannotReceiveCredentials() {
        repository.install(requireNotNull(repository.defaultPack(SlotName.VAD)).id, readToken = "hf_fixture")
    }

    @Test
    fun aSlotWithNoPackCannotBeLeased() {
        assertNull(repository.leaseForSlot(SlotName.MULTILINGUAL_ASR))
    }

    @Test
    fun theMultilingualSlotStillShipsNothing() {
        assertEquals(null, repository.defaultPack(SlotName.MULTILINGUAL_ASR))
        assertTrue(repository.packs().none { it.slot == SlotName.MULTILINGUAL_ASR })
    }

    @Test
    fun everyRowHasItsLicenceAndAttribution() {
        val hubPin = Regex("https://huggingface[.]co/[^/]+/[^/]+/resolve/[0-9a-f]{40}/.+")
        val moonshinePin = Regex(
            "https://download[.]moonshine[.]ai/model/(medium-streaming-en/quantized_[0-9_]+|diarization-community1)/.+"
        )
        repository.rows.value.forEach { row ->
            row.pack.artifacts.forEach { artifact ->
                assertNotNull(artifact.deliverable.licence)
                assertTrue(artifact.deliverable.credit.isNotBlank())
                val url = artifact.deliverable.pinnedUrl
                assertTrue(hubPin.matches(url) || moonshinePin.matches(url))
            }
        }
    }
}
