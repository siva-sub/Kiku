package com.kiku.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The invariants behind ADR-0026 and ADR-0027: a claim must know its side, a bullet must cite something unless it
 * says it is inferred, and a title is never blank.
 */
class NoteAndPerspectiveTest {

    private val ana = SpeakerId("ana")

    @Test
    fun `addressed-to-me requires the flag`() {
        assertThrows(IllegalArgumentException::class.java) {
            ClaimContext(perspective = Perspective.ADDRESSED_TO_ME)
        }
        val ok = ClaimContext(perspective = Perspective.ADDRESSED_TO_ME, addressedToOwner = true)
        assertEquals(Perspective.ADDRESSED_TO_ME, ok.perspective)
    }

    @Test
    fun `a factual bullet must cite an utterance`() {
        assertThrows(IllegalArgumentException::class.java) {
            NoteBullet(text = "Ana will confirm SSO", citations = emptyList(), kind = BulletKind.ACTION)
        }
        val cited = NoteBullet(
            text = "Ana will confirm SSO",
            citations = listOf(Citation("utt-19", 19_000)),
            kind = BulletKind.ACTION,
            assignee = ana
        )
        assertEquals(ana, cited.assignee)
    }

    @Test
    fun `an inferred bullet may have no citation, and says so by kind`() {
        val inferred = NoteBullet(text = "Likely a procurement blocker", citations = emptyList(), kind = BulletKind.INFERRED)
        assertEquals(BulletKind.INFERRED, inferred.kind)
    }

    @Test
    fun `a speaker id cannot be blank`() {
        assertThrows(IllegalArgumentException::class.java) { SpeakerId("  ") }
    }

    @Test
    fun `a derived title is never blank and carries its provenance`() {
        val title = DerivedTitle("Acme renewal", TitleSource.CALENDAR)
        assertEquals(TitleSource.CALENDAR, title.source)
        assertThrows(IllegalArgumentException::class.java) { DerivedTitle("   ", TitleSource.FALLBACK) }
    }

    @Test
    fun `a voiceprint compares by content, not identity`() {
        val a = Voiceprint(ana, floatArrayOf(1f, 0f, 0f), 0.02, 5, "wespeaker", 0L)
        val b = Voiceprint(ana, floatArrayOf(1f, 0f, 0f), 0.02, 5, "wespeaker", 0L)
        assertEquals(a, b)
        assertTrue(a.hashCode() == b.hashCode())
    }

    @Test
    fun `cluster labels keep the openoats mapping`() {
        assertEquals(SpeakerLabel.Them, SpeakerLabel.forCluster(0))
        assertEquals(SpeakerLabel.Remote(2), SpeakerLabel.forCluster(1))
        assertEquals("Speaker 2", SpeakerLabel.Remote(2).display)
    }

    @Test
    fun `a named speaker's key is identity while the legacy display key stays sanitised`() {
        val named = SpeakerLabel.Named(ana, "Ana: [Acme]*")
        val renamed = named.copy(name = "Alex")
        assertEquals("person:${ana.value}", named.storageKey)
        assertEquals(named.storageKey, renamed.storageKey)
        assertEquals("Ana Acme", named.legacyStorageKey)
        assertEquals("Ana: [Acme]*", named.display)
    }
}
