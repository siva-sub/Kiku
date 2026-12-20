package com.kiku.pipeline.suggest

import com.kiku.core.CleanupStatus
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.TriggerKind
import com.kiku.core.Utterance
import com.kiku.pipeline.speaker.OwnerMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** ADR-0008's three triggers, detected locally before any model is asked. */
class TriggerDetectorTest {
    @Test fun concreteClaimsWithoutHedgesStillNeedFactChecking() {
        listOf("The Atlas contract covers 400 seats", "Renewal costs $900 per year",
            "The storage limit is 80 GB", "We have a 20 percent discount",
            "The contract requires written approval").forEach {
            assertEquals(it, TriggerKind.CLAIM, TriggerDetector.detect(it))
        }
        listOf("See you at 4", "We had 3 coffees", "Is that 12?", "Agreed").forEach {
            assertEquals(it, false, TriggerDetector.detect(it) == TriggerKind.CLAIM)
        }
        assertEquals(TriggerKind.TOPIC, TriggerDetector.detect("We decided to buy 40 seats"))
    }

    @Test fun explicitLookupCanTriggerWithoutPunctuation() {
        assertEquals(TriggerKind.QUESTION, TriggerDetector.detect("please search the web for Apollo 11"))
        assertEquals(TriggerKind.QUESTION, TriggerDetector.detect("搜索一下登月日期"))
        assertNull(TriggerDetector.detect("I will look up the calendar"))
    }

    @Test fun questionsSurviveSpokenLeadInsAndMissingPunctuation() {
        listOf(
            "okay so can we still launch on Friday", "then what’s our next step",
            "the dates changed so who owns the handover", "well do we have approval",
            "remind me what we agreed last time", "is the audit complete",
            "whats the current deadline", "whos responsible for sign off",
            "我们应该怎么处理", "现在能上线吗", "boleh kita teruskan esok",
            "apa langkah seterusnya", "நாளை தொடங்க முடியுமா"
        ).forEach { assertEquals(it, TriggerKind.QUESTION, TriggerDetector.detect(it)) }
    }

    @Test fun decisionsAndObstaclesAreTopicsEvenWithoutAProductKeyword() {
        listOf(
            "we’ve decided to postpone the launch", "lets go with the second option",
            "we need to choose between Monday and Tuesday", "we are stuck waiting for sign off",
            "but we’re still blocked on the audit", "we can’t ship until legal signs off",
            "the problem is we are missing approval", "发布还在等审批",
            "kita masih menunggu kelulusan", "ஒப்புதலுக்காக காத்திருக்கிறோம்"
        ).forEach { assertEquals(it, TriggerKind.TOPIC, TriggerDetector.detect(it)) }
        assertEquals(false, TriggerDetector.asksQuestion("lets go with the second option"))
        assertEquals(true, TriggerDetector.isDecision("we’ve decided to postpone the launch"))
        assertEquals(true, TriggerDetector.isTension("we are blocked on sign off"))
    }

    @Test fun challengesAreClaimsButCasualSpeechAndSubstringMatchesStayQuiet() {
        assertEquals(TriggerKind.CLAIM, TriggerDetector.detect("I don’t agree with that estimate"))
        assertEquals(TriggerKind.CLAIM, TriggerDetector.detect("我不同意这个结论"))
        listOf("okay so thanks", "her debut went well", "we unblocked the build",
            "we are not blocked anymore", "we met yesterday and will meet again",
            "I know how to do it", "we were waiting for the bus", "好的", "baik", "சரி")
            .forEach { assertNull(it, TriggerDetector.detect(it)) }
    }

    @Test fun recentAndProposedDecisionsStayDistinctFromRequestsForPastFacts() {
        listOf("we have decided to ship on Thursday", "we need to decide today").forEach {
            assertEquals(it, TriggerKind.TOPIC, TriggerDetector.detect(it))
            assertEquals(it, false, TriggerDetector.asksQuestion(it))
        }
        assertEquals(false, TriggerDetector.isDecision("what was the date we agreed on"))
    }

    @Test fun decisionsRequireAWholeMarkerNotAnEnglishSubstring() {
        assertEquals(false, TriggerDetector.isDecision("Her decision isn’t final yet"))
        assertEquals(false, TriggerDetector.isDecision("They disagreed on packaging"))
        assertEquals(true, TriggerDetector.isDecision("We disagreed at first, but we decided to ship"))
    }

    @Test fun commonSpokenQuestionsAndDecisionsWithoutEnglishPunctuation() {
        listOf("这个项目谁负责", "我们什么时候提交？", "bila kita perlu hantar laporan ini",
            "laporan ini siapa yang akan semak", "இதை யார் செய்வது", "யார் இதற்குப் பொறுப்பு").forEach {
            assertEquals(it, TriggerKind.QUESTION, TriggerDetector.detect(it))
        }
        listOf("我们决定在五月发布", "kami memutuskan untuk menunda pelancaran",
            "வெள்ளிக்கிழமை வெளியிட முடிவு செய்தோம்").forEach {
            assertEquals(it, TriggerKind.TOPIC, TriggerDetector.detect(it))
        }
        listOf("好的", "谢谢", "terima kasih", "நன்றி", "Nobody disagreed yesterday.").forEach {
            assertNull(it, TriggerDetector.detect(it))
        }
    }

