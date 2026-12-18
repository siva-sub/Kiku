package com.kiku.pipeline.speaker

import com.kiku.core.SpeakerId
import com.kiku.core.Voiceprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Owner resolution (ADR-0026). Two thresholds with a band between them, because calling someone else `You`
 * corrupts every note and every suggestion's perspective, while asking `You?` merely asks a question.
 */
class OwnerAnchorTest {

    private val ownerPrint = Voiceprint(
        speakerId = SpeakerId("owner"),
        embedding = floatArrayOf(1f, 0f, 0f, 0f),
        spread = 0.02,
        segmentCount = 5,
        modelId = "wespeaker-resnet34-fp16",
        updatedAtMs = 0L
    )

    private val anchor = VoiceprintOwnerAnchor(ownerPrint)

    @Test
    fun `a matching voice is the owner`() {
        val match = anchor.match(floatArrayOf(0.99f, 0.02f, 0f, 0f))
        assertTrue("expected Owner, got $match", match is OwnerMatch.Owner)
    }

    @Test
    fun `a clearly different voice is not the owner`() {
        val match = anchor.match(floatArrayOf(0f, 1f, 0f, 0f))
        assertTrue("expected NotOwner, got $match", match is OwnerMatch.NotOwner)
    }

    @Test
    fun `a voice in the band is uncertain rather than guessed`() {
        val match = anchor.match(floatArrayOf(0.55f, 0.84f, 0f, 0f)) // cosine ≈ 0.55 → inside [0.46, 0.64)
        assertTrue("expected Uncertain, got $match", match is OwnerMatch.Uncertain)
    }

    @Test
    fun `without enrolment every segment is uncertain and the caller must fall back`() {
        val unenrolled = VoiceprintOwnerAnchor(null)
        assertFalse(unenrolled.isEnrolled)
        assertTrue(unenrolled.match(floatArrayOf(1f, 0f)) is OwnerMatch.Uncertain)
    }

    @Test
    fun `coverage asks for mic diarization only when someone else actually talks`() {
        val mostlyOwner = VoiceprintOwnerAnchor(null).coverage(
            listOf(
                30_000L to OwnerMatch.Owner(0.9),
                5_000L to OwnerMatch.Uncertain(0.5)
            )
        )
        assertFalse("one uncertain blip is not a second speaker", mostlyOwner.needsMicDiarization())

        val tableMeeting = VoiceprintOwnerAnchor(null).coverage(
            listOf(
                30_000L to OwnerMatch.Owner(0.9),
                20_000L to OwnerMatch.NotOwner(0.2)
            )
        )
        assertTrue("40% other speech means the mic holds a room", tableMeeting.needsMicDiarization())
        assertEquals(50_000L, tableMeeting.totalMs)
    }

    @Test
    fun `too little speech never triggers diarization`() {
        val short = VoiceprintOwnerAnchor(null).coverage(
            listOf(
                2_000L to OwnerMatch.Owner(0.9),
                3_000L to OwnerMatch.NotOwner(0.2)
            )
        )
        assertFalse(short.needsMicDiarization())
    }
}
