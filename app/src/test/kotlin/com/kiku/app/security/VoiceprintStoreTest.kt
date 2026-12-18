package com.kiku.app.security

import com.kiku.core.NameSource
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerProfile
import com.kiku.core.Voiceprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Enrolment stores encrypted biometrics; deletion reports the exact segments it removed. */
class VoiceprintStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun store(root: File = folder.newFolder("voices")) = VoiceprintStore(root, XorAead())

    private val ana = SpeakerProfile(
        id = SpeakerId("ana"),
        displayName = "Ana",
        nameSource = NameSource.TYPED,
        enrolledSegments = 3,
        createdAtMs = 100L
    )
    private val anaPrint = Voiceprint(ana.id, floatArrayOf(0.1f, 0.9f), 0.02, 3, "wespeaker", 200L)

    @Test
    fun `stores and loads a profile with its encrypted voiceprint`() {
        val store = store()
        assertEquals(EnrolmentCounts(3, 1), store.upsert(ana, anaPrint))
        val loaded = store.load(ana.id)
        assertNotNull(loaded)
        assertEquals("Ana", loaded?.profile?.displayName)
        assertTrue(loaded?.print?.embedding?.contentEquals(anaPrint.embedding) == true)
        assertEquals(1, store.all().size)
    }

    @Test
    fun `owner status survives the encrypted round trip`() {
        val store = store()
        val owner = ana.copy(isOwner = true)
        store.upsert(owner, anaPrint)
        assertTrue(store.load(ana.id)?.profile?.isOwner == true)
    }

    @Test
    fun `explicit replacement preserves owner metadata and identity even when names collide`() {
        val store = store()
        val owner = ana.copy(isOwner = true, tags = setOf("Acme"), contactId = 123L)
        val other = ana.copy(id = SpeakerId("other"))
        store.upsert(owner, anaPrint)
        store.upsert(other, anaPrint.copy(speakerId = other.id))
        val replacement = anaPrint.copy(embedding = floatArrayOf(0.3f, 0.8f), segmentCount = 6, updatedAtMs = 300L)
        store.replaceVoiceprint(replacement)
        assertEquals(owner.copy(enrolledSegments = 6), store.load(ana.id)?.profile)
        assertEquals(replacement, store.load(ana.id)?.print)
        assertEquals(other, store.load(other.id)?.profile)
        assertEquals(2, store.all().size)
    }

    @Test
    fun `replacement cannot resurrect a deleted profile or overwrite a different voice`() {
        val store = store()
        store.upsert(ana, anaPrint)
        val wrongVoice = anaPrint.copy(embedding = floatArrayOf(1f, 0f))
        assertThrows(IllegalArgumentException::class.java) { store.replaceVoiceprint(wrongVoice) }
        assertThrows(IllegalArgumentException::class.java) {
            store.replaceVoiceprint(anaPrint.copy(segmentCount = 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.replaceVoiceprint(anaPrint.copy(embedding = floatArrayOf(Float.NaN, 1f)))
        }
        assertEquals(anaPrint, store.load(ana.id)?.print)
        store.delete(ana.id)
        assertThrows(IllegalArgumentException::class.java) { store.replaceVoiceprint(anaPrint) }
        assertNull(store.load(ana.id))
    }

    @Test
    fun `encryption failure during re-enrolment keeps the previous owner and voiceprint`() {
        val root = folder.newFolder("voices")
        val store = store(root)
        val owner = ana.copy(isOwner = true)
        store.upsert(owner, anaPrint)
        val locked = object : Aead by XorAead() {
            override fun seal(plaintext: ByteArray, aad: ByteArray): ByteArray = error("Key unavailable")
        }
        val fresh = anaPrint.copy(embedding = floatArrayOf(0.2f, 0.8f))
        assertThrows(IllegalStateException::class.java) { VoiceprintStore(root, locked).replaceVoiceprint(fresh) }
        assertEquals(anaPrint, store.load(ana.id)?.print)
        assertEquals(owner, store.load(ana.id)?.profile)
    }

    @Test
    fun `a fresh enrolment in another model space replaces the old print without comparing or mixing vectors`() {
        val store = store()
        store.upsert(ana, anaPrint)
        val fresh = anaPrint.copy(modelId = "current-speaker-model", embedding = floatArrayOf(1f, 0f, 0f))
        store.replaceVoiceprint(fresh)
        assertEquals(fresh, store.load(ana.id)?.print)
    }

    @Test
    fun `a version 1 record reads as non-owner without guessing`() {
        val root = folder.newFolder("voices")
        val aead = XorAead()
        val legacy = legacyV1(ana, anaPrint)
        EncryptedFileStore(root, aead, "voiceprint").write("ana", legacy)
        val loaded = VoiceprintStore(root, aead).load(ana.id)
        assertNotNull(loaded)
        assertFalse(loaded?.profile?.isOwner == true)
    }

    @Test
    fun `the raw file contains neither the name nor the embedding`() {
        val root = folder.newFolder("voices")
        val store = VoiceprintStore(root, XorAead())
        store.upsert(ana, anaPrint)
        val text = File(root, "ana.bin").readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(text.contains("Ana"))
        assertFalse(text.contains("wespeaker"))
    }

    @Test
    fun `deleting a person reports profiles, voiceprints and segments`() {
        val store = store()
        store.upsert(ana, anaPrint)
        assertEquals(DeletionCounts(1, 1, 3), store.delete(ana.id))
        assertNull(store.load(ana.id))
        assertEquals(DeletionCounts(0, 0, 0), store.delete(ana.id))
    }

    @Test
    fun `delete all aggregates every person`() {
        val store = store()
        val ben = ana.copy(id = SpeakerId("ben"), displayName = "Ben")
        store.upsert(ana, anaPrint)
        store.upsert(ben, Voiceprint(ben.id, floatArrayOf(0.2f), 0.01, 2, "wespeaker", 300L))
        assertEquals(DeletionCounts(2, 2, 5), store.deleteAll())
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun `a tampered voiceprint is an integrity failure, not a match`() {
        val root = folder.newFolder("voices")
        val store = VoiceprintStore(root, XorAead())
        store.upsert(ana, anaPrint)
        val file = File(root, "ana.bin")
        val bytes = file.readBytes()
        bytes[bytes.size - 1] = (bytes.last().toInt() xor 0x01).toByte()
        file.writeBytes(bytes)
        try {
            store.load(ana.id)
            throw AssertionError("expected an integrity failure")
        } catch (expected: SecretIntegrityException) {
            assertTrue(expected.message.orEmpty().contains("voiceprint"))
        }
    }

    @Test
    fun `profile and print must be the same person`() {
        val store = store()
        val other = anaPrint.copy(speakerId = SpeakerId("ben"))
        try {
            store.upsert(ana, other)
            throw AssertionError("expected a rejection")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("same person"))
        }
    }

    private fun legacyV1(profile: SpeakerProfile, print: Voiceprint): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(out).use { data ->
            data.writeInt(0x4B5650)
            data.writeInt(1)
            data.writeUTF(profile.id.value)
            data.writeUTF(profile.displayName)
            data.writeUTF(profile.nameSource.name)
            data.writeBoolean(profile.contactId != null)
            profile.contactId?.let(data::writeLong)
            data.writeInt(profile.enrolledSegments)
            data.writeLong(profile.createdAtMs)
            data.writeUTF(print.modelId)
            data.writeDouble(print.spread)
            data.writeInt(print.segmentCount)
            data.writeLong(print.updatedAtMs)
            data.writeInt(print.embedding.size)
            print.embedding.forEach(data::writeFloat)
        }
        return out.toByteArray()
    }

    private class XorAead : Aead {
        override fun seal(plaintext: ByteArray, aad: ByteArray): ByteArray =
            byteArrayOf(7) + plaintext.map { (it.toInt() xor 0x5A).toByte() } + aad

        override fun open(ciphertext: ByteArray, aad: ByteArray): ByteArray {
            require(ciphertext.isNotEmpty() && ciphertext[0] == 7.toByte())
            require(ciphertext.takeLast(aad.size).toByteArray().contentEquals(aad))
            return ciphertext.copyOfRange(1, ciphertext.size - aad.size)
                .map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        }
    }
}
