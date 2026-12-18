# OpenOats: what it actually does, and what carries over

An analysis of `yazinsai/OpenOats` (MIT, Swift/SwiftUI, ~62k lines) as the behavioural specification for
Kiku. Read at the commit this repo's `docs/features/openoats-parity.md` was written against.

## Shape of the app

```
OpenOats/Sources/OpenOats/
├── App/          AppContainer, AppCoordinator, LiveSessionController, MeetingDetectionController,
│                 MenuBarController, NotesController            ← orchestration
├── Audio/        MicCapture, SystemAudioCapture, AudioRecorder  ← capture
├── Transcription/ TranscriptionEngine, StreamingTranscriber, ParakeetBackend, Qwen3Backend,
│                 DiarizationManager, BatchAudioTranscriber, AcousticEchoFilter
├── Intelligence/  SuggestionEngine, KnowledgeBase, NotesEngine, ConversationState,
│                 RealtimeGate, SidecastEngine, OllamaEmbedClient, VoyageClient
├── Meeting/      MeetingDetector, CalendarManager, SpeakerNameSeeder, NotificationService
├── Storage/      SessionRepository, GranaryImporter, TemplateStore
├── Models/       Utterance, Speaker, TranscriptStore, SuggestionModels
├── Views/        ~29 screens and panels
└── Settings/     SettingsStore, SettingsTypes
```

The architecture that matters: **orchestration is separated from capture, transcription, intelligence and
storage**, and every one of those is behind a protocol. That is the structure Kiku's `pipeline/` + `ml/`
split reproduces.

## Capture

- `MicCapture` — `AVAudioEngine` tap, optional voice processing (AEC) via `setVoiceProcessingEnabled(true)`.
  Notable bug they documented: on a 3-mic MacBook array, averaging channels causes destructive interference and
  ~25 dB attenuation, so they take **channel 0 directly** while the level meter reads the raw multi-channel
  buffer and stays full — "making the bug invisible at runtime".
- `SystemAudioCapture` — Core Audio process tap, with a genuinely exhaustive `SystemAudioDiagnosticsEvent`
  (requested output device, resolved device, transport type, process count, tap id, aggregate device, ioProc
  status, cleanup status, retry index). **This is the standard to copy for Android capture failures**: a named
  cause per attempt, not "recording failed".
- `AudioRecorder` — writes two CAF files, keeps **timing anchors** (frame → wall-clock) per stream, muxes to one
  M4A at finalisation.

**Kiku translation:** mic via `AudioRecord(VOICE_COMMUNICATION)`; system audio via
`AudioPlaybackCapture` (public) or the `AudioPolicy` path (privileged); keep the anchors concept, because
mapping a stream's samples to wall-clock is what makes cross-stream alignment and diarization timelines work.

## Transcription

- `StreamingTranscriber` — Silero VAD on **4096-sample chunks (256 ms)**, a **2-chunk preroll**, **1 s minimum
  speech** ("Parakeet TDT requires >= 1s of audio; shorter segments produce unreliable output"), 5 trailing
  words of `previousContext` for continuity, partial hypotheses skipped for cloud backends because upload+poll
  stalls the VAD loop.
- `TranscriptionBackend` protocol — `displayName`, `checkStatus()`, `prepare(onStatus:onProgress:)`,
  `transcribe(_ samples: [Float], locale:, previousContext:)`, `clearModelCache()`. **This is the interface
  Kiku's ASR slot should have**, with the model list swapped for deliverables.
- `DiarizationManager` — LS-EEND on the system stream only; `dominantSpeaker(from:to:)` picks the cluster with
  the largest timeline overlap; `speaker(forDiarizerIndex:)` maps index 0 → `.them`, n → `.remote(n+1)`, and
  documents *why* the mapping must not depend on how many clusters exist so far.

## Intelligence

`SuggestionEngine` + `KnowledgeBase` + `RealtimeGate`:

1. `SuggestionTriggerKind` has eight values, collapsed to `RealtimeTriggerKind` of `question` / `claim` /
   `topic` / `general` for the realtime path.
2. KB retrieval returns `KBContextPack` — matched text plus **relative path, folder breadcrumb, document title,
   header breadcrumb, and the previous/next sibling text**. The siblings are how a suggestion can be quoted
   with enough context to be useful.
3. `RealtimeGate` decides surfacing with `SuggestionDecision(shouldSurface, confidence, relevanceScore,
   helpfulnessScore, timingScore, noveltyScore, reason, trigger)`.
4. Verbosity sets both cooldown (90/45/15 s) and a **threshold multiplier** (1.0/0.85/0.70).
5. `suggestedAnglesRecentlyShown` on the conversation state prevents repetition.

