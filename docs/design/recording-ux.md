# Recording, live preview, and speakers — the interaction spec

Companion to [flows.md](flows.md) (layout budget) and [ADR-0025/0026](../adr/0025-the-live-surface-is-a-dock-plus-a-sheet.md).
Everything here is a decision with a reason; nothing is a mood.

## 1. Pre-flight: the three-second decision

Tapping start does **not** begin immediately when something would surprise the reader. It opens a **pre-flight
sheet** (55 %) that answers three questions in the order they are asked:

```
┌───────────────────────────────────────┐
│ Start a meeting                       │
│                                       │
│ ● Microphone                 ✓ ready  │   tier, with what it will and will not capture
│ ○ Microphone + playback      needs    │   ○ + "captures Zoom/Meet audio; stops when
│                              consent  │        the screen locks"   ← from the probe
│ ○ Privileged (Shizuku)       not set  │   ○ + "records both sides of calls" + setup link
│                                       │
│ Expected: Ana, Ben (Acme renewal)     │   calendar attendees → also the naming candidates
│ Models: Parakeet ✓ · notes not yet    │   readiness, with an artefact identity line
│ Est. storage: 0 MB · battery ~2 h     │   honest numbers, not reassurance
│                                       │
│         [ Cancel ]      [ Start ]     │
└───────────────────────────────────────┘
```

- The tier rows carry the *consequence*, not the mechanism: "stops when the screen locks" is the sentence the
  probe result earns; "privileged shell access" is not.
- If the chosen tier cannot work (no playback consent yet, Shizuku absent), the row is disabled **with the
  reason inline** — never a silent downgrade.
- Pre-flight is skipped entirely when the reader has a stored default and nothing has changed; the disc starts
  at once and a one-line snackbar-in-dock says which tier started.

## 2. Start: the first syllable is the requirement

| Moment | Rule |
|---|---|
| Tap-down | capture opens immediately (OpenWispr: ~45 ms warm) |
| Tap-up | session commits; the dock appears within one frame |
| Abandon | dragging off the disc before tap-up cancels silently, writes nothing, leaves no file |
| First speech | the dock shows a "listening" state until the first segment arrives |
| No speech for 20 s | dock hint: "No audio yet — check input" with a one-tap **Diagnostics** action |

The dock's elapsed timer starts at the tap-down, not at the first transcript, because the audio before the first
word is still part of the meeting.

## 3. Live preview: three text states, one rule

A streaming recogniser produces text that can still change. The UI must never pretend otherwise.

| State | Appearance | Interactive? |
|---|---|---|
| **Provisional** | the newest segment only, `ink-muted`, with a 2 px breathing dot in the speaker chip | **no** — not selectable, not copyable, not tappable. It will change |
| **Finalizing** | segment closed, text at full ink, a small spinner replaces the chip dot | yes (long-press actions still work) |
| **Final** | cleaned text, cleanup status honoured (ADR-0018) | yes, fully |

Rules:

1. **At most one provisional segment is shown.** Older provisional text is replaced by its final form or removed;
   a second provisional line is how you get a transcript that contradicts itself on screen.
2. **Provisional text is never persisted.** The session store only ever holds final segments, so a crash cannot
   leave half-revised sentences in the file.
3. **A provisional segment longer than ~12 s** is force-finalized with a note in diagnostics — the recogniser is
   stuck, and a wall of grey text is worse than a slightly worse sentence.
4. **Scroll position wins.** New text never yanks the view when the reader has scrolled up; the "jump to live"
   pill appears instead.
5. **Cleanup never runs on provisional text**, so the reader never sees a sentence punctuated twice.

### Two level meters, not one

When both streams are captured, the dock shows **two thin bars** stacked: mic (left dot) and system (right dot).
The single most common capture question in the field is "is *their* audio actually coming through?", and one
merged meter cannot answer it. A bar that has been silent for 30 s while the other moves gets a `warn` tint and
a one-tap diagnostics action.

## 4. Speakers, in the live view

The chip is the whole surface — 48 dp touch target, three visual states:

