# Notes, provenance, and titles — the interaction spec

Implements [ADR-0027](../adr/0027-notes-are-the-readers-and-the-model-enhances-them.md): the reader's notes are
the input, the model enhances around them, and every generated line can be checked.

## 1. The note screen

```
┌───────────────────────────────────────┐
│ ← Acme renewal — Ana, Ben      ⋯      │  title + auto chip; tap to edit
│ 24 min · today · You, Ana, Ben        │  metadata chips (tap a person → profile)
│  Transcript │ Notes                   │  segmented control, 48 dp
│                                       │
│  My notes                             │  reader's layer, always first
│   they want the 40-seat tier          │  shown in ink-700, never rewritten
│   + ask about SSO timeline            │
│                                       │
│  Summary                              │  generated sections
│   Acme asked for a 25 → 40 seat move   │
│   [0:04] [0:11]                       │  citation chips
│   Ana will confirm SSO by Friday      │
│   [0:19]                              │
│  Action items                         │
│   ▸ Send the tier comparison  → You   │  owner-assigned (ADR-0026)
│   ▸ Confirm SSO date          → Ana   │
│                                       │
│  ✨ Template · Generic   🔁 Regenerate │  sticky footer, 64 dp
└───────────────────────────────────────┘
```

- **My notes come first** and are editable in place. They are a normal template section, so `openoats/v1` stays
  valid (ADR-0007).
- Generated bullets are **read-only text with citation chips**; long-press a bullet to edit it, which marks that
  bullet `edited=true` and stops regeneration from silently reverting it.
- `INFERRED` bullets carry a visible chip and are never presented as fact.

## 2. Provenance: the magnifier, as a chip

Tapping a citation chip opens a **transcript peek** — the 3 utterances around that point, the target line
highlighted, with "Open transcript here" and "Play from here". This is Granola's per-point magnifier, adapted to
a phone: a sheet, not a side panel, and it never loses the note's scroll position.

Rules:

- A bullet with **no** citations must be `INFERRED`; the UI renders it with a dotted left edge.
- A bullet whose citation no longer resolves (utterance deleted, file edited by hand) shows a **broken-citation
  chip** and keeps its text. Silently dropping the line would be worse.
- Citation chips render **current** speaker names at display time, from the directory — so renaming Ana updates
  every past note without rewriting files (the drift bug Otter documents).

## 3. Generate, regenerate, versions

| Action | Behaviour |
|---|---|
| **Generate notes** (bar after stop) | runs the ADR-0010 chain, shows a chunk counter ("Summarising 3 of 7 chunks"), cancellable |
| **Regenerate** | keeps the previous result as a version; the picker shows "current" and up to three older versions with their template and timestamp |
| **Template** | chosen before generating; changing it regenerates. Built-ins: Generic, Customer discovery, Incident. Custom templates are data (ADR-0016) |
| **Edit my notes → regenerate** | takes the edits into account; the version list shows "after edits" |

A version can be restored, which makes experimenting safe — the reason Granola's regenerate button is used at all.

## 4. The title

```
┌───────────────────────────────────────┐
│ Acme renewal — Ana, Ben        auto ✎ │
└───────────────────────────────────────┘
```

- Derived at stage 3 by the ADR-0016/0027 chain: calendar title → current topic → "Topic — participants" →
  "Meeting".
- The `auto` chip explains where it came from: `calendar`, `topic`, `participants`, `fallback`. Tapping it shows
  one line of explanation and offers the alternatives that were rejected, one tap to accept.
- Editing flips `titleSource` to `USER`; no later derivation overwrites it, and the file name and H1 rename
  together.

## 5. Export and sharing

- **Copy as markdown** (the file body, `x_kiku_*` stripped), **Share transcript**, **Copy citations**.
- Share uses Android's `ACTION_SEND` with a `content://` URI from a `FileProvider` — never a raw path.
- The share sheet states what is included: "includes transcript and 3 speakers' names".

## 6. States

| State | What the screen shows |
|---|---|
| Not generated | notes area shows My notes + a `GenerateNotesBar` with the estimated time ("about 40 s on this phone") |
| Generating | chunk counter + cancel; the transcript tab stays usable |
| Generated | sections + citation chips + version picker |
| Failed | the reason and one retry; My notes and transcript are untouched |
| Transcript-only rung | "Notes weren't generated on this device — transcript is saved" with the rung recorded (ADR-0010) |

## 7. Why this shape

Because a note you cannot check is a note you learn to distrust, and because the reader's own jottings are the
only record of what they thought mattered. Granola's product is built on exactly that claim; Teams' own docs
show the cost of getting attribution wrong (*"attributed to the space… not the individuals"*); Otter's docs show
what happens when derived artefacts drift from renamed speakers. Kiku keeps the input, cites the output, and
keeps ids — not names — in the file.
