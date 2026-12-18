package com.kiku.pipeline.transcript

import com.kiku.pipeline.transcript.StableMeetingPartial237.PushResult.Accepted
import com.kiku.pipeline.transcript.StableMeetingPartial237.PushResult.Conflict
import com.kiku.pipeline.transcript.StableMeetingPartial237.PushResult.Rejected
import com.kiku.pipeline.transcript.StableMeetingPartial237.RejectionReason
import com.kiku.pipeline.transcript.StableMeetingPartial237.Snapshot
import com.kiku.pipeline.transcript.StableMeetingPartial237.Word
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class StableMeetingPartial237Test {
    @Test
    fun `two snapshots at the guard and clock limits commit the exact newer word`() {
        val reducer = StableMeetingPartial237()
        val previous = Word("Kiku!", 4_000, 15_000)
        val current = Word("Kiku!", 7_200, 11_800)

        assertEquals(Accepted(emptyList(), emptyList()), reducer.push(snapshot(35_480, previous)))
        assertEquals(Accepted(listOf(current), listOf(current)), reducer.push(snapshot(35_481, current)))
        assertEquals(listOf(current), reducer.committed)
        assertEquals(snapshot(35_481, current), reducer.previousSnapshot)
    }

    @Test
    fun `case punctuation and Unicode differences stop before the changed word and do not skip it`() {
        val same = Word("same", 1_000, 2_000)
        val tail = Word("tail", 8_000, 9_000)
        for ((old, new) in listOf("Kiku" to "kiku", "yes." to "yes!", "café" to "cafe\u0301")) {
            val reducer = StableMeetingPartial237(guardSamples = 0)
            reducer.push(snapshot(10_000, same, Word(old, 4_000, 6_000), tail))

            assertEquals(
                Accepted(listOf(same), listOf(same)),
                reducer.push(snapshot(11_000, same, Word(new, 4_000, 6_000), tail))
            )
        }
    }

    @Test
    fun `either clock edge beyond tolerance stops commitment even when the surface agrees`() {
        val previous = Word("same", 1_000, 6_000)
        for (changed in listOf(previous.copy(startSample = 4_201), previous.copy(endSample = 9_201))) {
            val reducer = StableMeetingPartial237(guardSamples = 0)
            reducer.push(snapshot(10_000, previous))
            assertEquals(Accepted(emptyList(), emptyList()), reducer.push(snapshot(11_000, changed)))
        }
    }

    @Test
    fun `a young word in the previous snapshot blocks even an older suffix`() {
        val reducer = StableMeetingPartial237(guardSamples = 2_000)
        val young = Word("young", 6_000, 8_001)
        val suffix = Word("suffix", 6_500, 7_000)
        val current = young.copy(endSample = 8_000)
        reducer.push(snapshot(10_000, young, suffix))

        assertEquals(Accepted(emptyList(), emptyList()), reducer.push(snapshot(10_100, current, suffix)))
        assertEquals(
            Accepted(listOf(current, suffix), listOf(current, suffix)),
            reducer.push(snapshot(10_200, current, suffix))
        )
    }

    @Test
    fun `a young word in the current snapshot blocks commitment despite a mature previous match`() {
        val reducer = StableMeetingPartial237(guardSamples = 2_000)
        val previous = Word("same", 6_000, 8_000)
        val current = previous.copy(endSample = 8_101)
        reducer.push(snapshot(10_000, previous))

        assertEquals(Accepted(emptyList(), emptyList()), reducer.push(snapshot(10_100, current)))
        assertEquals(Accepted(emptyList(), emptyList()), reducer.push(snapshot(10_200, current)))
        assertEquals(Accepted(listOf(current), listOf(current)), reducer.push(snapshot(10_300, current)))
    }

    @Test
    fun `half-open spans may touch the read end and share starts even when ends regress`() {
        val reducer = StableMeetingPartial237(guardSamples = 0)
        val words = listOf(Word("a", 0, 10), Word("b", 0, 9))
        assertEquals(Accepted(emptyList(), emptyList()), reducer.push(Snapshot(10, words)))
        assertEquals(Accepted(words, words), reducer.push(Snapshot(11, words)))
    }

    @Test
    fun `invalid clock or surface anywhere rejects the entire snapshot without replacing raw proof`() {
        val reducer = StableMeetingPartial237(guardSamples = 0)
        val first = Word("first", 1_000, 3_000)
        val prior = snapshot(10_000, first)
        reducer.push(prior)
        val invalidWords = listOf(
            Word("\t", 4_000, 5_000) to RejectionReason.INVALID_SURFACE,
            Word("negative", -1, 5_000) to RejectionReason.INVALID_SPAN,
            Word("zero", 4_000, 4_000) to RejectionReason.INVALID_SPAN,
            Word("reverse", 5_000, 4_000) to RejectionReason.INVALID_SPAN,
            Word("past read", 10_999, 11_001) to RejectionReason.INVALID_SPAN,
            Word("regressing", 999, 5_000) to RejectionReason.REGRESSING_START
        )
        for ((word, reason) in invalidWords) {
            assertEquals(Rejected(reason, 1), reducer.push(snapshot(11_000, first, word)))
            assertEquals(prior, reducer.previousSnapshot)
            assertEquals(emptyList<Word>(), reducer.committed)
        }
        assertEquals(Accepted(listOf(first), listOf(first)), reducer.push(snapshot(11_000, first)))
    }

    @Test
    fun `read ends must be nonnegative and strictly increase from the last accepted snapshot`() {
        val reducer = StableMeetingPartial237(guardSamples = 0)
        assertEquals(Rejected(RejectionReason.INVALID_READ_END), reducer.push(snapshot(-1)))
        assertNull(reducer.previousSnapshot)
        assertEquals(Accepted(emptyList(), emptyList()), reducer.push(snapshot(0)))
        val first = Word("first", 0, 1)
        val prior = snapshot(10, first)
        assertEquals(Accepted(emptyList(), emptyList()), reducer.push(prior))

        assertEquals(Rejected(RejectionReason.NON_INCREASING_READ_END), reducer.push(snapshot(10, first)))
        assertEquals(Rejected(RejectionReason.NON_INCREASING_READ_END), reducer.push(snapshot(9, first)))
        assertEquals(prior, reducer.previousSnapshot)
        assertEquals(Accepted(listOf(first), listOf(first)), reducer.push(snapshot(11, first)))
    }

    @Test
    fun `later pushes extend only after the pair proves the prefix and cannot rewrite old clocks`() {
        val reducer = StableMeetingPartial237(guardSamples = 0)
        val original = Word("first", 1_000, 4_000)
        val frozen = original.copy(startSample = 2_000)
        val tentative = Word("tail?", 5_000, 8_000)
        val seen = Word("tail!", 5_100, 8_100)
        val established = seen.copy(startSample = 5_200, endSample = 8_200)
        reducer.push(snapshot(10_000, original))
        val firstCommit = reducer.push(snapshot(11_000, frozen, tentative))
        assertEquals(Accepted(listOf(frozen), listOf(frozen)), firstCommit)
        assertEquals(Accepted(listOf(frozen), emptyList()), reducer.push(snapshot(12_000, original, seen)))
        assertEquals(
            Accepted(listOf(frozen, established), listOf(established)),
            reducer.push(snapshot(13_000, original, established))
        )
        assertEquals(Accepted(listOf(frozen), listOf(frozen)), firstCommit)
        assertEquals(snapshot(13_000, original, established), reducer.previousSnapshot)
    }

    @Test
    fun `timing drift across pushes cannot move beyond either committed clock anchor`() {
        val reducer = StableMeetingPartial237(guardSamples = 0)
        val frozen = Word("first", 4_000, 9_000)
        val drift = Word("first", 5_600, 10_600)
        val prior = snapshot(12_000, drift)
        reducer.push(snapshot(10_000, frozen))
        reducer.push(snapshot(11_000, frozen))
        assertEquals(Accepted(listOf(frozen), emptyList()), reducer.push(prior))

        for (revision in listOf(drift.copy(startSample = 7_201), drift.copy(endSample = 12_201))) {
            assertEquals(Conflict(0, frozen, revision), reducer.push(snapshot(13_000, revision)))
            assertEquals(prior, reducer.previousSnapshot)
            assertEquals(listOf(frozen), reducer.committed)
        }
    }

    @Test
    fun `a clock reversal exceeding adjacent pair tolerance invalidates a previously committed prefix`() {
        val reducer = StableMeetingPartial237(guardSamples = 0)
        val frozen = Word("first", 4_000, 9_000)
        val later = frozen.copy(startSample = 7_200)
        val earlier = frozen.copy(startSample = 800)
        reducer.push(snapshot(10_000, frozen))
        reducer.push(snapshot(11_000, frozen))
        reducer.push(snapshot(12_000, later))

        assertEquals(Conflict(0, frozen, earlier), reducer.push(snapshot(13_000, earlier)))
        assertEquals(snapshot(12_000, later), reducer.previousSnapshot)
    }

    @Test
    fun `rewriting or removing a committed literal yields the first conflict and does not overwrite proof`() {
        val reducer = StableMeetingPartial237(guardSamples = 0)
        val first = Word("one", 1_000, 2_000)
        val second = Word("two.", 3_000, 4_000)
        val tail = Word("three", 5_000, 6_000)
        val prior = snapshot(11_000, first, second, tail)
        reducer.push(snapshot(10_000, first, second))
        reducer.push(prior)
        val changed = second.copy(surface = "two!")

        assertEquals(Conflict(1, second, changed), reducer.push(snapshot(12_000, first, changed, tail)))
        assertEquals(Conflict(1, second, null), reducer.push(snapshot(12_000, first)))
        assertEquals(prior, reducer.previousSnapshot)
        assertEquals(listOf(first, second), reducer.committed)
        assertEquals(
            Accepted(listOf(first, second, tail), listOf(tail)),
            reducer.push(snapshot(12_000, first, second, tail))
        )
    }

    @Test
    fun `a recent committed-clock match that is too young must not prove any extension`() {
        val reducer = StableMeetingPartial237(guardSamples = 2_000)
        val frozen = Word("first", 1_000, 8_000)
        val shifted = frozen.copy(endSample = 8_200)
        val suffix = Word("suffix", 5_000, 6_000)
        reducer.push(snapshot(10_000, frozen))
        reducer.push(snapshot(10_001, frozen, suffix))

        val unchanged = Accepted(listOf(frozen), emptyList())
        assertEquals(unchanged, reducer.push(snapshot(10_002, shifted, suffix)))
        assertEquals(unchanged, reducer.push(snapshot(10_200, shifted, suffix)))
        assertEquals(
            Accepted(listOf(frozen, suffix), listOf(suffix)),
            reducer.push(snapshot(10_300, shifted, suffix))
        )
    }

    @Test
    fun `extension may not regress past a frozen start or invent a replacement clock`() {
        val reducer = StableMeetingPartial237(guardSamples = 0)
        val frozen = Word("first", 4_000, 6_000)
        val shifted = frozen.copy(startSample = 1_000)
        val tooEarly = Word("suffix", 2_000, 7_000)
        val eligible = tooEarly.copy(startSample = frozen.startSample)
        reducer.push(snapshot(10_000, frozen))
        reducer.push(snapshot(11_000, frozen, tooEarly.copy(startSample = frozen.startSample)))

        assertEquals(Accepted(listOf(frozen), emptyList()), reducer.push(snapshot(12_000, shifted, tooEarly)))
        assertEquals(
            Accepted(listOf(frozen, eligible), listOf(eligible)),
            reducer.push(snapshot(13_000, shifted, eligible))
        )
    }

    @Test
    fun `caller mutation and another session cannot change the retained raw snapshot or seed proof`() {
        val first = Word("first", 0, 10)
        val callerWords = mutableListOf(first)
        val left = StableMeetingPartial237(guardSamples = 0)
        val right = StableMeetingPartial237(guardSamples = 0)
        left.push(Snapshot(10, callerWords))
        callerWords.clear()
        val other = Word("other", 0, 1)
        assertEquals(Accepted(emptyList(), emptyList()), right.push(snapshot(1, other)))

        assertEquals(snapshot(10, first), left.previousSnapshot)
        assertEquals(Accepted(listOf(first), listOf(first)), left.push(snapshot(11, first)))
        assertEquals(emptyList<Word>(), right.committed)
        assertEquals(snapshot(1, other), right.previousSnapshot)
    }

    @Test
    fun `large sample offsets and a large guard remain exact without threshold wraparound`() {
        val nearEnd = Word("late", Long.MAX_VALUE - 3, Long.MAX_VALUE - 1)
        val reducer = StableMeetingPartial237(guardSamples = 0)
        reducer.push(snapshot(Long.MAX_VALUE - 1, nearEnd))
        assertEquals(Accepted(listOf(nearEnd), listOf(nearEnd)), reducer.push(snapshot(Long.MAX_VALUE, nearEnd)))

        val strict = StableMeetingPartial237(guardSamples = Long.MAX_VALUE)
        val early = Word("early", 0, 1)
        strict.push(snapshot(1, early))
        assertEquals(Accepted(emptyList(), emptyList()), strict.push(snapshot(Long.MAX_VALUE, early)))
        assertThrows(IllegalArgumentException::class.java) { StableMeetingPartial237(guardSamples = -1) }
    }

    private fun snapshot(readEndSample: Long, vararg words: Word): Snapshot = Snapshot(readEndSample, words.toList())
}
