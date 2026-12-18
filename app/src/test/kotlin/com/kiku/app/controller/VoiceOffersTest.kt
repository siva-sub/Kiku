package com.kiku.app.controller

import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceOffersTest {
    private val offers = VoiceOffers()
    private val speaker = SpeakerLabel.Local(1)
    private val turns = (0..2).map { i ->
        Utterance("$i", "s", Stream.ME, speaker, "example", startMs = i * 5000L, endMs = i * 5000L + 4000)
    }

    private fun observe(index: Int, vector: FloatArray = floatArrayOf(1f, 0f), ms: Long = 3100L) {
        val line = turns[index]
        offers.observe(speaker, "cam", vector, line.startMs, line.endMs, ms)
    }

    @Test fun reviewRequiresVisibleIndependentEvidenceAndExpiresAfterLeaving() {
        offers.begin("s")
        observe(0); observe(1)
        val hint = offers.finish("s", turns).single()
        assertEquals(2, hint.count)
        assertEquals(6200L, hint.speechMs)
        assertNull(offers.take(hint, turns.map { it.copy(sessionId = "other") }))
        offers.clear()
        assertNull(offers.take(hint, turns))
    }

    @Test fun skipShortAmbiguousRelabeledHiddenAndEchoedEvidence() {
        val variants = listOf(turns[0].copy(hiddenByUser = true), turns[0].copy(speaker = SpeakerLabel.You),
            turns[0].copy(droppedReason = "echo"), turns[0].copy(speaker = SpeakerLabel.Overlap))
        for (first in variants) {
            offers.begin("s")
            observe(0); observe(1)
            assertTrue(offers.finish("s", listOf(first, turns[1])).isEmpty())
        }
        offers.begin("s")
        observe(0); observe(0); observe(1, ms = 1600)
        assertTrue(offers.finish("s", turns).isEmpty())
        offers.begin("s")
        observe(0); observe(1, floatArrayOf(0f, 1f))
        assertTrue(offers.finish("s", turns).isEmpty())
    }

    @Test fun noOfferFromTwoCapturesOfTheSameTurn() {
        offers.begin("s")
        observe(0); observe(0)
        assertTrue(offers.finish("s", turns).isEmpty())
    }

    @Test fun revisedBoundariesAndReplayedHintsCannotAuthorizeNewVoiceData() {
        offers.begin("s")
        observe(0); observe(1)
        val hint = offers.finish("s", turns).single()
        assertNull(offers.take(hint, turns.map { it.copy(startMs = it.startMs + 50) }))
        offers.begin("s")
        observe(0); observe(1)
        val fresh = offers.finish("s", turns).single()
        assertNull(offers.take(hint, turns))
        assertEquals("cam", offers.take(fresh, turns)?.modelId)
    }

    @Test fun savingRequiresExactlyOneExplicitClaimAndCurrentLabels() {
        offers.begin("s")
        observe(0); observe(1)
        val hint = offers.finish("s", turns).single()
        assertEquals("cam", offers.take(hint, turns)?.modelId)
        assertNull(offers.take(hint, turns))
        offers.begin("s")
        observe(0); observe(1)
        val stale = offers.finish("s", turns).single()
        assertNull(offers.take(stale, turns.drop(1)))
    }
}
