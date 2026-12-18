package com.kiku.app.controller

import com.kiku.core.IndexedRawWordTiming
import com.kiku.core.PartialRawWordTimings
import com.kiku.core.RawWordTiming
import com.kiku.core.SlotStatus
import com.kiku.core.SpeakerLabel
import com.kiku.core.Stream
import com.kiku.core.Utterance
import com.kiku.pipeline.asr.AsrCapabilities
import com.kiku.pipeline.asr.AsrOptions
import com.kiku.pipeline.asr.AudioSource
import com.kiku.pipeline.asr.FloatArrayAudioSource
import com.kiku.pipeline.asr.SpeechSpan
import com.kiku.pipeline.asr.StreamAudio
import com.kiku.pipeline.asr.TimedAsrSlot
import com.kiku.pipeline.diarize.ChunkedTurnProjection161
import com.kiku.pipeline.diarize.SpeakerSpan
import com.kiku.pipeline.transcript.DiarizationTurn
import com.kiku.pipeline.transcript.TimedTranscription
import com.kiku.pipeline.transcript.TurnDiarizer
import com.kiku.pipeline.transcript.TimedWord
import com.kiku.pipeline.transcript.TokenWords
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimedFinalPassTest {

    private class FakeTimedSlot(private val result: () -> TimedTranscription) : TimedAsrSlot {
        constructor(words: List<TimedWord>, raw: String = words.joinToString(" ") { it.text }) :
            this({ TimedTranscription(raw, words) })

        val inputs = mutableListOf<FloatArray>()
        override val displayName = "fake timed"
        override val capabilities = AsrCapabilities(wordTiming = true)
        override fun status() = SlotStatus.Ready
        override suspend fun prepare(onStatus: (String) -> Unit, onProgress: (Double) -> Unit) = Unit
        override suspend fun transcribe(samples: FloatArray, previousContext: String?, options: AsrOptions) = ""
        override suspend fun transcribeTimed(samples: FloatArray, options: AsrOptions): TimedTranscription {
            inputs += samples
            return result()
        }
        override fun close() = Unit
    }

    private fun span(id: String, stream: Stream, startMs: Long, endMs: Long) =
        SpeechSpan(id, stream, startMs * 16, endMs * 16, ((endMs - startMs) * 16).toInt())

    private fun source(ms: Long) = FloatArrayAudioSource(FloatArray((ms * 16).toInt()))

    private fun pcm(sampleCount: Int) = FloatArray(sampleCount) { ((it % 4_093) + 1) / 4_096f }

    @Test
    fun `a partial lexical lane keeps a single unknown window and exact sparse sample clocks`() = runTest {
        val text = "  Good ‘bad clock’ 好.  "
        val slot = FakeTimedSlot(listOf(
            TimedWord("Good", 2, 20), TimedWord("bad", 22, 22),
            TimedWord("clock", 25, 1_001), TimedWord("好", 31, 70)
        ), text)
        val start = 16_003L
        val line = TimedFinalPass(slot).decode(
            streams = listOf(StreamAudio(Stream.THEM, source(3_000))),
            spans = listOf(SpeechSpan("time", Stream.THEM, start, start + 16_000, 16_000)),
            diarization = listOf(SpeakerSpan(1_000, 2_001, SpeakerLabel.Remote(1)))
        ).single()
        assertEquals(text, line.text)
        assertEquals("them-window-16003-0", line.id)
        assertEquals(SpeakerLabel.Unknown, line.speaker)
        assertEquals(1_000L to 2_001L, line.startMs to line.endMs)
        assertFalse(line.hasVerifiedWordAlignment)
        assertTrue(line.rawWordTimings.isEmpty())
        assertEquals(PartialRawWordTimings(4, listOf(
            IndexedRawWordTiming(0, RawWordTiming("Good", start + 32, start + 320)),
            IndexedRawWordTiming(3, RawWordTiming("好", start + 496, start + 1120))
        )), line.partialRawWordTimings)
    }

    @Test
    fun `sherpa token observations with one malformed word only persist valid siblings`() = runTest {
        val literal = "One damaged word."
        val observed = TokenWords.observeTokens(
            arrayOf("▁One", "▁dam", "aged", "▁word", "."),
            floatArrayOf(.04f, .10f, Float.NaN, .22f, .31f),
            floatArrayOf(.05f, .03f, .04f, .09f, 0f)
        )
        val transcript = TimedTranscription.fromObservations(literal, observed, "en")
        assertTrue(transcript.words.isEmpty())
        assertEquals(listOf("One", "damaged", "word."), transcript.wordClockObservations?.map { it.text })
        val line = TimedFinalPass(FakeTimedSlot { transcript }).decode(
            listOf(StreamAudio(Stream.THEM, source(1_000))), listOf(span("timed", Stream.THEM, 0, 1_000)),
            listOf(SpeakerSpan(0, 1_000, SpeakerLabel.Remote(1)))
        ).single()
        assertEquals(literal, line.text)
        assertEquals(SpeakerLabel.Unknown, line.speaker)
        assertFalse(line.hasVerifiedWordAlignment)
        assertTrue(line.rawWordTimings.isEmpty())
        assertEquals(PartialRawWordTimings(3, listOf(
            IndexedRawWordTiming(0, RawWordTiming("One", 640, 1440)),
            IndexedRawWordTiming(2, RawWordTiming("word.", 3520, 4960))
        )), line.partialRawWordTimings)
    }

    @Test
    fun `a mismatched full word surface does not expose sparse metadata`() = runTest {
        val slot = FakeTimedSlot(listOf(TimedWord("Good", 20, 50), TimedWord("bad", 60, 60)), "Good extra bad")
        val line = TimedFinalPass(slot).decode(
            listOf(StreamAudio(Stream.THEM, source(1000))), listOf(span("bad", Stream.THEM, 0, 1000)), emptyList()
        ).single()
        assertEquals("Good extra bad", line.text)
        assertFalse(line.hasVerifiedWordAlignment)
        assertEquals(null, line.partialRawWordTimings)
    }

    @Test
    fun `a whole stream becomes sentences with speaker labels`() = runTest {
        val slot = FakeTimedSlot(
            listOf(TimedWord("hello", 0, 200), TimedWord("there.", 250, 500))
        )
        val lines = TimedFinalPass(slot).decode(
            streams = listOf(StreamAudio(Stream.THEM, source(1_000)), StreamAudio(Stream.ME, source(1_000))),
            spans = listOf(span("t1", Stream.THEM, 0, 1_000), span("m1", Stream.ME, 0, 1_000)),
            diarization = listOf(SpeakerSpan(0, 500, SpeakerLabel.Remote(2)))
        )
        assertEquals(2, lines.size)
        val remote = lines.first { it.stream == Stream.THEM }
        val mine = lines.first { it.stream == Stream.ME }
        assertEquals("hello there.", remote.text)
        assertEquals(SpeakerLabel.Remote(2), remote.speaker)
        assertEquals(SpeakerLabel.You, mine.speaker)
        assertTrue(lines.map { it.id }.distinct().size == lines.size)
    }

    @Test
    fun `an unlabelled remote sentence says unknown, not narrates the first voice`() = runTest {
        val slot = FakeTimedSlot(listOf(TimedWord("hello", 0, 200), TimedWord("there.", 250, 500)))
        val lines = TimedFinalPass(slot).decode(
            streams = listOf(StreamAudio(Stream.THEM, source(1_000))),
            spans = listOf(span("t1", Stream.THEM, 0, 1_000)),
            diarization = listOf(SpeakerSpan(5_000, 6_000, SpeakerLabel.Remote(3)))
        )
        assertEquals(SpeakerLabel.Unknown, lines.single().speaker)
    }

    @Test
    fun `words from a later window carry the window offset`() = runTest {
        val slot = FakeTimedSlot(listOf(TimedWord("word", 0, 100)))
        val lines = TimedFinalPass(slot).decode(
            streams = listOf(StreamAudio(Stream.THEM, source(3_000))),
            spans = listOf(span("a", Stream.THEM, 0, 1_000), span("b", Stream.THEM, 2_000, 3_000)),
            diarization = emptyList()
        )
        assertEquals(2, lines.size)
        assertEquals(0, lines[0].startMs)
        assertEquals(2_000, lines[1].startMs)
    }

    @Test
    fun `untrimmed playback submits original samples including VAD gaps without changing the mic pass`() = runTest {
        val playback = pcm(44_009)
        val mic = pcm(2_003)
        val streams = listOf(StreamAudio(Stream.THEM, FloatArrayAudioSource(playback)),
            StreamAudio(Stream.ME, FloatArrayAudioSource(mic)))
        val spans = listOf(
            SpeechSpan("before gap", Stream.THEM, 37, 15_961, 15_924),
            SpeechSpan("after gap", Stream.THEM, 27_209, 43_207, 15_998),
            SpeechSpan("mic", Stream.ME, 71, 1_888, 1_817)
        )
        val words = listOf(TimedWord("word", 1, 5))
        val trimmed = FakeTimedSlot(words)
        val untrimmed = FakeTimedSlot(words)
        val trimmedLines = TimedFinalPass(trimmed).decode(streams, spans, emptyList())
        val untrimmedLines = TimedFinalPass(untrimmed).decode(streams, spans, emptyList(), untrimmedPlayback = true)

        assertEquals(3, trimmed.inputs.size)
        assertArrayEquals(playback.copyOfRange(37, 15_961), trimmed.inputs[0], 0f)
        assertArrayEquals(playback.copyOfRange(27_209, 43_207), trimmed.inputs[1], 0f)
        assertEquals(2, untrimmed.inputs.size)
        assertArrayEquals(playback, untrimmed.inputs[0], 0f)
        assertArrayEquals(mic.copyOfRange(71, 1_888), trimmed.inputs.last(), 0f)
        assertArrayEquals(trimmed.inputs.last(), untrimmed.inputs.last(), 0f)
        assertEquals(trimmedLines.single { it.stream == Stream.ME }, untrimmedLines.single { it.stream == Stream.ME })
        assertEquals(listOf(RawWordTiming("word", 16, 80)),
            untrimmedLines.single { it.stream == Stream.THEM }.rawWordTimings)
    }

    @Test
    fun `untrimmed playback with empty VAD retains a tiny raw tail and exact later word anchors`() = runTest {
        val windowSamples = 480_000
        val playback = pcm(windowSamples * 2 + 7)
        val results = listOf(
            TimedTranscription("", emptyList()),
            TimedTranscription("  Late!\t", listOf(TimedWord("Late", 2, 11))),
            TimedTranscription(" tail ", listOf(TimedWord("tail", 0, 1)))
        ).iterator()
        val slot = FakeTimedSlot(results::next)
        val lines = TimedFinalPass(slot).decode(
            streams = listOf(StreamAudio(Stream.THEM, FloatArrayAudioSource(playback)),
                StreamAudio(Stream.ME, FloatArrayAudioSource(pcm(10_000)))),
            spans = emptyList(),
            diarization = emptyList(),
            untrimmedPlayback = true
        )

        assertEquals(listOf(windowSamples, windowSamples, 7), slot.inputs.map { it.size })
        for ((index, samples) in slot.inputs.withIndex()) {
            val start = index * windowSamples
            assertArrayEquals(playback.copyOfRange(start, start + samples.size), samples, 0f)
        }
        assertEquals(listOf("  Late!\t", " tail "), lines.map { it.text })
        assertEquals(listOf(30_002L to 30_011L, 60_000L to 60_001L), lines.map { it.startMs to it.endMs })
        assertEquals(listOf(RawWordTiming("Late", 480_032, 480_176)), lines[0].rawWordTimings)
        assertEquals(listOf(true, false), lines.map { it.hasVerifiedWordAlignment })
        assertTrue(lines[1].rawWordTimings.isEmpty())
    }

    @Test
    fun `default planning rejects an out of source VAD tail before reading audio`() = runTest {
        val audio = object : AudioSource {
            override val sampleCount = 161L
            override fun read(startSample: Long, count: Int): FloatArray = error("invalid plan must not read PCM")
        }
        val slot = FakeTimedSlot(listOf(TimedWord("word", 0, 1)))
        val failure = runCatching {
            TimedFinalPass(slot).decode(
                streams = listOf(StreamAudio(Stream.THEM, audio)),
                spans = listOf(SpeechSpan("inside", Stream.THEM, 7, 37, 30),
                    SpeechSpan("past tail", Stream.THEM, 79, 162, 83)),
                diarization = emptyList()
            )
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertTrue(slot.inputs.isEmpty())
    }

    @Test
    fun `remote lines exactly cover raw punctuation and whitespace and retain native word anchors`() = runTest {
        val raw = "  “Good,\tday!”  Next line.\n"
        val words = listOf(TimedWord("Good", 20, 100), TimedWord("day", 120, 320),
            TimedWord("Next", 330, 410), TimedWord("line", 420, 500))
        val offset = 1_607L
        val lines = TimedFinalPass(FakeTimedSlot(words, raw)).decode(
            streams = listOf(StreamAudio(Stream.THEM, source(1_000))),
            spans = listOf(SpeechSpan("t", Stream.THEM, offset, offset + 9_600, 9_600)),
            diarization = emptyList()
        )

        assertEquals(listOf("  “Good,\tday!”  ", "Next line.\n"), lines.map { it.text })
        assertEquals(raw, lines.joinToString("") { it.text })
        assertEquals(listOf(120L to 420L, 430L to 600L), lines.map { it.startMs to it.endMs })
        assertEquals(words.map { RawWordTiming(it.text, offset + it.startMs * 16, offset + it.endMs * 16) },
            lines.flatMap { it.rawWordTimings })
        assertTrue(lines.all { it.hasVerifiedWordAlignment })
    }

    @Test
    fun `remote fallback retains untouched raw text even without a clock`() = runTest {
        val raw = "  Don't lose  this!\t"
        val offset = 23L
        val lines = TimedFinalPass(FakeTimedSlot(emptyList(), raw)).decode(
            streams = listOf(StreamAudio(Stream.THEM, source(1_000))),
            spans = listOf(SpeechSpan("t", Stream.THEM, offset, 1_607, 1_584)),
            diarization = listOf(SpeakerSpan(0, 1_000, SpeakerLabel.Remote(2)))
        )
        val line = lines.single()

        assertEquals(raw, line.text)
        assertEquals(SpeakerLabel.Unknown, line.speaker)
        assertEquals(1L to 101L, line.startMs to line.endMs)
        assertTrue(line.rawWordTimings.isEmpty())
        assertFalse(line.hasVerifiedWordAlignment)
    }

    @Test
    fun `remote incomplete mismatched and invalid alignments retain a single unassigned raw window`() = runTest {
        val raw = "  We’re here. Later.  "
        val validWords = listOf(TimedWord("We’re", 0, 40), TimedWord("here", 50, 110), TimedWord("Later", 120, 180))
        val invalidAlignments = listOf(
            validWords.dropLast(1),
            listOf(validWords.first().copy(text = "We're")) + validWords.drop(1),
            validWords.dropLast(1) + validWords.last().copy(endMs = 1_001),
            validWords.reversed()
        )
        for (words in invalidAlignments) {
            val line = TimedFinalPass(FakeTimedSlot(words, raw)).decode(
                streams = listOf(StreamAudio(Stream.THEM, source(1_000))),
                spans = listOf(span("t", Stream.THEM, 0, 1_000)),
                diarization = listOf(SpeakerSpan(0, 1_000, SpeakerLabel.Remote(2)))
            ).single()

            assertEquals(raw, line.text)
            assertEquals(SpeakerLabel.Unknown, line.speaker)
            assertTrue(line.rawWordTimings.isEmpty())
            assertFalse(line.hasVerifiedWordAlignment)
        }
    }

    @Test
    fun `complete raw windows remain independent of unaligned and textless windows`() = runTest {
        val results = listOf(
            TimedTranscription("end of", listOf(TimedWord("end", 700, 800), TimedWord("of", 900, 1_000))),
            TimedTranscription("  next?", listOf(TimedWord("next", 0, 100))),
            TimedTranscription("  raw-only! ", emptyList()),
            TimedTranscription(" \t", listOf(TimedWord("do not reconstruct", 0, 100)))
        ).iterator()
        val progress = mutableListOf<Double>()
        val lines = TimedFinalPass(FakeTimedSlot(results::next), onProgress = { progress += it }).decode(
            streams = listOf(StreamAudio(Stream.THEM, source(6_101))),
            spans = listOf(span("a", Stream.THEM, 0, 1_000), span("b", Stream.THEM, 1_601, 2_601),
                span("c", Stream.THEM, 3_500, 4_500), span("d", Stream.THEM, 5_101, 6_101)),
            diarization = emptyList()
        )

        assertEquals(listOf("end of", "  next?", "  raw-only! "), lines.map { it.text })
        assertEquals(listOf(700L, 1_601L, 3_500L), lines.map { it.startMs })
        assertEquals(listOf(true, true, false), lines.map { it.hasVerifiedWordAlignment })
        assertEquals(listOf(0.25, 0.5, 0.75, 1.0), progress)
    }

    @Test
    fun `complete timed remote text keeps simultaneous speech distinct from competing sequential voices`() = runTest {
        val slot = FakeTimedSlot(listOf(TimedWord("One", 0, 100), TimedWord("sentence.", 100, 400)))
        val spans = listOf(span("t", Stream.THEM, 0, 500))
        val streams = listOf(StreamAudio(Stream.THEM, source(500)))
        val first = SpeakerLabel.Remote(2)
        val second = SpeakerLabel.Remote(3)
        val simultaneous = TimedFinalPass(slot).decode(streams, spans,
            listOf(SpeakerSpan(0, 400, first), SpeakerSpan(100, 200, second)))
        val explicit = TimedFinalPass(slot).decode(streams, spans, listOf(SpeakerSpan(100, 200, SpeakerLabel.Overlap)))
        val sequential = TimedFinalPass(slot).decode(streams, spans,
            listOf(SpeakerSpan(0, 350, first), SpeakerSpan(350, 400, second)))

        assertEquals(SpeakerLabel.Overlap, simultaneous.single().speaker)
        assertEquals(SpeakerLabel.Overlap, explicit.single().speaker)
        assertEquals(SpeakerLabel.Unknown, sequential.single().speaker)
    }

    @Test
    fun `chunked playback preserves clean mixed and unlinked sentences inside one original VAD span`() = runTest {
        val span = span("t", Stream.THEM, 0, 1_800)
        val samples = FloatArrayAudioSource(FloatArray(1_800 * 16) { it.toFloat() })
        val turns = object : TurnDiarizer {
            override suspend fun turns(samples: FloatArray): List<DiarizationTurn> = if (samples.first() == 0f) {
                listOf(DiarizationTurn(4, 0, 1_300), DiarizationTurn(7, 500, 800))
            } else listOf(DiarizationTurn(4, 0, 440))
        }
        val chunked = ChunkedTurnProjection161.project(samples, listOf(span.sampleRange()), 1_200 * 16, turns) {
            if (it.first() < 1_200 * 16) floatArrayOf(1f, 0f) else null
        }
        val live = SpeakerLabel.Remote(2)
        val liveRemote = listOf(SpeakerSpan(0, 1_800, live))
        val raw = "First. Both. Again. Later."
        val words = listOf(TimedWord("First.", 50, 430), TimedWord("Both.", 520, 750),
            TimedWord("Again.", 835, 1_170), TimedWord("Later.", 1_220, 1_580))
        val streams = listOf(StreamAudio(Stream.THEM, samples))
        val finalLines = TimedFinalPass(FakeTimedSlot(words, raw)).decode(streams, listOf(span),
            selectPlaybackLabels(chunked, liveRemote, preferFinalDiarization = true))
        val liveLines = TimedFinalPass(FakeTimedSlot(words, raw)).decode(streams, listOf(span),
            selectPlaybackLabels(chunked, liveRemote, preferFinalDiarization = false))

        assertEquals(raw, finalLines.joinToString("") { it.text })
        assertEquals(listOf(SpeakerLabel.Them, SpeakerLabel.Overlap, SpeakerLabel.Them, SpeakerLabel.Unknown),
            finalLines.map { it.speaker })
        assertEquals(listOf(live, SpeakerLabel.Overlap, live, live), liveLines.map { it.speaker })
    }

    @Test
    fun `retaining live playback labels adds explicit overlap but never final speaker IDs`() = runTest {
        val results = listOf(
            TimedTranscription("First. Both.", listOf(TimedWord("First.", 0, 400), TimedWord("Both.", 400, 800))),
            TimedTranscription("Later.", listOf(TimedWord("Later.", 0, 400)))
        ).iterator()
        val live = SpeakerLabel.Remote(2)
        val labels = selectPlaybackLabels(
            diarized = listOf(
                SpeakerSpan(0, 1_000, SpeakerLabel.Remote(3)),
                SpeakerSpan(400, 500, SpeakerLabel.Overlap),
                SpeakerSpan(2_000, 2_500, live)
            ),
            liveRemote = listOf(SpeakerSpan(0, 1_000, live)),
            preferFinalDiarization = false
        )
        val lines = TimedFinalPass(FakeTimedSlot(results::next)).decode(
            streams = listOf(StreamAudio(Stream.THEM, source(3_000))),
            spans = listOf(span("a", Stream.THEM, 0, 1_000), span("b", Stream.THEM, 2_000, 3_000)),
            diarization = labels
        )

        assertEquals(listOf("First. ", "Both.", "Later."), lines.map { it.text })
        assertEquals(listOf(live, SpeakerLabel.Overlap, SpeakerLabel.Unknown), lines.map { it.speaker })
    }

    @Test
    fun `final playback ownership falls back to live IDs when final supplies overlap but no identities`() {
        val live = SpeakerSpan(0, 1_000, SpeakerLabel.Remote(2))
        val overlap = SpeakerSpan(400, 500, SpeakerLabel.Overlap)
        val final = SpeakerSpan(0, 1_000, SpeakerLabel.Them)

        assertEquals(listOf(live, overlap), selectPlaybackLabels(listOf(overlap), listOf(live), true))
        assertEquals(listOf(final, overlap), selectPlaybackLabels(listOf(final, overlap), listOf(live), true))
        assertEquals(listOf(final, overlap), selectPlaybackLabels(listOf(final, overlap), emptyList(), false))
    }

    @Test
    fun `voice naming excludes playback lines containing explicit overlap but allows touching boundaries`() {
        val live = SpeakerLabel.Remote(2)
        val labels = listOf(SpeakerSpan(0, 1_000, live), SpeakerSpan(400, 500, SpeakerLabel.Overlap))
        fun line(id: String, startMs: Long, endMs: Long, speaker: SpeakerLabel = live) =
            Utterance(id, "session", Stream.THEM, speaker, "speech", startMs = startMs, endMs = endMs)
        val lines = listOf(
            line("before", 0, 400),
            line("crosses start", 300, 401),
            line("crosses end", 499, 800),
            line("after", 500, 900),
            line("unknown", 10, 400, SpeakerLabel.Unknown),
            line("overlap label", 550, 850, SpeakerLabel.Overlap)
        )

        assertEquals(listOf("before", "after"), playbackNamingCandidates(lines, labels).map { it.id })
    }

    @Test
    fun `mic splits on actual word times and retains raw overlap without changing playback`() = runTest {
        val raw = "Good, morning!  Next."
        val words = listOf(TimedWord("Good", 20, 140), TimedWord("morning", 160, 340), TimedWord("Next", 360, 470))
        val lines = TimedFinalPass(FakeTimedSlot(words, raw)).decode(
            streams = listOf(StreamAudio(Stream.ME, source(1_000)), StreamAudio(Stream.THEM, source(1_000))),
            spans = listOf(span("m", Stream.ME, 200, 800), span("t", Stream.THEM, 200, 800)),
            diarization = listOf(SpeakerSpan(200, 800, SpeakerLabel.Remote(2))),
            micWords = TimedMeetingTurnSplitter(listOf(
                TimedMeetingTurnSplitter.SpeakerWindow(0, 400 * 16L, SpeakerLabel.Local(1)),
                TimedMeetingTurnSplitter.SpeakerWindow(400 * 16L, 800 * 16L, SpeakerLabel.Local(2))
            ), listOf((360 * 16L) until (550 * 16L)))
        )
        val local = lines.filter { it.stream == Stream.ME }
        val localSpeakers = listOf(SpeakerLabel.Local(1), SpeakerLabel.Overlap, SpeakerLabel.Local(2))
        assertEquals(localSpeakers, local.map { it.speaker })
        assertEquals(raw, local.joinToString("") { it.text })
        assertEquals(listOf(220L, 360L, 560L), local.map { it.startMs })
        val localAnchors = local.flatMap { line -> line.rawWordTimings.map { it.startSample } }
        assertEquals(listOf(220L * 16, 360L * 16, 560L * 16), localAnchors)
        assertTrue(local.all { it.micSpeakerResolvedByWords && it.hasVerifiedWordAlignment })
        val remote = lines.filter { it.stream == Stream.THEM }
        assertEquals(raw, remote.joinToString("") { it.text })
        // The short second sentence does not meet playback's minimum diarization overlap.
        assertEquals(listOf(SpeakerLabel.Remote(2), SpeakerLabel.Unknown), remote.map { it.speaker })
    }

    @Test
    fun `incomplete mic word coverage retains raw text without invented words or a speaker`() = runTest {
        val raw = "keep every  word"
        val line = TimedFinalPass(FakeTimedSlot(listOf(TimedWord("word", 10, 40)), raw)).decode(
            streams = listOf(StreamAudio(Stream.ME, source(100))),
            spans = listOf(span("m", Stream.ME, 1, 90)),
            diarization = emptyList(),
            micWords = TimedMeetingTurnSplitter(emptyList())
        ).single()
        assertEquals(raw, line.text)
        assertEquals(SpeakerLabel.Unknown, line.speaker)
        assertEquals(1L, line.startMs)
        assertEquals(90L, line.endMs)
        assertTrue(line.micSpeakerResolvedByWords)
        assertTrue(line.rawWordTimings.isEmpty())
    }

    @Test
    fun `a backend with no word times yields nothing so the caller can fall back`() = runTest {
        val lines = TimedFinalPass(FakeTimedSlot(emptyList())).decode(
            streams = listOf(StreamAudio(Stream.THEM, source(1_000))),
            spans = listOf(span("t1", Stream.THEM, 0, 1_000)),
            diarization = emptyList()
        )
        assertTrue(lines.isEmpty())
    }
}
