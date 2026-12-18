package com.kiku.pipeline.meeting

import com.kiku.core.CleanupStatus
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A transcript-only topic must be evidence of repetition, never a model call (ADR-0016/0027). */
class TitleTopicExtractorTest {

    @Test
    fun `a repeated two-word topic becomes the title`() {
        val topic = TitleTopicExtractor.from(
            transcript(
                "We need the Acme renewal signed.",
                "Acme renewal is the priority this week."
            )
        )
        assertEquals("Acme renewal", topic)
    }

    @Test
    fun `a repeated single topic word is used when no phrase repeats`() {
        val topic = TitleTopicExtractor.from(
            transcript(
                "Pricing is still open.",
                "We should finish pricing before Friday."
            )
        )
        assertEquals("Pricing", topic)
    }

    @Test
    fun `a repeated word is not turned into a stuttering phrase`() {
        val topic = TitleTopicExtractor.from(
            transcript("Pricing pricing pricing.", "Pricing again.")
        )
        assertEquals("Pricing", topic)
    }

    @Test
    fun `a one-off phrase is not evidence of a topic`() {
        assertNull(TitleTopicExtractor.from(transcript("The Acme renewal is signed.")))
    }

    @Test
    fun `a generic format word is never a topic`() {
        assertNull(TitleTopicExtractor.from(transcript("This meeting is a sync.", "The call is a sync.")))
    }

    @Test
    fun `participant names and speaker labels are not topics`() {
        val topic = TitleTopicExtractor.from(
            transcript("Ana: Ana will send it.", "Ana: Ana has it."),
            exclude = setOf("Ana")
        )
        assertNull(topic)
    }

    @Test
    fun `hidden and dropped utterances do not become a topic`() {
        val hidden = phrase("Acme renewal").copy(hiddenByUser = true)
        val dropped = phrase("Acme renewal").copy(droppedReason = "echo")
        val visible = phrase("Pricing pricing")
        val topic = TitleTopicExtractor.from(listOf(hidden, dropped, visible))
        assertEquals("Pricing", topic)
    }

    @Test
    fun `case punctuation and first-seen surface form are preserved`() {
        val topic = TitleTopicExtractor.from(
            transcript("SSO timeline is blocked.", "The SSO timeline needs an owner.")
        )
        assertEquals("SSO timeline", topic)
    }

    private fun transcript(vararg texts: String): List<Utterance> = texts.map(::phrase)

    private fun phrase(text: String): Utterance = Utterance(
        id = "u${text.hashCode()}",
        sessionId = "s1",
        stream = Stream.ME,
        speaker = SpeakerLabel.You,
        text = text,
        cleanupStatus = CleanupStatus.PENDING,
        startMs = 0,
        endMs = 1
    )
}
