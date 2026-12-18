# Diarization runs on the remote stream only, and is optional

From [ADR-0002](0002-two-streams-you-and-them.md): the microphone stream is one voice by construction.
Diarization therefore only ever answers "which of the people on the other side is talking".

## Decision

- Diarization runs on the **remote stream only**.
- On the privileged tier with a downlink split, "remote" is the downlink.
- The diarizer is a deliverable; a device that cannot hold it still gets a working app with *You*/*Them*
  labels, which is what OpenOats ships today.

## Model choice

| Deliverable | Size | Mode | Notes |
|---|--:|---|---|
| **LiteRT WeSpeaker ResNet34 + pyannote-seg 3.0** (default) | **18 MB** | offline, per-session clustering | measured GPU/NPU on Android; 1.99 ms p50/window on a Snapdragon 8 Elite class device |
| Nemotron 3 Diarization | 70 MB | streaming, ≤8 speakers, 0.32 s | only if live speaker turns are wanted |

The LiteRT stack is the default because it is a tenth of the size, runs on the GPU or NPU, and post-session
labelling is all the meeting file needs. Live turns are a nice-to-have, not the artefact.

## Consequences

- Speaker labels are assigned **after** the fact on the final transcript, so the live transcript may show
  `Them` where the final one shows `Speaker 2`. The UI says so once, rather than pretending.
- Cluster indices are mapped to stable labels by *arrival order*, never by current cluster count — the
  bug OpenOats documents in `DiarizationManager.speaker(forDiarizerIndex:)`, where a rule that depended on
  the cluster count split a single participant across two labels.
- Speaker *names* require the reader to label a cluster. Kiku must not invent names (see the speaker rules
  in `openoats/v1`).

## Amendments

- **ADR-0026** removes "only". The remote stream is always the one that needs diarization, but the microphone
  stream needs it too whenever owner coverage is low and other voices are present. The trigger is measured
  (`OwnerCoverage.needsMicDiarization`), the cost stays bounded, and the decision is recorded in the session.
