# How the open-source meeting tools actually behave

Read from source and from each project's own design/mechanics documents, 2026-10-25. The point is not to admire
them — it is to copy what survives contact with users and to steal the failure modes without paying for them.

| Project | Licence | Stack | ★ | Why it is in this study |
|---|---|---|--:|---|
| **OpenOats** | MIT | macOS, SwiftUI | — | The feature set Kiku rebuilds ([openoats-analysis.md](openoats-analysis.md)) |
| **Steno** (`stenolabs/stenoai`) | MIT | Electron + Python | 1.3 k | Has `DESIGN.md` **and** `MECHANICS.md` — the only project that documents *why* its UI is shaped that way |
| **Meetily** (`Zackriya-Solutions/meetily`) | MIT | Tauri + Rust + Next | **32 k** | The most-used open meeting-notetaker; its recording state machine is the reference |
| **anarlog** (ex-`hyprnote`) | MIT | Rust + Tauri | 9.6 k | "Open source Granola"; calendar + audio-timeline integration |
| **OpenWispr** (`tnfssc/OpenWispr`) | MIT | **Android** keyboard + floating bubble | small | The only **phone** reference: floating mic, in-key dictation, input latency |
| **eg2-transcribe** | MIT | Android LiteRT | small | Status-block honesty and three-phase timing ([analysis](eg2-transcribe-analysis.md)) |
| **ShizuCallRecorder** | GPL-3.0 | Android | 1.8 k | Tiered capture and permission onboarding |
| **Yomu** | AGPL-3.0 | Android | — | Paper visual system, state components |

## The patterns, by moment in the meeting

### 1. Starting

| Project | What happens |
|---|---|
| Meetily | Home is the recording controls; permissions gate the button; `RecordingStatus` machine `RECORDING → STOPPING → PROCESSING_TRANSCRIPTS → SAVING`; a **startup recovery check** looks for recoverable transcripts and offers a recovery dialog |
| Steno | Recording is started from a **pill dock** that coexists with the rest of the app — the window stays fully usable while recording |
| OpenWispr (Android) | The mic opens **on touch-down**, before the tap ends, because *"the first words after tapping were lost"*; a drag or long press abandons the take silently, and the undo history is cleared only once the tap is confirmed |
| OpenOats | Idle dashboard with one start affordance; consent view before the first capture |

**Kiku adopts:** a single large start affordance (Yomu), and **capture opens on tap-down while the session
commits on tap-up** — the OpenWispr trick applied to a 200 ms tap, so the first syllable is never lost, without
the privacy cost of an always-on mic. Meetily's state machine, including the recovery path, becomes Kiku's
`SessionPhase`.

### 2. While it is running

| Project | What the user sees |
|---|---|
| Steno | `PrimaryDock` / `LiveDock` / `LiveTranscriptBar` — a pill dock plus a live transcript bar, so the app remains usable |
| Meetily | `AudioLevelMeter`, `StatusOverlays`, `TranscriptPanel`, `ChunkProgressDisplay`, `ConfidenceIndicator`; sidebar collapses 16 rem → 4 rem |
| OpenWispr (Android) | **In-place voice key**: the user rejected a full-panel voice window *and* a 64 dp strip — *"dictation must take no extra space"*. The key's icon carries the state (warm disc + bars while listening, indigo disc + wave while transcribing) |
| OpenOats | Stacked suggestion cards at fade 1.0 / 0.6 / 0.3 in a `ultraThinMaterial` side panel |

