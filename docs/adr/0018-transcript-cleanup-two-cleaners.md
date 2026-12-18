# Cleanup runs twice: cheap rules live, model-assisted at the end

Raw ASR output is unpleasant to read: fillers, missing punctuation, no casing, and on the privileged tier,
echo artefacts from the far end's speakerphone. OpenOats runs two cleaners — a live one and a batch one —
and that split is right for a phone.

## Decision

**Live cleaner (rules only, no model).** Applied to each segment as it ends:

- Remove fillers (`uh`, `um`, `erm`, `you know`, `I mean`) only when they are surrounded by word boundaries
  and are not the whole segment.
- Capitalise sentence starts and lone `i`.
- Insert terminal punctuation where a segment ends without it.
- Never change meaning, never merge or split segments, never rewrite a word.

The original text is kept; the cleaned text is what the transcript shows. Both go to the session store.

**Batch cleaner (model-assisted, optional).** At session end, if a notes deliverable is loaded anyway, the
transcript may be re-punctuated and true-cased as a whole. This is stage 2 of the meeting file, and it
edits in place.

**Echo filter (capture level).** An acoustic echo artefact — the far end hearing itself — is detected per
utterance by text similarity to a recent utterance on the *other* stream, and dropped with a recorded
reason. This is the failure mode that makes transcripts look broken rather than merely imperfect.

## Considered Options

- **One model-assisted cleaner for everything.** Rejected: it puts a model on the critical path of the live
  transcript, and the live transcript has a latency budget of a few hundred ms.
- **No cleanup.** Rejected: fillers double the apparent word count and make the summary worse.
- **Two cleaners and an echo filter. (Chosen.)**

## Consequences

- The live transcript is deterministic, instant and testable without a model.
- Anything the batch cleaner changes is diffable: the session store has both versions.
- Cleanup must never touch numbers, names or quoted speech — a filler-removal regex that eats "I mean it" is
  a correctness bug, not a style issue, and it has a test.
