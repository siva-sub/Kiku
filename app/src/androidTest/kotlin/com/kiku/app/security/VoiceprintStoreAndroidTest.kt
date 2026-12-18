package com.kiku.app.security

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kiku.core.NameSource
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerProfile
import com.kiku.core.Voiceprint
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** End-to-end biometric storage: Keystore-sealed on disk, readable for matching, deletable with counts. */
@RunWith(AndroidJUnit4::class)
class VoiceprintStoreAndroidTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "kiku.test.voice.${UUID.randomUUID()}"
    private val root = File(context.cacheDir, "voice-test-${UUID.randomUUID()}")
    private val store = VoiceprintStore(root, KeystoreAead(alias))

    @After
    fun cleanUp() {
        root.deleteRecursively()
        KeystoreAead(alias).deleteKey()
    }

    @Test
    fun enrolsReadsAndDeletesWithExplicitCounts() {
        val profile = SpeakerProfile(SpeakerId("ana"), "Ana", NameSource.TYPED, null, 2, 1_000L)
        val print = Voiceprint(profile.id, floatArrayOf(0.3f, 0.7f), 0.01, 2, "wespeaker", 2_000L)
        assertEquals(EnrolmentCounts(2, 1), store.upsert(profile, print))
        val loaded = store.load(profile.id)
        assertNotNull(loaded)
        assertEquals("Ana", loaded?.profile?.displayName)
        assertEquals(DeletionCounts(1, 1, 2), store.delete(profile.id))
    }

    @Test
    fun theRawFileContainsNoNameModelOrEmbeddingText() {
        val profile = SpeakerProfile(SpeakerId("ana"), "Ana", NameSource.TYPED, null, 2, 1_000L)
        val print = Voiceprint(profile.id, floatArrayOf(0.3f, 0.7f), 0.01, 2, "wespeaker", 2_000L)
        store.upsert(profile, print)
        val file = root.listFiles().orEmpty().single()
        val text = file.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(text.contains("Ana"))
        assertFalse(text.contains("wespeaker"))
    }
}