**Kiku adopts:** the live surface is a **dock, not a takeover** (Steno), the dock carries level + elapsed + stop,
and suggestions **peek** rather than open (OpenOats' stack, compressed to a single peek bar on a phone). The
OpenWispr lesson is the constraint: *anything permanently occupying the middle of a phone screen will be
rejected*, so the transcript owns the space and everything else borrows it.

### 3. Speaker names

Only Kiku has a design for this (ADR-0021); nothing in the survey names speakers inline. Closest analogues:
anarlog's calendar attendees and Steno's meeting metadata. **Kiku's inline speaker chip is new work, not a copy**
— which is why it gets a disambiguation card rather than a silent rename.

### 4. Stopping and notes

| Project | What happens |
|---|---|
| Steno | **Transcript-first, notes decoupled.** Transcription always saves a transcript; summary is a separate optional stage behind `auto_summarize_enabled`, and when off the app offers a floating **"Generate notes"** bar. Notes can be generated later, from the note itself |
| Meetily | Stop triggers `PROCESSING_TRANSCRIPTS → SAVING` with `ChunkProgressDisplay`; then the meeting appears in the sidebar |
| OpenOats | Stage 2 cleanup and stage 3 notes run after the meeting; suggestions are gated on demand |

**Kiku adopts:** Steno's split wins outright and matches ADR-0010. A meeting always ends with a transcript file;
notes are an explicit bar with progress, never a silent wait. **`GenerateNotesBar` is the single most reusable
pattern in this survey** — it turns an unavoidable on-device delay into a user-chosen action.

### 5. Finding things later

| Project | Pattern |
|---|---|
| Steno | `CommandPalette.tsx` (⌘K) over meetings; folders; template gallery |
| anarlog | Audio **timeline scrubber** (`audio-player/timeline.tsx`), calendar integration, automations |
| Meetily | Collapsible sidebar, meeting list, notes routes |
| OpenOats | Session list + transcript deep links |

**Kiku adopts:** a search field at the top of Sessions (a phone has no ⌘K), folder chips rather than a folder
tree, and a **timeline scrubber in the session detail** — playback plus transcript highlighting is how you verify
a note, and anarlog's timeline is the model.

### 6. Trust surfaces

| Project | Pattern |
|---|---|
| Steno | `diagnostics-filter.js`: a stdout **allowlist** that forwards only content-free protocol lines (`HEARTBEAT/PROGRESS/SAVED`) and drops content; PostHog payload sanitisers; `live-snapshot-sweep.js` deletes orphaned temp files age-guarded at 60 s |
| Meetily | `AnalyticsConsentSwitch` + `AnalyticsDataModal`, `ComplianceNotification` |
| OpenWispr | API-key storage notes per platform |
| eg2-transcribe | Loaded-artefact identity line (name, size, sha256 prefix, compile time) |

**Kiku adopts:** Steno's *allowlist* idea for the egress audit (log the shape, never the content), the orphan-sweep
age guard (already in ADR-0024), and eg2's artefact identity line next to every loaded model.

### 7. The failures worth inheriting as *knowledge*, not code

From OpenWispr's Android notes — each of these is a bug Kiku will otherwise hit inside a month:

| Finding | Consequence for Kiku |
|---|---|
| `setCommunicationDevice` on every mic start routes audio to the **earpiece** and sets up a call-style route | Only touch audio routing when a Bluetooth SCO device is actually preferred, and clear only what we set |
| Fixed ~2 s silence detection cut off users who pause to think → made a **duration** setting (default 5 s, 0 = off) | Endpointing must be a duration, not a boolean (ADR-0004's VAD config) |
| Toast is suppressed on Android 13+ when notifications are off | State confirmations must be in-app, not toasts |
| Android 16: after hidden-keyboard mode, the app ignores the keyboard's show request until the IME resets itself | Kiku does not hide the keyboard; recorded so it does not try |
| `SET_TEXT` applies asynchronously in contenteditable fields and resets the caret | Kiku inserts into its own fields only — no external-field writing |
| Startup ANR on first launch while models are prepared | Model preparation is never on the first-frame path (ADR-0024 leases + a warm-up state) |

## What the phone changes

Every desktop project above assumes: a large window, a permanent sidebar, a keyboard shortcut, and a mouse. A
phone has none of those. The four rules Kiku derives:

1. **One primary action per screen.** Idle = start. Live = stop. Notes = generate. Everything else is behind a
   deliberate gesture, never competing for the same thumb.
2. **Nothing takes space it does not earn.** The transcript is the product; suggestions, docks, and bars borrow
   the bottom 88–160 dp and hand it back on scroll.
3. **Reachability is a feature.** Primary controls live in the lower 40 % of the screen; a bottom sheet, not a
   top dialog.
4. **Every wait is named.** Preparation, transcription, notes, download — each shows what it is doing and how far
   along, in the style eg2-transcribe insists on.

## Verdict

There is very little to invent in this app. The flows are solved by Steno and Meetily, the live dock by Steno,
the recovery path by Meetily, the honesty about state by eg2-transcribe, and the Android pitfalls by OpenWispr.
The genuinely new design in Kiku is **speaker identification on a phone**, and the screen-real-estate budget that
makes the rest fit — which is what [flows.md](../design/flows.md) is for.
