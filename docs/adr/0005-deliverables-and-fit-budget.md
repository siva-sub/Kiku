# The catalogue lists deliverables and gates them on a measured fit budget

Adopted almost verbatim from Yomu's ADR-0009/0014/0017, because the problem is identical: a phone must
decide *before downloading* whether a model will run.

## Decision

**Two sizes, never one.** `downloadBytes` is what the transfer costs (an archive is smaller than what it
unpacks to — sherpa-onnx ships `.tar.bz2`); `residentBytes` is what the model occupies once installed and
loaded. The fit budget uses `residentBytes`; the storage pre-check uses `downloadBytes`. Conflating them
under-states a live session by nearly 200 MB, which is the difference between "offered and fits" and "offered
and OOM-killed" (finding C1 in [the repo review](../analysis/repo-review.md)).

**An entry is a deliverable**: one model at one quantization, with its own size, sha256, pinned revision
URL and licence. Two quantizations are two entries.

**The fit budget** is `residentBytes + RESIDENT_OVERHEAD ≤ totalMem × USABLE_FRACTION`, estimated from
measurement, never by parsing a file that is not yet on disk. Entries that do not fit are **disabled with
the reason shown**, not hidden.

**Pinning is content-addressed.** `…/resolve/<revision-sha>/<file>` plus a sha256 recorded in the entry —
the Hugging Face LFS oid *is* the file's sha256. `/resolve/main/` is never used.

**Slots are mutually exclusive and loaded on demand.** A session holds the live ASR and the diarizer
together (≈720 MB); it unloads both before the final pass, and unloads that before the notes model. The
peak is one model, not the sum.

## Considered Options

- **Parse the GGUF/ONNX header to size the model.** Rejected: that requires the file to already be on
  disk, which is precisely the moment the decision is *not* being made.
- **One big "recommended" model per device tier.** Rejected in Yomu for the same reason it is rejected
  here: it multiplies the support surface and makes the shipped experience non-deterministic.
- **Sum of all slots as the budget.** Rejected: it would exclude a device that can comfortably run each
  stage in sequence.

## Consequences

- The downloads screen is a first-class surface, not a splash screen: sizes, speed labels, licences and
  credits are all shown before a byte is fetched.
- A device that fits only one accuracy tier gets the smaller deliverable explicitly, never a silent
  downgrade.
- The catalogue is the single place a model's claims live — and each claim links to its evidence
  ([CODING_STANDARDS.md](../../CODING_STANDARDS.md) rule 6).
