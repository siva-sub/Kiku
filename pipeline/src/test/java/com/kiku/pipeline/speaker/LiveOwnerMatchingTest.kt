package com.kiku.pipeline.speaker

import com.kiku.core.NameSource
import com.kiku.core.SpeakerId
import com.kiku.core.SpeakerProfile
import com.kiku.core.Voiceprint
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveOwnerMatchingTest {
    private fun person(id: String, vector: FloatArray, owner: Boolean) = KnownSpeaker(
        SpeakerProfile(SpeakerId(id), id, NameSource.TYPED, enrolledSegments = 3, createdAtMs = 1, isOwner = owner),
        Voiceprint(SpeakerId(id), vector, 0.01, 3, "fixture", 1)
    )

    @Test fun firstKnownVoiceIsNotTheOwnerWithoutAnExplicitSelection() {
        val ana = person("ana", floatArrayOf(1f, 0f), false)
        assertTrue(LiveOwnerMatching.match(ana.print.embedding, listOf(ana)) is OwnerMatch.Uncertain)
    }

    @Test fun anotherEnrolledPersonCanDefeatAnOwnerFalsePositive() {
        val ana = person("ana", floatArrayOf(1f, 0f), true)
        val ben = person("ben", floatArrayOf(0.8f, 0.6f), false)
        assertTrue(LiveOwnerMatching.match(ben.print.embedding, listOf(ana, ben)) is OwnerMatch.NotOwner)
    }

    @Test fun closeCompetingVoicesStayUncertainInsteadOfOwner() {
        val ana = person("ana", floatArrayOf(1f, 0f), true)
        val ben = person("ben", floatArrayOf(0.999f, 0.04f), false)
        assertTrue(LiveOwnerMatching.match(ana.print.embedding, listOf(ana, ben)) is OwnerMatch.Uncertain)
    }

    @Test fun changedSelectionAppliesToTheNextMatchWithoutRetraining() {
        val ana = person("ana", floatArrayOf(1f, 0f), true)
        val ben = person("ben", floatArrayOf(0f, 1f), false)
        assertTrue(LiveOwnerMatching.match(ben.print.embedding, listOf(ana, ben)) is OwnerMatch.NotOwner)
        val switched = listOf(ana.copy(profile = ana.profile.copy(isOwner = false)),
            ben.copy(profile = ben.profile.copy(isOwner = true)))
        assertTrue(LiveOwnerMatching.match(ben.print.embedding, switched) is OwnerMatch.Owner)
    }

    @Test fun multipleOwnerFlagsNeverResolveByFirstProfileOrder() {
        val ana = person("ana", floatArrayOf(1f, 0f), true)
        val ben = person("ben", floatArrayOf(0f, 1f), true)
        assertTrue(LiveOwnerMatching.match(ana.print.embedding, listOf(ana, ben)) is OwnerMatch.Uncertain)
    }
}
