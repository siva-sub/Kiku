# Live transcription and final transcription are different models, because no on-device model is best at both

The measured evidence is unambiguous. On the same benchmark family, the best streaming model on meeting
audio is roughly 40% relatively worse than the best offline model:

| Model | Mode | AMI (meetings) |
|---|---|---|
| Parakeet Ultra / Phonon-2.5 class | offline, VAD-segmented | **7.8 – 8.8** |
| Parakeet TDT v3 | offline, chunked | 9.4 |
| Nemotron 3.5 ASR Streaming 0.6B | native streaming | **13.4** |

Full table and sources: [research/on-device-models.md](../research/on-device-models.md).

## Decision

Two passes.

1. **Live pass.** A cache-aware streaming transducer produces the on-screen transcript, segment by
   segment. It is allowed to be less accurate; it exists to be *now*.
2. **Final pass.** When the session ends, every segment is re-decoded with the accuracy-tier deliverable.
   The final transcript replaces the live one in the meeting file.

## Considered Options

- **Streaming only.** Rejected: it permanently bakes a ~40% worse transcript into the artefact the reader
  keeps, to save one batch pass.
- **Batch only.** Rejected: a meeting app with no live transcript is a recorder, and the suggestions
  feature ([ADR-0008](0008-suggestions-pass-a-surfacing-gate.md)) needs a live transcript to trigger on.
- **Two passes. (Chosen.)** Live quality for the session, final quality for the record.

## Consequences

- Two ASR deliverables, and the slot machinery to swap them without holding both
  ([ADR-0005](0005-deliverables-and-fit-budget.md)).
- The live and final transcripts can disagree. That is expected, and the UI says the final pass is running.
- Segment boundaries come from VAD, not from the streaming model, so both passes see the same spans. This
  is what makes the re-decode cheap and safe.
- The accuracy tier is device-gated: a low-storage device gets the smaller deliverable for both passes
  rather than shipping without a final pass.