    @Test
    fun `an explicit question is a question`() {
        assertEquals(TriggerKind.QUESTION, TriggerDetector.detect("Should we renew the enterprise plan?"))
    }

    @Test
    fun `a question starter without punctuation is still a question`() {
        assertEquals(TriggerKind.QUESTION, TriggerDetector.detect("how do we price the 40-seat tier"))
    }

    @Test
    fun `a concrete decision is a live moment even without a product keyword`() {
        assertEquals(TriggerKind.TOPIC, TriggerDetector.detect("We decided to publish on Thursday."))
        assertNull(TriggerDetector.detect("Agreed."))
    }

    @Test
    fun `a claim marker is a claim`() {
        assertEquals(TriggerKind.CLAIM, TriggerDetector.detect("I think the renewal is too expensive"))
    }

    @Test
    fun `a topic word is a topic when no stronger trigger exists`() {
        assertEquals(TriggerKind.TOPIC, TriggerDetector.detect("the customer renewal is moving"))
    }

    @Test
    fun `ordinary conversation has no trigger`() {
        assertNull(TriggerDetector.detect("we moved the meeting to the afternoon"))
    }

    @Test
    fun `question detection wins over a claim word in the same sentence`() {
        assertEquals(TriggerKind.QUESTION, TriggerDetector.detect("I think we should renew, but what is the price?"))
    }

    @Test
    fun `a request addressed to the owner is recognised`() {
        assertEquals(true, TriggerDetector.addressedToOwner("can you send the pricing deck?"))
    }

    @Test
    fun `a question about a third party is not addressed to the owner`() {
        assertEquals(false, TriggerDetector.addressedToOwner("what did the customer say about pricing?"))
    }

    @Test
    fun `perspective is decided before the gate`() {
        val theirs = PerspectiveClassifier.classify(utterance("I think the renewal is too expensive", Stream.THEM))
        assertEquals(com.kiku.core.Perspective.THEIR_CLAIM, theirs.perspective)
        assertEquals("u1", theirs.subjectUtteranceId)

        val local = utterance("I think the renewal is too expensive", Stream.ME)
        assertEquals(com.kiku.core.Perspective.AMBIENT, PerspectiveClassifier.classify(local).perspective)
        val mine = PerspectiveClassifier.classify(local, OwnerMatch.Owner(0.95))
        assertEquals(com.kiku.core.Perspective.MY_CLAIM, mine.perspective)

        val asked = PerspectiveClassifier.classify(utterance("can you send the pricing deck?", Stream.THEM))
        assertEquals(com.kiku.core.Perspective.ADDRESSED_TO_ME, asked.perspective)
        assertEquals(true, asked.addressedToOwner)

        val ambient = PerspectiveClassifier.classify(utterance("the customer renewal is moving", Stream.THEM))
        assertEquals(com.kiku.core.Perspective.AMBIENT, ambient.perspective)
    }

    @Test
    fun `the microphone alone never means the reader spoke or was addressed`() {
        val question = utterance("Can you confirm the contract?", Stream.ME)
        assertEquals(false, PerspectiveClassifier.isOwner(question, null))
        listOf(null, OwnerMatch.Uncertain(0.5), OwnerMatch.Owner(0.99)).forEach { match ->
            assertEquals(false, PerspectiveClassifier.classify(question, match).addressedToOwner)
        }
    }

    @Test
    fun `an uncertain owner does not become my claim`() {
        val context = PerspectiveClassifier.classify(
            utterance("I think the renewal is too expensive", Stream.ME),
            com.kiku.pipeline.speaker.OwnerMatch.Uncertain(0.55)
        )
        assertEquals(com.kiku.core.Perspective.AMBIENT, context.perspective)
    }

    @Test
    fun `a different voice on the mic is not the owner`() {
        val context = PerspectiveClassifier.classify(
            utterance("I think the renewal is too expensive", Stream.ME),
            com.kiku.pipeline.speaker.OwnerMatch.NotOwner(0.1)
        )
        assertEquals(com.kiku.core.Perspective.THEIR_CLAIM, context.perspective)
    }

    private fun utterance(text: String, stream: Stream): Utterance = Utterance(
        id = "u1",
        sessionId = "s1",
        stream = stream,
        speaker = if (stream == Stream.ME) SpeakerLabel.You else SpeakerLabel.Them,
        text = text,
        cleanupStatus = CleanupStatus.PENDING,
        startMs = 0,
        endMs = 1_000
    )
}
