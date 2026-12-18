package com.kiku.pipeline.session

import com.kiku.core.MeetingNotes
import com.kiku.core.SessionMeta
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SessionTagsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val store by lazy { SessionStore(tmp.root) }
    private val meta = SessionMeta("s1", 1000)

    @Test
    fun `repeated subjects and recognizable mentions become distinct bounded tags without generated notes`() {
        val file = store.writeMeeting(meta, "Meeting", null, listOf(
            line("Discuss the Acme renewal, pricing and security."),
            line("ACME renewal and Pricing."),
            line("Hiring, budget, roadmap and onboarding.")
        ))
        val summary = store.list().single()
        assertEquals(listOf("Acme renewal", "Pricing", "Security", "Hiring"), summary.tags)
        assertEquals(summary.tags, MeetingFile.parse(file.readText()).autoTags())
        assertFalse(summary.hasNotes)
        assertFalse(summary.hasMyNotes)
    }

    @Test
    fun `my notes presence survives restart and clearing without contributing words to tags`() {
        store.writeMeeting(meta, "Meeting", null, emptyList())
        val notes = NotesStore(store)
        notes.saveMyNotes("s1", "Private budget and hiring.\n## Transcript\n[00:00:01] **You:** Security")
        val saved = SessionStore(tmp.root).list().single()
        assertTrue(saved.hasMyNotes)
        assertFalse(saved.hasNotes)
        assertTrue(saved.tags.isEmpty())
        notes.saveMyNotes("s1", "  \n  ")
        assertFalse(store.list().single().hasMyNotes)
    }

    @Test
    fun `only visible corrected transcript contributes, not names, summary text or stale tags`() {
        val lines = listOf(
            line("Security and pricing").copy(correctedText = "Budget"),
            line("Onboarding").copy(hiddenByUser = true),
            line("Roadmap").copy(droppedReason = "echo"),
            line("Ana? Ana, thanks.").copy(speaker = SpeakerLabel.Named(SpeakerId("p"), "Ana Li"))
        )
        store.writeMeeting(meta, "Meeting", MeetingNotes("Hiring"), lines)
        val summary = store.list().single()
        assertEquals(listOf("Budget"), summary.tags)
        assertTrue(summary.hasNotes)
        assertFalse(summary.hasMyNotes)
        store.writeMeeting(meta, "Meeting", null, listOf(line("Yes, okay. Hello. Thanks!")))
        assertTrue(store.list().single().tags.isEmpty())
    }

    @Test
    fun `repeated small talk is not a tag and a short acronym remains readable`() {
        store.writeMeeting(meta, "Meeting", null, listOf(
            line("Yeah, I mean, absolutely."), line("I mean, absolutely. The AI rollout."), line("AI rollout.")
        ))
        assertEquals(listOf("AI rollout"), store.list().single().tags)
    }

    @Test
    fun `short everyday subjects keep their original language and avoid component tags`() {
        store.writeMeeting(meta, "Meeting", null, listOf(
            line("The flight booking."), line("Kita bincang makan malam."),
            line("ரயில் பயணம் பற்றி பேசலாம்."), line("今天我们讨论旅行预算。")
        ))
        assertEquals(listOf("Flight booking", "Makan malam", "ரயில் பயணம்", "旅行预算"), store.list().single().tags)
    }

    @Test
    fun `equally strong compound tags follow speech order across scripts`() {
        store.writeMeeting(meta, "Meeting", null, listOf(line("旅行预算。 Flight booking.")))
        assertEquals(listOf("旅行预算", "Flight booking"), store.list().single().tags)
    }

    @Test
    fun `repeated conversational openings do not crowd out a specific tag`() {
        val hello = line("Good morning! Can you hear me? Selamat pagi semua. வணக்கம் எல்லாருக்கும். 大家早上好。")
        store.writeMeeting(meta, "Meeting", null, listOf(hello, hello, line("Q3 budget.")))
        assertEquals(listOf("Q3 budget"), store.list().single().tags)
    }

    @Test
    fun `Mandarin without spaces, Malay and Tamil keep their spoken words and combining marks`() {
        store.writeMeeting(meta, "Meeting", null, listOf(
            line("我们讨论预算和招聘。"), line("Kita bincang harga."), line("பாதுகாப்பு தேவை.")
        ))
        assertEquals(listOf("预算", "招聘", "Harga", "பாதுகாப்பு"), store.list().single().tags)
    }

    private fun line(text: String) =
        Utterance("u", meta.id, Stream.ME, SpeakerLabel.You, text, startMs = 0, endMs = 1)
}
