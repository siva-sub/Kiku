# The final pass is whole-stream, sentences are the unit, cleanup is a stage

The two-pass design (ADR-0004) is right about *when* to decode — live for latency, final for accuracy — and
wrong about *what a final decode produces*. The final pass re-decodes each VAD span in isolation, so a
sentence split by the 12 s forced cut is decoded as two fragments, the diarizer is asked for a label per span
rather than per turn, and the recogniser's unfinished text (fillers, stutters, "Thursday, no, Friday") is
written to the meeting file unchanged. Readers see that as bad ASR and bad speaker attribution; most of it is
the shape of the final pass, not the model.

## Decision

### A final pass reads the whole stream once

A final recogniser that can take long audio is given the entire captured stream, not one VAD span at a time.
`sherpa-onnx`'s offline transducer and the alternative final backends window internally and return the whole
transcript with word times, so context at a boundary is the model's, not ours. VAD spans stay in the
pipeline for two jobs only: they bound diarization work, and they preserve the sample-exact fallback used
when a final backend fails. The live pass is unchanged; it is still segment-by-segment because it must be.

The public shape is a *timed word*. `pipeline/transcript/TimedWord.kt` and `SentenceSegmenter` turn the final
recogniser's word times into sentences: break after terminal punctuation, on a pause of 700 ms, at 40 words,
or past 15 seconds. A sentence is what the transcript shows and what the notes prompt reads. A one-word
fragment is folded backward only when it does not follow terminal punctuation — "Okay" after a full stop is
a backchannel with its own time, not part of the previous sentence.

### Speaker attribution is sentence × turn overlap, and silence is not a label

`TurnAttribution` overlaps sentences with the diarizer's turns and picks the speaker with the most
milliseconds, not the first non-empty label. A sentence is labelled only when the winner covers at least 25 %
of it and at least 300 ms; otherwise its speaker is null and the transcript says so. Overlapping speech keeps
the primary speaker and reports the others, so "both were talking" is representable. The old fallback to
`Them` on empty evidence made "no evidence" indistinguishable from "the first remote voice", which is the
root of the cluster churn readers reported.

This decision does not change ADR-0006 (diarization runs on the remote stream only) or ADR-0026 (the owner is
an anchor, not a voice the microphone must prove). It changes what happens when the evidence is weak: nothing
is invented.

### Cleanup is two stages, and rules come first

Post-ASR text is cleaned in the order the evidence supports:

1. **Deterministic rules** — `CleanupRules` removes hesitation fillers by language, collapses a run of three
   or more identical words into the first (two is emphasis, not a stutter), normalises whitespace, and
   corrects vocabulary from an n-gram match for names and jargon ("Charge B" → "ChargeBee", "Chat G P T" →
   "ChatGPT"). Rules are pure functions of `(text, config)`: no clock, no network, no model, and they are
   cheap enough to run on every import and every final pass.
2. **A bounded local model** — `DictationCleanup` sends the rules' residual to a small on-device model that
   applies the correction the speaker actually made and otherwise returns the text character for character.
   Its system prompt is part of the model, thinking is off, and the output is never generated with a cap that
   can truncate a meeting. A model failure carries stage 1 forward; it never blocks a meeting.

A model is not trusted to do a table's job. Sending raw ASR to a generative model to remove "um" and add
punctuation asks it to redo four tables and hope it agrees with itself; it also invites the failure mode the
cleanup model exists to prevent — improving text that was already correct.

## Consequences

- The transcript's timing is now model word times, so the player and the meeting file can seek to a word.
- A diarizer that fails yields unlabelled sentences, not a wrong label; the UI must show "speaker unknown"
  rather than "Them".
- The rules stage is safe to run on imports and on the live cleanup path; the model stage is a separate,
  cancellable background step with its own evidence in the meeting file.
- Existing meeting files remain valid: `openoats/v1` records sentences as utterances and keeps the raw
  `Heard` text, so a re-imported transcript can be rebuilt with the new segmentation without a schema bump.
- Backends that cannot return word times (the current Parakeet export is one) must say so through
  capability flags; the pipeline then falls back to span timing rather than fabricating 80 ms precision.
- The cleanup model is rendered through its own chat template with thinking disabled; pre-filling an empty
  think block is wrong for this graph (it returns empty output on some inputs). The host gate that established
  this, and the 13/14 + 4/4 digit result, is `docs/verification/2026-11-01-cleanup-gate.md`.