`ConversationState` is the spine: `currentTopic`, `shortSummary`, `openQuestions`, `activeTensions`,
`recentDecisions`, `themGoals`, `suggestedAnglesRecentlyShown`, `lastUpdatedAt`. Every gate and every
suggestion reads it. **It is also where the meeting title comes from**, which is why Kiku's auto-title is free
([ADR-0016](../adr/0016-note-templates-and-auto-title.md)).

## Notes and files

- `NotesEngine` → `MarkdownMeetingWriter`, following `docs/meeting-format-spec.md` (`openoats/v1`).
- Templates from `TemplateStore`; `NotesTemplateResolver` picks one; `MarkdownMeetingWriter` patches an existing
  file in place so stage 3 *inserts* rather than rewrites.
- `LiveTranscriptCleaner` (cheap, per-utterance) and `BatchTextCleaner` (whole transcript) — the two-cleaner
  split Kiku adopts in [ADR-0018](../adr/0018-transcript-cleanup-two-cleaners.md).
- `AcousticEchoFilter` drops utterances that echo the far end.

## Meeting detection

`MeetingDetector` reads **which processes hold the input device** (`kAudioProcessPropertyIsRunningInput` per
Core Audio process, macOS 14+), correlates with running meeting apps (`meeting-apps.json` maps bundle IDs to
names: `us.zoom.xos`, `com.microsoft.teams2`, `com.apple.FaceTime`, `com.cisco.webexmeetingsapp`,
`app.tuple.app`, …), and raises a notification with accept / not-a-meeting / dismiss / timeout. It explicitly
does **not** capture audio to detect — only activation status.

Android analogue: `AudioManager.registerAudioRecordingCallback` gives the **recording configs and UIDs**, which
is the closest public signal, plus `UsageStatsManager` for the foreground app.

## UI and interaction patterns worth copying

Screens (by size): `MeetingDetailPane` (4,136 lines — session detail + transcript + notes), `SettingsView`
(1,654), `IdleHomeDashboardView` (1,129), `NotesView` (954), `HomeTimelineWorkspaceView` (923), `ContentView`
(866), `ControlBar` (539), `CalendarSettingsView` (489), `SidecastSettingsTab` (450), `SidecastPanelContent`
(357), `TranscriptView` (241), `MenuBarPopoverView` (257), `SuggestionPanelContent` (134), `MiniBarContent`
(126).

What is worth porting, concretely:

| Pattern | Detail |
|---|---|
| **Button state matrix** | `OpenOatsProminentButtonStyle`: pressed scale **0.985** at **120 ms**; disabled fill 26% (light) / 38% (dark) opacity, white border 16%/5%, **shadow removed**; padding and corner radius per control size |
| **Suggestion hierarchy** | index 0 opacity 1.0, index 1 0.6, index 2+ 0.3, animated 300 ms; primary card tinted `accentColor.opacity(0.06)`, others `primary.opacity(0.03)`; evidence breadcrumb with a doc icon first; match score in monospaced type |
| **Transcript entry animation** | `withAnimation(.easeOut(duration: 0.2))`, `.transition(.opacity.combined(with: .scale))`, scroll only when already at the bottom |
| **Audio meter** | level animated at `easeOut(0.1)` (bar) and `easeOut(0.08)` (mini bar) — fast enough to feel live, slow enough not to jitter |
| **Detail pane transition** | `.snappy(duration: 0.18, extraBounce: 0)` |
| **Consent screen** | A blocking gate before first recording, in plain language, with the legal risk stated rather than implied |
| **Mini bar** | A tiny always-on-top strip: state dot, elapsed time, level, stop — the precedent for Kiku's recording chip |

## What does not carry over

- **Cloud providers** (OpenRouter, Requesty, Voyage, AssemblyAI, ElevenLabs, Cohere) — [ADR-0001](../adr/0001-everything-runs-on-the-phone.md).
- **macOS-specific capture** (Core Audio process taps, `setVoiceProcessingEnabled`, input device selection) — the
  Android equivalents are different APIs with different failure modes.
- **Sidecast** (multi-persona sidebar) — deferred; it multiplies LLM load per suggestion.
- **Keychain, menu bar, DMG updater, Apple Notes mirroring** — replaced by Android equivalents.

## The honest gap

OpenOats runs on a Mac with a wall socket, 16 GB of RAM and a CoreML ANE. Kiku runs on a phone that is
simultaneously running the meeting app, holding a call, and thermally throttling. Every number that OpenOats
reports (model size, latency, concurrent model count) has to be re-established on the phone before it can be
assumed — which is why `scripts/run-speed-benchmark.sh` is part of the first release, not a later nicety.
