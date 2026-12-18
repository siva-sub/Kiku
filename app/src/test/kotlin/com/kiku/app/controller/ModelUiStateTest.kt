package com.kiku.app.controller

import com.kiku.pipeline.model.FailureCode
import com.kiku.pipeline.model.PackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelUiStateTest {

    @Test
    fun absentPackIsNotDownloaded() {
        assertEquals(ModelUiState.NotDownloaded, ModelUiState.from(PackState.Absent))
        assertEquals("Not downloaded", ModelUiState.NotDownloaded.summary())
    }

    @Test
    fun downloadNamesTheRealByteCounter() {
        val state = ModelUiState.from(
            PackState.Downloading(
                packId = "p1",
                artifactId = "a1",
                fileIndex = 2,
                fileCount = 3,
                bytes = 212_000_000,
                totalBytes = 453_000_000,
                bytesPerSecond = 1_000_000,
                resumable = true
            )
        )
        assertTrue(state is ModelUiState.Downloading)
        assertEquals(212_000_000L, (state as ModelUiState.Downloading).bytes)
        assertEquals("Downloading 2 of 3 · 212000000 of 453000000 bytes", state.summary())
        assertEquals(212.0 / 453.0, state.progressFraction ?: 0.0, 0.0001)
    }

    @Test
    fun installedPackIsDigestCheckedNotJustPresent() {
        val state = ModelUiState.from(PackState.Installed("p1", 453_000_000))
        assertEquals(ModelUiState.Installed(453_000_000), state)
        assertEquals("Downloaded and digest-checked", state.summary())
        assertNull(state.progressFraction)
    }

    @Test
    fun failureKeepsItsCodeAndRetryability() {
        val retryable = ModelUiState.from(PackState.Failed(FailureCode.OUT_OF_SPACE, "needs space", true))
        assertEquals(ModelUiState.Failed("out_of_space", true), retryable)
        assertTrue(retryable.canRetry)
        assertTrue(retryable.summary().contains("out_of_space"))

        val permanent = ModelUiState.from(PackState.Failed(FailureCode.DOES_NOT_FIT, "too large", false))
        assertFalse(permanent.canRetry)
    }

    @Test
    fun corruptPackSaysItIsQuarantined() {
        val state = ModelUiState.from(PackState.Corrupt("a1", "expected", null, "/tmp/q"))
        assertEquals(ModelUiState.Corrupt("a1", quarantined = true), state)
        assertTrue(state.summary().contains("quarantined"))
    }

    @Test
    fun partialPackCountsMissingFiles() {
        val state = ModelUiState.from(PackState.Partial(listOf("a1", "a2"), listOf("a3")))
        assertEquals(ModelUiState.Partial(missingCount = 2, installedCount = 1), state)
        assertEquals("Incomplete: 2 of 3 files missing", state.summary())
    }
}
