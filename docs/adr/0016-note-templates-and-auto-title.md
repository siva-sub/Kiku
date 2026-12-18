# Notes are shaped by a template, and the title comes free from the conversation state

The reader should never have to name a meeting, and should never get a file called `meeting.md`.

## Auto-title

**Decision: the title is derived, never asked for.**

Source order, first available wins:

1. **The calendar event** the session matched, if detection found one
   ([ADR-0017](0017-detect-meetings-and-never-auto-record.md)). The reader already named this meeting
   once, in their calendar.
2. **The conversation state's `currentTopic`**, which suggestions already compute. Deriving the title from
   a value the pipeline maintains anyway costs **zero extra model calls**.
3. **`"Meeting"`**, the format's own fallback, when neither exists.

The title becomes the filename slug (`YYYY-MM-DD-HHMM-kebab-title.md`, ASCII, ≤60 chars, `openoats/v1`
rules) and the `title` frontmatter field, which must always be quoted. When stage 3 produces a better title,
the file is **renamed** and the H1 updated together — never one without the other, because the spec requires
them to match.

## Note templates

**Decision: the sections and their rules are data, not code.**

A template is a system prompt plus an ordered section list:

| Template | Sections | Use |
|---|---|---|
| `generic` (default) | Summary, Action Items, Decisions | anything |
| `customer-discovery` | Summary, What They Need, Objections, Action Items, Decisions | sales, interviews |
| `incident` | Summary, Timeline, Impact, Root Cause Candidates, Action Items | post-mortems |

A template may **add** sections between `## Decision

**Amendment (ADR-0027):** the derivation gains a participants rung, which only became possible once speakers
could be identified (ADR-0021/0026): calendar title → `currentTopic` → **"Topic — Ana, Ben"** from identified
participants → `"Meeting"`.s` and `## Transcript` and may restate the rules for
existing ones. It may not change the required sections' order (the spec fixes it) and may not license a
rewrite of the transcript.

## Considered Options

- **Ask the reader for a title at stop.** Rejected: it is the moment they are least likely to be looking at
  the phone.
- **One hardcoded prompt.** Rejected: a post-mortem and a sales call genuinely want different sections, and
  the difference is text, not logic.
- **Derive the title; template the sections. (Chosen.)**

## Consequences

- Titling is free until stage 3, and stage 3 may improve it.
- A template is portable: it can be exported as text, shared, and tested against a fixed transcript.
- The grammar ([ADR-0010](0010-notes-generation-chain.md)) applies to Action Items under every template, so a
  custom template cannot produce malformed tasks.
