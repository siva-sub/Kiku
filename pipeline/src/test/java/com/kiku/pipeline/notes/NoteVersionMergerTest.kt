package com.kiku.pipeline.notes

import com.kiku.core.BulletKind
import com.kiku.core.Citation
import com.kiku.core.NoteBullet
import com.kiku.core.NoteVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** ADR-0027: regeneration never quietly reverts a bullet the reader edited. */
class NoteVersionMergerTest {

    private val edited = NoteBullet(
        text = "My words",
        citations = listOf(Citation("u1", 1_000)),
        kind = BulletKind.FACT,
        edited = true
    )

    @Test
    fun `an edited bullet missing from the fresh version is preserved`() {
        val previous = NoteVersion("generic", 1, "mlkit", listOf(edited))
        val fresh = NoteVersion("generic", 2, "local:qwen", listOf(freshBullet("Model words")))
        val merged = NoteVersionMerger.merge(previous, fresh)

        assertTrue(merged.bullets.any { it.text == "My words" && it.edited })
        assertTrue(merged.bullets.any { it.text == "Model words" })
    }

    @Test
    fun `an edited bullet replaces the fresh bullet with the same words`() {
        val previous = NoteVersion("generic", 1, "mlkit", listOf(edited))
        val fresh = NoteVersion("generic", 2, "local:qwen", listOf(freshBullet("my words")))
        val merged = NoteVersionMerger.merge(previous, fresh)

        assertEquals(1, merged.bullets.size)
        assertEquals("My words", merged.bullets.single().text)
        assertTrue(merged.bullets.single().edited)
    }

    @Test
    fun `sections reattach an edited bullet the model dropped`() {
        val previous = NoteVersion("generic", 1, "mlkit", listOf(edited))
        val fresh = listOf(NoteSectionResult("Summary", BulletKind.FACT, listOf(freshBullet("Model words"))))
        val merged = NoteVersionMerger.mergeSections(previous, fresh)

        assertTrue(merged.single().bullets.any { it.text == "My words" })
        assertEquals("Model words", merged.single().bullets.first().text)
    }

    @Test
    fun `changing templates keeps edited decisions even when the new template has no decisions section`() {
        val decision = edited.copy(kind = BulletKind.DECISION)
        val previous = NoteVersion("generic", 1, "local", listOf(decision))
        val fresh = listOf(NoteSectionResult("Summary", BulletKind.FACT, listOf(freshBullet("Other"))))
        val merged = NoteVersionMerger.mergeSections(previous, fresh)
        assertEquals(listOf(decision), merged.single { it.kind == BulletKind.DECISION }.bullets)
    }

    @Test
    fun `edited bullets match their original section before another section of the same kind`() {
        val previous = NoteVersion("incident", 1, "local", listOf(edited))
        val fresh = listOf(
            NoteSectionResult("Summary", BulletKind.FACT, listOf(freshBullet("Other"))),
            NoteSectionResult("Impact", BulletKind.FACT, listOf(freshBullet("my words")))
        )
        val merged = NoteVersionMerger.mergeSections(previous, fresh)
        assertEquals(listOf(edited), merged.flatMap { it.bullets }.filter { it.edited })
        assertEquals(edited, merged.last().bullets.single())
    }

    private fun freshBullet(text: String) = NoteBullet(
        text = text,
        citations = listOf(Citation("u1", 1_000)),
        kind = BulletKind.FACT
    )
}
