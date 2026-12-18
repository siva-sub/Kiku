package com.kiku.app.security

import com.kiku.core.NameSource
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerProfile
import com.kiku.core.Voiceprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OwnerSelectionTest {
    @get:Rule val folder = TemporaryFolder()
    private val ana = SpeakerProfile(SpeakerId("ana"), "Ana", NameSource.TYPED,
        enrolledSegments = 3, createdAtMs = 1)
    private val ben = ana.copy(id = SpeakerId("ben"), displayName = "Ben")
    private fun print(profile: SpeakerProfile) = Voiceprint(profile.id,
        floatArrayOf(0.6f, 0.8f), 0.01, profile.enrolledSegments, "fixture-model", 2)
    private fun seeded(): VoiceprintStore = VoiceprintStore(folder.root, TestAead()).also {
        it.upsert(ana, print(ana))
        it.upsert(ben, print(ben))
    }

    @Test fun firstEnrolledPersonIsNotAutomaticallyTheOwner() {
        assertTrue(seeded().all().none { it.profile.isOwner })
    }

    @Test fun switchingOwnerIsDurableAndDoesNotChangeAnyEmbedding() {
        val store = seeded()
        store.selectOwner(ana.id)
        val before = store.load(ben.id)?.print
        store.selectOwner(ben.id)
        val reopened = VoiceprintStore(folder.root, TestAead())
        assertEquals(listOf(ben.id), reopened.all().filter { it.profile.isOwner }.map { it.person })
        assertEquals(before, reopened.load(ben.id)?.print)
        assertFalse(reopened.load(ana.id)?.profile?.isOwner == true)
    }

    @Test fun clearingOwnerDoesNotFallBackToTheOldEnrolmentFlag() {
        val store = seeded()
        store.upsert(ana.copy(isOwner = true), print(ana))
        store.selectOwner(null)
        assertTrue(VoiceprintStore(folder.root, TestAead()).all().none { it.profile.isOwner })
    }

    @Test fun unknownOrUnenrolledOwnerCannotReplaceAWorkingSelection() {
        val store = seeded()
        store.selectOwner(ana.id)
        assertThrows(IllegalArgumentException::class.java) { store.selectOwner(SpeakerId("missing")) }
        val short = ben.copy(enrolledSegments = 1)
        store.upsert(short, print(short))
        assertThrows(IllegalArgumentException::class.java) { store.selectOwner(ben.id) }
        assertEquals(ana.id, store.all().single { it.profile.isOwner }.person)
    }

    @Test fun deletingTheOwnerNeverPromotesTheFirstRemainingSpeaker() {
        val store = seeded()
        store.selectOwner(ana.id)
        store.delete(ana.id)
        assertTrue(store.all().none { it.profile.isOwner })
        assertEquals(ben.id, store.all().single().person)
    }

    @Test fun editableNamesAndTagsPersistWithoutRetrainingTheVoiceprint() {
        val store = seeded()
        val before = store.load(ana.id)?.print
        store.updateProfile(ana.id, "Ana Rivera", setOf(" customer ", "Acme", "customer"))
        val updated = VoiceprintStore(folder.root, TestAead()).load(ana.id)
        assertEquals("Ana Rivera", updated?.name)
        assertEquals(setOf("customer", "Acme"), updated?.profile?.tags)
        assertEquals(before, updated?.print)
    }

    private class TestAead : Aead {
        override fun seal(plaintext: ByteArray, aad: ByteArray): ByteArray =
            aad + byteArrayOf(0) + plaintext.map { (it.toInt() xor 0x5a).toByte() }
        override fun open(ciphertext: ByteArray, aad: ByteArray): ByteArray {
            require(ciphertext.take(aad.size).toByteArray().contentEquals(aad))
            return ciphertext.drop(aad.size + 1).map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
        }
    }
}
