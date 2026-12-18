# The live surface is a dock plus a sheet, never a full-screen takeover

## Context

While a meeting is being recorded, three things compete for a 390 × 844 dp phone screen: the transcript (the
product), the state of the recording (the trust), and live suggestions (the differentiator). Desktop projects
solve this with a permanent sidebar and a side panel — space a phone does not have. The one Android project in
the survey records a decisive user rejection: OpenWispr's dictation went from a full-panel window, to a 64 dp
strip, to **nothing but the key itself**, because *"dictation must take no extra space"*.

## Decision

1. **A dock owns recording state.** Always at the bottom, 88 dp including insets: elapsed time, an audio level
   meter, and stop. It is the only permanently visible chrome during a session.
2. **The transcript owns the rest of the screen** and is the only scrolling surface.
3. **Suggestions peek, then expand.** A 64 dp peek bar above the dock showing the current suggestion's first
   line and its evidence count; tapping opens a bottom sheet at 55 % height, draggable to full. Collapsed by
   default, always dismissible by swipe-down, and it never animates open on its own.
4. **Nothing is a dialog** unless it blocks a decision that cannot be deferred (permissions, egress consent).
   Everything else is a sheet, an inline card, or a snackbar-in-dock.
5. **Auto-scroll yields to the reader.** If the transcript is scrolled up, new utterances do not pull it down;
   a "jump to live" pill appears above the dock instead.
6. **The dock carries every wait:** preparation, transcription of a segment, notes progress, download. One place
   to look for "what is happening".

## Considered Options

- **Full-screen live view with tabs (Transcript / Suggestions / Notes).** Rejected: it hides the transcript behind
  navigation exactly when the reader is watching it, and OpenWispr's users rejected the same instinct twice.
- **Side-by-side split.** Rejected on width: 390 dp split in two leaves 195 dp per pane, below the readable
  minimum for a transcript line.
- **Notifications only, no in-app live surface.** Rejected: the reader is in the app, and Meetily/Steno both keep
  the live surface in-window.
- **Dock + peek + sheet.** Chosen.

## Consequences

- `docs/design/flows.md` holds the dp budget; the dock at 88 dp and the peek at 64 dp are the numbers other
  screens must respect.
- Live-surface motion is capped at 120 ms (ui-language.md) because the dock updates constantly; the sheet uses the
  240 ms enter/exit.
- The suggestion card component must render in two densities — one line in the peek, full card in the sheet —
  which is why `SuggestionCard` takes a `density` parameter rather than being two components.
- Accessibility: the dock's level meter is never the only signal (timer text is), and transcript updates use
  `liveRegion` semantics, not announcements (deprecated in Android 16).
