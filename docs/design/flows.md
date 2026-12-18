# Flows and screen real estate

The dp budget everything else must respect, followed by the flows that use it. Target: **390 × 844 dp**, phone
portrait, edge-to-edge, one hand. Tablet/fold is a later concern and must not distort these numbers.

## The budget

```
844  viewport
 -24 status bar / top inset
 -64 top bar (session title, overflow)
      ── content viewport 732 dp ──
 -88 live dock (elapsed · level meter · stop)         ← ADR-0025
 -64 suggestion peek bar (optional, above the dock)
 -24 navigation-bar inset
 -80 bottom navigation (Now · Sessions · Notes · Settings)   — visible during a live session
 ===
 660 dp of transcript when live, 588 dp with a suggestion peeking, 732 dp when idle
```

**Approved delta:** the tab bar stays visible during a live session so manual Chat and the other destinations
can be opened without stopping capture. The 88 dp dock and 64 dp peek are shared chrome under that destination
(the transcript pane never draws a second dock), so the transcript still keeps about 500 dp with a peek. This
supersedes the earlier "hidden during a live session" budget note; leaving a session is still explicit.

Rules that fall out of the numbers:

| Rule | Why |
|---|---|
| The transcript needs ≥ 520 dp to be worth scrolling | below that it is a ticker, not a transcript |
| No component may exceed **160 dp** of permanent chrome during a session | dock + peek = 152 dp, which is the whole allowance |
| Sheets open at **55 %** (≈ 464 dp), drag to 100 %; the peek is 64 dp | a half sheet still shows 3–4 transcript lines above it |
| Primary controls live in the **lower 40 %** (≥ 338 dp from the bottom) | thumb reach on a 844 dp screen |
| Touch targets ≥ 48 dp, and ≥ 56 dp for the two session controls | the stop button is pressed under stress |
| Text ≥ 14 sp for transcript, ≥ 16 sp for anything the reader taps | transcript is read at arm's length in a meeting |

## Screen graph

```
Now (idle) ──tap start──▶ Now (live) ──stop──▶ Session detail (Transcript | Notes)
   │                          │                          │
   │                          └─sheet: suggestions        └─bar: Generate notes ─▶ Notes (generating → done)
   ├─▶ Sessions ──▶ Session detail
   ├─▶ Notes    ──▶ Note editor (read | edit)
   └─▶ Settings ──▶ Providers · Models & storage · Egress audit · Speaker profiles · Appearance
```

The original plan used four bottom tabs. During a live session the tabs stay available and the
shared dock is rendered under the current destination. Predictive back returns to Now from another destination;
from the live transcript it opens the leave confirmation — leaving a live session is always an explicit act.

## Flow 1 — start a meeting

```
┌───────────────────────────────┐   idle
│ Kiku                     ⋯    │   64 dp top bar
│                               │
│         ╭───────────╮         │   the one start affordance:
│         │   start   │         │   240 dp paper disc, centred,
│         ╰───────────╯         │   whole disc is the target
│                               │
│  Capture: mic · playback  ▾   │   48 dp tier row, tappable
│  Last: Standup · 12 min       │   one-line resume affordance
├───────────────────────────────┤
│  Now   Sessions  Notes  Set.  │   80 dp
└───────────────────────────────┘
```

