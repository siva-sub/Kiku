# Capture is modelled as two streams with fixed identities, not as one recording to be diarized

Diarization is the hard, expensive, error-prone part of meeting transcription. Most of it is unnecessary
if capture already separates the voices.

## Decision

Audio is captured as exactly two **streams** with fixed identities: *Me* (the microphone — always the
person holding the phone) and *Them* (whatever the phone is playing). Speaker labels within a stream come
from diarization, and diarization never runs across streams.

This mirrors OpenOats' `Speaker` model: `.you`, `.them`, `.remote(n)`.

## Considered Options

- **One mixed recording, then diarize everything.** Rejected: it throws away a free, perfect separation,
  then pays a model to reconstruct it badly. It is also the case where diarization is hardest — overlapping
  speech from a speakerphone.
- **Two streams, diarize both.** Rejected: the microphone stream of a person holding a phone is one voice
  by construction. Diarizing it only adds error.
- **Two streams, diarize the remote stream only. (Chosen.)**

## Consequences

- "You" is always correct and never a model's guess. That is the label the reader cares about most.
- On the privileged capture tier the downlink is already remote-only, so diarization is the *only* thing
  separating several remote participants, and it is worth spending 18 MB on
  ([ADR-0006](0006-diarize-the-remote-stream-only.md)).
- The meeting file's `participants` is `["You", "Them"]` until diarization adds `Speaker N` labels, which
  is exactly the extension point `openoats/v1` already specifies.

## Amendments

- **ADR-0026** corrects this ADR's claim that *"the microphone is always one person"*. A phone on a table
  captures everyone in the room, so `Stream.ME` is a **position**, not a person: the owner is resolved
  per-segment by voiceprint, and the mic stream is diarized when non-owner speech is detected. The two-stream
  model itself stands — it is the *mapping from stream to speaker* that is now evidence-based.
