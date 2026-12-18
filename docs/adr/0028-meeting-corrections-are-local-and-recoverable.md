# Meeting corrections are local, replayable, and recoverable

A meeting transcript is a record the reader must be able to correct without putting the durable ASR audit at
risk. The correction surface has to support the mistakes that actually happen — a wrong speaker on one turn,
a voice merged into the wrong person, a line that should not be shown, a sentence the recogniser mangled —
and it has to survive the final ASR pass that may re-decode the same utterance id after the reader edited it.

## Decision

### Corrections are meeting-local operations

A `MeetingParticipant` belongs to one meeting. Its `id` is the identity; `displayName` is presentation; an
optional `profileId` is only an association with a saved person. Assigning a turn to a participant never
renames a global profile, writes a voiceprint, or edits another meeting. Two profiles with the same name — or
two participants linked to the same profile — remain distinct identities.

The supported operations are add, rename, remove, reassign (selected stable utterance ids, or all current
turns of one speaker in this meeting), merge (reassign a whole speaker to an existing participant), unassign,
transcript edit, hide, and manual turn. Names are unique within a meeting (case-insensitive); a collision is
an explicit failure. Removing or unassigning a participant keeps the spoken text and labels it `Unknown`.
Manual turns carry `MANUAL` as their source and are rejected when their end time exceeds a known finished
recording duration; a session with no recorded audio accepts the reader's valid chosen times.

### Raw records are never rewritten

`Utterance.text`, `id`, `startMs` and `endMs` stay the ASR record. A correction sets `correctedText`; hiding
sets `hiddenByUser`; a typed turn sets `source = MANUAL`. `displayText` reads corrected → cleaned → raw.

Every edit is one append-only JSONL operation with a unique operation id. Projection replays all active
operations **after** the latest `Heard` record, so a later final-ASR pass cannot undo a typed name or a
corrected sentence. Undo and redo append `UNDO`/`REDO` records that refer to operation ids; a new edit clears
the redo stack. One operation is one fsynced line, and the meeting file is rebuilt from the projection while
the raw JSONL stays intact.

`SessionStore.transcript(sessionId)` returns the reader-facing projection, hiding removed turns. The
`includeHidden` overload is for citation resolution, tombstones and audit, not for notes or exports.

### Existing notes are kept and flagged, never silently regenerated

A correction does not rewrite the summary, any generated bullet, an action owner or a due date. It flags the
selected note version for review instead. Each generated version stores a `transcriptRevision` digest of the
exact input the model saw — visible utterance ids, speaker identities and names, text, timing, source, and
canonical participant names. `MeetingEditor.notesNeedReview` compares that digest with the current
`MeetingTranscriptSnapshot`; `snapshot()` returns the same transcript, names and digest under the store lock
for a generation run.

The comparison survives restart, a later final-ASR `Heard` and version restore. Undoing back to the generated
source clears it when the digest matches. A legacy version without a digest is clean until a correction exists,
then conservatively flagged. A stale meeting carries a visible `## Notes Review` section in the markdown as
well as the private revision, so stripping `x_kiku_*` metadata cannot hide the warning from a public reader.

Action owners are names, not speakers. A correction never reassigns an owner to the new speaker; instead the
existing owner string stays in the Action Items section and is kept in the frontmatter `participants` list, so
the `openoats/v1` owner constraint remains satisfied without inventing a person or destroying the note. The
visible review section explains that the owner is unchanged.

### Trash is a complete, restorable meeting

Meeting deletion moves the markdown file, its JSONL trail and its audio directory into a private trash
directory. Because three filesystem moves cannot be atomic, a same-filesystem journal is written before the
first move and completed on the next trash operation; an interrupted move is finished rather than leaving a
half-meeting. Restore uses the original session id, keeps notes, note versions, citations, manual edits and
audio, and picks an unused filename suffix if another meeting now owns the name. Live collisions are refused,
never overwritten.

Permanent deletion only searches the trash directory. It cannot reach speaker profiles, voiceprints, security
storage or another meeting by construction, and there is no automatic age-based purge. The trash root and each
entry are canonical-confined, so a symlink cannot make list, recovery, restore or delete read outside it.

Editor mutations and trash operations share the `SessionStore` monitor for their whole read/append/rewrite or
move/restore transaction. `updateContent`, rename, delete, append and meeting writes refuse while a trash
operation is pending. `fileFor` stays deliberately raw for recovery during `MOVING`, but the reader-facing
`list` hides sessions with a pending trash journal; the trash recovers before the parent refreshes that list.
This is what stops a background notes update from recreating the markdown after its move.

## Consequences

- `SessionStore.delete` remains for callers that explicitly want permanent deletion; the UI routes ordinary
  deletion through `SessionTrash`.
- A citation to a hidden turn stays resolvable with `transcript(includeHidden = true)`, so provenance is not
  lost when a reader removes a line from view.
- A merge is one `MERGE_PARTICIPANTS` operation: every source-assigned turn moves to the target, the source
  leaves the active roster, and one undo restores both sides together. A named speaker's persisted key is
  `person:<id>`, never the display name; old name-keyed JSONL is replayed by person id, or by a legacy name
  only when that name maps to one unambiguous identity.
- The trash journal is internal metadata, not part of `openoats/v1`.
