# Shipped weights are Apache-2.0 or MIT; everything else must be earned

Yomu arrived at the same rule after discovering that "a model you may not redistribute is not curated".
Kiku adds a second axis: the models that are *best* on arm64 Android are increasingly NVIDIA-licensed or
CC-BY, and those need handling, not rejection.

## Decision

| Licence class | Policy |
|---|---|
| **Apache-2.0, MIT** | Ship. Licence shown in the picker. |
| **CC-BY-4.0** (Parakeet family, WeSpeaker weights, Phonon-2 weights) | Ship, with the attribution rendered in-app next to the deliverable, not buried in a licence screen. |
| **OpenMDW-1.1** (Nemotron ASR, Nemotron Diarization) | Review before shipping; until reviewed, tagged Experimental and not the default. |
| **CC-BY-NC** (some LiteRT community ports) | **Do not ship.** The non-commercial clause is incompatible with this app's licence. |
| **GPL-3.0 / AGPL-3.0 code** (ShizuCallRecorder, OpenOats-adjacent code) | Technique may be read and reimplemented; code may only be copied if the whole app's licence is compatible. |

Every deliverable carries its licence and, where required, its credit in the catalogue entry — the same
place the size and sha256 live, so it cannot drift.

## Considered Options

- **Apache/MIT only (Yomu's rule).** Rejected: it would exclude Parakeet, Phonon and WeSpeaker, which are
  the best-measured speech models on this platform, and CC-BY is a tractable obligation.
- **Ship anything with a model card.** Rejected: CC-BY-NC ports of permissively-licensed originals are
  common (the Omnilingual LiteRT port is nc, its originals are Apache-2.0) and would be a silent violation.
- **The table above. (Chosen.)**

## Consequences

- Attribution is a UI requirement, not a legal appendix: a CC-BY deliverable shows its credit where the
  reader picks it.
- The licence check happens at catalogue-review time and its result is a field on the entry, dated.
- A deliverable whose licence is unclear is Experimental and off the default path.
