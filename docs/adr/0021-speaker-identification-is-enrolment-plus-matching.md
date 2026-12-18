# Speaker identification is enrolment plus matching, and it is a separate slot from diarization

## Context

ADR-0006 answers "how many voices, and when did each speak" — diarization. It does not answer "who was that".
OpenOats has the same gap: its `Speaker.remote(n)` labels are structural, and its named-participant support is
a UI affordance rather than an identification pipeline. A meeting app that cannot attach a name to a voice
produces notes nobody can act on ("Speaker 3 will send the deck").

The platform supplies names but never a voice: `CalendarContract` attendees for the meeting being recorded,
`ContactsContract` for a person, and **no speaker-verification API of any kind**. So identification is Kiku's
job, and the voiceprints it creates are biometric data.

## Decision

### Three layers, never conflated

| Layer | Question | Slot | Runs |
|---|---|---|---|
| **Diarization** | who spoke when, within this session | `DIARIZATION` | per session, offline (ADR-0006) |
| **Enrolment** | create a voiceprint for a known person | `SPEAKER_EMBEDDING` | on demand, one window per person |
| **Identification** | which known person is this cluster | `SPEAKER_EMBEDDING` + matcher | once per session, after diarization |

Identification consumes diarization's clusters; it never replaces them. A cluster that fails to match stays
`Remote(n)` and is offered for enrolment — a wrong name is worse than no name.

### The matching rule

1. **Only clusters with ≥2 segments and ≥1.5 s of speech are matched.** One short turn is not evidence.
2. Embeddings come from the WeSpeaker ResNet34 deliverable already chosen in ADR-0006 (12.7 MB), normalised,
   compared by cosine similarity. One voiceprint per person is a **mean of up to 10 enrolled segments**,
   recomputed as more are added; the spread is stored and used to widen that person's acceptance range.
3. **Thresholds are per-person, calibrated from their own enrolment spread**, with a global floor. A match
   needs both `score ≥ threshold` **and** a margin over the runner-up name; otherwise the cluster is
   ambiguous and stays unnamed. Ambiguity is reported, not guessed.
4. Matching is **whole-session batch**, inside the same pass that produces the final transcript. No live
   naming from a partial cluster.

### Name priority

`user-typed during the meeting` > `calendar attendee matched by voice` > `contact matched by voice` >
`enrolled voiceprint` > `Speaker N`. Stage 3 writes the winning name into the transcript and the H1, per
ADR-0016.

### Biometric handling (this is the part that must not be softened)

- Voiceprints are **stored encrypted at rest** with a Keystore-backed key, in the app's private store.
- They are **never exported**, never included in the `openoats/v1` file, never uploaded, and not covered by
  the network paths ADR-0022 permits — a voiceprint is not a document.
- Enrolling a person requires an explicit action naming them; there is no silent enrolment from meeting audio.
- Deleting a person deletes every voiceprint and embedding derived from their audio, and the deletion is
  reported in the settings screen with a count.
- The settings screen states plainly that voice data is biometric and stays on the device.

## Considered Options

- **Name clusters by voice without enrolment** (embedding-to-embedding within the session only). This is what
  diarization already does; it cannot give a name.
- **Use `EXTRA_BIASING_STRINGS` alone** to make the ASR spell names correctly. Necessary but insufficient —
  it improves spelling, not attribution.
- **Full online speaker recognition service.** Excluded by ADR-0001 and by the biometric rule above.
- **Enrolment + per-person calibrated matching, offline.** Chosen.

## Consequences

- `SlotName` gains `SPEAKER_EMBEDDING`; the catalogue gains one 12.7 MB deliverable (shared with ADR-0006's
  diarization stack — same model, same slot budget).
- `core/Speaker.kt` gains `SpeakerId`, `SpeakerProfile`, `NameSource`, and `SpeakerLabel.Named`, so the
  `openoats/v1` writer stops inventing participant names from strings.
- The transcript UI needs one new state: **"Speaker 2 — is this Ana? [Yes] [No] [Not in this meeting]"**,
  which is the only place a name is ever confirmed from a voice, and the only place enrolment is offered.
- Name spellings feed `AsrOptions.biasingStrings` for the next session, so the system improves without any
  model retraining.