| Chip | Meaning | Tap | Long-press |
|---|---|---|---|
| `You` (filled) | owner print matched | profile sheet | rename / stop identifying me |
| `Ana` (filled) | identified participant | profile sheet (meetings together, rename) | rename |
| `Speaker 2` (outlined) | diarized, unnamed | **disambiguation card** | rename / merge into… |
| `Speaker 2` (dashed) | diarized, low confidence or too little speech | same, with the reason shown | merge |

- The disambiguation card offers at most **three** candidates with their scores, plus "Not this person" and
  "Someone new" (which creates a profile). Naming is two taps, never automatic (ADR-0021).
- **Naming is retroactive and immediate**: naming `Speaker 2` relabels every past segment in the session, not
  just future ones, and the transcript animates the change in ≤120 ms so it does not look like a glitch.
- **`ATTRIBUTE` mode is offered once**, after the first meeting ends: "Name the voices you heard?" — with the
  same disambiguation card per cluster. This is the only place enrolment is proposed.
- `You` with **uncertain** owner confidence renders as `You?` and, when tapped, asks once whether to enrol the
  owner's voice (ADR-0026).

## 5. Interruptions, each with one sentence and one action

| Event | UI | Action |
|---|---|---|
| Incoming call | dock turns `warn`, capture auto-pauses | "Resume" / "End meeting" |
| Screen locked (playback tier) | dock notice + timeline marker | "Resume capture" (needs the consent tap again) |
| Bluetooth route change | one-line dock note naming the new device | none needed, informational |
| Mic taken by another app | `warn` + capture paused | "Reclaim microphone" |
| Storage below threshold | `error` strip above the dock, names the model to delete | open Models & storage |
| Battery saver engaged | note in dock | "Keep running" (foreground service stays) |

Each is a **state of the dock**, not a dialog — a meeting should not be interrupted by a modal because a cable
moved.

## 6. Stop

One tap, no confirmation, because the transcript is already saved (Steno). A sheet then offers exactly three
things: **Generate notes**, **Open transcript**, **Done**. If the session captured both streams, the sheet also
reports the split ("12 min · both sides") so the reader knows what they got.

## 7. Recovery

When a session ended without a stop (process death, crash, device reboot):

```
┌───────────────────────────────────────┐
│ A meeting ended unexpectedly          │
│ 42 utterances · 23 min · yesterday    │
│ Transcript saved. Notes not generated.│
│      [ Generate notes ]  [ Open ]     │
└───────────────────────────────────────┘
```

Recovery is a card on Now, never a dialog on launch — launch is the worst moment to interrupt someone. If the
file is unreadable, the card says which segment range survived and offers the diagnostic copy action.

## 8. Ask, during the meeting

An **Ask** field lives in the suggestion sheet, not on the main screen: one line, "Ask about this meeting…",
pushing the sheet to full height while typing. Answers stream into a card whose first line is the answer and
whose second line is the citation chips (ADR-0023). Ask bypasses the gate, and the card says so with a small
"you asked" affordance — the reader can always tell what the model volunteered from what they requested.

## 9. Copy that matters

| Where | Copy |
|---|---|
| No owner enrolment | "Speaker identification is off — the microphone is treated as you" |
| Tier: playback | "Captures app audio. Stops if you lock the screen." |
| Tier: privileged | "Records both sides of calls. Needs Shizuku set up." |
| Low system level | "No audio from the other side yet" |
| Provisional | (none — the greyed text is the signal) |
| Naming | "Who was Speaker 2?" |
| Post-meeting | "Name the voices you heard?" |
| Stop sheet | "Transcript saved · 23 min · both sides" |
| Recovery | "Transcript saved. Notes not generated." |

## 10. Accessibility and one-handed use

- Live transcript updates use `liveRegion = Politeness`, never `announceForAccessibility` (deprecated in
  Android 16).
- The level meter is decorative (`contentDescription = null`); the dock's timer text carries the state in words.
- Colour is never the only signal: paused = icon + word, warn = icon + word.
- Stop and start are ≥ 56 dp and sit in the lower 40 % of the screen; nothing critical is above 338 dp from the
  bottom.
- Reduce-motion collapses the provisional breathing dot and the naming animation to fades (ui-language.md).
