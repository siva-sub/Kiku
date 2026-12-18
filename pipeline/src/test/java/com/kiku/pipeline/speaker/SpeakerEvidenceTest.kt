package com.kiku.pipeline.speaker

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeakerEvidenceTest {

    @Test
    fun `a minute of speech is enough to name`() {
        assertEquals(
            SpeakerEvidence.Confidence.NAMING,
            SpeakerEvidence.confidence(speechMs = 60_000, segments = 5)
        )
    }

    @Test
    fun `six seconds is the naming line`() {
        assertEquals(SpeakerEvidence.Confidence.ASKING, SpeakerEvidence.confidence(5_999, 3))
        assertEquals(SpeakerEvidence.Confidence.NAMING, SpeakerEvidence.confidence(6_000, 3))
    }

    @Test
    fun `one segment cannot name however long it is`() {
        assertEquals(
            SpeakerEvidence.Confidence.INSUFFICIENT,
            SpeakerEvidence.confidence(120_000, 1)
        )
    }

    @Test
    fun `a short backchannel is never named or offered`() {
        assertEquals(SpeakerEvidence.Confidence.INSUFFICIENT, SpeakerEvidence.confidence(1_900, 4))
    }
}
