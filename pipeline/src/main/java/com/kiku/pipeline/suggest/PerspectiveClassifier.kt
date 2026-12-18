package com.kiku.pipeline.suggest

import com.kiku.core.ClaimContext
import com.kiku.core.Perspective
import com.kiku.core.Stream
import com.kiku.core.TriggerKind
import com.kiku.core.Utterance
import com.kiku.pipeline.speaker.OwnerMatch

/**
 * Decides whose claim an utterance is before any score is considered (ADR-0026).
 *
 * Neither a microphone nor a legacy “You” label verifies the reader. Until the voice matcher can tell
 * whose turn it is, keep the microphone perspective neutral, including for second-person questions.
 */
object PerspectiveClassifier {

    fun classify(utterance: Utterance, ownerMatch: OwnerMatch? = null): ClaimContext {
        val text = utterance.displayText
        val trigger = TriggerDetector.detect(text)
        val subject = ClaimContext(
            perspective = Perspective.AMBIENT,
            subjectUtteranceId = utterance.id,
            subjectSpeaker = utterance.speaker
        )
        val owner = isOwner(utterance, ownerMatch)
        val unknown = ownerMatch is OwnerMatch.Uncertain || (ownerMatch == null && utterance.stream == Stream.ME)
        val addressed = !unknown && !owner && trigger == TriggerKind.QUESTION && TriggerDetector.addressedToOwner(text)

        val perspective = when {
            addressed -> Perspective.ADDRESSED_TO_ME
            unknown -> Perspective.AMBIENT
            trigger == TriggerKind.CLAIM && owner -> Perspective.MY_CLAIM
            trigger == TriggerKind.CLAIM -> Perspective.THEIR_CLAIM
            else -> Perspective.AMBIENT
        }
        return subject.copy(perspective = perspective, addressedToOwner = addressed)
    }

    fun isOwner(utterance: Utterance, ownerMatch: OwnerMatch?): Boolean =
        ownerMatch is OwnerMatch.Owner && !utterance.hiddenByUser && utterance.droppedReason == null
}
