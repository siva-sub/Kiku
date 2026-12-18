# Model storage is content-addressed, atomically installed, and reconciled on every start

## Context

By ADR-0005 a deliverable is one model at one quantization, pinned to a revision and verified by SHA-256. That
was a *rule*; it said nothing about the mechanics. The mechanics are where large on-device apps break:

- a 650 MB–1.5 GB download interrupted at 90% and restarted from zero on a phone network;
- a half-written file that later loads as garbage because nothing checked it;
- a `.part` file, a renamed blob, or a temp directory left behind after a crash, invisible and permanent;
- a model deleted by a cleanup pass while a session was still holding it open;
- two downloads racing and interleaving into the same path;
- an SD card removed, turning a missing model into a "corrupt" error that tells the reader nothing.

None of those are model problems; they are storage-lifecycle problems, and they make an app feel broken.

## Decision

### Layout

```
files/models/
  manifest.json                 # atomic: manifest.json.tmp -> rename
  blobs/<sha256>/…              # immutable, content-addressed, path derived from the digest
  tmp/<deliverableId>.part      # exactly one per deliverable, nowhere else
  quarantine/<sha256>-<ts>/     # bad blobs, kept for one session as evidence
```

The install sequence is fixed:

**download to `tmp/<id>.part` → stream-verify the digest → `fsync` → `rename` into `blobs/<sha256>` → append
the manifest entry.**

Because the rename is same-filesystem and the manifest write is itself a rename, a crash at any instant leaves
either no deliverable or a `.part`. It cannot leave a deliverable that exists but is wrong.

### Rules

1. **Blobs are immutable and content-addressed.** Nothing rewrites a blob in place; a re-download to a
   different digest is a different directory. The path is derived, never stored as free text.
2. **`reconcile()` runs at start-up and after any crash.** A blob with no manifest entry is quarantined (not
   deleted — it is evidence, and it may be the only copy of something); a manifest entry with no blob becomes
   `Corrupt`; a `.part` older than 24 hours is deleted; a `.part` whose deliverable is `Installed` is deleted.
3. **Nothing is deleted while leased.** A session takes a `DeliverableLease` and `gc()` skips leased ids,
   reporting them. Leases are registered with `SessionResources`, so a cancelled session cannot leak one.
4. **One transfer at a time, in a queue.** Parallel downloads on a phone network buy nothing and make cancel
   and progress dishonest. `cancel()` is a state (`InstallResult.Cancelled`), not an escaping exception.
5. **Resume with `Range`, and admit when you cannot.** If the server answers 200 instead of 206, the transfer
   restarts at zero and says so (`Downloading.resumable = false`). The digest is always checked at the end,
   so a resume can never install wrong bytes.
6. **Two different absences.** `Absent` means "download it"; `Corrupt` means "the bytes are wrong, quarantine
   them". A removed SD card is `Absent` (with `STORAGE_UNAVAILABLE`), never `Corrupt` — the reader should not
   be told their model is damaged when it is on a card in a drawer.
7. **The fit budget is checked before a byte moves** (ADR-0005), and free space before the transfer starts.
   Peak disk use is `downloadBytes` plus the manifest, because the rename moves the `.part` rather than
   copying it — while the fit budget on RAM reads `residentBytes` (ADR-0005's two sizes).
8. **Internal storage is the default.** `filesDir/models` is private and always mounted. An external/SD
   location is opt-in and recorded in the manifest, so a missing volume is detectable as a volume rather than
   inferred from a missing file.

### Why quarantine instead of delete

A digest mismatch after a 650 MB download is either a corrupted transfer or a pinned URL that no longer serves
the documented bytes. Deleting the evidence makes the second case indistinguishable from the first, and the
second case needs a person to look at it. Quarantine keeps the bytes for the session, records the actual
digest next to the expected one, and lets `gc()` reclaim the space once the report has been written.

## Considered Options

- **Download straight to the final path and verify afterwards.** Rejected: an interrupted download leaves a
  loadable-looking file that fails at first inference, far from the cause.
- **Trust the transport and skip the digest.** Rejected by ADR-0005, and by every CDN incident ever.
- **Delete unreferenced blobs aggressively at start-up.** Rejected: it races with an install that has just
  written a blob but not yet its manifest line. Quarantine with an age threshold removes the race.
- **Let the platform downloader (`DownloadManager`) own the files.** Rejected: no control over the final path,
  no streaming digest, and its database is a second source of truth beside the manifest.

## Consequences

- `DeliverableStore` is the only writer of model bytes; `SessionResources` is the only owner of leases.
- Every start-up pays one directory scan (a few ms for a handful of directories) and the app reports
  `ReconcileReport.clean` in diagnostics rather than silently fixing things.
- The settings screen can show real storage numbers — `StorageUsage` includes `quarantinedBytes`, so "why is
  1.2 GB free but the model won't fit" has an answer.
- Storage assumptions that the store relies on (same-volume atomic rename, digest sensitivity, free-space
  reporting) are probed on the device by `DeviceContractTest` probe `storage`, so they are verified rather
  than assumed.
