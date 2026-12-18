# Notes are the reader's; the model enhances them and cites every line

## Context

Two post-meeting shapes exist in the survey:

- **Generate-and-replace** (Steno, Meetily): the model writes the note, the reader reads it.
- **Enhance-the-reader's-notes** (Granola): the reader's own raw notes are an *input*; the model adds structure
  and context around them, shows them highlighted, and puts a magnifier beside every generated point that jumps
  to the transcript or raw note it came from.

Granola's own write-up is explicit that this is the reason its output is trustworthy: *"Granola is built to
anchor AI assistance in your own notes… you jot what matters during the meeting."* Otter's speaker-management
docs also reveal the failure mode of the other direction: after a rename, *"summaries, outlines, Otter Chat and
search results may not always reflect updated speaker information"* — derived artefacts drift from their
sources unless provenance is stored.

## Decision

### 1. Two layers, never overwritten

| Layer | Who writes it | Where it lives |
|---|---|---|
| **My notes** | the reader, during or after the meeting | a normal template section ("My notes"), placed before the generated sections |
| **Enhanced notes** | the model, on request | the standard `openoats/v1` sections (Summary, Decisions, Action items, Open questions) |

The enhancer reads the transcript **and** My notes. My notes are quoted inline in the enhanced output with a
distinct style, so the reader can see which sentences are theirs. The model may add around them; it may never
rewrite or delete them.

### 2. Every generated bullet cites its source

```kotlin
data class Citation(val utteranceId: String, val atMs: Long)
data class NoteBullet(
    val text: String,
    val citations: List<Citation>,   // empty only when kind == INFERRED
    val kind: BulletKind             // FACT, DECISION, ACTION, QUESTION, INFERRED
)
```

- A bullet with no citations is only allowed as `INFERRED`, and is rendered with a visible "inferred" chip.
- A **citation chip** (timestamp) sits on every bullet; tapping it opens the transcript at that utterance with
  the line highlighted — Granola's magnifier, as a chip.
- Citations are stored in the file (`x_kiku_note_citations`), not recomputed, so a reader six months later can
  still jump to the sentence. When a speaker is renamed, bullets render the **current** profile name at display
  time (Otter's drift bug, avoided by keeping ids in the citation and names in the directory).

### 3. Generate, then regenerate — never silently replace

- "Generate notes" is an explicit bar (Steno), with a chunk counter while it runs.
- **Regenerate** keeps the previous result as a version (`x_kiku_note_versions`), so a second attempt can be
  compared rather than feared.
- A template is chosen before generating and can be changed afterwards by regenerating with a different one
  (Granola's ✨ / 🔁).
- Editing the enhanced note edits the file in place; editing My notes and regenerating takes the edits into
  account.

### 4. The title is derived, shown, and editable

[ADR-0016](0016-note-templates-and-auto-title.md)'s chain gains participants — and, per ADR-0026, participants
now actually exist:

1. calendar event title, when there is one;
2. `currentTopic` from the conversation state;
3. **participants**: "Acme renewal — Ana, Ben" when the topic is generic but the people are known;
4. `"Meeting"`, the honest fallback.

The title appears as an editable header with a small "auto" affordance. An edit flips `titleSource` to `USER`
and is never overwritten by a later derivation; the file name and H1 are renamed together (ADR-0016).

### 5. Notes generation is a chain, and the rung is recorded

ADR-0010's chain is unchanged: ML Kit GenAI → local deliverable → transcript-only. The rung, the provider, the
duration and the token count are recorded in `x_kiku_notes_engine`, because "why is this note worse than last
week's" must have an answer.

## Considered Options

- **Generate-and-replace.** Rejected: it discards the one input that encodes what the reader thought mattered,
  and it makes the reader a passive recipient of a summary they must then verify from scratch.
- **Enhance without provenance.** Rejected: a bullet you cannot check is a bullet you learn to distrust.
- **Citations as character offsets.** Rejected: speaker renames and cleanup edits shift offsets; utterance ids
  are stable by construction (ADR-0007).

## Consequences

- The note file carries `x_kiku_note_citations`, `x_kiku_note_versions` and `x_kiku_notes_engine`; readers of
  `openoats/v1` ignore unknown `x_kiku_*` fields by definition (ADR-0007).
- The note UI needs a two-mode editor (My notes / Enhanced) and a citation-chip renderer — specified in
  [notes-ux.md](../design/notes-ux.md).
- A note bullet whose cited utterance was deleted keeps its text and shows a broken-citation chip rather than
  vanishing.