- **Tap-down opens the mic; tap-up commits the session** (OpenWispr's latency fix applied to a tap). A drag off
  the disc abandons silently and nothing is written.
- The tier row is a sheet, not a dialog: it explains what each tier records and what it needs, and the Privileged
  tier is only listed when Shizuku is present.
- If a previous session ended without a stop (process death), the disc is replaced by a **recovery card** —
  Meetily's startup check, with "Resume writing to this session" and "Keep transcript, start a new one".

**States:** ready · preparing (model warm-up, with the artefact identity line) · needs-permission (one action) ·
needs-download (size + fits/doesn't fit, per ADR-0005) · recovery.

## Flow 2 — the live session

```
┌───────────────────────────────┐
│ ● Standup — 12:04          ⋯  │   64 dp  (● pulses at ≤120 ms)
│                               │
│  You        0:03              │   transcript, 660 dp
│   Let's start with the deck.  │   speaker chip = 48 dp target
│  Speaker 2  0:09              │
│   I sent it last night…       │
│  ── jump to live ──           │   pill appears only when scrolled up
│                               │
├───────────────────────────────┤
│ Pricing: 40-seat floor · 2 ev │   64 dp peek, one line + evidence count
├───────────────────────────────┤
│ 12:04  ▁▃▅▂▁  ⏸  ■            │   88 dp dock: elapsed · level · pause · stop
└───────────────────────────────┘
```

- **Auto-scroll yields to the reader**: scrolling up stops following; the "jump to live" pill restores it.
- **Speaker chip** opens the disambiguation card (ADR-0021): "Speaker 2 — is this Ana? [Ana] [Ben] [Not this
  person]". Naming is a two-tap act, never automatic.
- **Long-press an utterance** → actions sheet: copy · rename speaker · mark as decision · mark as action item ·
  open notes at this point later.
- **The peek bar** shows one suggestion. Tap → sheet at 55 % with the full card, its evidence, its `Why` line.
  Swipe down dismisses. Feedback is two icons — that is the whole interaction.
- **Stop** is a 56 dp target, and it asks nothing: the transcript is already saved (Steno's transcript-first rule).
  A sheet then offers "Generate notes" and "Open transcript".

## Flow 3 — after the meeting

```
┌───────────────────────────────┐
│ ← Standup · 12:04 · 24 min ⋯  │
│  Transcript │ Notes           │   48 dp segmented control
│  [0:00 ───────●─────── 24:00] │   56 dp scrubber (anarlog's timeline)
│                               │
│  You        0:03              │   transcript highlights the playing line
│  Ana        0:09              │
├───────────────────────────────┤
│  Generate notes               │   64 dp bar (Steno's GenerateNotesBar)
└───────────────────────────────┘
```

- Notes generation is an explicit bar, with a chunk counter while it runs, then the Notes tab opens.
- Playing audio highlights the utterance and scrolls to it — the verification loop for a note you do not trust.
- The file on disk is `openoats/v1` from the first second; this screen only reads it.

## Flow 4 — finding a meeting

```
┌───────────────────────────────┐
│ Sessions                      │
│ ┌───────────────────────────┐ │   search field, 56 dp, no ⌘K on a phone
│ │ search titles, speakers…  │ │
│ └───────────────────────────┘ │
│  All · Customers · 1:1        │   40 dp folder chips
│                               │
│  Standup            24 min    │   row 88 dp: title, date, duration,
│  You, Ana, Ben · today        │   participants, one-line gist
│ ─────────────────────────     │
│  Acme renewal       51 min    │
└───────────────────────────────┘
```

- Pull-to-refresh is deliberately absent: nothing is remote, so a refresh affordance would be a lie.
- Search matches title, participants and note text; results show the matched line, not just the title.

## Flow 5 — settings, models and trust

| Screen | Contents |
|---|---|
| Providers | One row per role (ASR · notes · suggestions · embeddings): current provider, class badge, capabilities summary; tapping opens `EgressConsentSheet` for network classes |
| Models & storage | Every catalogue entry with its **resident/download sizes, licence chip, attribution, and fit verdict**; `StorageUsage` including quarantined bytes; "Verify" and "Delete" per entry |
| Egress audit | The session's `x_kiku_egress` records — role, provider, bytes, duration — for the meeting you are looking at |
| Speaker profiles | Enrolled people, their segment counts, per-person delete, and the biometric statement (ADR-0021) |

## Gesture map

| Gesture | Where | Does |
|---|---|---|
| Predictive back | everywhere | closes sheet → then screen → never leaves a live session silently (confirms) |
| Swipe down | sheets | dismiss |
| Long press | utterance · suggestion · session row | actions / feedback / rename |
| Drag | sheet handle · scrubber | resize sheet · scrub audio |
| Tap-down/tap-up | the start disc | open mic / commit session |
| Double-tap | — | nothing. Deliberately unassigned |

## States every screen must define

Taken from [components.md](components.md) and the projects in
[interaction-patterns.md](../research/interaction-patterns.md): **empty** (with one action), **loading** (shimmer
+ what is loading), **error** (cause + one retry), **disabled** (why, inline), **recovery** (what survived, what to
do). A screen without all five is unfinished.
