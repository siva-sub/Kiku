package com.kiku.pipeline.speaker

import com.kiku.core.NameSource
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.SpeakerProfile
import com.kiku.core.Stream
import com.kiku.core.Voiceprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class RoutedVoicesTest {
    private val id = SpeakerId("speaker")
    private val voice = floatArrayOf(1f, 0f)
    private val profile = SpeakerProfile(id, "Min", NameSource.TYPED, enrolledSegments = 3, createdAtMs = 0)
    private val known = KnownSpeaker(profile, Voiceprint(id, voice, 0.0, 3, "cam", 0))
    private val voices = RoutedVoices("cam")

    private fun rival(embedding: FloatArray): KnownSpeaker {
        val rivalId = SpeakerId("other")
        return KnownSpeaker(profile.copy(id = rivalId, displayName = "Jo"),
            known.print.copy(speakerId = rivalId, embedding = embedding))
    }

    @Test
    fun `distinct gallery winners do not erase one another on acoustically similar room turns`() {
        val other = floatArrayOf(0.8f, 0.6f)
        val rival = rival(other)
        val gallery = listOf(known.copy(profile = profile.copy(isOwner = true)), rival)
        val a = voices.route("a", Stream.ME, voice, 3000, 0, 3000, gallery)
        val b = voices.route("b", Stream.ME, other, 3000, 3000, 6000, gallery)
        val a2 = voices.route("a2", Stream.ME, voice, 3000, 6000, 9000, gallery)
        val b2 = voices.route("b2", Stream.ME, other, 3000, 9000, 12000, gallery)
        assertEquals(SpeakerLabel.Local(1), a.label)
        assertEquals(SpeakerLabel.Local(2), b.label)
        assertEquals(SpeakerLabel.You, a2.label)
        assertEquals(mapOf("a" to a.label), a2.earlier)
        assertEquals(SpeakerLabel.Named(rival.person, "Jo"), b2.label)
        assertEquals(mapOf("b" to b.label), b2.earlier)
    }

    @Test
    fun `an uncertain turn stays anonymous without making a confirmed voice start over`() {
        val gallery = listOf(known, rival(floatArrayOf(0f, 1f)))
        val a = voices.route("a", Stream.ME, voice, 3000, 0, 3000, gallery)
        val b = voices.route("b", Stream.ME, voice, 3000, 3000, 6000, gallery)
        val unclear = voices.route("unclear", Stream.ME, floatArrayOf(1f, 1f), 3000, 6000, 9000, gallery)
        val next = voices.route("next", Stream.ME, voice, 1500, 9000, 10500, gallery)
        assertEquals(SpeakerLabel.Named(id, "Min"), b.label)
        assertEquals(a.label, unclear.label)
        assertEquals(false, unclear.offerEligible)
        assertEquals(b.label, next.label)
        assertEquals(emptyMap<String, SpeakerLabel>(), next.earlier)
    }

    @Test
    fun `new competition invalidates a confirmation whose earlier votes no longer clear the gallery`() {
        val a = voices.route("a", Stream.ME, floatArrayOf(1f, 1f), 3000, 0, 3000, listOf(known))
        val b = voices.route("b", Stream.ME, voice, 3000, 3000, 6000, listOf(known))
        assertEquals(SpeakerLabel.Named(id, "Min"), b.label)
        val gallery = listOf(known, rival(floatArrayOf(0f, 1f)))
        val c = voices.route("c", Stream.ME, voice, 3000, 6000, 9000, gallery)
        val d = voices.route("d", Stream.ME, voice, 3000, 9000, 12000, gallery)
        assertEquals(a.label, c.label)
        assertEquals(b.label, d.label)
        assertEquals(mapOf("c" to c.label), d.earlier)
    }

    @Test
    fun `a clear gallery winner cannot bypass a tie with another enrolled track`() {
        val left = floatArrayOf(0.8f, 0.6f)
        val right = floatArrayOf(0.8f, -0.6f)
        val gallery = listOf(known, rival(right))
        voices.route("left", Stream.ME, left, 3000, 0, 3000, gallery)
        voices.route("right", Stream.ME, right, 3000, 3000, 6000, gallery)
        val tie = voices.route("tie", Stream.ME, voice, 3000, 6000, 9000, gallery)
        assertEquals(SpeakerLabel.Unknown, tie.label)
        assertEquals(emptyMap<String, SpeakerLabel>(), tie.earlier)
    }

    @Test
    fun `late echo cannot keep corroborating a confirmed voice`() {
        val gallery = listOf(known)
        val a = voices.route("echo", Stream.ME, voice, 3000, 0, 3000, gallery)
        val b = voices.route("b", Stream.ME, voice, 3000, 3000, 6000, gallery)
        assertEquals(SpeakerLabel.Named(id, "Min"), b.label)
        voices.discard("echo")
        val c = voices.route("c", Stream.ME, voice, 3000, 6000, 9000, gallery)
        val d = voices.route("d", Stream.ME, voice, 3000, 9000, 12000, gallery)
        assertEquals(a.label, c.label)
        assertEquals(mapOf("c" to c.label), d.earlier)
    }

    @Test
    fun `a tie between tracks neither invents a person nor merges the tracks`() {
        val other = floatArrayOf(0f, 1f)
        val a = voices.label(Stream.ME, voice, 3000, 0, 3000, emptyList())
        val b = voices.label(Stream.ME, other, 3000, 3000, 6000, emptyList())
        repeat(3) { i ->
            val start = 6000L + i * 3000
            val tied = voices.route("tie$i", Stream.ME, floatArrayOf(1f, 1f), 3000, start, start + 3000, emptyList())
            assertEquals(SpeakerLabel.Unknown, tied.label)
            assertEquals(false, tied.offerEligible)
        }
        assertEquals(a, voices.label(Stream.ME, voice, 3000, 15000, 18000, emptyList()))
        assertEquals(b, voices.label(Stream.ME, other, 3000, 18000, 21000, emptyList()))
        assertEquals(SpeakerLabel.Local(3),
            voices.label(Stream.ME, floatArrayOf(-1f, 0f), 3000, 21000, 24000, emptyList()))
    }

    @Test
    fun `one voice keeps its history across languages and changing output order, never across streams`() {
        val first = voices.label(Stream.THEM, voice, 3000, 0, 3000, listOf(known))
        assertEquals(SpeakerLabel.Remote(1), first)
        assertEquals(SpeakerLabel.Local(1), voices.label(Stream.ME, voice, 3000, 0, 3000, listOf(known)))
        val other = voices.label(Stream.THEM, floatArrayOf(0f, 1f), 3000, 3100, 6100, listOf(known))
        assertEquals(SpeakerLabel.Remote(2), other)
        val second = voices.label(Stream.THEM, voice, 3000, 3100, 6100, listOf(known))
        assertEquals(SpeakerLabel.Named(id, "Min"), second)
        assertNotEquals(second, voices.label(Stream.THEM, voice, 3000, 3100, 6100, listOf(known)))
    }

    @Test
    fun `unmatched separated turns never reuse an active track number`() {
        assertEquals(SpeakerLabel.Remote(1), voices.anonymous(Stream.THEM))
        assertEquals(SpeakerLabel.Remote(2), voices.label(Stream.THEM, voice, 3000, 0, 3000, listOf(known)))
        assertEquals(SpeakerLabel.Remote(3), voices.anonymous(Stream.THEM))
        assertEquals(SpeakerLabel.Local(1), voices.anonymous(Stream.ME))
    }

    @Test
    fun `owner needs corroboration and cannot own both sides of an overlap`() {
        val owner = known.copy(profile = profile.copy(isOwner = true))
        val gallery = listOf(owner)
        assertEquals(SpeakerLabel.Local(1), voices.label(Stream.ME, voice, 4000, 0, 4000, gallery))
        assertEquals(SpeakerLabel.You, voices.label(Stream.ME, voice, 3000, 4000, 7000, gallery))
        assertEquals(SpeakerLabel.Local(2), voices.label(Stream.ME, voice, 3000, 4000, 7000, gallery))
    }

    @Test
    fun `mismatched or removed voiceprint does not reuse an old name`() {
        val old = known.copy(print = known.print.copy(modelId = "wespeaker"))
        voices.label(Stream.ME, voice, 4000, 0, 4000, listOf(known))
        assertEquals(SpeakerLabel.Local(1), voices.label(Stream.ME, voice, 3000, 5000, 8000, listOf(old)))
        assertEquals(SpeakerLabel.Local(1), voices.label(Stream.ME, voice, 3000, 8000, 11000, emptyList()))
    }

    @Test
    fun `a close runner-up breaks a run instead of contributing to a later name`() {
        val rivalId = SpeakerId("other")
        val rival = KnownSpeaker(profile.copy(id = rivalId, displayName = "Bo"),
            known.print.copy(speakerId = rivalId, embedding = floatArrayOf(0f, 1f)))
        val gallery = listOf(known, rival)
        val anonymous = SpeakerLabel.Remote(1)
        assertEquals(anonymous, voices.label(Stream.THEM, voice, 2000, 0, 2000, gallery))
        assertEquals(anonymous, voices.label(Stream.THEM, floatArrayOf(1f, 1f), 2000, 2000, 4000, gallery))
        assertEquals(anonymous, voices.label(Stream.THEM, voice, 2000, 4000, 6000, gallery))
        assertEquals(SpeakerLabel.Named(id, "Min"), voices.label(Stream.THEM, voice, 4000, 6000, 10000, gallery))
    }

    @Test
    fun `a replaced print cannot inherit the first vote`() {
        val replacement = known.copy(print = known.print.copy(updatedAtMs = 42))
        voices.label(Stream.ME, voice, 3000, 0, 3000, listOf(known))
        assertEquals(SpeakerLabel.Local(1), voices.label(Stream.ME, voice, 3000, 3000, 6000, listOf(replacement)))
    }

    @Test
    fun `owner needs the stricter owner gate for every vote not just the latest`() {
        val owner = known.copy(profile = profile.copy(isOwner = true))
        val gallery = listOf(owner)
        voices.label(Stream.ME, floatArrayOf(0.63f, 0.7766f), 3000, 0, 3000, gallery)
        assertEquals(SpeakerLabel.Local(1), voices.label(Stream.ME, voice, 3000, 3000, 6000, gallery))
    }

    @Test
    fun `only the first confirmed match promotes exact earlier turns including its own maybe`() {
        val first = voices.route("a", Stream.THEM, voice, 1500, 0, 1500, listOf(known))
        val second = voices.route("b", Stream.THEM, voice, 2500, 2000, 4500, listOf(known))
        assertEquals(SpeakerLabel.Remote(1), first.label)
        assertEquals(false, first.offerEligible)
        assertEquals(SpeakerLabel.Maybe(id, "Min"), second.label)
        assertEquals(emptyMap<String, SpeakerLabel>(), second.earlier)
        val third = voices.route("c", Stream.THEM, voice, 2000, 5000, 7000, listOf(known))
        assertEquals(SpeakerLabel.Named(id, "Min"), third.label)
        assertEquals(mapOf("a" to first.label, "b" to second.label), third.earlier)
        val fourth = voices.route("d", Stream.THEM, voice, 3000, 7000, 10000, listOf(known))
        assertEquals(third.label, fourth.label)
        assertEquals(emptyMap<String, SpeakerLabel>(), fourth.earlier)
    }

    @Test
    fun `an overlapping first vote on another stream cannot later be claimed by the same person`() {
        val gallery = listOf(known.copy(profile = profile.copy(isOwner = true)))
        val first = voices.route("mic", Stream.ME, voice, 3000, 0, 3000, gallery)
        voices.route("playback", Stream.THEM, voice, 3000, 0, 3000, gallery)
        val owner = voices.route("mic2", Stream.ME, voice, 3000, 3000, 6000, gallery)
        assertEquals(SpeakerLabel.You, owner.label)
        assertEquals(mapOf("mic" to first.label), owner.earlier)
        val later = voices.route("later", Stream.THEM, voice, 3000, 7000, 10000, gallery)
        assertEquals(SpeakerLabel.Remote(1), later.label)
        assertEquals(emptyMap<String, SpeakerLabel>(), later.earlier)
        assertEquals(false, later.offerEligible)
    }

    @Test
    fun `two simultaneous sources confirm only their own earlier turns even in swapped order`() {
        val other = floatArrayOf(0f, 1f)
        val rivalId = SpeakerId("rival")
        val rival = KnownSpeaker(profile.copy(id = rivalId, displayName = "Jo"),
            known.print.copy(speakerId = rivalId, embedding = other))
        val gallery = listOf(known, rival)
        val a = voices.route("lane0", Stream.THEM, voice, 3000, 0, 3000, gallery)
        val b = voices.route("lane1", Stream.THEM, other, 3000, 0, 3000, gallery)
        val b2 = voices.route("next0", Stream.THEM, other, 3000, 3000, 6000, gallery)
        val a2 = voices.route("next1", Stream.THEM, voice, 3000, 3000, 6000, gallery)
        assertEquals(SpeakerLabel.Named(id, "Min"), a2.label)
        assertEquals(SpeakerLabel.Named(rivalId, "Jo"), b2.label)
        assertEquals(mapOf("lane0" to a.label), a2.earlier)
        assertEquals(mapOf("lane1" to b.label), b2.earlier)
    }

    @Test
    fun `a late echo withdraws its unconfirmed evidence and only unknown tracks are offer eligible`() {
        val gallery = listOf(known)
        voices.route("echo", Stream.ME, voice, 3000, 0, 3000, gallery)
        voices.discard("echo")
        val next = voices.route("mic", Stream.ME, voice, 3000, 3000, 6000, gallery)
        assertEquals(SpeakerLabel.Local(1), next.label)
        assertEquals(emptyMap<String, SpeakerLabel>(), next.earlier)
        assertEquals(false, next.offerEligible)
        val near = voices.route("near", Stream.THEM, floatArrayOf(0.5f, 0.866f), 3000, 0, 3000, gallery)
        assertEquals(false, near.offerEligible)
        val unknown = voices.route("new", Stream.ME, floatArrayOf(0f, 1f), 3000, 6000, 9000, gallery)
        assertEquals(true, unknown.offerEligible)
    }

    @Test
    fun `two votes that only agree through an intermediate voice cannot confirm the cluster`() {
        val gallery = listOf(known)
        voices.route("a", Stream.THEM, voice, 2000, 0, 2000, gallery)
        voices.route("b", Stream.THEM, floatArrayOf(0.72f, 0.69f), 2000, 2000, 4000, gallery)
        val third = voices.route("c", Stream.THEM, floatArrayOf(0.72f, -0.69f), 2000, 4000, 6000, gallery)
        assertEquals(SpeakerLabel.Remote(1), third.label)
        assertEquals(emptyMap<String, SpeakerLabel>(), third.earlier)
    }

    @Test
    fun `a repeat of the same utterance is not corroboration`() {
        val gallery = listOf(known)
        voices.route("same", Stream.THEM, voice, 3000, 0, 3000, gallery)
        val duplicate = voices.route("same", Stream.THEM, voice, 3000, 3000, 6000, gallery)
        assertEquals(SpeakerLabel.Remote(1), duplicate.label)
        assertEquals(emptyMap<String, SpeakerLabel>(), duplicate.earlier)
    }

    @Test
    fun `distinct simultaneous lanes cannot merge into one name on later non-overlapping turns`() {
        val gallery = listOf(known)
        val one = floatArrayOf(0.8f, 0.6f)
        val two = floatArrayOf(0.8f, -0.6f)
        voices.route("a", Stream.THEM, one, 3000, 0, 3000, gallery)
        val b = voices.route("b", Stream.THEM, two, 3000, 0, 3000, gallery)
        val a2 = voices.route("a2", Stream.THEM, one, 3000, 3000, 6000, gallery)
        assertEquals(SpeakerLabel.Named(id, "Min"), a2.label)
        voices.route("b2", Stream.THEM, two, 3000, 6000, 9000, gallery)
        val b3 = voices.route("b3", Stream.THEM, two, 3000, 9000, 12000, gallery)
        assertEquals(b.label, b3.label)
        assertEquals(emptyMap<String, SpeakerLabel>(), b3.earlier)
    }

    @Test
    fun `new competition in the gallery can invalidate an earlier anonymous vote`() {
        val rivalId = SpeakerId("rival")
        val rival = KnownSpeaker(profile.copy(id = rivalId, displayName = "Jo"),
            known.print.copy(speakerId = rivalId, embedding = floatArrayOf(0f, 1f)))
        val gallery = listOf(known, rival)
        voices.route("a", Stream.THEM, floatArrayOf(1f, 1f), 3000, 0, 3000, listOf(known))
        val second = voices.route("b", Stream.THEM, voice, 3000, 3000, 6000, gallery)
        assertEquals(SpeakerLabel.Remote(1), second.label)
        assertEquals(emptyMap<String, SpeakerLabel>(), second.earlier)
        val third = voices.route("c", Stream.THEM, voice, 3000, 6000, 9000, gallery)
        assertEquals(SpeakerLabel.Named(id, "Min"), third.label)
        assertEquals(mapOf("b" to second.label), third.earlier)
    }
}
