# The meeting file is `openoats/v1`, adopted unchanged

OpenOats already specifies a meeting format with the properties this app needs, and it has thought about
the things that are easy to get wrong (filename ordering, frontmatter types, why the summary sits above the
transcript). Re-specifying it would be pure loss.

## Decision

Kiku writes `openoats/v1` unchanged:

- Filename `YYYY-MM-DD-HHMM-kebab-title.md`, lexical order = chronological order.
- Flat YAML frontmatter, ≤20 lines, `title` always quoted, arrays never comma-strings, `x_*` for extensions.
- Body order: `# Title`, then `## Summary`, `## Action Items`, `## Decisions`, then `## Transcript` last.
- Transcript lines match `^\[(\d{2}:\d{2}:\d{2})\] \*\*(.+?):\*\* (.*)$`, timestamps relative to meeting start.
- Action items are `- [ ] task [owner:: Name] [due:: YYYY-MM-DD]`, owner before due, one line each.

Stage 3 **inserts** sections above the transcript and never rewrites the transcript.

## Considered Options

- **JSON-only session store, no markdown.** Rejected: the artefact a reader keeps has to be readable,
  greppable and Obsidian-native. The JSONL store stays for word-level data and suggestion events.
- **A Kiku-specific schema.** Rejected: it fragments a small ecosystem for no benefit, and the `x_` escape
  hatch already covers anything Kiku needs (`x_kiku_capture_tier`, `x_kiku_live_model`).
- **Adopt `openoats/v1`. (Chosen.)**

## Consequences

- Files produced by OpenOats open correctly in Kiku and vice versa. That is the strongest available check
  that the writer is right.
- Kiku's extras ride in `x_kiku_*` fields and are ignored by parsers that do not know them.
- If the format ever needs to change, it changes upstream or it becomes `openoats/v2`; Kiku does not fork it.
